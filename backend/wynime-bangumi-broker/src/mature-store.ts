import type {
  MatureKind,
  MatureStoredRecord,
  MatureSyncResponse,
} from "./protocol";

/**
 * Per-account mature library storage. One Durable Object per Wynime account
 * (idFromName(accountId)); payloads arrive already encrypted by the worker
 * with a per-account key, so this object only ever holds ciphertext plus the
 * plaintext ordering fields (kind/plugin/subject ids, modifiedAt, deleted,
 * revision). Nothing here talks to Bangumi.
 */

export interface MatureStoredChange {
  mutationId: string;
  kind: MatureKind;
  pluginId: string;
  subjectId: string;
  modifiedAt: number;
  deleted: boolean;
  payloadCiphertext: string | null;
}

export interface MatureStoreSyncResult {
  cursor: number;
  records: MatureStoredRecord[];
  accepted: MatureSyncResponse["accepted"];
}

type MatureStoreCommand =
  | { op: "sync"; deviceId: string; cursor: number; changes: MatureStoredChange[]; now: number }
  | { op: "clear" }
  | { op: "wipe" };

interface StoredMeta {
  cursor: number;
}

interface StoredMutationResult {
  revision: number;
  changed: boolean;
}

const META_KEY = "meta";
const RECORD_PREFIX = "record:";
const MUTATION_PREFIX = "mutation:";
const STORAGE_BATCH_SIZE = 128;
const MAX_FUTURE_CLOCK_SKEW_MS = 5 * 60 * 1000;
// Tombstones are kept at least this long so a device that stays offline for
// months cannot resurrect a deleted record. They are not proactively pruned;
// only clear/wipe removes them.
export const MATURE_TOMBSTONE_RETENTION_MS = 180 * 24 * 60 * 60 * 1000;

export class MatureLibraryStore {
  constructor(private readonly state: DurableObjectState) {}

  async fetch(request: Request): Promise<Response> {
    if (request.method !== "POST") return json({ ok: false, error: "method_not_allowed" }, 405);
    try {
      const command = (await request.json()) as MatureStoreCommand;
      const result = command.op === "sync"
        ? await this.sync(command)
        : await this.clearAll();
      return json({ ok: true, result });
    } catch {
      return json({ ok: false, error: "mature_store_request_failed" }, 400);
    }
  }

  private async sync(
    command: Extract<MatureStoreCommand, { op: "sync" }>,
  ): Promise<MatureStoreSyncResult> {
    return this.state.storage.transaction(async (storage) => {
      const meta = (await storage.get<StoredMeta>(META_KEY)) ?? { cursor: 0 };
      const initialCursor = meta.cursor;
      const accepted: MatureSyncResponse["accepted"] = [];
      const touched = new Map<string, MatureStoredRecord>();

      for (const change of command.changes) {
        const key = recordKey(change.kind, change.pluginId, change.subjectId);
        const mutationKey = MUTATION_PREFIX + change.mutationId;
        const prior = await storage.get<StoredMutationResult>(mutationKey);
        if (prior) {
          // Idempotent replay: return the original outcome, and include the
          // current authoritative record so the caller converges.
          accepted.push({ mutationId: change.mutationId, revision: prior.revision });
          const current = touched.get(key) ?? await storage.get<MatureStoredRecord>(key);
          if (current) touched.set(key, current);
          continue;
        }
        const modifiedAt = Math.min(change.modifiedAt, command.now + MAX_FUTURE_CLOCK_SKEW_MS);
        const current = touched.get(key) ?? await storage.get<MatureStoredRecord>(key);
        let result: StoredMutationResult;
        if (current && !isNewer(modifiedAt, command.deviceId, current)) {
          result = { revision: current.revision, changed: false };
          touched.set(key, current);
        } else {
          const revision = ++meta.cursor;
          const record: MatureStoredRecord = {
            kind: change.kind,
            pluginId: change.pluginId,
            subjectId: change.subjectId,
            modifiedAt,
            deviceId: command.deviceId,
            deleted: change.deleted,
            revision,
            payloadCiphertext: change.deleted ? null : change.payloadCiphertext,
          };
          await storage.put(key, record);
          touched.set(key, record);
          result = { revision, changed: true };
        }
        await storage.put(mutationKey, result);
        accepted.push({ mutationId: change.mutationId, revision: result.revision });
      }

      if (meta.cursor !== initialCursor) await storage.put(META_KEY, meta);

      const records = new Map<string, MatureStoredRecord>();
      if (command.cursor <= 0 || command.cursor > initialCursor) {
        // Full snapshot: first sync, or the client's cursor is ahead of the
        // server (cloud data was cleared), so resend everything that exists.
        for (const [key, record] of await storage.list<MatureStoredRecord>({ prefix: RECORD_PREFIX })) {
          records.set(key, record);
        }
      } else if (command.cursor < initialCursor) {
        for (const [key, record] of await storage.list<MatureStoredRecord>({ prefix: RECORD_PREFIX })) {
          if (record.revision > command.cursor) records.set(key, record);
        }
      }
      for (const [key, record] of touched) records.set(key, record);

      return {
        cursor: meta.cursor,
        records: [...records.values()].sort((left, right) => left.revision - right.revision),
        accepted,
      };
    });
  }

  private async clearAll(): Promise<{ cleared: number }> {
    const entries = await this.state.storage.list();
    const keys = [...entries.keys()];
    const cleared = keys.filter((key) => key.startsWith(RECORD_PREFIX)).length;
    for (let offset = 0; offset < keys.length; offset += STORAGE_BATCH_SIZE) {
      await this.state.storage.delete(keys.slice(offset, offset + STORAGE_BATCH_SIZE));
    }
    return { cleared };
  }
}

function isNewer(modifiedAt: number, deviceId: string, current: MatureStoredRecord): boolean {
  if (modifiedAt !== current.modifiedAt) return modifiedAt > current.modifiedAt;
  // Same-millisecond edits resolve deterministically by device id so every
  // device computes the same winner.
  return deviceId > current.deviceId;
}

function recordKey(kind: MatureKind, pluginId: string, subjectId: string): string {
  return RECORD_PREFIX + kind + ":" + encodeURIComponent(pluginId) + ":" + encodeURIComponent(subjectId);
}

function json(value: unknown, status = 200): Response {
  return new Response(JSON.stringify(value), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" },
  });
}
