import assert from "node:assert/strict";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { build } from "esbuild";
import { Miniflare, Response, convertV4MiniflareOptions } from "miniflare";

const config = JSON.parse(await readFile("wrangler.staging.jsonc", "utf8"));
assert.equal(config.name, "wynime-bangumi-broker-staging");
const { outputFiles } = await build({ entryPoints: [config.main], bundle: true, format: "esm", write: false });
let authorized = true;
let remoteStatus = 200;
const storage = await mkdtemp(join(tmpdir(), "wynime-sync-"));
const options = convertV4MiniflareOptions({
  name: config.name,
  resourcePersistencePath: storage,
  modules: true,
  script: outputFiles[0].text,
  compatibilityDate: config.compatibility_date,
  durableObjects: Object.fromEntries(config.durable_objects.bindings.map(b =>
    [b.name, { className: b.class_name, useSQLite: true }])),
  bindings: {
    ...config.vars,
    BANGUMI_CLIENT_ID: "fake-client",
    BANGUMI_CLIENT_SECRET: "fake-secret",
    BANGUMI_TOKEN_URL: "https://mock.invalid/access_token",
    GOOGLE_CLIENT_SECRET: "mock-google-secret",
    GOOGLE_CLIENT_ID: "mock-client.apps.googleusercontent.com",
    SESSION_ENCRYPTION_KEY: crypto.randomUUID(),
  },
  outboundService: async req => {
    const path = new URL(req.url).pathname;
    if (path === "/access_token") return Response.json({
      access_token: "mock", refresh_token: "mock-refresh", expires_in: 3600,
    });
    if (path === "/v0/me" && !authorized) return new Response(null, { status: 401 });
    if (path === "/v0/users/tester/collections/1") return new Response(null, { status: remoteStatus });
    if (path === "/v0/me") return Response.json({ id: 42, username: "tester" });
    if (path === "/v0/users/tester/collections") {
      return Response.json({ total: 1, data: [{ subject_id: 2, type: 3 }] });
    }
    if (path === "/v0/users/-/collections/1") return new Response(null, { status: 204 });
    assert.equal(path, "/tokeninfo");
    return Response.json({
      aud: "mock-client.apps.googleusercontent.com", iss: "https://accounts.google.com", exp: Date.now() / 1000 + 300,
      sub: "mock-user", email: "test@example.invalid", email_verified: true,
    });
  },
});
let runtime = new Miniflare(options);

async function call(path, body, token, status = 200) {
  const headers = { "content-type": "application/json" };
  if (token) headers.authorization = "Bearer " + token;
  const response = await runtime.dispatchFetch("https://staging.invalid" + path, {
    method: body ? "POST" : "GET", headers, body: JSON.stringify(body),
  });
  const result = await response.json();
  assert.equal(response.status, status, path + " " + (result.error ?? response.status));
  return result;
}

try {
  assert.equal((await call("/healthz")).environment, "staging");
  const links = await call("/.well-known/assetlinks.json");
  assert.deepEqual(links.map(x => x.target.package_name), ["com.wynime.app.debug2"]);
  assert.deepEqual(links[0].target.sha256_cert_fingerprints, [config.vars.ANDROID_APP_SHA256_CERT_FINGERPRINTS]);
  const google = new URL("/api/v1/oauth/google/start", config.vars.APP_LINK_REDIRECT_URI);
  const startGoogle = () => runtime.dispatchFetch(google.href, { redirect: "manual" });
  assert.equal((await startGoogle()).status, 400);
  google.searchParams.set("state", "mock-google-state-123");
  google.searchParams.set("redirect_uri", "https://other.invalid");
  const start = await startGoogle();
  assert.equal(start.status, 302);
  const auth = new URL(start.headers.get("location"));
  assert.equal(auth.origin + auth.pathname, "https://accounts.google.com/o/oauth2/v2/auth");
  assert.equal(auth.searchParams.get("redirect_uri"), config.vars.APP_LINK_REDIRECT_URI);
  assert.equal(auth.searchParams.get("state"), "mock-google-state-123");
  assert(!auth.href.includes("mock-google-secret"));
  const login = deviceId => call("/api/v1/auth/google", { deviceId, idToken: "fake" });
  const phone = await login("phone");
  const pc = await login("desktop");
  assert.equal(phone.accountId, pc.accountId);
  const sync = (token, changes) => call("/api/v1/collections/sync",
    { deviceId: "test", mode: "fast", cursor: 0, changes }, token);
  const change = { kind: "subject", subjectId: 1, deviceId: "phone", mutationId: "one",
    modifiedAt: 100, changedFields: ["collectionType"], collectionType: "DONE" };
  const saved = await sync(phone.accessToken, [change]);
  assert.equal(saved.cursor, 1);
  assert.equal((await sync(phone.accessToken, [change])).cursor, saved.cursor);
  const stale = await sync(pc.accessToken, [{ ...change, deviceId: "desktop", mutationId: "two",
    modifiedAt: 90, collectionType: "WISH" }]);
  assert.equal(stale.records[0].collectionType, "DONE");
  assert.equal(stale.pendingCount, 1);
  const callback = async (state, query) => {
    await call("/api/v1/account/bangumi/link/start", { state }, phone.accessToken);
    const result = await runtime.dispatchFetch(
      "https://staging.invalid/api/v1/oauth/bangumi/callback?state=" + state + "&" + query,
      { redirect: "manual" },
    );
    assert.equal(result.status, 200);
    assert.equal(result.headers.has("location"), false);
    return call("/api/v1/oauth/bangumi/result?state=" + state, undefined, undefined, query.startsWith("error=") ? 400 : 200);
  };
  const cancelled = await callback("mock-cancellation-state", "error=access_denied");
  assert.equal(cancelled.error, "access_denied");
  const retry = await callback("mock-retry-state-123456", "code=fake");
  const linked = await call("/api/v1/account/bangumi/link/complete",
    { ticket: retry.ticket }, phone.accessToken);
  assert.equal(linked.legacyDataAdopted, true);
  const imported = await call("/api/v1/collections/sync",
    { deviceId: "desktop", cursor: 0, mode: "reconcile", changes: [] }, pc.accessToken);
  assert.equal(imported.records.length, 2);
  assert.equal(imported.upstreamStatus, "synced");
  assert.deepEqual(imported.records.map(r => r.subjectId).sort(), [1, 2]);
  // Reopen the SQLite files with a fresh Worker, without another upstream import.
  await runtime.dispose();
  runtime = new Miniflare(options);
  assert.deepEqual((await sync(phone.accessToken, [])).records, imported.records);
  const reconcile = (changes = []) => call("/api/v1/collections/sync",
    { deviceId: "desktop", cursor: 0, mode: "reconcile", changes }, pc.accessToken);
  authorized = false;
  const removal = { ...change, mutationId: "remove", modifiedAt: Date.now(), collectionType: "NOT_COLLECTED" };
  const expired = await reconcile([removal]);
  assert.equal(expired.upstreamStatus, "unavailable");
  assert.equal(expired.pendingCount, 1);
  await call("/api/v1/account", undefined, pc.accessToken);
  assert.equal((await sync(phone.accessToken, [])).records.find(r => r.subjectId === 1).collectionType, "NOT_COLLECTED");
  authorized = true;
  for (remoteStatus of [503, 200]) {
    const blocked = await reconcile();
    assert.equal(blocked.pendingCount, 1);
    assert.notEqual(blocked.upstreamStatus, "synced");
  }
  remoteStatus = 404;
  const confirmed = await reconcile();
  assert.equal(confirmed.pendingCount, 0);
  assert.equal(confirmed.upstreamStatus, "synced");
  await call("/api/v1/account/bangumi/unlink", {}, pc.accessToken);
  assert.deepEqual((await sync(phone.accessToken, [])).records, confirmed.records);
  await call("/api/v1/account/devices/revoke", { deviceId: "phone" }, pc.accessToken);
  await call("/api/v1/account", undefined, phone.accessToken, 401);
  await call("/api/v1/account/delete", { email: "wrong@example.invalid" }, pc.accessToken, 400);
  await call("/api/v1/account/delete", { email: "test@example.invalid" }, pc.accessToken);
  await call("/api/v1/account", undefined, pc.accessToken, 401);
  console.log("Local staging smoke passed with SQLite Durable Objects and mocked Google and Bangumi.");
} finally {
  await runtime.dispose();
  await rm(storage, { recursive: true, force: true });
}
