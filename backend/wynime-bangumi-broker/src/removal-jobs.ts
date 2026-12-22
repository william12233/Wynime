import {
  decryptEnvelopeJson,
  decryptJson,
  encryptJson,
  randomToken,
  type EnvelopeCiphertext,
} from "./crypto";
import {
  derivedEncryptionKey,
  encryptionKeyRing,
  exchangeBangumiToken,
  fetchResponseWithTimeout,
} from "./bangumi-api";
import type {
  AccountRecord,
  BangumiGrant,
  BangumiWebSessionStatus,
  Env,
  RemovalJob,
} from "./protocol";

/**
 * Bangumi web-session storage and the collection-removal job queue.
 *
 * The web session cookie is envelope-encrypted with a per-account KEK and
 * AAD bound to the account; it is only decrypted inside the job executor.
 * Jobs are created when a subject tombstone syncs, run serially per account
 * from the global Durable Object alarm (and opportunistically during
 * reconcile), and confirm deletion through the Bangumi API returning 404.
 */

export interface StoredBangumiWebSession {
  accountId: string;
  bangumiUserKey: string | null;
  envelope: EnvelopeCiphertext;
  cookieNames: string[];
  userAgent: string;
  expiresAt: number | null;
  createdAt: number;
  updatedAt: number;
  lastVerifiedAt: number | null;
  status: "active" | "invalid";
}

type JobStorage = DurableObjectStorage | DurableObjectTransaction;

interface WebSessionCookie {
  name: string;
  value: string;
}

const WEB_SESSION_PREFIX = "bangumi-web-session:";
const JOB_PREFIX = "removal-job:";
const MAX_ATTEMPTS = 5;
const WEB_FETCH_TIMEOUT_MS = 8_000;
const DEFAULT_WEB_BASE_URL = "https://bgm.tv";
const DEFAULT_API_BASE_URL = "https://api.bgm.tv";

export function webSessionKey(accountId: string): string {
  return WEB_SESSION_PREFIX + accountId;
}

export function removalJobKey(accountId: string, subjectId: number): string {
  return JOB_PREFIX + accountId + ":" + subjectId;
}

export function webSessionAad(accountId: string): string {
  return "bangumi-web-session:" + accountId;
}

export function webSessionKek(env: Env, accountId: string) {
  return derivedEncryptionKey(env, ":bangumi-web-session:" + accountId);
}

export async function getWebSession(
  storage: JobStorage,
  accountId: string,
): Promise<StoredBangumiWebSession | null> {
  return (await storage.get<StoredBangumiWebSession>(webSessionKey(accountId))) ?? null;
}

export function webSessionStatus(
  record: StoredBangumiWebSession | null,
): BangumiWebSessionStatus {
  if (!record) {
    return {
      authorized: false,
      status: "missing",
      cookieNames: [],
      userAgent: null,
      expiresAtMillis: null,
      lastVerifiedAtMillis: null,
      updatedAtMillis: null,
    };
  }
  return {
    authorized: true,
    status: record.status,
    cookieNames: record.cookieNames,
    userAgent: record.userAgent,
    expiresAtMillis: record.expiresAt,
    lastVerifiedAtMillis: record.lastVerifiedAt,
    updatedAtMillis: record.updatedAt,
  };
}

/** Stores a fresh web session and re-queues jobs waiting for authorization. */
export async function putWebSession(
  storage: JobStorage,
  record: StoredBangumiWebSession,
  now: number,
): Promise<{ resumedJobs: number }> {
  await storage.put(webSessionKey(record.accountId), record);
  let resumedJobs = 0;
  for (const [key, job] of await listJobs(storage, record.accountId)) {
    if (job.status === "awaiting_auth") {
      await storage.put(key, {
        ...job,
        status: "queued",
        nextAttemptAt: now,
        updatedAt: now,
        lastError: null,
      } satisfies RemovalJob);
      resumedJobs++;
    }
  }
  return { resumedJobs };
}

/** Destroys the stored cookie and parks queued jobs in awaiting_auth. */
export async function deleteWebSession(
  storage: JobStorage,
  accountId: string,
  now: number,
): Promise<{ deleted: boolean; pausedJobs: number }> {
  const existed = Boolean(await getWebSession(storage, accountId));
  await storage.delete(webSessionKey(accountId));
  let pausedJobs = 0;
  for (const [key, job] of await listJobs(storage, accountId)) {
    if (job.status === "queued" || job.status === "running") {
      await storage.put(key, {
        ...job,
        status: "awaiting_auth",
        updatedAt: now,
        lastError: "web_session_revoked",
      } satisfies RemovalJob);
      pausedJobs++;
    }
  }
  return { deleted: existed, pausedJobs };
}

export async function listJobs(
  storage: JobStorage,
  accountId?: string,
): Promise<Map<string, RemovalJob>> {
  const prefix = accountId ? JOB_PREFIX + accountId + ":" : JOB_PREFIX;
  return storage.list<RemovalJob>({ prefix });
}

export async function getRemovalJob(
  storage: JobStorage,
  accountId: string,
  subjectId: number,
): Promise<RemovalJob | null> {
  return (await storage.get<RemovalJob>(removalJobKey(accountId, subjectId))) ?? null;
}

export async function upsertRemovalJob(
  storage: JobStorage,
  input: {
    accountId: string;
    bangumiUserKey: string;
    subjectId: number;
    mutationId: string | null;
    now: number;
  },
): Promise<RemovalJob> {
  const key = removalJobKey(input.accountId, input.subjectId);
  const existing = await storage.get<RemovalJob>(key);
  const active = existing && existing.status !== "confirmed" && existing.status !== "cancelled";
  if (active && existing.bangumiUserKey === input.bangumiUserKey) {
    const session = await getWebSession(storage, input.accountId);
    const next: RemovalJob = {
      ...existing,
      mutationId: input.mutationId ?? existing.mutationId,
      status: existing.status === "failed"
        ? "queued"
        : existing.status === "awaiting_auth" && session
          ? "queued"
          : existing.status,
      attempts: existing.status === "failed" ? 0 : existing.attempts,
      nextAttemptAt: existing.status === "running" ? existing.nextAttemptAt : input.now,
      updatedAt: input.now,
    };
    await storage.put(key, next);
    return next;
  }
  const job: RemovalJob = {
    jobId: randomToken(18),
    accountId: input.accountId,
    bangumiUserKey: input.bangumiUserKey,
    subjectId: input.subjectId,
    mutationId: input.mutationId,
    status: "queued",
    attempts: 0,
    nextAttemptAt: input.now,
    createdAt: input.now,
    updatedAt: input.now,
    lastError: null,
    confirmedAt: null,
  };
  await storage.put(key, job);
  return job;
}

export async function cancelRemovalJob(
  storage: JobStorage,
  accountId: string,
  subjectId: number,
  now: number,
  reason = "cancelled",
): Promise<RemovalJob | null> {
  const key = removalJobKey(accountId, subjectId);
  const job = await storage.get<RemovalJob>(key);
  if (!job) return null;
  if (job.status === "confirmed" || job.status === "cancelled") return job;
  const next: RemovalJob = { ...job, status: "cancelled", updatedAt: now, lastError: reason };
  await storage.put(key, next);
  return next;
}

export async function retryRemovalJob(
  storage: JobStorage,
  accountId: string,
  subjectId: number,
  now: number,
): Promise<RemovalJob | null> {
  const key = removalJobKey(accountId, subjectId);
  const job = await storage.get<RemovalJob>(key);
  if (!job) return null;
  if (job.status !== "failed" && job.status !== "awaiting_auth" && job.status !== "queued") {
    return job;
  }
  const session = await getWebSession(storage, accountId);
  const next: RemovalJob = {
    ...job,
    status: session ? "queued" : "awaiting_auth",
    attempts: job.status === "failed" ? 0 : job.attempts,
    nextAttemptAt: now,
    updatedAt: now,
    lastError: session ? null : "web_session_missing",
  };
  await storage.put(key, next);
  return next;
}

export async function confirmRemovalJobRecord(
  storage: JobStorage,
  accountId: string,
  subjectId: number,
  now: number,
): Promise<RemovalJob | null> {
  const key = removalJobKey(accountId, subjectId);
  const job = await storage.get<RemovalJob>(key);
  if (!job || job.status === "confirmed") return job ?? null;
  const next: RemovalJob = {
    ...job,
    status: "confirmed",
    updatedAt: now,
    confirmedAt: now,
    lastError: null,
  };
  await storage.put(key, next);
  return next;
}

/** Unlink keeps a cancelled audit record; account deletion removes jobs. */
export async function clearRemovalJobsForAccount(
  storage: JobStorage,
  accountId: string,
  now: number,
  deleteJobs: boolean,
): Promise<void> {
  await storage.delete(webSessionKey(accountId));
  for (const [key, job] of await listJobs(storage, accountId)) {
    if (deleteJobs) {
      await storage.delete(key);
    } else if (job.status !== "confirmed" && job.status !== "cancelled") {
      await storage.put(key, {
        ...job,
        status: "cancelled",
        updatedAt: now,
        lastError: "bangumi_unlinked",
      } satisfies RemovalJob);
    }
  }
}

export async function nextRemovalAlarmAt(
  storage: JobStorage,
): Promise<number | null> {
  let next: number | null = null;
  for (const job of (await listJobs(storage)).values()) {
    if (job.status === "queued" && (next === null || job.nextAttemptAt < next)) {
      next = job.nextAttemptAt;
    }
  }
  return next;
}

export interface RemovalRunResult {
  processed: Array<{
    accountId: string;
    subjectId: number;
    mutationId: string | null;
    status: RemovalJob["status"];
  }>;
  nextAlarmAt: number | null;
}

/**
 * Runs due jobs, at most one per account per pass so deletions for one
 * Bangumi account stay serial. Safe to call from the alarm and from sync.
 */
export async function runRemovalJobs(
  storage: JobStorage,
  env: Env,
  options: { accountId?: string; limit?: number; now?: number } = {},
): Promise<RemovalRunResult> {
  const now = options.now ?? Date.now();
  const limit = options.limit ?? 3;
  const due = [...(await listJobs(storage, options.accountId)).values()]
    .filter((job) => job.status === "queued" && job.nextAttemptAt <= now)
    .sort((left, right) => left.createdAt - right.createdAt);
  const seenAccounts = new Set<string>();
  const batch: RemovalJob[] = [];
  for (const job of due) {
    if (seenAccounts.has(job.accountId)) continue;
    seenAccounts.add(job.accountId);
    batch.push(job);
    if (batch.length >= limit) break;
  }
  const processed: RemovalRunResult["processed"] = [];
  for (const job of batch) {
    const result = await executeRemovalJob(storage, env, job, Date.now());
    processed.push({
      accountId: result.accountId,
      subjectId: result.subjectId,
      mutationId: result.mutationId,
      status: result.status,
    });
  }
  return { processed, nextAlarmAt: await nextRemovalAlarmAt(storage) };
}

async function executeRemovalJob(
  storage: JobStorage,
  env: Env,
  job: RemovalJob,
  now: number,
): Promise<RemovalJob> {
  const key = removalJobKey(job.accountId, job.subjectId);
  const save = async (next: RemovalJob): Promise<RemovalJob> => {
    await storage.put(key, next);
    return next;
  };
  const awaitingAuth = (reason: string) =>
    save({ ...job, status: "awaiting_auth", updatedAt: now, lastError: reason });
  const retryOrFail = (reason: string) => {
    const attempts = job.attempts + 1;
    return save({
      ...job,
      status: attempts >= MAX_ATTEMPTS ? "failed" : "queued",
      attempts,
      nextAttemptAt: now + backoffMs(attempts),
      updatedAt: now,
      lastError: reason,
    });
  };

  const session = await getWebSession(storage, job.accountId);
  if (!session) return awaitingAuth("web_session_missing");
  if (session.expiresAt !== null && session.expiresAt <= now) {
    await markSessionInvalid(storage, session, now);
    return awaitingAuth("web_session_expired");
  }

  let cookies: WebSessionCookie[];
  try {
    const payload = await decryptEnvelopeJson<{ cookies: WebSessionCookie[] }>(
      session.envelope,
      webSessionKek(env, job.accountId),
      webSessionAad(job.accountId),
    );
    cookies = payload.cookies.filter(
      (cookie) => /^[A-Za-z0-9_-]+$/.test(cookie.name) && !/[;\r\n]/.test(cookie.value),
    );
    if (cookies.length === 0) throw new Error("empty cookie jar");
  } catch {
    return awaitingAuth("web_session_undecryptable");
  }

  const grant = await loadGrant(storage, env, job);
  if (grant === "not_linked") return awaitingAuth("bangumi_not_linked");
  if (grant === "account_changed") {
    return save({ ...job, status: "cancelled", updatedAt: now, lastError: "bangumi_account_changed" });
  }
  if (!grant) return retryOrFail("bangumi_grant_unavailable");

  await save({ ...job, status: "running", updatedAt: now });
  const webBase = (env.BANGUMI_WEB_BASE_URL || DEFAULT_WEB_BASE_URL).replace(/\/$/, "");
  const subjectUrl = webBase + "/subject/" + job.subjectId;
  const cookieHeader = cookies.map((cookie) => cookie.name + "=" + cookie.value).join("; ");
  const webHeaders = {
    cookie: cookieHeader,
    "user-agent": session.userAgent || "Wynime/1.0",
    accept: "text/html",
  };

  let page: Response;
  try {
    page = await fetchResponseWithTimeout(subjectUrl, {
      headers: { ...webHeaders, referer: webBase + "/" },
      redirect: "manual",
    }, WEB_FETCH_TIMEOUT_MS);
  } catch {
    return retryOrFail("bangumi_web_unreachable");
  }
  if (isAuthRedirect(page) || page.status === 401 || page.status === 403) {
    await markSessionInvalid(storage, session, now);
    return awaitingAuth("web_session_invalid");
  }
  if (!page.ok) return retryOrFail("bangumi_web_http_" + page.status);
  const html = (await page.text()).slice(0, 512 * 1024);
  if (looksLikeLoginPage(html)) {
    await markSessionInvalid(storage, session, now);
    return awaitingAuth("web_session_invalid");
  }
  if (/captcha|recaptcha|hcaptcha|turnstile/i.test(html) && !html.includes("formhash")) {
    return awaitingAuth("captcha_required");
  }

  const form = findDeletionForm(html, job.subjectId);
  if (!form) {
    // No deletion form usually means the subject is not collected anymore;
    // the API check decides.
    const verified = await verifyRemoved(env, grant, job.subjectId);
    if (verified === "removed") return confirmJob(storage, env, job, session, now);
    if (verified === "present") return retryOrFail("deletion_form_not_found");
    return retryOrFail("bangumi_verification_failed");
  }

  let actionUrl: URL;
  try {
    actionUrl = new URL(form.action, webBase + "/");
  } catch {
    return save({ ...job, status: "failed", attempts: job.attempts + 1, updatedAt: now, lastError: "deletion_form_invalid" });
  }
  if (actionUrl.origin !== new URL(webBase).origin) {
    return save({ ...job, status: "failed", attempts: job.attempts + 1, updatedAt: now, lastError: "deletion_form_origin_mismatch" });
  }
  try {
    const posted = await fetchResponseWithTimeout(actionUrl.toString(), {
      method: "POST",
      headers: {
        ...webHeaders,
        referer: subjectUrl,
        "content-type": "application/x-www-form-urlencoded",
      },
      body: new URLSearchParams(form.fields).toString(),
      redirect: "manual",
    }, WEB_FETCH_TIMEOUT_MS);
    if (isAuthRedirect(posted) || posted.status === 401 || posted.status === 403) {
      await markSessionInvalid(storage, session, now);
      return awaitingAuth("web_session_invalid");
    }
  } catch {
    return retryOrFail("bangumi_web_unreachable");
  }

  const verified = await verifyRemoved(env, grant, job.subjectId);
  if (verified === "removed") return confirmJob(storage, env, job, session, now);
  if (verified === "present") return retryOrFail("deletion_not_confirmed");
  return retryOrFail("bangumi_verification_failed");
}

async function confirmJob(
  storage: JobStorage,
  env: Env,
  job: RemovalJob,
  session: StoredBangumiWebSession,
  now: number,
): Promise<RemovalJob> {
  const confirmed: RemovalJob = {
    ...job,
    status: "confirmed",
    attempts: job.attempts + 1,
    updatedAt: now,
    confirmedAt: now,
    lastError: null,
  };
  await storage.put(removalJobKey(job.accountId, job.subjectId), confirmed);
  // Keep the manual-removal record consistent for clients reading it.
  await storage.put(
    "collection-removal:" + encodeURIComponent("account:" + job.accountId) + ":" + job.subjectId,
    {
      subjectId: job.subjectId,
      status: "confirmed",
      webUrl: (env.BANGUMI_WEB_BASE_URL || DEFAULT_WEB_BASE_URL).replace(/\/$/, "") + "/subject/" + job.subjectId,
      expiresAt: now + 7 * 24 * 60 * 60 * 1000,
      jobStatus: "confirmed",
      mutationId: job.mutationId,
    },
  );
  await storage.put(webSessionKey(job.accountId), {
    ...session,
    status: "active",
    lastVerifiedAt: now,
    updatedAt: session.updatedAt,
  } satisfies StoredBangumiWebSession);
  if (job.mutationId && env.COLLECTION_STORES) {
    try {
      const id = env.COLLECTION_STORES.idFromName("account:" + job.accountId);
      await env.COLLECTION_STORES.get(id).fetch("https://collection-stores/rpc", {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ op: "markUpstreamSynced", mutationIds: [job.mutationId] }),
      });
    } catch {
      // The tombstone pending entry is cleared on the next reconcile pass,
      // whose upstream check now sees the collection gone.
    }
  }
  return confirmed;
}

async function loadGrant(
  storage: JobStorage,
  env: Env,
  job: RemovalJob,
): Promise<BangumiGrant | "not_linked" | "account_changed" | null> {
  const account = await storage.get<AccountRecord>("account:" + job.accountId);
  if (!account?.bangumi) return "not_linked";
  if (account.bangumi.userKey !== job.bangumiUserKey) return "account_changed";
  try {
    const grant = await decryptJson<BangumiGrant>(
      account.bangumi.payloadCiphertext,
      encryptionKeyRing(env),
    );
    if (grant.expiresAt > Date.now() + 60_000) return grant;
    const token = await exchangeBangumiToken(env, {
      grant_type: "refresh_token",
      refresh_token: grant.refreshToken,
    });
    const nextGrant: BangumiGrant = {
      ...grant,
      accessToken: token.accessToken,
      refreshToken: token.refreshToken || grant.refreshToken,
      expiresAt: token.expiresAt,
    };
    const current = await storage.get<AccountRecord>("account:" + job.accountId);
    if (current?.bangumi?.payloadCiphertext === account.bangumi.payloadCiphertext) {
      await storage.put("account:" + job.accountId, {
        ...current,
        bangumi: {
          ...current.bangumi,
          payloadCiphertext: await encryptJson(nextGrant, encryptionKeyRing(env)),
        },
      } satisfies AccountRecord);
    }
    return nextGrant;
  } catch {
    return null;
  }
}

async function verifyRemoved(
  env: Env,
  grant: BangumiGrant,
  subjectId: number,
): Promise<"removed" | "present" | "unknown"> {
  const base = env.BANGUMI_API_BASE_URL || DEFAULT_API_BASE_URL;
  const headers = {
    authorization: "Bearer " + grant.accessToken,
    accept: "application/json",
    "user-agent": "Wynime/1.0",
  };
  try {
    const me = await fetchResponseWithTimeout(base + "/v0/me", { headers }, WEB_FETCH_TIMEOUT_MS);
    if (!me.ok) return "unknown";
    const user = (await me.json()) as { id?: number; username?: string };
    if (!user.id || !user.username || "bangumi:" + user.id !== grant.userKey) return "unknown";
    const remote = await fetchResponseWithTimeout(
      base + "/v0/users/" + encodeURIComponent(user.username) + "/collections/" + subjectId,
      { headers },
      WEB_FETCH_TIMEOUT_MS,
    );
    if (remote.status === 404) return "removed";
    if (remote.ok) return "present";
    return "unknown";
  } catch {
    return "unknown";
  }
}

async function markSessionInvalid(
  storage: JobStorage,
  session: StoredBangumiWebSession,
  now: number,
): Promise<void> {
  await storage.put(webSessionKey(session.accountId), {
    ...session,
    status: "invalid",
    lastVerifiedAt: now,
  } satisfies StoredBangumiWebSession);
}

function isAuthRedirect(response: Response): boolean {
  if (response.status < 300 || response.status >= 400) return false;
  const location = response.headers.get("location") ?? "";
  return /\/login(\?|$|\/)/.test(location);
}

function looksLikeLoginPage(html: string): boolean {
  return /<form[^>]+action="[^"]*\/login/i.test(html) || /name="password"/i.test(html);
}

interface DeletionForm {
  action: string;
  fields: Record<string, string>;
}

/**
 * Finds the subject-page form that removes the collection. The form must
 * either post to an erase/delete/remove action or carry a formhash for this
 * subject; all hidden inputs (formhash included) are replayed verbatim.
 */
export function findDeletionForm(html: string, subjectId: number): DeletionForm | null {
  const formPattern = /<form\b([^>]*)>([\s\S]*?)<\/form>/gi;
  let match: RegExpExecArray | null;
  while ((match = formPattern.exec(html)) !== null) {
    const attributes = match[1];
    const body = match[2];
    const action = attributeValue(attributes, "action");
    if (!action) continue;
    const isRemovalAction = /(erase|delete|remove)/i.test(action);
    const isSubjectForm = action.includes("/subject/" + subjectId) && body.includes("formhash");
    if (!isRemovalAction && !isSubjectForm) continue;
    const fields: Record<string, string> = {};
    const inputPattern = /<input\b([^>]*)>/gi;
    let input: RegExpExecArray | null;
    while ((input = inputPattern.exec(body)) !== null) {
      const name = attributeValue(input[1], "name");
      if (!name) continue;
      const type = (attributeValue(input[1], "type") ?? "text").toLowerCase();
      if (type !== "hidden" && type !== "submit") continue;
      fields[name] = decodeHtmlEntities(attributeValue(input[1], "value") ?? "");
    }
    if (Object.keys(fields).length === 0 && !isRemovalAction) continue;
    return { action: decodeHtmlEntities(action), fields };
  }
  return null;
}

function attributeValue(attributes: string, name: string): string | null {
  const match = new RegExp(name + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", "i").exec(attributes);
  if (!match) return null;
  return match[1] ?? match[2] ?? match[3] ?? "";
}

function decodeHtmlEntities(value: string): string {
  return value
    .replaceAll("&amp;", "&")
    .replaceAll("&quot;", '"')
    .replaceAll("&#39;", "'")
    .replaceAll("&lt;", "<")
    .replaceAll("&gt;", ">");
}

function backoffMs(attempts: number): number {
  return Math.min(60 * 60 * 1000, 30 * 1000 * 2 ** Math.max(0, attempts - 1));
}
