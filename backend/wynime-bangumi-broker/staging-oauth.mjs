import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";

const config = "wrangler.staging.jsonc";
const target = "wynime-bangumi-broker-staging";
const origin = "https://" + target + ".wzhou785.workers.dev";
const { name, vars } = JSON.parse(readFileSync(config, "utf8"));
assert.equal(name, target);
assert.equal(vars.WYNIME_ENVIRONMENT, "staging");
assert.equal(vars.APP_LINK_REDIRECT_URI, origin + "/app/oauth-complete");
assert.equal(vars.ANDROID_APP_PACKAGES, "com.wynime.app.debug2");

async function get(path) {
  const response = await fetch(origin + path, { redirect: "error", signal: AbortSignal.timeout(15000) });
  assert.equal(response.status, 200);
  return response.json();
}

async function check() {
  const health = await get("/healthz");
  assert.equal(health.environment, "staging");
  assert.equal(health.ok, true);
  const links = await get("/.well-known/assetlinks.json");
  assert.deepEqual(links.map(link => link.target), [{
    namespace: "android_app", package_name: "com.wynime.app.debug2",
    sha256_cert_fingerprints: [vars.ANDROID_APP_SHA256_CERT_FINGERPRINTS],
  }]);
  console.log("Staging health and preview App Links verified.");
}

function secrets(input) {
  try {
    return execFileSync(process.execPath, ["node_modules/wrangler/bin/wrangler.js", "secret",
      input ? "bulk" : "list", "--config", config, "--name", target],
    { input, encoding: "utf8", stdio: "pipe", timeout: 60000 });
  } catch {
    throw new Error("Wrangler failed. Check staging authorization and secret names.");
  }
}

const keys = ["GOOGLE_CLIENT_ID", "GOOGLE_CLIENT_SECRET", "BANGUMI_CLIENT_ID", "BANGUMI_CLIENT_SECRET"];
function missing() {
  const existing = new Set(JSON.parse(secrets()).map(entry => entry.name));
  assert(existing.has("SESSION_ENCRYPTION_KEY"), "Missing staging encryption key");
  return keys.filter(key => !existing.has(key));
}

await check();
const needed = missing();
if (needed.length && process.argv[2] === "--apply") {
  const values = {};
  for (const key of needed) {
    const value = process.env["WYNIME_STAGING_" + key]?.trim();
    assert(value, "Missing WYNIME_STAGING_" + key);
    if (key === "GOOGLE_CLIENT_ID") assert(value.endsWith(".apps.googleusercontent.com"), "Invalid Google client ID");
    values[key] = value;
  }
  secrets(JSON.stringify(values));
  await check();
  assert.deepEqual(missing(), []);
} else if (needed.length) {
  console.error("Missing staging secrets:", needed.join(", "));
  process.exitCode = 2;
}
if (!process.exitCode) console.log("Secret names verified. Real OAuth sign-in still required.");
