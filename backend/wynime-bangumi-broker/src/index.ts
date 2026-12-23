import { decryptJson, encryptJson, encryptEnvelopeJson, hashToken, randomToken } from "./crypto";
import {
  derivedEncryptionKey,
  encryptionKeyRing as encryptionKey,
  exchangeBangumiToken,
  fetchResponseWithTimeout,
  fetchWithTimeout,
} from "./bangumi-api";
import { CollectionStore, type StoredRecord } from "./collection-store";
import { ReplayMarker } from "./replay-markers";
import { MatureLibraryStore, type MatureStoredChange } from "./mature-store";
import { collectionRemoval } from "./collection-removal";
import { webSessionAad, webSessionKek, type StoredBangumiWebSession } from "./removal-jobs";
import type {
  AccountAccessTokenPayload,
  AccountDeviceRecord,
  AccountRecord,
  BangumiGrant,
  CollectionSyncMutation,
  CollectionSyncRequest,
  CollectionStoreMarkSyncedResponse,
  CollectionStoreSyncResponse,
  Env,
  MatureChange,
  MaturePayload,
  MatureStoredRecord,
  MatureSyncRequest,
  OAuthStateRecord,
  RemovalJob,
  OAuthTicketRecord,
  PlaybackChange,
  PlaybackSyncRequest,
  SessionRecord,
} from "./protocol";

export { ReplayMarker };
export { CollectionStore };
export { MatureLibraryStore };

const DEFAULT_AUTHORIZE_URL = "https://bgm.tv/oauth/authorize";
const DEFAULT_API_BASE_URL = "https://api.bgm.tv";
const COLLECTION_SYNC_API_VERSION = 1;
const DEFAULT_APP_LINK_REDIRECT_URI =
  "https://wynime-bangumi-broker.wzhou785.workers.dev/app/oauth-complete";
const DEFAULT_CUSTOM_SCHEME_REDIRECT_URI = "wynime://bangumi-oauth-callback";
const LEGACY_ASSETLINKS_PACKAGE = "io.github.william12233.wynime";
const LEGACY_ASSETLINKS_FINGERPRINT =
  "32:FA:14:32:9B:DA:4D:DD:9C:2F:9D:6B:E9:73:EF:70:A4:27:2B:56:30:AB:BA:B7:14:FF:50:F0:F6:25:4B:53";
const OAUTH_STATE_TTL_MS = 10 * 60 * 1000;
const OAUTH_TICKET_TTL_MS = 5 * 60 * 1000;
const SESSION_TTL_MS = 30 * 24 * 60 * 60 * 1000;
const MAX_REQUEST_BYTES = 128 * 1024;
const ACCOUNT_ACCESS_TTL_MS = 15 * 60 * 1000;
const ACCOUNT_REFRESH_TTL_MS = 180 * 24 * 60 * 60 * 1000;

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.method === "OPTIONS") {
      return cors(request, env, new Response(null, { status: 204 }));
    }
    const configError = encryptionConfigError(request, env);
    if (configError) return cors(request, env, json({ error: configError }, 503));
    const limited = await checkRateLimit(request);
    if (limited) return cors(request, env, limited);

    try {
      const response = await route(request, env);
      return cors(request, env, response);
    } catch (error) {
      if (error instanceof HttpError) {
        return cors(request, env, json({ error: error.code }, error.status));
      }
      return cors(request, env, json({ error: "service_unavailable" }, 503));
    }
  },
};

const MIN_ENCRYPTION_KEY_LENGTH = 32;

/**
 * Startup validation for the master secret. Health checks stay up so the
 * misconfiguration is visible; everything else fails with a clear code
 * instead of obscure decrypt errors. Rotation: set
 * SESSION_ENCRYPTION_KEY_PREVIOUS to the old secret, SESSION_ENCRYPTION_KEY
 * to the new one, and increment ENCRYPTION_KEY_VERSION; ciphertexts carry
 * their version and decrypt with the matching key.
 */
function encryptionConfigError(request: Request, env: Env): string | null {
  if (new URL(request.url).pathname === "/healthz") return null;
  if (!isNonEmptyString(env.SESSION_ENCRYPTION_KEY) ||
      env.SESSION_ENCRYPTION_KEY.trim().length < MIN_ENCRYPTION_KEY_LENGTH) {
    return "encryption_key_too_short";
  }
  if (isNonEmptyString(env.SESSION_ENCRYPTION_KEY_PREVIOUS) &&
      env.SESSION_ENCRYPTION_KEY_PREVIOUS.trim().length < MIN_ENCRYPTION_KEY_LENGTH) {
    return "encryption_key_too_short";
  }
  if (env.ENCRYPTION_KEY_VERSION !== undefined && env.ENCRYPTION_KEY_VERSION !== "") {
    const version = Number(env.ENCRYPTION_KEY_VERSION);
    if (!Number.isSafeInteger(version) || version < 1) return "encryption_key_version_invalid";
  }
  return null;
}

interface RateLimitBucket {
  limit: number;
  windowMs: number;
  perToken: boolean;
}

const RATE_LIMITS: Array<{ bucket: string; test: (path: string) => boolean } & RateLimitBucket> = [
  {
    bucket: "auth", limit: 30, windowMs: 5 * 60 * 1000, perToken: false,
    test: (path) => path === "/api/v1/auth/google" ||
      path === "/api/v1/oauth/google/start" ||
      path === "/api/v1/oauth/bangumi/start" ||
      path === "/api/v1/account/bangumi/link/start",
  },
  {
    bucket: "ticket", limit: 120, windowMs: 60 * 1000, perToken: false,
    test: (path) => path.endsWith("/oauth/google/result") ||
      path.endsWith("/oauth/bangumi/result") ||
      path.endsWith("/ticket/exchange"),
  },
  {
    bucket: "refresh", limit: 60, windowMs: 5 * 60 * 1000, perToken: false,
    test: (path) => path === "/api/v1/auth/refresh" || path === "/api/v1/session/refresh",
  },
  {
    bucket: "sync", limit: 300, windowMs: 60 * 1000, perToken: true,
    test: (path) => path === "/api/v1/collections/sync" ||
      path === "/api/v1/playback/sync" ||
      path.startsWith("/api/v1/mature/"),
  },
  {
    bucket: "removal", limit: 60, windowMs: 60 * 1000, perToken: true,
    test: (path) => path.startsWith("/api/v1/account/bangumi/web-session") ||
      path.startsWith("/api/v1/account/bangumi/removal-jobs") ||
      /^\/api\/v1\/collections\/\d+\/removal/.test(path),
  },
];

// Per-isolate fixed-window counters. This is a conservative abuse brake, not
// a precise global quota: Cloudflare may run several isolates.
const rateLimitCounters = new Map<string, { count: number; resetAt: number }>();

async function checkRateLimit(request: Request): Promise<Response | null> {
  const path = new URL(request.url).pathname;
  const rule = RATE_LIMITS.find((candidate) => candidate.test(path));
  if (!rule) return null;
  const ip = request.headers.get("cf-connecting-ip") ??
    request.headers.get("x-forwarded-for")?.split(",")[0]?.trim();
  // Without a client IP (local development, tests) there is nothing stable
  // to count against; production traffic always carries cf-connecting-ip.
  if (!ip) return null;
  let key = rule.bucket + ":" + ip;
  if (rule.perToken) {
    const authorization = request.headers.get("authorization") ?? "";
    if (authorization) key += ":" + (await hashToken(authorization)).slice(0, 16);
  }
  const now = Date.now();
  if (rateLimitCounters.size > 10_000) {
    for (const [entryKey, entry] of rateLimitCounters) {
      if (entry.resetAt <= now) rateLimitCounters.delete(entryKey);
    }
  }
  let entry = rateLimitCounters.get(key);
  if (!entry || entry.resetAt <= now) {
    entry = { count: 0, resetAt: now + rule.windowMs };
    rateLimitCounters.set(key, entry);
  }
  entry.count++;
  if (entry.count <= rule.limit) return null;
  const retryAfter = Math.max(1, Math.ceil((entry.resetAt - now) / 1000));
  return new Response(JSON.stringify({ error: "rate_limited" }), {
    status: 429,
    headers: {
      "cache-control": "no-store",
      "content-type": "application/json; charset=utf-8",
      "retry-after": String(retryAfter),
    },
  });
}

async function route(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  const removalMatch = /^\/api\/v1\/collections\/(\d+)\/removal(\/confirm)?$/.exec(url.pathname);
  if (removalMatch) {
    const action = removalMatch[2] ? "confirm" : request.method === "POST" ? "start" : "status";
    if (request.method !== (action === "status" ? "GET" : "POST")) throw new HttpError(405, "method_not_allowed");
    return handleCollectionRemoval(request, env, Number(removalMatch[1]), action);
  }
  if (url.pathname === "/.well-known/assetlinks.json") {
    return assetLinks(env);
  }
  if (url.pathname === "/healthz" && request.method === "GET") {
    return json({
      ok: true,
      serverTimeMillis: Date.now(),
      apiVersion: COLLECTION_SYNC_API_VERSION,
      ...(env.WYNIME_ENVIRONMENT === "staging" ? { environment: "staging" } : {}),
    });
  }
  if (url.pathname === "/app/oauth-complete" && request.method === "GET") {
    return oauthAppLinkFallback(url, env);
  }
  if (url.pathname === "/api/v1/oauth/google/callback" && request.method === "GET") {
    return completeGoogleOAuth(url, env);
  }
  if (url.pathname === "/api/v1/oauth/google/result" && request.method === "GET") {
    return googleOAuthResult(url, env);
  }
  if (url.pathname === "/api/v1/oauth/google/ticket/exchange" && request.method === "POST") {
    return exchangeGoogleTicket(request, env);
  }
  if (url.pathname === "/api/v1/oauth/google/start" && request.method === "GET") {
    return startGoogleOAuth(url, env);
  }
  if (url.pathname === "/api/v1/oauth/bangumi/start" && request.method === "GET") {
    return startOAuth(url, env);
  }
  if (url.pathname === "/api/v1/oauth/bangumi/callback" && request.method === "GET") {
    return completeOAuth(url, env);
  }
  if (url.pathname === "/api/v1/oauth/bangumi/result" && request.method === "GET") {
    return oauthResult(url, env);
  }
  if (url.pathname === "/api/v1/oauth/bangumi/ticket/exchange" && request.method === "POST") {
    return exchangeTicket(request, env);
  }
  if (url.pathname === "/api/v1/session/refresh" && request.method === "POST") {
    return refreshSession(request, env);
  }
  if (url.pathname === "/api/v1/session/revoke" && request.method === "POST") {
    return revokeSession(request, env);
  }
  if (url.pathname === "/api/v1/auth/google" && request.method === "POST") {
    return loginWithGoogle(request, env);
  }
  if (url.pathname === "/api/v1/auth/refresh" && request.method === "POST") {
    return refreshAccountSession(request, env);
  }
  if (url.pathname === "/api/v1/auth/logout" && request.method === "POST") {
    return logoutAccountSession(request, env);
  }
  if (url.pathname === "/api/v1/account" && request.method === "GET") {
    return getAccountProfile(request, env);
  }
  if (url.pathname === "/api/v1/account/devices" && request.method === "GET") {
    return listAccountDevices(request, env);
  }
  if (url.pathname === "/api/v1/account/devices/revoke" && request.method === "POST") {
    return revokeAccountDevice(request, env);
  }
  if (url.pathname === "/api/v1/account/delete" && request.method === "POST") {
    return deleteAccount(request, env);
  }
  if (url.pathname === "/api/v1/account/bangumi/link/start" && request.method === "POST") {
    return startBangumiLink(request, env);
  }
  if (url.pathname === "/api/v1/account/bangumi/link/complete" && request.method === "POST") {
    return completeBangumiLink(request, env);
  }
  if (url.pathname === "/api/v1/account/bangumi/unlink" && request.method === "POST") {
    return unlinkBangumi(request, env);
  }
  if (url.pathname === "/api/v1/account/bangumi/status" && request.method === "GET") {
    return getBangumiLinkStatus(request, env);
  }
  if (url.pathname === "/api/v1/account/bangumi/access-token" && request.method === "POST") {
    return getBangumiAccessToken(request, env);
  }
  if (url.pathname === "/api/v1/account/bangumi/web-session") {
    if (request.method === "POST") return putBangumiWebSession(request, env);
    if (request.method === "GET") return getBangumiWebSession(request, env);
    if (request.method === "DELETE") return deleteBangumiWebSession(request, env);
    throw new HttpError(405, "method_not_allowed");
  }
  if (url.pathname === "/api/v1/account/bangumi/removal-jobs" && request.method === "GET") {
    return listRemovalJobs(request, env);
  }
  const removalJobMatch = /^\/api\/v1\/account\/bangumi\/removal-jobs\/(\d+)\/(retry|cancel)$/.exec(url.pathname);
  if (removalJobMatch && request.method === "POST") {
    return removalJobMatch[2] === "retry"
      ? retryRemovalJobEndpoint(request, env, Number(removalJobMatch[1]))
      : cancelRemovalJobEndpoint(request, env, Number(removalJobMatch[1]));
  }
  if (url.pathname === "/api/v1/playback/sync" && request.method === "POST") {
    return syncPlayback(request, env);
  }
  if (url.pathname === "/api/v1/collections/sync" && request.method === "POST") {
    return syncCollections(request, env);
  }
  if (url.pathname === "/api/v1/mature/sync" && request.method === "POST") {
    return syncMature(request, env);
  }
  if (url.pathname === "/api/v1/mature/clear" && request.method === "POST") {
    return clearMature(request, env);
  }
  if (url.pathname === "/api/v1/diagnostics/storage-test" && request.method === "POST") {
    return testCollectionStorage(request, env);
  }
  throw new HttpError(404, "not_found");
}


function validateCodeChallenge(
  challenge: string | null,
  method: string | null,
): string | undefined {
  if (challenge === null || challenge === undefined || challenge === "") return undefined;
  if (method !== null && method !== undefined && method !== "" && method !== "S256") {
    throw new HttpError(400, "invalid_code_challenge_method");
  }
  if (!/^[A-Za-z0-9_-]{43,128}$/.test(challenge)) {
    throw new HttpError(400, "invalid_code_challenge");
  }
  return challenge;
}

/**
 * PKCE binds a ticket to the client that started the flow: the challenge is
 * stored with the OAuth state and the verifier is checked at exchange time.
 * Flows started without a challenge keep working for older clients.
 */
async function verifyPkce(
  codeChallenge: string | undefined,
  codeVerifier: unknown,
): Promise<boolean> {
  if (!codeChallenge) return true;
  if (typeof codeVerifier !== "string" ||
      !/^[A-Za-z0-9\-._~]{43,128}$/.test(codeVerifier)) {
    return false;
  }
  return await hashToken(codeVerifier) === codeChallenge;
}

function googleRedirectUri(url: URL, env: Env): string | null {
  if (isNonEmptyString(env.GOOGLE_CALLBACK_URL)) return env.GOOGLE_CALLBACK_URL;
  const redirect = env.APP_LINK_REDIRECT_URI;
  return redirect === url.origin + "/app/oauth-complete" ? redirect : null;
}

async function startGoogleOAuth(url: URL, env: Env): Promise<Response> {
  const state = url.searchParams.get("state") ?? "";
  if (!/^[a-zA-Z0-9_-]{16,256}$/.test(state)) throw new HttpError(400, "invalid_state");
  const clientId = env.GOOGLE_CLIENT_ID?.trim();
  const redirect = googleRedirectUri(url, env);
  if (!clientId || !/^[a-zA-Z0-9_-]+[.]apps[.]googleusercontent[.]com$/.test(clientId)
      || !isNonEmptyString(env.GOOGLE_CLIENT_SECRET) || !redirect) {
    throw new HttpError(503, "google_not_configured");
  }
  const codeChallenge = validateCodeChallenge(
    url.searchParams.get("code_challenge"), url.searchParams.get("code_challenge_method"));
  const deviceId = url.searchParams.get("deviceId") ?? undefined;
  const deviceName = url.searchParams.get("deviceName") ?? undefined;
  if (deviceId !== undefined && deviceId.length > 256) throw new HttpError(400, "invalid_device_id");
  if (deviceName !== undefined && deviceName.length > 128) throw new HttpError(400, "invalid_device_name");
  await rpc(env, {
    op: "oauthStart",
    stateHash: await hashToken(state),
    record: {
      redirectUri: redirect,
      expiresAt: Date.now() + OAUTH_STATE_TTL_MS,
      status: "pending",
      purpose: "login",
      provider: "google",
      codeChallenge,
      deviceId,
      deviceName,
    } satisfies OAuthStateRecord,
  });
  const params = new URLSearchParams({
    client_id: clientId, redirect_uri: redirect, response_type: "code",
    scope: "openid email profile", state, prompt: "select_account",
  });
  return new Response(null, { status: 302, headers: {
    location: "https://accounts.google.com/o/oauth2/v2/auth?" + params,
    "cache-control": "no-store", "referrer-policy": "no-referrer",
  } });
}

/**
 * Google callback: the broker exchanges the code, stores a one-time ticket
 * keyed by the client state, and shows a completion page. The app collects
 * the session by polling the result endpoint and exchanging the ticket, so
 * the code never travels through the clipboard or a custom scheme.
 */
async function completeGoogleOAuth(url: URL, env: Env): Promise<Response> {
  const state = url.searchParams.get("state");
  if (!state || !/^[a-zA-Z0-9_-]{16,256}$/.test(state)) {
    return oauthCompletionPage(false, "invalid_state");
  }
  const stateHash = await hashToken(state);
  let record = await rpc<OAuthStateRecord | null>(env, {
    op: "oauthState", stateHash, now: Date.now(),
  }).catch(() => null);
  if (record?.status === "complete") return oauthCompletionPage(true);
  if (record?.status === "error") return oauthCompletionPage(false, record.error ?? "oauth_failed");
  if (!record) {
    record = {
      redirectUri: googleRedirectUri(url, env) ?? url.origin + "/app/oauth-complete",
      expiresAt: Date.now() + OAUTH_STATE_TTL_MS,
      status: "pending",
      purpose: "login",
      provider: "google",
    };
    await rpc(env, { op: "oauthStart", stateHash, record }).catch(() => undefined);
  }
  if (url.searchParams.get("error")) {
    await markOAuthError(env, stateHash, "access_denied").catch(() => undefined);
    return oauthCompletionPage(false, "access_denied");
  }
  const code = url.searchParams.get("code");
  if (!code || code.length > 4096) {
    await markOAuthError(env, stateHash, "missing_code").catch(() => undefined);
    return oauthCompletionPage(false, "missing_code");
  }
  try {
    const redirectUri = googleRedirectUri(url, env) ?? record.redirectUri;
    const idToken = await exchangeGoogleAuthorizationCode(env, code, redirectUri);
    const identity = await verifyGoogleIdToken(env, idToken);
    const ticket = randomToken();
    const payloadCiphertext = await encryptJson({
      ticket,
      provider: "google",
      identity,
      codeChallenge: record.codeChallenge,
    }, encryptionKey(env));
    const result = await rpc<{ accepted: boolean }>(env, {
      op: "oauthComplete",
      stateHash,
      ticketHash: await hashToken(ticket),
      ticket: {
        expiresAt: Date.now() + OAUTH_TICKET_TTL_MS,
        payloadCiphertext,
      } satisfies OAuthTicketRecord,
    });
    if (!result.accepted) return oauthCompletionPage(true);
    return oauthCompletionPage(true);
  } catch (error) {
    console.error("google_oauth_complete_failed", {
      type: error instanceof Error ? error.message : "unknown",
    });
    await markOAuthError(env, stateHash, "upstream_authorization_failed").catch(() => undefined);
    return oauthCompletionPage(false, "upstream_authorization_failed");
  }
}

async function googleOAuthResult(url: URL, env: Env): Promise<Response> {
  const state = url.searchParams.get("state");
  if (!state) throw new HttpError(400, "missing_state");
  const result = await rpc<{
    status: "pending" | "complete" | "error" | "missing" | "exchanged";
    error?: string;
  }>(env, {
    op: "oauthResult",
    stateHash: await hashToken(state),
    now: Date.now(),
  });
  if (result.status === "pending") return json({ status: "pending", ticket: null }, 425);
  if (result.status === "error") {
    return json({ status: "error", error: result.error || "oauth_failed" }, 400);
  }
  if (result.status !== "complete") {
    return json({ status: result.status, error: "oauth_ticket_unavailable" }, 404);
  }
  return json({ status: "complete", ticket: null });
}

async function exchangeGoogleTicket(request: Request, env: Env): Promise<Response> {
  requireAccountSecrets(env);
  const body = await readJson<{
    state?: unknown; deviceId?: unknown; deviceName?: unknown; codeVerifier?: unknown;
  }>(request);
  if (!isNonEmptyString(body.state) || body.state.length > 256) {
    throw new HttpError(400, "invalid_state");
  }
  const deviceId = validateDeviceId(body.deviceId);
  const deviceName = validateDeviceName(body.deviceName);
  const result = await rpc<{
    status: "pending" | "complete" | "error" | "missing" | "exchanged";
    payloadCiphertext?: string;
    ticketHash?: string;
    error?: string;
  }>(env, {
    op: "oauthResult",
    stateHash: await hashToken(body.state),
    now: Date.now(),
  });
  if (result.status === "pending") return json({ status: "pending", ticket: null }, 425);
  if (result.status === "error") throw new HttpError(400, result.error || "oauth_failed");
  if (result.status !== "complete" || !result.payloadCiphertext || !result.ticketHash) {
    throw new HttpError(410, "ticket_expired");
  }
  const payload = await decryptJson<{
    ticket: string; provider?: string; identity: GoogleIdentity; codeChallenge?: string;
  }>(result.payloadCiphertext, encryptionKey(env));
  if (payload.provider !== "google" || !payload.identity?.sub) {
    throw new HttpError(403, "invalid_ticket_purpose");
  }
  if (!await verifyPkce(payload.codeChallenge, body.codeVerifier)) {
    throw new HttpError(403, "pkce_verification_failed");
  }
  const consumed = await rpc<string | null>(env, {
    op: "consumeTicket",
    ticketHash: result.ticketHash,
    now: Date.now(),
  });
  if (!consumed) throw new HttpError(410, "ticket_expired");
  return loginWithGoogleIdentity(env, payload.identity, deviceId, deviceName);
}

/**
 * Binding callbacks get a completion page with an app-link button (the app
 * polls for the ticket, so no custom-scheme dead end on desktop). Legacy
 * login keeps redirecting to the app link / custom scheme as before.
 */
function oauthCompletion(
  redirectUri: string,
  state: string,
  ticket?: string,
  error?: string,
  purpose?: "login" | "link",
): Response {
  if (purpose === "link" && redirectUri.startsWith("https://")) {
    const target = new URL(redirectUri);
    target.searchParams.set("state", state);
    if (ticket) target.searchParams.set("ticket", ticket);
    if (error) target.searchParams.set("error", error);
    return oauthCompletionPage(!error, error, target.toString());
  }
  return redirectToApp(redirectUri, state, ticket, error);
}

function oauthCompletionPage(success: boolean, error?: string, appLink?: string): Response {
  const title = success ? "登入完成" : "登入未完成";
  const message = success
    ? "已完成授權，請回到 Wynime 繼續。"
    : "授權沒有完成，請回到 Wynime 再試一次。";
  const link = appLink
    ? `<p><a href="${escapeHtml(appLink)}">開啟 Wynime</a></p>`
    : "";
  const errorNote = !success && error
    ? `<p>${escapeHtml(error)}</p>`
    : "";
  return new Response(
    `<!doctype html>
<html lang="zh-Hant"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${title} - Wynime</title>
</head><body>
<h1>${title}</h1>
<p>${message}</p>
${errorNote}${link}</body></html>`,
    {
      headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" },
    },
  );
}

async function startOAuth(url: URL, env: Env): Promise<Response> {
  const state = url.searchParams.get("state");
  if (!state || state.length < 16 || state.length > 256) {
    throw new HttpError(400, "invalid_state");
  }
  const redirectUri = selectAppRedirectUri(url.searchParams.get("redirectUri"), env);
  const codeChallenge = validateCodeChallenge(
    url.searchParams.get("code_challenge"), url.searchParams.get("code_challenge_method"));
  const authorizeUrl = await createBangumiAuthorizeUrl(
    env, state, redirectUri, "login", undefined, url.origin, codeChallenge);
  return json({ url: authorizeUrl });
}

async function createBangumiAuthorizeUrl(
  env: Env,
  state: string,
  redirectUri: string,
  purpose: "login" | "link",
  accountId?: string,
  origin?: string,
  codeChallenge?: string,
): Promise<string> {
  const clientId = env.BANGUMI_CLIENT_ID;
  if (!isNonEmptyString(clientId)) throw new HttpError(503, "oauth_not_configured");
  const stateHash = await hashToken(state);
  await rpc(env, {
    op: "oauthStart",
    stateHash,
    record: {
      redirectUri,
      expiresAt: Date.now() + OAUTH_STATE_TTL_MS,
      status: "pending",
      purpose,
      accountId,
      provider: "bangumi",
      codeChallenge,
    } satisfies OAuthStateRecord,
  });
  const callbackUri =
    env.BANGUMI_CALLBACK_URL ||
    new URL("/api/v1/oauth/bangumi/callback", origin).toString();
  const authorizeUrl = new URL(env.BANGUMI_AUTHORIZE_URL || DEFAULT_AUTHORIZE_URL);
  authorizeUrl.searchParams.set("client_id", clientId);
  authorizeUrl.searchParams.set("response_type", "code");
  authorizeUrl.searchParams.set("redirect_uri", callbackUri);
  authorizeUrl.searchParams.set("state", state);
  return authorizeUrl.toString();
}

async function completeOAuth(url: URL, env: Env): Promise<Response> {
  const state = url.searchParams.get("state");
  if (!state || state.length < 16 || state.length > 256) {
    throw new HttpError(400, "invalid_state");
  }
  const stateHash = await hashToken(state);
  const stateRecord = await rpc<OAuthStateRecord | null>(env, {
    op: "oauthState",
    stateHash,
    now: Date.now(),
  });
  if (!stateRecord) throw new HttpError(400, "expired_state");
  if (stateRecord.status !== "pending") {
    // Binding flows land on the completion page and poll for the ticket;
    // legacy login keeps the conflict response older clients handle.
    if (stateRecord.purpose === "link") {
      return stateRecord.status === "complete"
        ? oauthCompletionPage(true)
        : oauthCompletionPage(false, stateRecord.error ?? "oauth_failed");
    }
    throw new HttpError(409, "oauth_state_already_completed");
  }

  const upstreamError = url.searchParams.get("error");
  if (upstreamError) {
    await markOAuthError(env, stateHash, "access_denied");
    return oauthCompletion(stateRecord.redirectUri, state, undefined, "access_denied", stateRecord.purpose);
  }

  const code = url.searchParams.get("code");
  if (!code || code.length > 4096) {
    await markOAuthError(env, stateHash, "missing_code");
    return oauthCompletion(stateRecord.redirectUri, state, undefined, "missing_code", stateRecord.purpose);
  }

  let failureStage = "validate_config";
  try {
    requireOAuthSecrets(env);
    const callbackUri =
      env.BANGUMI_CALLBACK_URL ||
      new URL("/api/v1/oauth/bangumi/callback", url.origin).toString();
    failureStage = "bangumi_token_exchange";
    const token = await exchangeBangumiToken(env, {
      grant_type: "authorization_code",
      code,
      redirect_uri: callbackUri,
    });
    if (!token.refreshToken) throw new Error("Bangumi token response is missing refresh token");
    failureStage = "bangumi_user_lookup";
    const userKey = await fetchBangumiUserKey(env, token.accessToken);
    const grant: BangumiGrant = {
      userKey,
      accessToken: token.accessToken,
      refreshToken: token.refreshToken,
      expiresAt: token.expiresAt,
    };
    const ticket = randomToken();
    const ticketHash = await hashToken(ticket);
    failureStage = "ticket_encrypt";
    const payloadCiphertext = await encryptJson({ ticket, grant, purpose: stateRecord.purpose ?? "login", accountId: stateRecord.accountId, codeChallenge: stateRecord.codeChallenge }, encryptionKey(env));
    const ticketRecord: OAuthTicketRecord = {
      expiresAt: Date.now() + OAUTH_TICKET_TTL_MS,
      payloadCiphertext,
    };
    failureStage = "oauth_state_commit";
    const result = await rpc<{ accepted: boolean }>(env, {
      op: "oauthComplete",
      stateHash,
      ticketHash,
      ticket: ticketRecord,
    });
    if (!result.accepted) throw new HttpError(409, "oauth_state_already_completed");
    return oauthCompletion(stateRecord.redirectUri, state, ticket, undefined, stateRecord.purpose);
  } catch (error) {
    if (error instanceof HttpError && error.status === 409) throw error;
    console.error("oauth_complete_failed", {
      stage: failureStage,
      type: error instanceof Error ? error.message : "unknown",
    });
    await markOAuthError(env, stateHash, "upstream_authorization_failed");
    return oauthCompletion(stateRecord.redirectUri, state, undefined, "upstream_authorization_failed", stateRecord.purpose);
  }
}

async function oauthResult(url: URL, env: Env): Promise<Response> {
  const state = url.searchParams.get("state");
  if (!state) throw new HttpError(400, "missing_state");
  const result = await rpc<{
    status: "pending" | "complete" | "error" | "missing" | "exchanged";
    payloadCiphertext?: string;
    error?: string;
  }>(env, {
    op: "oauthResult",
    stateHash: await hashToken(state),
    now: Date.now(),
  });
  if (result.status === "pending") return json({ ticket: null }, 425);
  if (result.status === "error") return json({ error: result.error || "oauth_failed" }, 400);
  if (result.status !== "complete" || !result.payloadCiphertext) {
    throw new HttpError(404, "oauth_ticket_unavailable");
  }
  const payload = await decryptJson<{ ticket: string; grant: BangumiGrant; purpose?: string; accountId?: string }>(
    result.payloadCiphertext,
    encryptionKey(env),
  );
  return json({ ticket: payload.ticket });
}

async function exchangeTicket(request: Request, env: Env): Promise<Response> {
  const body = await readJson<{ ticket?: unknown; codeVerifier?: unknown }>(request);
  if (!isNonEmptyString(body.ticket) || body.ticket.length > 512) {
    throw new HttpError(400, "invalid_ticket");
  }
  const ticketHash = await hashToken(body.ticket);
  const payloadCiphertext = await rpc<string | null>(env, {
    op: "peekTicket",
    ticketHash,
    now: Date.now(),
  });
  if (!payloadCiphertext) throw new HttpError(410, "ticket_expired");

  const payload = await decryptJson<{
    ticket: string; grant: BangumiGrant; purpose?: string; accountId?: string; codeChallenge?: string;
  }>(payloadCiphertext, encryptionKey(env));
  if (payload.ticket !== body.ticket) throw new HttpError(410, "ticket_expired");
  if (payload.purpose !== "login") throw new HttpError(403, "invalid_ticket_purpose");
  if (!await verifyPkce(payload.codeChallenge, body.codeVerifier)) {
    throw new HttpError(403, "pkce_verification_failed");
  }
  const consumed = await rpc<string | null>(env, {
    op: "consumeTicket",
    ticketHash,
    now: Date.now(),
  });
  if (!consumed) throw new HttpError(410, "ticket_expired");
  return createSession(payload.grant, env);
}

async function refreshSession(request: Request, env: Env): Promise<Response> {
  const sessionToken = requireBearerToken(request);
  const oldSessionHash = await hashToken(sessionToken);
  const session = await rpc<SessionRecord | null>(env, {
    op: "getSession",
    sessionHash: oldSessionHash,
    now: Date.now(),
  });
  if (!session) throw new HttpError(401, "session_expired");

  const grant = await decryptJson<BangumiGrant>(session.payloadCiphertext, encryptionKey(env));
  try {
    requireOAuthSecrets(env);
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
    return rotateSession(oldSessionHash, nextGrant, env);
  } catch {
    throw new HttpError(502, "bangumi_refresh_failed");
  }
}

async function revokeSession(request: Request, env: Env): Promise<Response> {
  const sessionToken = requireBearerToken(request);
  await rpc(env, { op: "deleteSession", sessionHash: await hashToken(sessionToken) });
  return json({ ok: true });
}


async function handleCollectionRemoval(
  request: Request,
  env: Env,
  subjectId: number,
  action: "start" | "status" | "confirm",
): Promise<Response> {
  let session = await authenticateSession(request, env);
  const accountId = session.userKey.startsWith("account:")
    ? session.userKey.slice("account:".length)
    : null;
  if (accountId && session.linked) {
    // Refresh the grant first so confirm does not fail on an expired token.
    const grant = await activeGrant(env, accountId, session.payloadCiphertext).catch(() => null);
    if (grant) {
      session = { ...session, payloadCiphertext: await encryptJson(grant, encryptionKey(env)) };
    }
  }
  const hooks = accountId && session.linked
    ? {
        ensureJob: async (targetSubjectId: number, mutationId?: string) => {
          const grant = await decryptJson<BangumiGrant>(session.payloadCiphertext, encryptionKey(env))
            .catch(() => null);
          if (!grant?.userKey?.startsWith("bangumi:")) return null;
          return rpc<RemovalJob>(env, {
            op: "upsertRemovalJob",
            accountId,
            bangumiUserKey: grant.userKey,
            subjectId: targetSubjectId,
            mutationId: mutationId ?? null,
            now: Date.now(),
          });
        },
        getJob: (targetSubjectId: number) =>
          rpc<RemovalJob | null>(env, { op: "getRemovalJob", accountId, subjectId: targetSubjectId }),
        runJobs: async () => {
          await rpc(env, { op: "runRemovalJobs", accountId, limit: 1 });
        },
        confirmJob: async (targetSubjectId: number) => {
          await rpc(env, {
            op: "confirmRemovalJob", accountId, subjectId: targetSubjectId, now: Date.now(),
          });
        },
      }
    : undefined;
  return collectionRemoval(request, env, session, subjectId, action, rpc, hooks);
}

/**
 * Tombstone mutations create deletion jobs; re-collecting cancels them.
 * Failures are logged and retried from the pending queue on reconcile.
 */
async function syncRemovalJobs(
  env: Env,
  session: SessionRecord,
  changes: CollectionSyncMutation[],
): Promise<void> {
  if (!session.userKey.startsWith("account:") || !session.linked) return;
  const relevant = changes.filter(
    (change) => change.kind === "subject" && change.changedFields.includes("collectionType"));
  if (relevant.length === 0) return;
  const accountId = session.userKey.slice("account:".length);
  try {
    const grant = await decryptJson<BangumiGrant>(session.payloadCiphertext, encryptionKey(env));
    if (!grant.userKey?.startsWith("bangumi:")) return;
    for (const change of relevant) {
      if (change.collectionType === "NOT_COLLECTED") {
        await rpc(env, {
          op: "upsertRemovalJob",
          accountId,
          bangumiUserKey: grant.userKey,
          subjectId: change.subjectId,
          mutationId: change.mutationId,
          now: Date.now(),
        });
      } else if (change.collectionType) {
        await rpc(env, {
          op: "cancelRemovalJob", accountId, subjectId: change.subjectId, now: Date.now(),
        });
      }
    }
  } catch (error) {
    console.warn("removal_job_sync_failed", {
      type: error instanceof Error ? error.message : "unknown",
    });
  }
}

async function runRemovalJobsForSync(
  env: Env,
  session: SessionRecord,
  pendingChanges: CollectionSyncMutation[],
): Promise<Set<string>> {
  const confirmed = new Set<string>();
  if (!session.userKey.startsWith("account:") || !session.linked) return confirmed;
  const removals = pendingChanges.filter(
    (mutation) => mutation.kind === "subject" &&
      mutation.collectionType === "NOT_COLLECTED" &&
      mutation.changedFields.includes("collectionType"));
  if (removals.length === 0) return confirmed;
  const accountId = session.userKey.slice("account:".length);
  try {
    await syncRemovalJobs(env, session, removals);
    const result = await rpc<{
      processed: Array<{ mutationId: string | null; status: string }>;
    }>(env, { op: "runRemovalJobs", accountId, limit: 3 });
    for (const entry of result.processed) {
      if (entry.status === "confirmed" && entry.mutationId) confirmed.add(entry.mutationId);
    }
    // Jobs confirmed by an earlier alarm run also clear their pending entry.
    for (const mutation of removals) {
      if (confirmed.has(mutation.mutationId)) continue;
      const job = await rpc<RemovalJob | null>(env, {
        op: "getRemovalJob", accountId, subjectId: mutation.subjectId,
      });
      if (job?.status === "confirmed") confirmed.add(mutation.mutationId);
    }
  } catch (error) {
    console.warn("removal_job_run_failed", {
      type: error instanceof Error ? error.message : "unknown",
    });
  }
  return confirmed;
}

const BANGUMI_COOKIE_NAME = /^chii_[a-z0-9_]+$/i;

async function putBangumiWebSession(request: Request, env: Env): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  if (!account.bangumi) throw new HttpError(409, "bangumi_not_linked");
  const body = await readJson<{ cookies?: unknown; userAgent?: unknown; expiresAt?: unknown }>(request);
  if (!Array.isArray(body.cookies) || body.cookies.length === 0 || body.cookies.length > 20) {
    throw new HttpError(400, "invalid_web_session_cookies");
  }
  const cookies: Array<{ name: string; value: string }> = [];
  for (const entry of body.cookies) {
    if (!isRecord(entry) || typeof entry.name !== "string" || typeof entry.value !== "string" ||
        !BANGUMI_COOKIE_NAME.test(entry.name) || entry.value.length === 0 ||
        entry.value.length > 4096 || /[;\r\n]/.test(entry.value)) {
      throw new HttpError(400, "invalid_web_session_cookies");
    }
    cookies.push({ name: entry.name, value: entry.value });
  }
  const userAgent = body.userAgent === undefined || body.userAgent === null
    ? "Wynime/1.0"
    : typeof body.userAgent === "string" && body.userAgent.length <= 512 && !/[\r\n]/.test(body.userAgent)
      ? body.userAgent
      : null;
  if (userAgent === null) throw new HttpError(400, "invalid_user_agent");
  let expiresAt: number | null = null;
  if (body.expiresAt !== undefined && body.expiresAt !== null) {
    if (!isSafeNonNegativeInteger(body.expiresAt) ||
        body.expiresAt <= Date.now() ||
        body.expiresAt > Date.now() + 400 * 24 * 60 * 60 * 1000) {
      throw new HttpError(400, "invalid_web_session_expiry");
    }
    expiresAt = body.expiresAt;
  }
  const now = Date.now();
  const record: StoredBangumiWebSession = {
    accountId: account.accountId,
    bangumiUserKey: account.bangumi.userKey,
    envelope: await encryptEnvelopeJson(
      { cookies },
      webSessionKek(env, account.accountId),
      webSessionAad(account.accountId),
    ),
    cookieNames: cookies.map((cookie) => cookie.name),
    userAgent,
    expiresAt,
    createdAt: now,
    updatedAt: now,
    lastVerifiedAt: null,
    status: "active",
  };
  const result = await rpc<{ resumedJobs: number }>(env, {
    op: "putWebSession", record, now,
  });
  const status = await rpc<object>(env, {
    op: "getWebSessionStatus", accountId: account.accountId,
  });
  return json({ ...status, resumedJobs: result.resumedJobs });
}

async function getBangumiWebSession(request: Request, env: Env): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  return json(await rpc(env, { op: "getWebSessionStatus", accountId: account.accountId }));
}

async function deleteBangumiWebSession(request: Request, env: Env): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  const result = await rpc<{ deleted: boolean; pausedJobs: number }>(env, {
    op: "deleteWebSession", accountId: account.accountId, now: Date.now(),
  });
  return json({ ok: true, ...result });
}

function publicRemovalJob(job: RemovalJob) {
  return {
    jobId: job.jobId,
    subjectId: job.subjectId,
    mutationId: job.mutationId,
    status: job.status,
    attempts: job.attempts,
    nextAttemptAtMillis: job.nextAttemptAt,
    createdAtMillis: job.createdAt,
    updatedAtMillis: job.updatedAt,
    lastError: job.lastError,
    confirmedAtMillis: job.confirmedAt,
    webUrl: "https://bgm.tv/subject/" + job.subjectId,
  };
}

async function listRemovalJobs(request: Request, env: Env): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  const jobs = await rpc<RemovalJob[]>(env, {
    op: "listRemovalJobs", accountId: account.accountId,
  });
  return json({ jobs: jobs.map(publicRemovalJob) });
}

async function retryRemovalJobEndpoint(
  request: Request,
  env: Env,
  subjectId: number,
): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  const job = await rpc<RemovalJob | null>(env, {
    op: "retryRemovalJob", accountId: account.accountId, subjectId, now: Date.now(),
  });
  if (!job) throw new HttpError(404, "removal_job_not_found");
  if (job.status === "queued") {
    await rpc(env, { op: "runRemovalJobs", accountId: account.accountId, limit: 1 });
    const refreshed = await rpc<RemovalJob | null>(env, {
      op: "getRemovalJob", accountId: account.accountId, subjectId,
    });
    if (refreshed) return json(publicRemovalJob(refreshed));
  }
  return json(publicRemovalJob(job));
}

async function cancelRemovalJobEndpoint(
  request: Request,
  env: Env,
  subjectId: number,
): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  const job = await rpc<RemovalJob | null>(env, {
    op: "cancelRemovalJob", accountId: account.accountId, subjectId, now: Date.now(),
  });
  if (!job) throw new HttpError(404, "removal_job_not_found");
  return json(publicRemovalJob(job));
}

async function syncPlayback(request: Request, env: Env): Promise<Response> {
  const session = await authenticateSession(request, env);
  const body = validatePlaybackRequest(await readJson<unknown>(request));
  return json(
    await rpc(env, {
      op: "playbackSync",
      userKey: session.userKey,
      request: body,
      now: Date.now(),
    }),
  );
}



async function matureRpc<T>(env: Env, accountId: string, command: object): Promise<T> {
  if (!env.MATURE_LIBRARY_STORES) throw new HttpError(503, "mature_storage_unavailable");
  const id = env.MATURE_LIBRARY_STORES.idFromName(accountId);
  const response = await env.MATURE_LIBRARY_STORES.get(id).fetch("https://mature-library-stores/rpc", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(command),
  });
  const payload = (await response.json()) as { ok: boolean; result?: T };
  if (!response.ok || !payload.ok) throw new HttpError(503, "mature_storage_unavailable");
  return payload.result as T;
}

/**
 * Mature sync is bound to the Wynime account identity only. Legacy
 * Bangumi-only sessions are rejected so mature data can never enter a
 * Bangumi-keyed namespace. This handler never calls Bangumi and never logs
 * payload contents.
 */
async function requireMatureAccountId(request: Request, env: Env): Promise<string> {
  const session = await authenticateSession(request, env);
  if (!session.userKey.startsWith("account:")) throw new HttpError(403, "account_required");
  return session.userKey.slice("account:".length);
}

async function syncMature(request: Request, env: Env): Promise<Response> {
  const accountId = await requireMatureAccountId(request, env);
  const body = validateMatureSyncRequest(await readJson<unknown>(request));
  const key = derivedEncryptionKey(env, ":mature:" + accountId);
  const aad = "mature:" + accountId;
  const changes: MatureStoredChange[] = [];
  for (const change of body.changes) {
    changes.push({
      mutationId: change.mutationId,
      kind: change.kind,
      pluginId: change.pluginId,
      subjectId: change.subjectId,
      modifiedAt: change.modifiedAt,
      deleted: change.deleted,
      payloadCiphertext: change.deleted || !change.payload
        ? null
        : await encryptJson(change.payload, key, { aad }),
    });
  }
  const stored = await matureRpc<{
    cursor: number;
    records: MatureStoredRecord[];
    accepted: Array<{ mutationId: string; revision: number }>;
  }>(env, accountId, {
    op: "sync",
    deviceId: body.deviceId,
    cursor: body.cursor,
    changes,
    now: Date.now(),
  });
  const records = [];
  for (const record of stored.records) {
    let payload: MaturePayload | null = null;
    if (record.payloadCiphertext) {
      try {
        payload = await decryptJson<MaturePayload>(record.payloadCiphertext, key, { aad });
      } catch {
        throw new HttpError(503, "mature_storage_unavailable");
      }
    }
    records.push({
      kind: record.kind,
      pluginId: record.pluginId,
      subjectId: record.subjectId,
      modifiedAt: record.modifiedAt,
      deleted: record.deleted,
      revision: record.revision,
      payload,
    });
  }
  return json({ cursor: stored.cursor, records, accepted: stored.accepted });
}

async function clearMature(request: Request, env: Env): Promise<Response> {
  const accountId = await requireMatureAccountId(request, env);
  const result = await matureRpc<{ cleared: number }>(env, accountId, { op: "clear" });
  return json({ ok: true, cleared: result.cleared });
}

const MATURE_FAVORITE_PAYLOAD_FIELDS = new Set(["title", "coverUrl", "coverTransform", "addedAt"]);
const MATURE_HISTORY_PAYLOAD_FIELDS = new Set([
  "title", "coverUrl", "coverTransform", "episodeId", "episodeTitle", "positionMs", "durationMs",
]);

function validateMatureSyncRequest(value: unknown): MatureSyncRequest {
  if (!isRecord(value)) throw new HttpError(400, "invalid_mature_sync_request");
  if (!isNonEmptyString(value.deviceId) || value.deviceId.length > 256) {
    throw new HttpError(400, "invalid_device_id");
  }
  if (!isSafeNonNegativeInteger(value.cursor)) throw new HttpError(400, "invalid_mature_cursor");
  if (!Array.isArray(value.changes) || value.changes.length > 100) {
    throw new HttpError(400, "invalid_mature_changes");
  }
  // The whole batch is validated before anything is applied.
  return {
    deviceId: value.deviceId,
    cursor: value.cursor,
    changes: value.changes.map(validateMatureChange),
  };
}

function validateMatureChange(value: unknown): MatureChange {
  const invalid = () => new HttpError(400, "invalid_mature_change");
  if (!isRecord(value)) throw invalid();
  if (!isNonEmptyString(value.mutationId) || value.mutationId.length > 256) throw invalid();
  if (value.kind !== "favorite" && value.kind !== "history") throw invalid();
  if (!isNonEmptyString(value.pluginId) || value.pluginId.length > 128) throw invalid();
  if (!isNonEmptyString(value.subjectId) || value.subjectId.length > 256) throw invalid();
  if (!isSafeNonNegativeInteger(value.modifiedAt)) throw invalid();
  if (typeof value.deleted !== "boolean") throw invalid();
  const payload = value.payload === undefined || value.payload === null
    ? null
    : validateMaturePayload(value.kind, value.payload);
  if (!value.deleted && !payload) throw invalid();
  return {
    mutationId: value.mutationId,
    kind: value.kind,
    pluginId: value.pluginId,
    subjectId: value.subjectId,
    modifiedAt: value.modifiedAt,
    deleted: value.deleted,
    payload,
  };
}

function validateMaturePayload(kind: "favorite" | "history", value: unknown): MaturePayload {
  const invalid = () => new HttpError(400, "invalid_mature_payload");
  if (!isRecord(value)) throw invalid();
  const allowed = kind === "favorite" ? MATURE_FAVORITE_PAYLOAD_FIELDS : MATURE_HISTORY_PAYLOAD_FIELDS;
  for (const field of Object.keys(value)) {
    if (!allowed.has(field)) throw invalid();
  }
  if (!isNonEmptyString(value.title) || value.title.length > 512) throw invalid();
  const payload: MaturePayload = { title: value.title };
  if (value.coverUrl !== undefined && value.coverUrl !== null) {
    if (typeof value.coverUrl !== "string" || value.coverUrl.length > 2048) throw invalid();
    payload.coverUrl = value.coverUrl;
  } else if (value.coverUrl === null) {
    payload.coverUrl = null;
  }
  if (value.coverTransform !== undefined && value.coverTransform !== null) {
    if (!isRecord(value.coverTransform)) throw invalid();
    for (const field of Object.keys(value.coverTransform)) {
      if (field !== "kind" && field !== "keyBase64" && field !== "ivBase64") throw invalid();
    }
    const transform = value.coverTransform;
    if (!isNonEmptyString(transform.kind) || transform.kind.length > 64) throw invalid();
    for (const field of ["keyBase64", "ivBase64"] as const) {
      const part = transform[field];
      if (part !== undefined && part !== null &&
          (typeof part !== "string" || part.length > 512)) throw invalid();
    }
    payload.coverTransform = {
      kind: transform.kind,
      keyBase64: (transform.keyBase64 as string | null | undefined) ?? null,
      ivBase64: (transform.ivBase64 as string | null | undefined) ?? null,
    };
  } else if (value.coverTransform === null) {
    payload.coverTransform = null;
  }
  if (kind === "favorite") {
    if (value.addedAt !== undefined) {
      if (!isSafeNonNegativeInteger(value.addedAt)) throw invalid();
      payload.addedAt = value.addedAt;
    }
  } else {
    if (value.episodeId !== undefined && value.episodeId !== null) {
      if (typeof value.episodeId !== "string" || value.episodeId.length > 256) throw invalid();
      payload.episodeId = value.episodeId;
    } else if (value.episodeId === null) {
      payload.episodeId = null;
    }
    if (value.episodeTitle !== undefined && value.episodeTitle !== null) {
      if (typeof value.episodeTitle !== "string" || value.episodeTitle.length > 512) throw invalid();
      payload.episodeTitle = value.episodeTitle;
    } else if (value.episodeTitle === null) {
      payload.episodeTitle = null;
    }
    for (const field of ["positionMs", "durationMs"] as const) {
      if (value[field] !== undefined) {
        if (!isSafeNonNegativeInteger(value[field])) throw invalid();
        payload[field] = value[field] as number;
      }
    }
  }
  return payload;
}

async function adoptLegacy(env: Env, target: string, source: string): Promise<boolean> {
  const checkpoint = "legacy:" + source;
  let after = await collectionRpc<string>(env, target, { op: "checkpoint", checkpoint });
  for (let page = 0; after !== "done" && page < 5; page++) {
    const batch = await collectionRpc<{ records: StoredRecord[]; pending: CollectionSyncMutation[]; next?: string }>(
      env, source, { op: "exportPage", after: after || undefined });
    after = batch.next ?? "done";
    await collectionRpc(env, target, { op: "importPage", records: batch.records, pending: batch.pending, checkpoint, next: after });
  }
  return after === "done";
}

async function importBangumi(env: Env, target: string, grant: BangumiGrant, refresh: boolean): Promise<boolean> {
  if (!await adoptLegacy(env, target, grant.userKey)) return false;
  const checkpoint = "initial:" + grant.userKey;
  let next = await collectionRpc<string>(env, target, { op: "checkpoint", checkpoint });
  const base = env.BANGUMI_API_BASE_URL || DEFAULT_API_BASE_URL;
  const types = ["", "WISH", "DONE", "DOING", "ON_HOLD", "DROPPED"];
  if (next === "done") {
    if (!refresh) return true;
    next = "0";
  }
  // Keep room for upstream writes. Larger libraries resume from the saved offset.
  const pageBudget = refresh ? 20 : 4;
  const headers = { authorization: "Bearer " + grant.accessToken, "user-agent": "Wynime/1.0" };
  const profile = await fetchWithTimeout(base + "/v0/me", { headers });
  const user = await profile.json() as { id: number; username: string };
  if ("bangumi:" + user.id !== grant.userKey || !isNonEmptyString(user.username)) {
    throw new Error("bangumi_account_mismatch");
  }
  const username = encodeURIComponent(user.username);
  for (let page = 0; next !== "done" && page < pageBudget; page++) {
    const offset = Number(next);
    const response = await fetchWithTimeout(
      base + "/v0/users/" + username + "/collections?subject_type=2&limit=50&offset=" + offset,
      { headers },
    );
    const result = await response.json() as { total: number; data: Record<string, unknown>[] };
    if (!Array.isArray(result.data) || !isSafeNonNegativeInteger(result.total) ||
        (!result.data.length && offset < result.total)) throw new Error("invalid_collection_page");
    const records: StoredRecord[] = result.data.map(row => {
      if (!isSafePositiveInteger(row.subject_id) || !isSafePositiveInteger(row.type) || !types[row.type]) {
        throw new Error("invalid_collection_row");
      }
      const fields: StoredRecord["fields"] = {};
      const values = {
        collectionType: types[row.type], rate: row.rate, tags: row.tags, comment: row.comment,
        private: row.private, episodeStatus: row.ep_status, volumeStatus: row.vol_status,
      };
      for (const [name, value] of Object.entries(values)) {
        if (value == null) continue;
        fields[name] = { value, modifiedAt: 0, serverReceivedAt: 0, deviceId: "bangumi",
          mutationId: "import:" + row.subject_id };
      }
      return { kind: "subject", subjectId: row.subject_id, fields, revision: 0 };
    });
    const end = offset + records.length;
    next = end >= result.total ? "done" : String(end);
    await collectionRpc(env, target, { op: "importPage", records, checkpoint, next });
  }
  return next === "done";
}

async function syncCollections(request: Request, env: Env): Promise<Response> {
  const session = await authenticateSession(request, env);
  const body = validateCollectionSyncRequest(await readJson<unknown>(request));
  let importReady = true;
  let linkedGrant: BangumiGrant | undefined;
  if (body.mode === "reconcile" && session.userKey.startsWith("account:") && session.linked) {
    try {
      linkedGrant = await activeGrant(env, session.userKey.slice(8), session.payloadCiphertext);
      importReady = await importBangumi(env, session.userKey, linkedGrant, body.fullSnapshot === true && !body.subjectIds);
    } catch {
      importReady = false;
    }
  }
  const stored = await collectionRpc<CollectionStoreSyncResponse>(env, session.userKey, {
    op: "sync",
    request: body,
  });
  await syncRemovalJobs(env, session, body.changes);
  if (body.mode !== "reconcile") {
    return json(publicCollectionSyncResponse(stored));
  }
  if (!importReady) {
    return json(publicCollectionSyncResponse({ ...stored, upstreamStatus: "unavailable" }));
  }
  if (stored.pendingChanges.length === 0) {
    return json(publicCollectionSyncResponse({ ...stored, upstreamStatus: stored.pendingCount ? "pending" : "synced" }));
  }

  let grant: BangumiGrant;
  try {
    grant = linkedGrant ?? await decryptJson<BangumiGrant>(session.payloadCiphertext, encryptionKey(env));
  } catch {
    return json(publicCollectionSyncResponse({
      ...stored,
      upstreamStatus: "unavailable",
    }));
  }

  if (!grant.accessToken) {
    return json(publicCollectionSyncResponse({
      ...stored,
      upstreamStatus: "unavailable",
    }));
  }
  const confirmedByJob = await runRemovalJobsForSync(env, session, stored.pendingChanges);
  const pendingToPush = stored.pendingChanges.filter(
    (mutation) => !confirmedByJob.has(mutation.mutationId));
  const syncedMutationIds: string[] = [...confirmedByJob];
  const outcomes = await mapWithConcurrency(pendingToPush, 4, async (mutation) => {
    try {
      await pushCollectionMutation(env, grant, grant.userKey, mutation);
      syncedMutationIds.push(mutation.mutationId);
      return true;
    } catch (error) {
      console.warn("collection_upstream_push_failed", {
        mutationId: mutation.mutationId,
        type: error instanceof Error ? error.message : "unknown",
      });
      return false;
    }
  });
  let pendingCount = stored.pendingCount;
  if (syncedMutationIds.length > 0) {
    const marked = await collectionRpc<CollectionStoreMarkSyncedResponse>(env, session.userKey, {
      op: "markUpstreamSynced",
      mutationIds: syncedMutationIds,
    });
    pendingCount = marked.pendingCount;
  }
  return json(publicCollectionSyncResponse({
    ...stored,
    upstreamStatus: outcomes.every(Boolean) && pendingCount === 0 ? "synced" : "unavailable",
    pendingCount,
  }));
}

function publicCollectionSyncResponse(
  response: CollectionStoreSyncResponse,
): Omit<CollectionStoreSyncResponse, "pendingChanges"> {
  const { pendingChanges: _pendingChanges, ...publicResponse } = response;
  return publicResponse;
}

async function pushCollectionMutation(
  env: Env,
  grant: BangumiGrant,
  userKey: string,
  mutation: CollectionSyncMutation,
): Promise<void> {
  const base = env.BANGUMI_API_BASE_URL || DEFAULT_API_BASE_URL;
  const headers = {
    authorization: `Bearer ${grant.accessToken}`,
    accept: "application/json",
    "content-type": "application/json",
    "user-agent": "Wynime/1.0",
  };
  if (mutation.kind === "subject") {
    if (mutation.collectionType === "NOT_COLLECTED" && mutation.changedFields.includes("collectionType")) {
      await confirmCollectionRemovalUpstream(env, grant, userKey, mutation.subjectId);
      return;
    }
    const body: Record<string, unknown> = {};
    for (const field of mutation.changedFields) {
      switch (field) {
        case "collectionType": body.type = bangumiSubjectCollectionType(mutation.collectionType); break;
        case "rate": body.rate = mutation.rate; break;
        case "comment": body.comment = mutation.comment; break;
        case "tags": body.tags = mutation.tags; break;
        case "private": body.private = mutation.private; break;
        case "episodeStatus": body.ep_status = mutation.episodeStatus; break;
        case "volumeStatus": body.vol_status = mutation.volumeStatus; break;
      }
    }
    await fetchWithTimeout(`${base}/v0/users/-/collections/${mutation.subjectId}`, {
      method: "POST",
      headers,
      body: JSON.stringify(body),
    });
    return;
  }

  if (mutation.episodeId == null) throw new Error("missing_episode_id");
  await fetchWithTimeout(`${base}/v0/users/-/collections/${mutation.subjectId}/episodes`, {
    method: "PATCH",
    headers,
    body: JSON.stringify({
      episode_id: [mutation.episodeId],
      type: bangumiEpisodeCollectionType(mutation.collectionType),
    }),
  });
}

async function confirmCollectionRemovalUpstream(
  env: Env,
  grant: BangumiGrant,
  userKey: string,
  subjectId: number,
): Promise<void> {
  const base = env.BANGUMI_API_BASE_URL || DEFAULT_API_BASE_URL;
  const headers = {
    authorization: `Bearer ${grant.accessToken}`,
    accept: "application/json",
    "user-agent": "Wynime/1.0",
  };
  const me = await fetchWithTimeout(`${base}/v0/me`, { headers });
  const user = await me.json() as { id?: number; username?: string };
  if (!user.id || !user.username || `bangumi:${user.id}` !== userKey) {
    throw new Error("bangumi_account_mismatch");
  }
  const remote = await fetchResponseWithTimeout(
    `${base}/v0/users/${encodeURIComponent(user.username)}/collections/${subjectId}`,
    { headers },
  );
  if (remote.status === 404) return;
  if (remote.ok) throw new Error("collection_removal_requires_web_confirmation");
  throw new Error(`bangumi_http_${remote.status}`);
}

function bangumiSubjectCollectionType(value: string | null | undefined): number {
  const types: Record<string, number> = { WISH: 1, DONE: 2, DOING: 3, ON_HOLD: 4, DROPPED: 5 };
  const type = value ? types[value] : undefined;
  if (!type) throw new Error("invalid_subject_collection_type");
  return type;
}

function bangumiEpisodeCollectionType(value: string | null | undefined): number {
  const types: Record<string, number> = {
    NOT_COLLECTED: 0,
    WISH: 1,
    DOING: 1,
    DONE: 2,
    ON_HOLD: 1,
    DROPPED: 3,
  };
  const type = value ? types[value] : undefined;
  if (type === undefined) throw new Error("invalid_episode_collection_type");
  return type;
}


async function mapWithConcurrency<T, R>(
  values: T[],
  concurrency: number,
  mapper: (value: T) => Promise<R>,
): Promise<R[]> {
  const results: R[] = [];
  let cursor = 0;
  const worker = async () => {
    while (cursor < values.length) {
      const index = cursor++;
      results[index] = await mapper(values[index]);
    }
  };
  await Promise.all(Array.from({ length: Math.min(concurrency, values.length) }, worker));
  return results;
}

async function loginWithGoogle(request: Request, env: Env): Promise<Response> {
  requireAccountSecrets(env);
  const body = await readJson<{
    idToken?: unknown;
    authorizationCode?: unknown;
    redirectUri?: unknown;
    deviceId?: unknown;
    deviceName?: unknown;
  }>(request);
  const deviceId = validateDeviceId(body.deviceId);
  const deviceName = validateDeviceName(body.deviceName);
  let idToken: string;
  if (isNonEmptyString(body.idToken)) {
    idToken = body.idToken;
  } else if (isNonEmptyString(body.authorizationCode)) {
    idToken = await exchangeGoogleAuthorizationCode(
      env,
      body.authorizationCode,
      typeof body.redirectUri === "string" ? body.redirectUri : undefined,
    );
  } else {
    throw new HttpError(400, "missing_google_credential");
  }
  const identity = await verifyGoogleIdToken(env, idToken);
  return loginWithGoogleIdentity(env, identity, deviceId, deviceName);
}

async function loginWithGoogleIdentity(
  env: Env,
  identity: GoogleIdentity,
  deviceId: string,
  deviceName?: string,
): Promise<Response> {
  const result = await rpc<{ account: AccountRecord; created: boolean }>(env, {
    op: "getOrCreateGoogleAccount",
    googleSub: identity.sub,
    googleSubHash: await hashToken("google-sub:" + identity.sub),
    accountId: randomToken(18),
    email: identity.email,
    displayName: identity.name,
    avatarUrl: identity.picture,
    now: Date.now(),
  });
  const tokens = await issueAccountTokens(env, result.account, deviceId, deviceName);
  return json({
    ...tokens,
    accountId: result.account.accountId,
    email: result.account.email ?? null,
    displayName: result.account.displayName ?? null,
    avatarUrl: result.account.avatarUrl ?? null,
    isNewAccount: result.created,
    bangumiLinked: Boolean(result.account.bangumi),
  });
}

interface GoogleIdentity {
  sub: string;
  email?: string;
  name?: string;
  picture?: string;
}

function googleClientIds(env: Env): string[] {
  const ids = [env.GOOGLE_CLIENT_ID, ...(env.GOOGLE_CLIENT_IDS?.split(",") ?? [])]
    .map((value) => value?.trim())
    .filter((value): value is string => Boolean(value));
  return [...new Set(ids)];
}

async function exchangeGoogleAuthorizationCode(
  env: Env,
  code: string,
  redirectUri?: string,
): Promise<string> {
  const clientId = env.GOOGLE_CLIENT_ID?.trim();
  if (!clientId || !isNonEmptyString(env.GOOGLE_CLIENT_SECRET)) {
    throw new HttpError(503, "google_not_configured");
  }
  const form = new URLSearchParams({
    code,
    client_id: clientId,
    client_secret: env.GOOGLE_CLIENT_SECRET,
    grant_type: "authorization_code",
  });
  if (redirectUri) form.set("redirect_uri", redirectUri);
  let response: Response;
  try {
    response = await fetchWithTimeout(env.GOOGLE_TOKEN_URL || "https://oauth2.googleapis.com/token", {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: form.toString(),
    });
  } catch {
    throw new HttpError(401, "google_code_exchange_failed");
  }
  const payload = await response.json().catch(() => null) as { id_token?: unknown } | null;
  if (!payload || !isNonEmptyString(payload.id_token)) {
    throw new HttpError(401, "google_code_exchange_failed");
  }
  return payload.id_token;
}

async function verifyGoogleIdToken(env: Env, idToken: string): Promise<GoogleIdentity> {
  const allowedAudiences = googleClientIds(env);
  if (allowedAudiences.length === 0) {
    throw new HttpError(503, "google_not_configured");
  }
  const tokenInfoUrl = new URL(env.GOOGLE_TOKENINFO_URL || "https://oauth2.googleapis.com/tokeninfo");
  tokenInfoUrl.searchParams.set("id_token", idToken);
  let response: Response;
  try {
    response = await fetchResponseWithTimeout(tokenInfoUrl.toString(), { method: "GET" });
  } catch {
    throw new HttpError(502, "google_verify_unavailable");
  }
  if (!response.ok) throw new HttpError(401, "invalid_google_token");
  const payload = await response.json().catch(() => null) as Record<string, unknown> | null;
  if (!payload) throw new HttpError(401, "invalid_google_token");
  const issuer = payload.iss;
  if (issuer !== "accounts.google.com" && issuer !== "https://accounts.google.com") {
    throw new HttpError(401, "invalid_google_token");
  }
  if (typeof payload.aud !== "string" || !allowedAudiences.includes(payload.aud)) {
    throw new HttpError(401, "invalid_google_token");
  }
  const expiresAtSeconds = Number(payload.exp);
  if (!Number.isFinite(expiresAtSeconds) || expiresAtSeconds * 1000 <= Date.now()) {
    throw new HttpError(401, "invalid_google_token");
  }
  if (!isNonEmptyString(payload.sub)) {
    throw new HttpError(401, "invalid_google_token");
  }
  const emailVerified = payload.email_verified === true || payload.email_verified === "true";
  const email = isNonEmptyString(payload.email) && emailVerified
    ? payload.email.trim().toLowerCase()
    : undefined;
  return {
    sub: payload.sub,
    email,
    name: isNonEmptyString(payload.name) ? payload.name : undefined,
    picture: isNonEmptyString(payload.picture) ? payload.picture : undefined,
  };
}

async function refreshAccountSession(request: Request, env: Env): Promise<Response> {
  const body = await readJson<{ refreshToken?: unknown }>(request);
  const refreshToken = validateRefreshToken(body.refreshToken);
  const nextRefreshToken = randomToken();
  const now = Date.now();
  const expiresAt = now + ACCOUNT_REFRESH_TTL_MS;
  const result = await rpc<
    | { ok: true; accountId: string; deviceId: string; familyId: string }
    | { ok: false; error: string }
  >(env, {
    op: "rotateAccountSession",
    oldSessionHash: await hashToken(refreshToken),
    newSessionHash: await hashToken(nextRefreshToken),
    now,
    expiresAt,
  });
  if (!result.ok) throw new HttpError(401, result.error);
  return json({
    accessToken: await createAccountAccessToken(env, result.accountId, result.deviceId, result.familyId),
    accessExpiresAtMillis: now + ACCOUNT_ACCESS_TTL_MS,
    refreshToken: nextRefreshToken,
    refreshExpiresAtMillis: expiresAt,
    accountId: result.accountId,
  });
}

async function logoutAccountSession(request: Request, env: Env): Promise<Response> {
  const body = await readJson<{ refreshToken?: unknown }>(request);
  const refreshToken = validateRefreshToken(body.refreshToken);
  await rpc(env, {
    op: "revokeAccountSession",
    sessionHash: await hashToken(refreshToken),
  });
  return json({ ok: true });
}

async function getAccountProfile(request: Request, env: Env): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  return json(accountProfile(account));
}

async function listAccountDevices(request: Request, env: Env): Promise<Response> {
  const { account, deviceId } = await authenticateAccount(request, env);
  const devices = await rpc<AccountDeviceRecord[]>(env, {
    op: "listAccountDevices",
    accountId: account.accountId,
    now: Date.now(),
  });
  return json({
    devices: devices.map((device) => ({
      deviceId: device.deviceId,
      deviceName: device.deviceName ?? null,
      createdAtMillis: device.createdAt,
      lastUsedAtMillis: device.lastUsedAt,
      expiresAtMillis: device.expiresAt,
      current: device.deviceId === deviceId,
    })),
  });
}

async function revokeAccountDevice(request: Request, env: Env): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  const body = await readJson<{ deviceId?: unknown }>(request);
  const deviceId = validateDeviceId(body.deviceId);
  const result = await rpc<{ ok: true; revoked: boolean }>(env, {
    op: "revokeAccountDevice",
    accountId: account.accountId,
    deviceId,
  });
  return json(result);
}

async function deleteAccount(request: Request, env: Env): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  const body = await readJson<{ email?: unknown }>(request);
  if (!account.email || normalizeEmail(body.email) !== account.email) {
    throw new HttpError(400, "email_confirmation_mismatch");
  }
  const result = await rpc<
    | { ok: true; bangumiUserKey?: string }
    | { ok: false; error: string }
  >(env, {
    op: "deleteAccount",
    accountId: account.accountId,
    googleSubHash: await hashToken("google-sub:" + account.googleSub),
  });
  if (!result.ok) throw new HttpError(404, result.error);
  await collectionRpc(env, "account:" + account.accountId, { op: "wipe" });
  if (env.MATURE_LIBRARY_STORES) {
    await matureRpc(env, account.accountId, { op: "wipe" });
  }
  if (result.bangumiUserKey) {
    await collectionRpc(env, result.bangumiUserKey, { op: "wipe" });
  }
  return json({ ok: true });
}

async function startBangumiLink(request: Request, env: Env): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  const body = await readJson<{
    state?: unknown; redirectUri?: unknown; codeChallenge?: unknown; codeChallengeMethod?: unknown;
  }>(request);
  const state = body.state;
  if (!isNonEmptyString(state) || state.length < 16 || state.length > 256) {
    throw new HttpError(400, "invalid_state");
  }
  const redirectUri = selectAppRedirectUri(
    typeof body.redirectUri === "string" ? body.redirectUri : null,
    env,
  );
  const codeChallenge = validateCodeChallenge(
    typeof body.codeChallenge === "string" ? body.codeChallenge : null,
    typeof body.codeChallengeMethod === "string" ? body.codeChallengeMethod : null);
  const url = await createBangumiAuthorizeUrl(
    env, state, redirectUri, "link", account.accountId, new URL(request.url).origin, codeChallenge);
  return json({ url });
}

async function completeBangumiLink(request: Request, env: Env): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  const body = await readJson<{ ticket?: unknown; codeVerifier?: unknown }>(request);
  if (!isNonEmptyString(body.ticket) || body.ticket.length > 512) {
    throw new HttpError(400, "invalid_ticket");
  }
  const ticketHash = await hashToken(body.ticket);
  const payloadCiphertext = await rpc<string | null>(env, {
    op: "peekTicket",
    ticketHash,
    now: Date.now(),
  });
  if (!payloadCiphertext) throw new HttpError(410, "ticket_expired");
  const payload = await decryptJson<{
    ticket: string; grant: BangumiGrant; purpose?: string; accountId?: string; codeChallenge?: string;
  }>(payloadCiphertext, encryptionKey(env));
  if (payload.ticket !== body.ticket) throw new HttpError(410, "ticket_expired");
  if (payload.purpose !== "link" || payload.accountId !== account.accountId) {
    throw new HttpError(403, "invalid_link_ticket");
  }
  if (!await verifyPkce(payload.codeChallenge, body.codeVerifier)) {
    throw new HttpError(403, "pkce_verification_failed");
  }
  const consumed = await rpc<string | null>(env, {
    op: "consumeTicket",
    ticketHash,
    now: Date.now(),
  });
  if (!consumed) throw new HttpError(410, "ticket_expired");
  const result = await rpc<
    | { ok: true; account: AccountRecord }
    | { ok: false; error: string }
  >(env, {
    op: "linkBangumi",
    accountId: account.accountId,
    userKey: payload.grant.userKey,
    payloadCiphertext: await encryptJson(payload.grant, encryptionKey(env)),
    now: Date.now(),
  });
  if (!result.ok) throw new HttpError(409, result.error);
  const adopted = await adoptLegacy(env, "account:" + account.accountId, payload.grant.userKey)
    .catch(() => false);
  return json({
    ok: true,
    bangumiLinked: true,
    bangumiUserKey: payload.grant.userKey,
    legacyDataAdopted: adopted,
  });
}

async function unlinkBangumi(request: Request, env: Env): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  const result = await rpc<
    | { ok: true; account: AccountRecord }
    | { ok: false; error: string }
  >(env, { op: "unlinkBangumi", accountId: account.accountId });
  if (!result.ok) throw new HttpError(404, result.error);
  return json({ ok: true, bangumiLinked: false });
}

async function getBangumiLinkStatus(request: Request, env: Env): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  return json({
    bangumiLinked: Boolean(account.bangumi),
    bangumiUserKey: account.bangumi?.userKey ?? null,
    linkedAtMillis: account.bangumi?.linkedAt ?? null,
  });
}

async function getBangumiAccessToken(request: Request, env: Env): Promise<Response> {
  const { account } = await authenticateAccount(request, env);
  if (!account.bangumi) throw new HttpError(409, "bangumi_not_linked");
  const grant = await activeGrant(env, account.accountId, account.bangumi.payloadCiphertext);
  return json({ bangumiAccessToken: grant.accessToken, expiresAtMillis: grant.expiresAt });
}

async function activeGrant(env: Env, accountId: string, ciphertext: string): Promise<BangumiGrant> {
  const grant = await decryptJson<BangumiGrant>(ciphertext, encryptionKey(env));
  if (grant.expiresAt > Date.now() + 60_000) return grant;
  let token: { accessToken: string; refreshToken: string; expiresAt: number };
  try {
    requireOAuthSecrets(env);
    token = await exchangeBangumiToken(env, {
      grant_type: "refresh_token",
      refresh_token: grant.refreshToken,
    });
  } catch {
    throw new HttpError(502, "bangumi_refresh_failed");
  }
  const nextGrant: BangumiGrant = {
    ...grant,
    accessToken: token.accessToken,
    refreshToken: token.refreshToken || grant.refreshToken,
    expiresAt: token.expiresAt,
  };
  const updated = await rpc<{ ok: boolean }>(env, {
    op: "updateBangumiGrant", accountId, previous: ciphertext,
    payloadCiphertext: await encryptJson(nextGrant, encryptionKey(env)),
  });
  if (!updated.ok) throw new HttpError(409, "bangumi_link_changed");
  return nextGrant;
}

async function issueAccountTokens(
  env: Env,
  account: AccountRecord,
  deviceId: string,
  deviceName?: string,
) {
  const now = Date.now();
  const refreshToken = randomToken();
  const refreshExpiresAt = now + ACCOUNT_REFRESH_TTL_MS;
  const familyId = randomToken(18);
  await rpc(env, {
    op: "createAccountSession",
    sessionHash: await hashToken(refreshToken),
    deviceName,
    record: {
      accountId: account.accountId,
      deviceId,
      familyId,
      createdAt: now,
      lastUsedAt: now,
      expiresAt: refreshExpiresAt,
    },
  });
  return {
    accessToken: await createAccountAccessToken(env, account.accountId, deviceId, familyId),
    accessExpiresAtMillis: now + ACCOUNT_ACCESS_TTL_MS,
    refreshToken,
    refreshExpiresAtMillis: refreshExpiresAt,
  };
}

async function createAccountAccessToken(
  env: Env,
  accountId: string,
  deviceId: string,
  familyId: string,
): Promise<string> {
  requireAccountSecrets(env);
  return encryptJson(
    {
      typ: "account-access",
      familyId,
      accountId,
      deviceId,
      expiresAt: Date.now() + ACCOUNT_ACCESS_TTL_MS,
    } satisfies AccountAccessTokenPayload,
    encryptionKey(env),
  );
}

async function authenticateAccount(
  request: Request,
  env: Env,
): Promise<{ account: AccountRecord; deviceId: string }> {
  const payload = await parseAccountAccessToken(request, env);
  if (!payload) throw new HttpError(401, "invalid_access_token");
  const account = await rpc<AccountRecord | null>(env, {
    op: "getAccount",
    deviceId: payload.deviceId,
    familyId: payload.familyId,
    accountId: payload.accountId,
  });
  if (!account) throw new HttpError(401, "account_not_found");
  return { account, deviceId: payload.deviceId };
}

async function parseAccountAccessToken(
  request: Request,
  env: Env,
): Promise<AccountAccessTokenPayload | null> {
  const token = requireBearerToken(request);
  if (!isNonEmptyString(env.SESSION_ENCRYPTION_KEY)) return null;
  try {
    const payload = await decryptJson<AccountAccessTokenPayload>(
      token,
      encryptionKey(env),
    );
    if (payload.typ !== "account-access" || payload.expiresAt <= Date.now()) return null;
    if (!isNonEmptyString(payload.accountId) || !isNonEmptyString(payload.deviceId)) return null;
    return payload;
  } catch {
    return null;
  }
}

function accountProfile(account: AccountRecord) {
  return {
    accountId: account.accountId,
    email: account.email ?? null,
    displayName: account.displayName ?? null,
    avatarUrl: account.avatarUrl ?? null,
    createdAtMillis: account.createdAt,
    bangumiLinked: Boolean(account.bangumi),
    bangumiUserKey: account.bangumi?.userKey ?? null,
  };
}

function normalizeEmail(value: unknown): string {
  if (!isNonEmptyString(value)) throw new HttpError(400, "invalid_email");
  const email = value.trim().toLowerCase();
  if (email.length > 254 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
    throw new HttpError(400, "invalid_email");
  }
  return email;
}

function validateDeviceId(value: unknown): string {
  if (!isNonEmptyString(value) || value.length > 256) {
    throw new HttpError(400, "invalid_device_id");
  }
  return value;
}

function validateDeviceName(value: unknown): string | undefined {
  if (value === undefined || value === null) return undefined;
  if (typeof value !== "string" || value.length > 128) {
    throw new HttpError(400, "invalid_device_name");
  }
  return value.trim() || undefined;
}

function validateRefreshToken(value: unknown): string {
  if (!isNonEmptyString(value) || value.length < 32 || value.length > 512) {
    throw new HttpError(401, "invalid_refresh_token");
  }
  return value;
}

function requireAccountSecrets(env: Env) {
  if (!isNonEmptyString(env.SESSION_ENCRYPTION_KEY)) {
    throw new HttpError(503, "account_not_configured");
  }
}

async function testCollectionStorage(request: Request, env: Env): Promise<Response> {
  const session = await authenticateSession(request, env);
  const startedAt = Date.now();
  const result = await collectionRpc<{ ok: true; storageLatencyMs: number }>(
    env,
    session.userKey,
    { op: "storageProbe" },
  );
  return json({
    ...result,
    roundTripLatencyMs: Math.max(0, Date.now() - startedAt),
  });
}

async function authenticateSession(request: Request, env: Env): Promise<SessionRecord> {
  const token = requireBearerToken(request);
  const session = await rpc<SessionRecord | null>(env, {
    op: "getSession",
    sessionHash: await hashToken(token),
    now: Date.now(),
  });
  if (session) return session;
  const payload = await parseAccountAccessToken(request, env);
  if (!payload) throw new HttpError(401, "session_expired");
  const account = await rpc<AccountRecord | null>(env, {
    op: "getAccount",
    deviceId: payload.deviceId,
    familyId: payload.familyId,
    accountId: payload.accountId,
  });
  if (!account) throw new HttpError(401, "session_expired");
  if (account.bangumi) {
    return {
      userKey: "account:" + account.accountId,
      expiresAt: payload.expiresAt,
      linked: true,
      payloadCiphertext: account.bangumi.payloadCiphertext,
    };
  }
  return {
    userKey: "account:" + account.accountId,
    expiresAt: payload.expiresAt,
    payloadCiphertext: await encryptJson(
      {
        userKey: "account:" + account.accountId,
        accessToken: "",
        refreshToken: "",
        expiresAt: 0,
      } satisfies BangumiGrant,
      encryptionKey(env),
    ),
  };
}

async function createSession(grant: BangumiGrant, env: Env): Promise<Response> {
  const sessionToken = randomToken();
  await rpc(env, {
    op: "putSession",
    sessionHash: await hashToken(sessionToken),
    record: {
      userKey: grant.userKey,
      expiresAt: Date.now() + SESSION_TTL_MS,
      payloadCiphertext: await encryptJson(grant, encryptionKey(env)),
    } satisfies SessionRecord,
  });
  return json({
    sessionToken,
    bangumiAccessToken: grant.accessToken,
    expiresAtMillis: grant.expiresAt,
  });
}

async function rotateSession(
  oldSessionHash: string,
  grant: BangumiGrant,
  env: Env,
): Promise<Response> {
  const sessionToken = randomToken();
  await rpc(env, {
    op: "replaceSession",
    oldSessionHash,
    newSessionHash: await hashToken(sessionToken),
    record: {
      userKey: grant.userKey,
      expiresAt: Date.now() + SESSION_TTL_MS,
      payloadCiphertext: await encryptJson(grant, encryptionKey(env)),
    } satisfies SessionRecord,
  });
  return json({
    sessionToken,
    bangumiAccessToken: grant.accessToken,
    expiresAtMillis: grant.expiresAt,
  });
}

async function fetchBangumiUserKey(env: Env, accessToken: string): Promise<string> {
  const response = await fetch((env.BANGUMI_API_BASE_URL || DEFAULT_API_BASE_URL) + "/v0/me", {
    headers: {
      authorization: "Bearer " + accessToken,
      accept: "application/json",
      "user-agent": "Wynime/1.0",
    },
  });
  if (!response.ok) throw new Error("Bangumi user lookup failed");
  const payload = (await response.json()) as Record<string, unknown>;
  const id = payload.id ?? payload.user_id;
  if (typeof id !== "number" && typeof id !== "string") throw new Error("Bangumi user id is missing");
  return "bangumi:" + String(id);
}

function validatePlaybackRequest(value: unknown): PlaybackSyncRequest {
  if (!isRecord(value)) throw new HttpError(400, "invalid_playback_request");
  const deviceId = value.deviceId;
  const cursor = value.cursor;
  const changes = value.changes;
  if (!isNonEmptyString(deviceId) || deviceId.length > 256 || !isSafeNonNegativeInteger(cursor)) {
    throw new HttpError(400, "invalid_playback_request");
  }
  if (!Array.isArray(changes) || changes.length > 100) {
    throw new HttpError(400, "invalid_playback_request");
  }
  return {
    deviceId,
    cursor,
    changes: changes.map(validatePlaybackChange),
  };
}

function validatePlaybackChange(value: unknown): PlaybackChange {
  if (!isRecord(value)) throw new HttpError(400, "invalid_playback_change");
  const subjectId = value.subjectId;
  const episodeId = value.episodeId;
  const positionMs = value.positionMs;
  const durationMs = value.durationMs;
  const completed = value.completed;
  const lastPlayedAt = value.lastPlayedAt;
  const baseRevision = value.baseRevision;
  const deleted = value.deleted;
  if (
    !isSafePositiveInteger(subjectId) ||
    !isSafePositiveInteger(episodeId) ||
    !isSafeNonNegativeInteger(positionMs) ||
    !isSafeNonNegativeInteger(durationMs) ||
    typeof completed !== "boolean" ||
    !isSafeNonNegativeInteger(lastPlayedAt) ||
    !isSafeNonNegativeInteger(baseRevision) ||
    (deleted !== undefined && typeof deleted !== "boolean")
  ) {
    throw new HttpError(400, "invalid_playback_change");
  }
  return {
    subjectId,
    episodeId,
    positionMs,
    durationMs,
    completed,
    lastPlayedAt,
    baseRevision,
    deleted: deleted === true,
  };
}

/**
 * Exact custom-scheme redirect URIs accepted for this deployment: the
 * current wynime scheme and the legacy ani scheme of the same flavour
 * (production or -preview), derived from the configured value so staging
 * accepts wynime-preview/ani-preview and production accepts wynime/ani.
 */
function allowedCustomSchemeRedirectUris(env: Env): string[] {
  const configured = env.CUSTOM_SCHEME_REDIRECT_URI || DEFAULT_CUSTOM_SCHEME_REDIRECT_URI;
  const current = configured.replace(/^ani(?=(-preview)?:\/\/)/, "wynime");
  const legacy = current.replace(/^wynime(?=(-preview)?:\/\/)/, "ani");
  return [...new Set([current, legacy])];
}

/** Default custom-scheme redirect: always the current wynime scheme. */
function defaultCustomSchemeRedirectUri(env: Env): string {
  return allowedCustomSchemeRedirectUris(env)[0];
}

function selectAppRedirectUri(requested: string | null, env: Env): string {
  const configuredAppLink = env.APP_LINK_REDIRECT_URI?.trim();
  if (!configuredAppLink && env.WYNIME_ENVIRONMENT === "staging") {
    throw new HttpError(503, "app_link_not_configured");
  }
  const appLink = configuredAppLink || DEFAULT_APP_LINK_REDIRECT_URI;
  const candidate = requested || appLink;
  if (candidate !== appLink && !allowedCustomSchemeRedirectUris(env).includes(candidate)) {
    throw new HttpError(400, "invalid_redirect_uri");
  }
  return candidate;
}

async function markOAuthError(env: Env, stateHash: string, error: string) {
  await rpc(env, { op: "oauthComplete", stateHash, error });
}

function redirectToApp(
  redirectUri: string,
  state: string,
  ticket?: string,
  error?: string,
): Response {
  const target = new URL(redirectUri);
  target.searchParams.set("state", state);
  if (ticket) target.searchParams.set("ticket", ticket);
  if (error) target.searchParams.set("error", error);
  return Response.redirect(target.toString(), 302);
}

   
                                                                               
                                                                     
                                                                       
                                                                             
   
async function oauthAppLinkFallback(url: URL, env: Env): Promise<Response> {
  const state = url.searchParams.get("state");
  const ticket = url.searchParams.get("ticket");
  const error = url.searchParams.get("error");
  if (url.searchParams.get("code")) {
    // Google returns the authorization code to the registered app-link URI;
    // the broker exchanges it and the app collects the result by polling.
    return completeGoogleOAuth(url, env);
  }
  if (state && error && !ticket) {
    const record = await rpc<OAuthStateRecord | null>(env, {
      op: "oauthState", stateHash: await hashToken(state), now: Date.now(),
    }).catch(() => null);
    if (record?.provider === "google") {
      if (record.status === "pending") {
        await markOAuthError(env, await hashToken(state), "access_denied");
      }
      return oauthCompletionPage(false, "access_denied");
    }
  }
  if (!state || (!ticket && !error)) {
    return oauthCompletionPage(false, "missing_result");
  }

  const target = new URL(defaultCustomSchemeRedirectUri(env));
  target.searchParams.set("state", state);
  if (ticket) target.searchParams.set("ticket", ticket);
  if (error) target.searchParams.set("error", error);

  const targetUrl = target.toString();
  const escapedTargetUrl = escapeHtml(targetUrl);
  const scriptTargetUrl = JSON.stringify(targetUrl)
    .replaceAll("<", "\\u003c")
    .replaceAll(">", "\\u003e")
    .replaceAll("&", "\\u0026");
  return new Response(
    `<!doctype html>
<html><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="refresh" content="0;url=${escapedTargetUrl}">
<title>Return to Wynime</title>
</head><body>
<p>Returning to Wynime…</p>
<p><a href="${escapedTargetUrl}">Open Wynime</a></p>
<script>window.location.replace(${scriptTargetUrl});</script>
</body></html>`,
    {
      headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" },
    },
  );
}

function escapeHtml(value: string): string {
  const entities: Record<string, string> = {
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    '"': "&quot;",
    "'": "&#39;",
  };
  return value.replace(/[&<>"']/g, (character) => entities[character]);
}

async function assetLinks(env: Env): Promise<Response> {
  const statements = env.WYNIME_ENVIRONMENT === "staging" ? [] : [
    {
      relation: ["delegate_permission/common.handle_all_urls"],
      target: {
        namespace: "android_app",
        package_name: LEGACY_ASSETLINKS_PACKAGE,
        sha256_cert_fingerprints: [LEGACY_ASSETLINKS_FINGERPRINT],
      },
    },
  ];

  const packages = splitEnvironmentList(env.ANDROID_APP_PACKAGES || env.ANDROID_APP_PACKAGE);
  const fingerprints = splitEnvironmentList(
    env.ANDROID_APP_SHA256_CERT_FINGERPRINTS || env.ANDROID_APP_SHA256_CERT_FINGERPRINT,
  );
  if (packages.length > 0 && fingerprints.length > 0) {
    for (const packageName of packages) {
      statements.push({
        relation: ["delegate_permission/common.handle_all_urls"],
        target: {
          namespace: "android_app",
          package_name: packageName,
          sha256_cert_fingerprints: fingerprints,
        },
      });
    }
  }
  return json(statements);
}

function splitEnvironmentList(value: string | undefined): string[] {
  return value
    ?.split(",")
    .map((item) => item.trim())
    .filter((item) => item.length > 0) || [];
}

function requireBearerToken(request: Request): string {
  const header = request.headers.get("authorization") || "";
  if (!header.startsWith("Bearer ")) throw new HttpError(401, "missing_session");
  const token = header.slice("Bearer ".length).trim();
  if (token.length < 32 || token.length > 512) throw new HttpError(401, "invalid_session");
  return token;
}

function requireOAuthSecrets(env: Env) {
  if (!isNonEmptyString(env.BANGUMI_CLIENT_ID) ||
      !isNonEmptyString(env.BANGUMI_CLIENT_SECRET) ||
      !isNonEmptyString(env.SESSION_ENCRYPTION_KEY)) {
    throw new HttpError(503, "oauth_not_configured");
  }
}

async function readJson<T>(request: Request): Promise<T> {
  const text = await request.text();
  if (text.length > MAX_REQUEST_BYTES) throw new HttpError(413, "request_too_large");
  try {
    return JSON.parse(text) as T;
  } catch {
    throw new HttpError(400, "invalid_json");
  }
}

async function rpc<T>(env: Env, command: object): Promise<T> {
  const id = env.REPLAY_MARKERS.idFromName("wynime-global");
  const response = await env.REPLAY_MARKERS.get(id).fetch("https://replay-markers/rpc", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(command),
  });
  const payload = (await response.json()) as {
    ok: boolean;
    result?: T;
  };
  if (!response.ok || !payload.ok) throw new HttpError(503, "storage_unavailable");
  return payload.result as T;
}

async function collectionRpc<T>(env: Env, userKey: string, command: object): Promise<T> {
  const id = env.COLLECTION_STORES.idFromName(userKey);
  const response = await env.COLLECTION_STORES.get(id).fetch("https://collection-stores/rpc", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(command),
  });
  const payload = (await response.json()) as {
    ok: boolean;
    result?: T;
  };
  if (!response.ok || !payload.ok) throw new HttpError(503, "collection_storage_unavailable");
  return payload.result as T;
}

function validateCollectionSyncRequest(value: unknown): CollectionSyncRequest {
  if (!isRecord(value)) throw new HttpError(400, "invalid_collection_sync_request");
  const deviceId = value.deviceId;
  const cursor = value.cursor;
  const mode = value.mode;
  const changes = value.changes;
  if (!isNonEmptyString(deviceId) || deviceId.length > 256) {
    throw new HttpError(400, "invalid_device_id");
  }
  if (!isSafeNonNegativeInteger(cursor)) throw new HttpError(400, "invalid_collection_cursor");
  if (mode !== "fast" && mode !== "reconcile") throw new HttpError(400, "invalid_collection_sync_mode");
  if (!Array.isArray(changes) || changes.length > 200) throw new HttpError(400, "invalid_collection_changes");
  const subjectIds = value.subjectIds;
  if (subjectIds !== undefined && (!Array.isArray(subjectIds) || subjectIds.length > 200 ||
      subjectIds.some((id) => !isSafePositiveInteger(id)))) {
    throw new HttpError(400, "invalid_collection_subject_ids");
  }
  if (value.fullSnapshot !== undefined && typeof value.fullSnapshot !== "boolean") {
    throw new HttpError(400, "invalid_collection_snapshot_flag");
  }
  if (value.includeEpisodes !== undefined && typeof value.includeEpisodes !== "boolean") {
    throw new HttpError(400, "invalid_collection_episode_flag");
  }

  const parsedChanges = changes.map((change) => validateCollectionMutation(change));
  return {
    deviceId,
    cursor,
    mode,
    fullSnapshot: value.fullSnapshot as boolean | undefined,
    subjectIds: subjectIds as number[] | undefined,
    includeEpisodes: value.includeEpisodes as boolean | undefined,
    changes: parsedChanges,
  };
}

function validateCollectionMutation(value: unknown): CollectionSyncMutation {
  if (!isRecord(value)) throw new HttpError(400, "invalid_collection_mutation");
  const kind = value.kind;
  const changedFields = value.changedFields;
  if (kind !== "subject" && kind !== "episode") throw new HttpError(400, "invalid_collection_kind");
  if (!isSafePositiveInteger(value.subjectId)) throw new HttpError(400, "invalid_subject_id");
  if (kind === "episode" && !isSafePositiveInteger(value.episodeId)) {
    throw new HttpError(400, "invalid_episode_id");
  }
  if (!isNonEmptyString(value.mutationId) || value.mutationId.length > 256) {
    throw new HttpError(400, "invalid_mutation_id");
  }
  if (!isNonEmptyString(value.deviceId) || value.deviceId.length > 256) {
    throw new HttpError(400, "invalid_device_id");
  }
  if (!isSafeNonNegativeInteger(value.modifiedAt)) throw new HttpError(400, "invalid_modified_at");
  if (!Array.isArray(changedFields) || changedFields.length === 0 || changedFields.length > 7 ||
      changedFields.some((field) => typeof field !== "string")) {
    throw new HttpError(400, "invalid_changed_fields");
  }
  if (value.fieldModifiedAt !== undefined && (!isRecord(value.fieldModifiedAt) ||
      Object.entries(value.fieldModifiedAt).some(([field, modifiedAt]) =>
        !changedFields.includes(field) || !isSafeNonNegativeInteger(modifiedAt)))) {
    throw new HttpError(400, "invalid_field_modified_at");
  }
  return value as unknown as CollectionSyncMutation;
}

function isRecord(value: unknown): value is Record<string, any> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isNonEmptyString(value: unknown): value is string {
  return typeof value === "string" && value.trim().length > 0;
}

function isSafeNonNegativeInteger(value: unknown): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= 0;
}

function isSafePositiveInteger(value: unknown): value is number {
  return isSafeNonNegativeInteger(value) && value > 0;
}

function json(value: unknown, status = 200): Response {
  return new Response(JSON.stringify(value), {
    status,
    headers: {
      "cache-control": "no-store",
      "content-type": "application/json; charset=utf-8",
    },
  });
}

/**
 * CORS is closed by default: app requests carry no Origin and need no CORS
 * grant, and browser origins are only echoed when explicitly allowlisted
 * through CORS_ALLOWED_ORIGINS (comma-separated) or same-origin.
 */
function cors(request: Request, env: Env, response: Response): Response {
  const origin = request.headers.get("origin");
  if (!origin) return response;
  const allowed = new Set(
    (env.CORS_ALLOWED_ORIGINS ?? "").split(",").map((value) => value.trim()).filter(Boolean),
  );
  allowed.add(new URL(request.url).origin);
  if (!allowed.has(origin)) return response;
  const headers = new Headers(response.headers);
  headers.set("access-control-allow-origin", origin);
  headers.set("access-control-allow-headers", "authorization, content-type");
  headers.set("access-control-allow-methods", "GET, POST, DELETE, OPTIONS");
  headers.set("vary", "Origin");
  return new Response(response.body, {
    status: response.status,
    statusText: response.statusText,
    headers,
  });
}

class HttpError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
  ) {
    super(code);
  }
}
