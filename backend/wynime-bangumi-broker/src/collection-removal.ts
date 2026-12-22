import { decryptJson } from "./crypto";
import { encryptionKeyRing, fetchResponseWithTimeout } from "./bangumi-api";
import type { BangumiGrant, Env, RemovalJob, RemovalJobStatus, SessionRecord } from "./protocol";

/**
 * Manual-removal compatibility record. When a deletion job exists (account
 * session with a linked Bangumi account), start/status/confirm are backed by
 * the job queue and the server deletes on the user's behalf; the record
 * shape stays readable for older clients. Without a job (legacy session or
 * no web session), the flow degrades to guiding the user to delete on the
 * Bangumi website and confirming through the API.
 */
export interface CollectionRemoval {
  subjectId: number;
  status: "awaiting_web_action" | "confirmed";
  webUrl: string;
  expiresAt: number;
  jobStatus?: RemovalJobStatus;
  mutationId?: string | null;
}

type Rpc = <T>(env: Env, command: object) => Promise<T>;

export interface CollectionRemovalHooks {
  ensureJob: (subjectId: number, mutationId?: string) => Promise<RemovalJob | null>;
  getJob: (subjectId: number) => Promise<RemovalJob | null>;
  runJobs: () => Promise<void>;
  confirmJob: (subjectId: number) => Promise<void>;
}

export async function collectionRemoval(
  request: Request,
  env: Env,
  session: SessionRecord,
  subjectId: number,
  action: "start" | "status" | "confirm",
  rpc: Rpc,
  hooks?: CollectionRemovalHooks,
): Promise<Response> {
  if (!Number.isSafeInteger(subjectId) || subjectId <= 0) return response({ error: "invalid_subject" }, 400);
  const now = Date.now();
  let record = await rpc<CollectionRemoval | null>(env, {
    op: "getCollectionRemoval", userKey: session.userKey, subjectId, now,
  });
  let job = hooks ? await hooks.getJob(subjectId).catch(() => null) : null;

  if (action === "start") {
    const mutationId = await readMutationId(request);
    if (hooks) {
      job = await hooks.ensureJob(subjectId, mutationId).catch(() => null);
    }
    record = job
      ? recordFromJob(job, now)
      : {
          subjectId, status: "awaiting_web_action", webUrl: `https://bgm.tv/subject/${subjectId}`,
          expiresAt: now + 60 * 60 * 1000,
        };
    await rpc(env, { op: "putCollectionRemoval", userKey: session.userKey, record });
  }

  if (job && action !== "start") {
    record = recordFromJob(job, now);
  }
  if (!record) return response({ error: "removal_not_found" }, 404);
  if (action === "confirm" && record.status !== "confirmed") {
    if (hooks && job) {
      await hooks.runJobs().catch(() => undefined);
      job = await hooks.getJob(subjectId).catch(() => job);
      if (job?.status === "confirmed") {
        record = recordFromJob(job, now);
        await rpc(env, { op: "putCollectionRemoval", userKey: session.userKey, record });
        return response(record);
      }
    }
    const grant = await decryptJson<BangumiGrant>(session.payloadCiphertext, encryptionKeyRing(env));
    const base = env.BANGUMI_API_BASE_URL || "https://api.bgm.tv";
    const headers = { authorization: `Bearer ${grant.accessToken}`, accept: "application/json", "user-agent": "Wynime/1.0" };
    let userResponse: Response;
    try {
      userResponse = await fetchResponseWithTimeout(`${base}/v0/me`, { headers });
    } catch {
      return response({ error: "bangumi_verification_failed" }, 502);
    }
    if (!userResponse.ok) return response({ error: "bangumi_authentication_failed" }, userResponse.status === 401 ? 401 : 502);
    const user = await userResponse.json() as { id: number; username: string };
    if (`bangumi:${user.id}` !== grant.userKey || !user.username) return response({ error: "account_mismatch" }, 409);
    let remote: Response;
    try {
      remote = await fetchResponseWithTimeout(
        `${base}/v0/users/${encodeURIComponent(user.username)}/collections/${subjectId}`, { headers });
    } catch {
      return response({ error: "bangumi_verification_failed" }, 502);
    }
    if (remote.status === 404) {
      record = { ...record, status: "confirmed", jobStatus: job ? "confirmed" : record.jobStatus };
      await rpc(env, { op: "putCollectionRemoval", userKey: session.userKey, record });
      if (hooks && job) await hooks.confirmJob(subjectId).catch(() => undefined);
    } else if (remote.ok) {
      record = {
        ...record,
        status: "awaiting_web_action",
        jobStatus: job?.status ?? record.jobStatus,
      };
      await rpc(env, { op: "putCollectionRemoval", userKey: session.userKey, record });
    } else {
      return response({ error: "bangumi_verification_failed" }, 502);
    }
  }
  return response(record);
}

function recordFromJob(job: RemovalJob, now: number): CollectionRemoval {
  return {
    subjectId: job.subjectId,
    status: job.status === "confirmed" ? "confirmed" : "awaiting_web_action",
    webUrl: `https://bgm.tv/subject/${job.subjectId}`,
    expiresAt: now + 7 * 24 * 60 * 60 * 1000,
    jobStatus: job.status,
    mutationId: job.mutationId,
  };
}

async function readMutationId(request: Request): Promise<string | undefined> {
  try {
    const text = await request.text();
    if (!text) return undefined;
    const body = JSON.parse(text) as { mutationId?: unknown };
    return typeof body.mutationId === "string" && body.mutationId.length <= 256
      ? body.mutationId
      : undefined;
  } catch {
    return undefined;
  }
}

function response(body: object, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status, headers: { "content-type": "application/json", "cache-control": "no-store" },
  });
}
