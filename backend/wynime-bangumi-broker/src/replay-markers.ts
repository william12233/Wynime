import type {
  Env,
  OAuthStateRecord,
  OAuthTicketRecord,
  PlaybackChange,
  PlaybackServerChange,
  PlaybackSyncRequest,
  PlaybackSyncResponse,
  SessionRecord,
} from "./protocol";
import { isPlaybackChangeNewer } from "./playback-policy";
import { executeAccountCommand, type AccountCommand } from "./account-ops";
import type { CollectionRemoval } from "./collection-removal";
import {
  cancelRemovalJob,
  confirmRemovalJobRecord,
  deleteWebSession,
  getRemovalJob,
  getWebSession,
  listJobs,
  nextRemovalAlarmAt,
  putWebSession,
  retryRemovalJob,
  runRemovalJobs,
  upsertRemovalJob,
  webSessionStatus,
  type StoredBangumiWebSession,
} from "./removal-jobs";

interface StoredPlaybackRecord extends PlaybackServerChange {
  deviceId: string;
  cursor: number;
}

type RpcCommand =
  | AccountCommand
  | { op: "putCollectionRemoval"; userKey: string; record: CollectionRemoval }
  | { op: "getCollectionRemoval"; userKey: string; subjectId: number; now: number }
  | {
      op: "oauthStart";
      stateHash: string;
      record: OAuthStateRecord;
    }
  | {
      op: "oauthComplete";
      stateHash: string;
      ticketHash?: string;
      ticket?: OAuthTicketRecord;
      error?: string;
    }
  | {
      op: "oauthResult";
      stateHash: string;
      now: number;
    }
  | {
      op: "oauthState";
      stateHash: string;
      now: number;
    }
  | {
      op: "peekTicket";
      ticketHash: string;
      now: number;
    }
  | {
      op: "consumeTicket";
      ticketHash: string;
      now: number;
    }
  | {
      op: "putSession";
      sessionHash: string;
      record: SessionRecord;
    }
  | {
      op: "replaceSession";
      oldSessionHash: string;
      newSessionHash: string;
      record: SessionRecord;
    }
  | {
      op: "getSession";
      sessionHash: string;
      now: number;
    }
  | {
      op: "deleteSession";
      sessionHash: string;
    }
  | { op: "putWebSession"; record: StoredBangumiWebSession; now: number }
  | { op: "getWebSessionStatus"; accountId: string }
  | { op: "deleteWebSession"; accountId: string; now: number }
  | {
      op: "upsertRemovalJob";
      accountId: string;
      bangumiUserKey: string;
      subjectId: number;
      mutationId: string | null;
      now: number;
    }
  | { op: "getRemovalJob"; accountId: string; subjectId: number }
  | { op: "listRemovalJobs"; accountId: string }
  | { op: "cancelRemovalJob"; accountId: string; subjectId: number; now: number }
  | { op: "retryRemovalJob"; accountId: string; subjectId: number; now: number }
  | { op: "confirmRemovalJob"; accountId: string; subjectId: number; now: number }
  | { op: "runRemovalJobs"; accountId?: string; limit?: number }
  | {
      op: "playbackSync";
      userKey: string;
      request: PlaybackSyncRequest;
      now: number;
    };

export class ReplayMarker {
  constructor(
    private readonly state: DurableObjectState,
    private readonly env: Env,
  ) {}

  async fetch(request: Request): Promise<Response> {
    if (request.method !== "POST") {
      return json({ ok: false, error: "method_not_allowed" }, 405);
    }

    try {
      const command = (await request.json()) as RpcCommand;
      const result = await this.execute(command);
      return json({ ok: true, result });
    } catch {
      return json({ ok: false, error: "durable_object_request_failed" }, 400);
    }
  }

  async alarm(): Promise<void> {
    const result = await runRemovalJobs(this.state.storage, this.env, { limit: 3 });
    await this.scheduleRemovalAlarm(result.nextAlarmAt);
  }

  private async scheduleRemovalAlarm(at: number | null): Promise<void> {
    if (at === null || typeof this.state.storage.setAlarm !== "function") return;
    const existing = await this.state.storage.getAlarm();
    const target = Math.max(at, Date.now() + 1000);
    if (existing === null || target < existing) {
      await this.state.storage.setAlarm(target);
    }
  }

  private async execute(command: RpcCommand): Promise<unknown> {
    switch (command.op) {
      case "putWebSession": {
        const result = await putWebSession(this.state.storage, command.record, command.now);
        await this.scheduleRemovalAlarm(await nextRemovalAlarmAt(this.state.storage));
        return result;
      }
      case "getWebSessionStatus":
        return webSessionStatus(await getWebSession(this.state.storage, command.accountId));
      case "deleteWebSession":
        return deleteWebSession(this.state.storage, command.accountId, command.now);
      case "upsertRemovalJob": {
        const job = await upsertRemovalJob(this.state.storage, command);
        await this.scheduleRemovalAlarm(job.nextAttemptAt);
        return job;
      }
      case "getRemovalJob":
        return getRemovalJob(this.state.storage, command.accountId, command.subjectId);
      case "listRemovalJobs":
        return [...(await listJobs(this.state.storage, command.accountId)).values()]
          .sort((left, right) => right.createdAt - left.createdAt);
      case "cancelRemovalJob":
        return cancelRemovalJob(this.state.storage, command.accountId, command.subjectId, command.now);
      case "retryRemovalJob": {
        const job = await retryRemovalJob(
          this.state.storage, command.accountId, command.subjectId, command.now);
        if (job?.status === "queued") await this.scheduleRemovalAlarm(job.nextAttemptAt);
        return job;
      }
      case "confirmRemovalJob":
        return confirmRemovalJobRecord(
          this.state.storage, command.accountId, command.subjectId, command.now);
      case "runRemovalJobs": {
        const result = await runRemovalJobs(this.state.storage, this.env, {
          accountId: command.accountId,
          limit: command.limit,
        });
        await this.scheduleRemovalAlarm(result.nextAlarmAt);
        return result;
      }
      case "putCollectionRemoval":
        await this.state.storage.put("collection-removal:" + storageKeyPart(command.userKey) + ":" + command.record.subjectId, command.record);
        return null;
      case "getCollectionRemoval": {
        const key = "collection-removal:" + storageKeyPart(command.userKey) + ":" + command.subjectId;
        const record = await this.state.storage.get<CollectionRemoval>(key);
        if (!record || record.expiresAt <= command.now) {
          await this.state.storage.delete(key);
          return null;
        }
        return record;
      }
      case "oauthStart":
        await this.state.storage.put(stateKey(command.stateHash), command.record);
        return null;
      case "oauthComplete":
        return this.completeOAuth(command);
      case "oauthResult":
        return this.getOAuthResult(command.stateHash, command.now);
      case "oauthState":
        return this.getOAuthState(command.stateHash, command.now);
      case "peekTicket":
        return this.peekTicket(command.ticketHash, command.now);
      case "consumeTicket":
        return this.consumeTicket(command.ticketHash, command.now);
      case "putSession":
        await this.state.storage.put(sessionKey(command.sessionHash), command.record);
        return null;
      case "replaceSession":
        await this.state.storage.delete(sessionKey(command.oldSessionHash));
        await this.state.storage.put(sessionKey(command.newSessionHash), command.record);
        return null;
      case "getSession":
        return this.getSession(command.sessionHash, command.now);
      case "deleteSession":
        await this.state.storage.delete(sessionKey(command.sessionHash));
        return null;
      case "playbackSync":
        return this.syncPlayback(command.userKey, command.request);
      default:
        return executeAccountCommand(this.state.storage, command);
    }
  }

  private async completeOAuth(command: Extract<RpcCommand, { op: "oauthComplete" }>) {
    const key = stateKey(command.stateHash);
    const state = await this.state.storage.get<OAuthStateRecord>(key);
    if (!state || state.expiresAt <= Date.now() || state.status !== "pending") {
      return { accepted: false };
    }

    if (command.error) {
      await this.state.storage.put(key, {
        ...state,
        status: "error",
        error: command.error,
      } satisfies OAuthStateRecord);
      return { accepted: true };
    }

    if (!command.ticketHash || !command.ticket) {
      throw new Error("completed OAuth state requires a ticket");
    }
    await this.state.storage.put(ticketKey(command.ticketHash), command.ticket);
    await this.state.storage.put(key, {
      ...state,
      status: "complete",
      ticketHash: command.ticketHash,
    } satisfies OAuthStateRecord);
    return { accepted: true };
  }

  private async getOAuthResult(stateHash: string, now: number) {
    const key = stateKey(stateHash);
    const state = await this.state.storage.get<OAuthStateRecord>(key);
    if (!state || state.expiresAt <= now) {
      await this.state.storage.delete(key);
      return { status: "missing" as const };
    }
    if (state.status === "pending") return { status: "pending" as const };
    if (state.status === "error") {
      return { status: "error" as const, error: state.error ?? "oauth_failed" };
    }
    const ticket = state.ticketHash
      ? await this.state.storage.get<OAuthTicketRecord>(ticketKey(state.ticketHash))
      : null;
    if (!ticket || ticket.expiresAt <= now) {
      return { status: "exchanged" as const };
    }
    return {
      status: "complete" as const,
      payloadCiphertext: ticket.payloadCiphertext,
      ticketHash: state.ticketHash,
    };
  }

  private async getOAuthState(stateHash: string, now: number) {
    const key = stateKey(stateHash);
    const state = await this.state.storage.get<OAuthStateRecord>(key);
    if (!state || state.expiresAt <= now) {
      await this.state.storage.delete(key);
      return null;
    }
    return state;
  }

  private async peekTicket(ticketHash: string, now: number) {
    const key = ticketKey(ticketHash);
    const ticket = await this.state.storage.get<OAuthTicketRecord>(key);
    if (!ticket || ticket.expiresAt <= now) {
      await this.state.storage.delete(key);
      return null;
    }
    return ticket.payloadCiphertext;
  }

  private async consumeTicket(ticketHash: string, now: number) {
    const key = ticketKey(ticketHash);
    const ticket = await this.state.storage.get<OAuthTicketRecord>(key);
    if (!ticket || ticket.expiresAt <= now) {
      await this.state.storage.delete(key);
      return null;
    }
    await this.state.storage.delete(key);
    return ticket.payloadCiphertext;
  }

  private async getSession(sessionHash: string, now: number) {
    const key = sessionKey(sessionHash);
    const session = await this.state.storage.get<SessionRecord>(key);
    if (!session || session.expiresAt <= now) {
      await this.state.storage.delete(key);
      return null;
    }
    return session;
  }

  private async syncPlayback(
    userKey: string,
    request: PlaybackSyncRequest,
  ): Promise<PlaybackSyncResponse> {
    const user = storageKeyPart(userKey);
    const cursorKey = "playback-cursor:" + user;
    const initialCursor = Math.max(0, Math.floor(request.cursor));
    return this.state.storage.transaction(async (storage) => {
      const previousCursor = (await storage.get<number>(cursorKey)) ?? 0;
      let cursor = previousCursor;
      let mayNeedPruning = false;
      const accepted: PlaybackSyncResponse["accepted"] = [];
      const touched = new Map<string, StoredPlaybackRecord>();

      for (const change of request.changes) {
        const key = playbackRecordKey(user, change.subjectId, change.episodeId);
        const current = touched.get(key) ?? await storage.get<StoredPlaybackRecord>(key);
        if (current && !isPlaybackChangeNewer(change, current, request.deviceId)) {
          touched.set(key, current);
          continue;
        }

        const next: StoredPlaybackRecord = {
          subjectId: change.subjectId,
          episodeId: change.episodeId,
          positionMs: change.deleted ? 0 : change.positionMs,
          durationMs: change.deleted ? 0 : change.durationMs,
          completed: change.deleted ? false : change.completed,
          lastPlayedAt: change.lastPlayedAt,
          revision: (current?.revision ?? 0) + 1,
          deleted: Boolean(change.deleted),
          deviceId: request.deviceId,
          cursor: ++cursor,
        };
        if (next.completed && !next.deleted && !current?.completed) mayNeedPruning = true;
        await storage.put(key, next);
        touched.set(key, next);
        accepted.push({ subjectId: next.subjectId, episodeId: next.episodeId, revision: next.revision });
      }

      if (cursor !== previousCursor) await storage.put(cursorKey, cursor);

      const serverChanges = new Map<string, StoredPlaybackRecord>();
      if (initialCursor < previousCursor || mayNeedPruning) {
        const records = await storage.list<StoredPlaybackRecord>({ prefix: "playback-record:" + user + ":" });
        if (mayNeedPruning) {
          const completed = [...records.entries()]
            .filter(([, record]) => record.completed && !record.deleted)
            .sort(([, left], [, right]) => left.lastPlayedAt - right.lastPlayedAt);
          const excess = Math.max(0, completed.length - MAX_COMPLETED_RECORDS);
          const keys = completed.slice(0, excess).map(([key]) => key);
          for (let offset = 0; offset < keys.length; offset += 128) {
            await storage.delete(keys.slice(offset, offset + 128));
          }
          for (const key of keys) {
            records.delete(key);
            touched.delete(key);
          }
        }
        for (const [key, record] of records) {
          if (record.cursor > initialCursor) serverChanges.set(key, record);
        }
      }
      for (const [key, record] of touched) serverChanges.set(key, record);

      return {
        cursor,
        serverChanges: [...serverChanges.values()].map(toServerChange)
          .sort((left, right) => left.revision - right.revision),
        accepted,
      };
    });
  }

}

function toServerChange(record: StoredPlaybackRecord): PlaybackServerChange {
  return {
    subjectId: record.subjectId,
    episodeId: record.episodeId,
    positionMs: record.positionMs,
    durationMs: record.durationMs,
    completed: record.completed,
    lastPlayedAt: record.lastPlayedAt,
    revision: record.revision,
    deleted: record.deleted,
  };
}

function storageKeyPart(value: string): string {
  return encodeURIComponent(value);
}

function stateKey(hash: string): string {
  return "oauth-state:" + hash;
}

function ticketKey(hash: string): string {
  return "oauth-ticket:" + hash;
}

function sessionKey(hash: string): string {
  return "session:" + hash;
}

function playbackRecordKey(user: string, subjectId: number, episodeId: number): string {
  return "playback-record:" + user + ":" + String(subjectId) + ":" + String(episodeId);
}

function json(value: unknown, status = 200): Response {
  return new Response(JSON.stringify(value), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" },
  });
}

const MAX_COMPLETED_RECORDS = 10_000;
