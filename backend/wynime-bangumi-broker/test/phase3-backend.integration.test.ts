import { afterEach, describe, expect, it, vi } from "vitest";
import worker from "../src/index";
import { CollectionStore } from "../src/collection-store";
import { MatureLibraryStore } from "../src/mature-store";
import { ReplayMarker } from "../src/replay-markers";
import {
  decryptEnvelopeJson,
  decryptJson,
  encryptEnvelopeJson,
  encryptJson,
  hashToken,
} from "../src/crypto";
import type { Env } from "../src/protocol";

class MemoryStorage {
  readonly values = new Map<string, unknown>();
  alarmAt: number | null = null;

  async get<T>(key: string): Promise<T | undefined>;
  async get<T>(keys: string[]): Promise<Map<string, T>>;
  async get<T>(key: string | string[]): Promise<T | undefined | Map<string, T>> {
    if (typeof key === "string") {
      return structuredClone(this.values.get(key)) as T | undefined;
    }
    const results = new Map<string, T>();
    for (const item of key) {
      const value = await this.get<T>(item);
      if (value !== undefined) results.set(item, value);
    }
    return results;
  }

  async put<T>(key: string, value: T): Promise<void> {
    this.values.set(key, structuredClone(value));
  }

  async delete(key: string | string[]): Promise<boolean> {
    if (Array.isArray(key)) {
      let deleted = false;
      for (const item of key) deleted = this.values.delete(item) || deleted;
      return deleted;
    }
    return this.values.delete(key);
  }

  async list<T>(options: DurableObjectListOptions = {}): Promise<Map<string, T>> {
    const entries = [...this.values.entries()]
      .filter(([key]) =>
        key.startsWith(options.prefix ?? "") &&
        (options.startAfter === undefined || key > options.startAfter) &&
        (options.end === undefined || key < options.end))
      .sort(([left], [right]) => left < right ? -1 : left > right ? 1 : 0)
      .slice(0, options.limit);
    return new Map(entries.map(([key, value]) => [key, structuredClone(value) as T]));
  }

  async transaction<T>(operation: (storage: MemoryStorage) => Promise<T>): Promise<T> {
    const before = new Map(this.values);
    try {
      return await operation(this);
    } catch (error) {
      this.values.clear();
      for (const [key, value] of before) this.values.set(key, value);
      throw error;
    }
  }

  async setAlarm(at: number): Promise<void> {
    this.alarmAt = at;
  }

  async getAlarm(): Promise<number | null> {
    return this.alarmAt;
  }
}

interface UpstreamState {
  collected: boolean;
  webLoginPage: boolean;
  eraseCookie: string | null;
  eraseBody: string | null;
}

function createEnv() {
  const markerStorage = new MemoryStorage();
  const collectionStorages = new Map<string, MemoryStorage>();
  const matureStorages = new Map<string, MemoryStorage>();
  let marker: ReplayMarker;
  const namespace = {
    idFromName: () => ({}) as DurableObjectId,
    get: () => ({
      fetch: (input: string | URL | Request, init?: RequestInit) =>
        marker.fetch(input instanceof Request ? input : new Request(input, init)),
    }),
  } as any;
  const keyedNamespace = (
    storages: Map<string, MemoryStorage>,
    create: (storage: MemoryStorage) => { fetch: (request: Request) => Promise<Response> },
  ) => ({
    idFromName: (name: string) => name as any,
    get: (name: string) => ({
      fetch: (input: string | URL | Request, init?: RequestInit) => {
        let storage = storages.get(name);
        if (!storage) {
          storage = new MemoryStorage();
          storages.set(name, storage);
        }
        return create(storage).fetch(
          input instanceof Request ? input : new Request(input, init));
      },
    }),
  }) as any;
  const env: Env = {
    REPLAY_MARKERS: namespace,
    COLLECTION_STORES: keyedNamespace(
      collectionStorages, (storage) => new CollectionStore({ storage } as any)),
    MATURE_LIBRARY_STORES: keyedNamespace(
      matureStorages, (storage) => new MatureLibraryStore({ storage } as any)),
    BANGUMI_CLIENT_ID: "test-client",
    BANGUMI_CLIENT_SECRET: "test-secret",
    SESSION_ENCRYPTION_KEY: "test-session-encryption-key-0123456789",
    BANGUMI_AUTHORIZE_URL: "https://bgm.tv/oauth/authorize",
    BANGUMI_TOKEN_URL: "https://mock.bangumi.test/access_token",
    BANGUMI_API_BASE_URL: "https://mock.bangumi.test",
    BANGUMI_WEB_BASE_URL: "https://mock.bgm.test",
    BANGUMI_CALLBACK_URL: "https://broker.test/api/v1/oauth/bangumi/callback",
    APP_LINK_REDIRECT_URI: "https://broker.test/app/oauth-complete",
    CUSTOM_SCHEME_REDIRECT_URI: "wynime://bangumi-oauth-callback",
    GOOGLE_CLIENT_ID: "web.apps.googleusercontent.com",
    GOOGLE_CLIENT_IDS: "web.apps.googleusercontent.com",
    GOOGLE_CLIENT_SECRET: "test-google-secret",
    GOOGLE_TOKEN_URL: "https://mock.google.test/token",
    GOOGLE_TOKENINFO_URL: "https://mock.google.test/tokeninfo",
  };
  marker = new ReplayMarker({ storage: markerStorage } as any, env);
  return { env, markerStorage, collectionStorages, matureStorages };
}

function mockUpstream(state: UpstreamState) {
  vi.stubGlobal("fetch", vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = new URL(String(input));
    const path = url.origin + url.pathname;
    if (path === "https://mock.google.test/tokeninfo") {
      const [sub, email] = (url.searchParams.get("id_token") ?? "").split("|");
      return Response.json({
        iss: "https://accounts.google.com",
        aud: "web.apps.googleusercontent.com",
        exp: String(Math.floor(Date.now() / 1000) + 3600),
        sub,
        email,
        email_verified: "true",
        name: "Test User",
      });
    }
    if (path === "https://mock.google.test/token") {
      const form = new URLSearchParams(String(init?.body ?? ""));
      if (form.get("code") !== "google-auth-code") {
        return Response.json({ error: "invalid_grant" }, { status: 400 });
      }
      return Response.json({ id_token: "google-sub-ticket|ticket@example.com" });
    }
    if (path === "https://mock.bangumi.test/access_token") {
      return Response.json({
        access_token: "bgm-access", refresh_token: "bgm-refresh", expires_in: 3600,
      });
    }
    if (path === "https://mock.bangumi.test/v0/me") {
      return Response.json({ id: 123, username: "tester" });
    }
    if (/^https:\/\/mock\.bangumi\.test\/v0\/users\/tester\/collections\/\d+$/.test(path)) {
      return state.collected
        ? Response.json({ type: 3 })
        : new Response(null, { status: 404 });
    }
    const subject = /^https:\/\/mock\.bgm\.test\/subject\/(\d+)$/.exec(path);
    if (subject && (init?.method ?? "GET") === "GET") {
      if (state.webLoginPage) {
        return new Response(
          '<html><form action="/login" method="post"><input name="password" type="password"></form></html>',
          { headers: { "content-type": "text/html" } });
      }
      return new Response(
        `<html><form action="/subject/${subject[1]}/erase" method="post">` +
          '<input type="hidden" name="formhash" value="abc123">' +
          '<input type="submit" value="erase"></form></html>',
        { headers: { "content-type": "text/html" } });
    }
    if (/^https:\/\/mock\.bgm\.test\/subject\/\d+\/erase$/.test(path)) {
      state.eraseCookie = new Headers(init?.headers).get("cookie");
      state.eraseBody = String(init?.body ?? "");
      state.collected = false;
      return new Response(null, { status: 302, headers: { location: "/subject/10" } });
    }
    throw new Error("unexpected upstream URL: " + url);
  }));
}

async function request(env: Env, path: string, init: RequestInit = {}): Promise<Response> {
  return worker.fetch(new Request("https://broker.test" + path, init), env);
}

function post(body: unknown, token?: string): RequestInit {
  return {
    method: "POST",
    headers: {
      "content-type": "application/json",
      ...(token ? { authorization: "Bearer " + token } : {}),
    },
    body: JSON.stringify(body),
  };
}

async function login(env: Env, email = "user@example.com"): Promise<any> {
  const sub = "google-sub-" + email.split("@")[0];
  const response = await request(env, "/api/v1/auth/google",
    post({ idToken: sub + "|" + email, deviceId: "device-1" }));
  expect(response.status).toBe(200);
  return response.json();
}

async function linkBangumi(env: Env, accessToken: string): Promise<void> {
  const state = "link-state-1234567890";
  const start = await request(env, "/api/v1/account/bangumi/link/start",
    post({ state }, accessToken));
  expect(start.status).toBe(200);
  const callback = await request(env,
    `/api/v1/oauth/bangumi/callback?code=bangumi-code&state=${state}`);
  expect(callback.status).toBe(200);
  const page = await callback.text();
  expect(page).toContain("登入完成");
  expect(page).not.toContain("ani://");
  const result = await request(env, `/api/v1/oauth/bangumi/result?state=${state}`);
  const { ticket } = await result.json() as any;
  const complete = await request(env, "/api/v1/account/bangumi/link/complete",
    post({ ticket }, accessToken));
  expect(complete.status).toBe(200);
  await expect(complete.json()).resolves.toMatchObject({ bangumiLinked: true });
}

function matureChange(overrides: Record<string, unknown> = {}) {
  return {
    mutationId: "mutation-1",
    kind: "favorite",
    pluginId: "huangguo",
    subjectId: "subject-1",
    modifiedAt: 1000,
    deleted: false,
    payload: { title: "SecretTitle", coverUrl: "https://example.com/cover.jpg", addedAt: 900 },
    ...overrides,
  };
}

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe("mature library sync backend", () => {
  it("syncs with cursor, idempotent mutations, LWW tie-break, and tombstones", async () => {
    const { env, matureStorages } = createEnv();
    mockUpstream({ collected: true, webLoginPage: false, eraseCookie: null, eraseBody: null });
    const account = await login(env);

    const first = await request(env, "/api/v1/mature/sync", post({
      deviceId: "device-b", cursor: 0, changes: [matureChange()],
    }, account.accessToken));
    expect(first.status).toBe(200);
    const firstBody = await first.json() as any;
    expect(firstBody.cursor).toBe(1);
    expect(firstBody.accepted).toEqual([{ mutationId: "mutation-1", revision: 1 }]);
    expect(firstBody.records[0].payload.title).toBe("SecretTitle");

    // Payload is encrypted at rest: no title or cover URL in stored values.
    const stored = JSON.stringify([...matureStorages.get(account.accountId)!.values.values()]);
    expect(stored).not.toContain("SecretTitle");
    expect(stored).not.toContain("cover.jpg");

    // Idempotent replay returns the original revision without a new cursor.
    const replay = await request(env, "/api/v1/mature/sync", post({
      deviceId: "device-b", cursor: 1, changes: [matureChange()],
    }, account.accessToken));
    const replayBody = await replay.json() as any;
    expect(replayBody.cursor).toBe(1);
    expect(replayBody.accepted).toEqual([{ mutationId: "mutation-1", revision: 1 }]);

    // Same modifiedAt: device-b wins over device-a deterministically.
    const loser = await request(env, "/api/v1/mature/sync", post({
      deviceId: "device-a", cursor: 1,
      changes: [matureChange({
        mutationId: "mutation-2",
        payload: { title: "LoserTitle", addedAt: 900 },
      })],
    }, account.accessToken));
    const loserBody = await loser.json() as any;
    expect(loserBody.records[0].payload.title).toBe("SecretTitle");

    // Tombstone propagates and drops the payload.
    const deleted = await request(env, "/api/v1/mature/sync", post({
      deviceId: "device-b", cursor: 1,
      changes: [matureChange({ mutationId: "mutation-3", modifiedAt: 2000, deleted: true, payload: null })],
    }, account.accessToken));
    const deletedBody = await deleted.json() as any;
    expect(deletedBody.records[0]).toMatchObject({ deleted: true, payload: null });

    const pull = await request(env, "/api/v1/mature/sync", post({
      deviceId: "device-c", cursor: 0, changes: [],
    }, account.accessToken));
    const pullBody = await pull.json() as any;
    expect(pullBody.records).toHaveLength(1);
    expect(pullBody.records[0].deleted).toBe(true);
  });

  it("rejects the whole batch on invalid payloads and legacy sessions with 403", async () => {
    const { env, markerStorage } = createEnv();
    mockUpstream({ collected: true, webLoginPage: false, eraseCookie: null, eraseBody: null });
    const account = await login(env);

    const invalid = await request(env, "/api/v1/mature/sync", post({
      deviceId: "device-1", cursor: 0,
      changes: [
        matureChange(),
        matureChange({ mutationId: "mutation-x", subjectId: "subject-2",
          payload: { title: "Ok", unexpected: true } }),
      ],
    }, account.accessToken));
    expect(invalid.status).toBe(400);
    const pull = await request(env, "/api/v1/mature/sync", post({
      deviceId: "device-1", cursor: 0, changes: [],
    }, account.accessToken));
    await expect(pull.json()).resolves.toMatchObject({ records: [] });

    const legacyToken = "legacy-session-token-1234567890abcdef";
    markerStorage.values.set("session:" + await hashToken(legacyToken), {
      userKey: "bangumi:123",
      expiresAt: Date.now() + 60_000,
      payloadCiphertext: await encryptJson(
        { userKey: "bangumi:123", accessToken: "x", refreshToken: "y", expiresAt: Date.now() + 60_000 },
        env.SESSION_ENCRYPTION_KEY),
    });
    const legacy = await request(env, "/api/v1/mature/sync", post({
      deviceId: "device-1", cursor: 0, changes: [],
    }, legacyToken));
    expect(legacy.status).toBe(403);
    await expect(legacy.json()).resolves.toMatchObject({ error: "account_required" });
  });

  it("clears cloud data and wipes the mature store on account deletion", async () => {
    const { env, matureStorages } = createEnv();
    mockUpstream({ collected: true, webLoginPage: false, eraseCookie: null, eraseBody: null });
    const account = await login(env);
    await request(env, "/api/v1/mature/sync", post({
      deviceId: "device-1", cursor: 0, changes: [matureChange()],
    }, account.accessToken));

    const cleared = await request(env, "/api/v1/mature/clear",
      post({}, account.accessToken));
    await expect(cleared.json()).resolves.toMatchObject({ ok: true, cleared: 1 });
    const pull = await request(env, "/api/v1/mature/sync", post({
      deviceId: "device-1", cursor: 0, changes: [],
    }, account.accessToken));
    await expect(pull.json()).resolves.toMatchObject({ cursor: 0, records: [] });

    await request(env, "/api/v1/mature/sync", post({
      deviceId: "device-1", cursor: 0,
      changes: [matureChange({ mutationId: "mutation-9" })],
    }, account.accessToken));
    const deleted = await request(env, "/api/v1/account/delete",
      post({ email: "user@example.com" }, account.accessToken));
    expect(deleted.status).toBe(200);
    expect(matureStorages.get(account.accountId)!.values.size).toBe(0);
  });
});

describe("Bangumi removal jobs", () => {
  it("creates a job from a tombstone, waits for auth, then deletes via web session", async () => {
    const { env, markerStorage } = createEnv();
    const upstream: UpstreamState = {
      collected: true, webLoginPage: false, eraseCookie: null, eraseBody: null,
    };
    mockUpstream(upstream);
    const account = await login(env);
    await linkBangumi(env, account.accessToken);

    const sync = await request(env, "/api/v1/collections/sync", post({
      deviceId: "device-1", cursor: 0, mode: "fast",
      changes: [{
        mutationId: "delete-10", deviceId: "device-1", kind: "subject", subjectId: 10,
        modifiedAt: 1000, changedFields: ["collectionType"], collectionType: "NOT_COLLECTED",
      }],
    }, account.accessToken));
    expect(sync.status).toBe(200);

    const jobs = await request(env, "/api/v1/account/bangumi/removal-jobs", {
      headers: { authorization: "Bearer " + account.accessToken },
    });
    const jobsBody = await jobs.json() as any;
    expect(jobsBody.jobs).toHaveLength(1);
    expect(jobsBody.jobs[0]).toMatchObject({
      subjectId: 10, mutationId: "delete-10", status: "queued",
    });
    expect(markerStorage.alarmAt).not.toBeNull();

    // Without a web session the job parks in awaiting_auth.
    const retry = await request(env, "/api/v1/account/bangumi/removal-jobs/10/retry",
      post({}, account.accessToken));
    await expect(retry.json()).resolves.toMatchObject({ status: "awaiting_auth" });

    const upload = await request(env, "/api/v1/account/bangumi/web-session", post({
      cookies: [{ name: "chii_auth", value: "secret-cookie-value" }],
      userAgent: "TestAgent/1.0",
    }, account.accessToken));
    expect(upload.status).toBe(200);
    const uploadBody = await upload.json() as any;
    expect(uploadBody).toMatchObject({ authorized: true, status: "active", resumedJobs: 1 });
    expect(JSON.stringify(uploadBody)).not.toContain("secret-cookie-value");
    expect(JSON.stringify([...markerStorage.values.values()]))
      .not.toContain("secret-cookie-value");

    const run = await request(env, "/api/v1/account/bangumi/removal-jobs/10/retry",
      post({}, account.accessToken));
    await expect(run.json()).resolves.toMatchObject({ status: "confirmed" });
    expect(upstream.collected).toBe(false);
    expect(upstream.eraseCookie).toContain("chii_auth=secret-cookie-value");
    expect(upstream.eraseBody).toContain("formhash=abc123");

    // The tombstone pending entry is cleared once the job confirms.
    const reconcile = await request(env, "/api/v1/collections/sync", post({
      deviceId: "device-1", cursor: 0, mode: "reconcile", changes: [],
    }, account.accessToken));
    await expect(reconcile.json()).resolves.toMatchObject({ pendingCount: 0 });

    // Revoking destroys the cookie and parks queued jobs.
    await request(env, "/api/v1/collections/sync", post({
      deviceId: "device-1", cursor: 0, mode: "fast",
      changes: [{
        mutationId: "delete-11", deviceId: "device-1", kind: "subject", subjectId: 11,
        modifiedAt: 2000, changedFields: ["collectionType"], collectionType: "NOT_COLLECTED",
      }],
    }, account.accessToken));
    const revoke = await request(env, "/api/v1/account/bangumi/web-session", {
      method: "DELETE",
      headers: { authorization: "Bearer " + account.accessToken },
    });
    await expect(revoke.json()).resolves.toMatchObject({ ok: true, deleted: true, pausedJobs: 1 });
    const status = await request(env, "/api/v1/account/bangumi/web-session", {
      headers: { authorization: "Bearer " + account.accessToken },
    });
    await expect(status.json()).resolves.toMatchObject({ authorized: false, status: "missing" });
    const jobsAfter = await request(env, "/api/v1/account/bangumi/removal-jobs", {
      headers: { authorization: "Bearer " + account.accessToken },
    });
    const jobsAfterBody = await jobsAfter.json() as any;
    expect(jobsAfterBody.jobs.find((job: any) => job.subjectId === 11))
      .toMatchObject({ status: "awaiting_auth", lastError: "web_session_revoked" });
  });

  it("degrades to awaiting_auth when the web session is no longer logged in", async () => {
    const { env } = createEnv();
    const upstream: UpstreamState = {
      collected: true, webLoginPage: true, eraseCookie: null, eraseBody: null,
    };
    mockUpstream(upstream);
    const account = await login(env);
    await linkBangumi(env, account.accessToken);
    await request(env, "/api/v1/account/bangumi/web-session", post({
      cookies: [{ name: "chii_auth", value: "stale-cookie" }],
    }, account.accessToken));
    await request(env, "/api/v1/collections/sync", post({
      deviceId: "device-1", cursor: 0, mode: "fast",
      changes: [{
        mutationId: "delete-12", deviceId: "device-1", kind: "subject", subjectId: 12,
        modifiedAt: 1000, changedFields: ["collectionType"], collectionType: "NOT_COLLECTED",
      }],
    }, account.accessToken));
    const retry = await request(env, "/api/v1/account/bangumi/removal-jobs/12/retry",
      post({}, account.accessToken));
    await expect(retry.json()).resolves.toMatchObject({
      status: "awaiting_auth", lastError: "web_session_invalid",
    });
    const status = await request(env, "/api/v1/account/bangumi/web-session", {
      headers: { authorization: "Bearer " + account.accessToken },
    });
    await expect(status.json()).resolves.toMatchObject({ status: "invalid" });
  });
});

describe("google ticket polling with PKCE", () => {
  it("exchanges the callback code for a one-time ticket bound by PKCE", async () => {
    const { env } = createEnv();
    mockUpstream({ collected: true, webLoginPage: false, eraseCookie: null, eraseBody: null });
    const verifier = "verifier-0123456789-0123456789-0123456789-ab";
    const challenge = await hashToken(verifier);
    const state = "google-state-1234567890";
    const start = await request(env,
      `/api/v1/oauth/google/start?state=${state}&code_challenge=${challenge}` +
      "&code_challenge_method=S256&deviceId=device-1");
    expect(start.status).toBe(302);
    const target = new URL(start.headers.get("location")!);
    expect(target.searchParams.get("redirect_uri"))
      .toBe("https://broker.test/app/oauth-complete");

    const pending = await request(env, `/api/v1/oauth/google/result?state=${state}`);
    expect(pending.status).toBe(425);

    const callback = await request(env,
      `/app/oauth-complete?code=google-auth-code&state=${state}`);
    expect(callback.status).toBe(200);
    const page = await callback.text();
    expect(page).toContain("登入完成");
    expect(page).not.toContain("google-auth-code");

    const ready = await request(env, `/api/v1/oauth/google/result?state=${state}`);
    await expect(ready.json()).resolves.toMatchObject({ status: "complete" });

    const wrong = await request(env, "/api/v1/oauth/google/ticket/exchange", post({
      state, deviceId: "device-1",
      codeVerifier: "wrong-verifier-0123456789-0123456789-01234",
    }));
    expect(wrong.status).toBe(403);

    const exchanged = await request(env, "/api/v1/oauth/google/ticket/exchange", post({
      state, deviceId: "device-1", codeVerifier: verifier,
    }));
    expect(exchanged.status).toBe(200);
    const session = await exchanged.json() as any;
    expect(session.accessToken).toBeTruthy();
    expect(session.email).toBe("ticket@example.com");

    const replay = await request(env, "/api/v1/oauth/google/ticket/exchange", post({
      state, deviceId: "device-1", codeVerifier: verifier,
    }));
    expect(replay.status).toBe(410);
  });
});

describe("broker security", () => {
  it("rate limits repeated login attempts per client IP", async () => {
    const { env } = createEnv();
    const ip = "203.0.113." + Math.floor(Math.random() * 200 + 1);
    let last: Response | null = null;
    for (let attempt = 0; attempt < 31; attempt++) {
      last = await request(env, "/api/v1/auth/google", {
        ...post({ deviceId: "device-1" }),
        headers: { "content-type": "application/json", "cf-connecting-ip": ip },
      });
    }
    expect(last!.status).toBe(429);
    expect(last!.headers.get("retry-after")).toBeTruthy();
    await expect(last!.json()).resolves.toMatchObject({ error: "rate_limited" });
  });

  it("does not grant CORS to unlisted browser origins", async () => {
    const { env } = createEnv();
    const response = await request(env, "/healthz", {
      headers: { origin: "https://evil.example" },
    });
    expect(response.headers.get("access-control-allow-origin")).toBeNull();
    const sameOrigin = await request(env, "/healthz", {
      headers: { origin: "https://broker.test" },
    });
    expect(sameOrigin.headers.get("access-control-allow-origin"))
      .toBe("https://broker.test");
  });

  it("versions ciphertexts, binds AAD, and envelopes web-session payloads", async () => {
    const oldKey = "old-encryption-key-0123456789-abcdef";
    const newKey = "new-encryption-key-0123456789-abcdef";
    const legacy = await encryptJson({ value: 1 }, oldKey);
    expect(legacy.startsWith("v1.")).toBe(true);
    const ring = { current: newKey, previous: oldKey, version: 2 };
    await expect(decryptJson(legacy, ring)).resolves.toEqual({ value: 1 });
    const rotated = await encryptJson({ value: 2 }, ring);
    expect(rotated.startsWith("v2.")).toBe(true);
    await expect(decryptJson(rotated, ring)).resolves.toEqual({ value: 2 });

    const bound = await encryptJson({ value: 3 }, ring, { aad: "mature:account-1" });
    await expect(decryptJson(bound, ring, { aad: "mature:account-2" })).rejects.toThrow();
    await expect(decryptJson(bound, ring, { aad: "mature:account-1" }))
      .resolves.toEqual({ value: 3 });

    const envelope = await encryptEnvelopeJson(
      { cookies: [{ name: "chii_auth", value: "secret" }] },
      ring,
      "bangumi-web-session:account-1",
    );
    expect(JSON.stringify(envelope)).not.toContain("secret");
    await expect(decryptEnvelopeJson(envelope, ring, "bangumi-web-session:account-1"))
      .resolves.toEqual({ cookies: [{ name: "chii_auth", value: "secret" }] });
    await expect(decryptEnvelopeJson(envelope, ring, "bangumi-web-session:account-2"))
      .rejects.toThrow();
  });
});
