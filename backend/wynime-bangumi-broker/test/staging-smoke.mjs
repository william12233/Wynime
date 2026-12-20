import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { build } from "esbuild";
import { Miniflare, Response, convertV4MiniflareOptions } from "miniflare";

const config = JSON.parse(await readFile("wrangler.staging.jsonc", "utf8"));
assert.equal(config.name, "wynime-bangumi-broker-staging");
const { outputFiles } = await build({ entryPoints: [config.main], bundle: true, format: "esm", write: false });
const runtime = new Miniflare(convertV4MiniflareOptions({
  name: config.name,
  modules: true,
  script: outputFiles[0].text,
  compatibilityDate: config.compatibility_date,
  durableObjects: Object.fromEntries(config.durable_objects.bindings.map(b =>
    [b.name, { className: b.class_name, useSQLite: true }])),
  bindings: {
    ...config.vars,
    GOOGLE_CLIENT_ID: "mock-client",
    SESSION_ENCRYPTION_KEY: crypto.randomUUID(),
  },
  outboundService: async req => {
    assert.equal(new URL(req.url).pathname, "/tokeninfo");
    return Response.json({
      aud: "mock-client", iss: "https://accounts.google.com", exp: Date.now() / 1000 + 300,
      sub: "mock-user", email: "test@example.invalid", email_verified: true,
    });
  },
}));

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
  await call("/api/v1/account/devices/revoke", { deviceId: "phone" }, pc.accessToken);
  await call("/api/v1/account", undefined, phone.accessToken, 401);
  await call("/api/v1/account/delete", { email: "wrong@example.invalid" }, pc.accessToken, 400);
  await call("/api/v1/account/delete", { email: "test@example.invalid" }, pc.accessToken);
  await call("/api/v1/account", undefined, pc.accessToken, 401);
  console.log("Local staging smoke passed with SQLite Durable Objects and mocked Google.");
} finally {
  await runtime.dispose();
}
