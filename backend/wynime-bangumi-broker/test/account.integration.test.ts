import { afterEach, describe, expect, it, vi } from "vitest";
import worker from "../src/index";
import { CollectionStore } from "../src/collection-store";
import { ReplayMarker } from "../src/replay-markers";
import type { Env } from "../src/protocol";

class MemoryStorage {
  readonly values = new Map<string, unknown>();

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
}

function createEnv() {
  const markerStorage = new MemoryStorage();
  const marker = new ReplayMarker({ storage: markerStorage } as any, {} as Env);
  const collectionStorages = new Map<string, MemoryStorage>();
  const namespace = {
    idFromName: () => ({}) as DurableObjectId,
    get: () => ({
      fetch: (input: string | URL | Request, init?: RequestInit) =>
        marker.fetch(input instanceof Request ? input : new Request(input, init)),
    }),
  } as any;
  const collectionNamespace = {
    idFromName: (name: string) => name as any,
    get: (name: string) => ({
      fetch: (input: string | URL | Request, init?: RequestInit) => {
        let storage = collectionStorages.get(name);
        if (!storage) {
          storage = new MemoryStorage();
          collectionStorages.set(name, storage);
        }
        const store = new CollectionStore({ storage } as any);
        return store.fetch(input instanceof Request ? input : new Request(input, init));
      },
    }),
  } as any;
  const env: Env = {
    REPLAY_MARKERS: namespace,
    COLLECTION_STORES: collectionNamespace,
    MATURE_LIBRARY_STORES: collectionNamespace,
    BANGUMI_CLIENT_ID: "test-client",
    BANGUMI_CLIENT_SECRET: "test-secret",
    SESSION_ENCRYPTION_KEY: "test-session-encryption-key-0123456789",
    BANGUMI_AUTHORIZE_URL: "https://bgm.tv/oauth/authorize",
    BANGUMI_TOKEN_URL: "https://mock.bangumi.test/access_token",
    BANGUMI_API_BASE_URL: "https://mock.bangumi.test",
    BANGUMI_CALLBACK_URL: "https://broker.test/api/v1/oauth/bangumi/callback",
    APP_LINK_REDIRECT_URI: "https://broker.test/app/oauth-complete",
    CUSTOM_SCHEME_REDIRECT_URI: "wynime://bangumi-oauth-callback",
    GOOGLE_CLIENT_ID: "test-google-client",
    GOOGLE_CLIENT_IDS: "test-google-client,test-google-android",
    GOOGLE_CLIENT_SECRET: "test-google-secret",
    GOOGLE_TOKEN_URL: "https://mock.google.test/token",
    GOOGLE_TOKENINFO_URL: "https://mock.google.test/tokeninfo",
  };
  return { env, markerStorage, collectionStorages };
}

async function request(
  env: Env,
  path: string,
  init: RequestInit = {},
): Promise<Response> {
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

function mockGoogleTokenInfo() {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = new URL(String(input));
      if (url.origin + url.pathname === "https://mock.google.test/tokeninfo") {
        const idToken = url.searchParams.get("id_token") ?? "";
        const [sub, email] = idToken.split("|");
        if (!sub || sub === "invalid") {
          return new Response(JSON.stringify({ error: "invalid_token" }), { status: 400 });
        }
        return new Response(
          JSON.stringify({
            iss: "https://accounts.google.com",
            aud: "test-google-client",
            exp: String(Math.floor(Date.now() / 1000) + 3600),
            sub,
            email,
            email_verified: "true",
            name: "Test User",
            picture: "https://example.com/avatar.png",
          }),
          { status: 200 },
        );
      }
      if (url.origin + url.pathname === "https://mock.google.test/token") {
        const form = new URLSearchParams(String(init?.body ?? ""));
        if (form.get("code") !== "google-auth-code") {
          return new Response(JSON.stringify({ error: "invalid_grant" }), { status: 400 });
        }
        return new Response(
          JSON.stringify({ id_token: "google-sub-code|code@example.com" }),
          { status: 200 },
        );
      }
      throw new Error("unexpected upstream URL: " + url);
    }),
  );
}

async function login(
  env: Env,
  email: string,
  deviceId = "device-1",
): Promise<any> {
  mockGoogleTokenInfo();
  const sub = "google-sub-" + email.split("@")[0].toLowerCase();
  const verify = await request(
    env,
    "/api/v1/auth/google",
    post({ idToken: sub + "|" + email.toLowerCase(), deviceId, deviceName: "Test Device" }),
  );
  expect(verify.status).toBe(200);
  return verify.json();
}

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe("google account", () => {
  it("starts Google sign-in with the registered production callback only", async () => {
    const { env } = createEnv();
    const path = "/api/v1/oauth/google/start?state=wynime-production-state&redirect_uri=https://other.invalid";
    env.GOOGLE_CLIENT_ID = "web.apps.googleusercontent.com";
    const response = await request(env, path);
    expect(response.status).toBe(302);
    const target = new URL(response.headers.get("location")!);
    expect(target.origin).toBe("https://accounts.google.com");
    expect(target.searchParams.get("redirect_uri")).toBe("https://broker.test/app/oauth-complete");
    expect(target.searchParams.get("state")).toBe("wynime-production-state");
    expect(target.href).not.toContain("test-google-secret");
    env.APP_LINK_REDIRECT_URI = "https://staging.invalid/app/oauth-complete";
    expect((await request(env, path)).status).toBe(503);
  });

  it("registers and logs in with a Google ID token", async () => {
    const { env } = createEnv();
    const first = await login(env, "User@Example.com");
    expect(first.isNewAccount).toBe(true);
    expect(first.email).toBe("user@example.com");
    expect(first.displayName).toBe("Test User");
    expect(first.bangumiLinked).toBe(false);
    expect(first.refreshExpiresAtMillis).toBeGreaterThan(Date.now() + 179 * 86400000);

    const profile = await request(env, "/api/v1/account", {
      headers: { authorization: "Bearer " + first.accessToken },
    });
    expect(profile.status).toBe(200);
    await expect(profile.json()).resolves.toMatchObject({
      accountId: first.accountId,
      email: "user@example.com",
      displayName: "Test User",
    });

    const second = await login(env, "user@example.com", "device-2");
    expect(second.isNewAccount).toBe(false);
    expect(second.accountId).toBe(first.accountId);
  });

  it("rejects invalid Google tokens and accepts authorization codes", async () => {
    const { env } = createEnv();
    mockGoogleTokenInfo();
    const invalid = await request(
      env,
      "/api/v1/auth/google",
      post({ idToken: "invalid", deviceId: "d1" }),
    );
    expect(invalid.status).toBe(401);

    const byCode = await request(
      env,
      "/api/v1/auth/google",
      post({
        authorizationCode: "google-auth-code",
        redirectUri: "https://broker.test/app/google-complete",
        deviceId: "d1",
      }),
    );
    expect(byCode.status).toBe(200);
    await expect(byCode.json()).resolves.toMatchObject({ email: "code@example.com" });
  });

  it("returns 503 when Google login is not configured", async () => {
    const { env } = createEnv();
    delete env.GOOGLE_CLIENT_ID;
    delete env.GOOGLE_CLIENT_IDS;
    const response = await request(
      env,
      "/api/v1/auth/google",
      post({ idToken: "google-sub-x|x@example.com", deviceId: "d1" }),
    );
    expect(response.status).toBe(503);
    await expect(response.json()).resolves.toMatchObject({ error: "google_not_configured" });
  });

  it("rotates refresh tokens and revokes the device on reuse", async () => {
    const { env } = createEnv();
    const session = await login(env, "rotate@example.com");

    const refreshed = await request(
      env,
      "/api/v1/auth/refresh",
      post({ refreshToken: session.refreshToken }),
    );
    expect(refreshed.status).toBe(200);
    const refreshedBody = await refreshed.json() as any;
    expect(refreshedBody.refreshToken).not.toBe(session.refreshToken);

    const reuse = await request(
      env,
      "/api/v1/auth/refresh",
      post({ refreshToken: session.refreshToken }),
    );
    expect(reuse.status).toBe(401);
    await expect(reuse.json()).resolves.toMatchObject({ error: "reuse_detected" });

    const afterReuse = await request(
      env,
      "/api/v1/auth/refresh",
      post({ refreshToken: refreshedBody.refreshToken }),
    );
    expect(afterReuse.status).toBe(401);
  });

  it("lists and revokes devices, and logout invalidates refresh", async () => {
    const { env } = createEnv();
    const phone = await login(env, "devices@example.com", "phone");

    const desktop = await login(env, "devices@example.com", "desktop");
    expect(desktop.isNewAccount).toBe(false);
    expect(desktop.accountId).toBe(phone.accountId);

    const list = await request(env, "/api/v1/account/devices", {
      headers: { authorization: "Bearer " + desktop.accessToken },
    });
    const listBody = await list.json() as any;
    expect(listBody.devices.map((d: any) => d.deviceId).sort()).toEqual(["desktop", "phone"]);
    expect(listBody.devices.find((d: any) => d.deviceId === "desktop").current).toBe(true);
    expect(JSON.stringify(listBody)).not.toContain("sessionHash");

    const revoke = await request(
      env,
      "/api/v1/account/devices/revoke",
      post({ deviceId: "phone" }, desktop.accessToken),
    );
    expect(revoke.status).toBe(200);
    const phoneRefresh = await request(
      env,
      "/api/v1/auth/refresh",
      post({ refreshToken: phone.refreshToken }),
    );
    expect(phoneRefresh.status).toBe(401);
    const revokedRead = await request(env, "/api/v1/account", {
      headers: { authorization: "Bearer " + phone.accessToken },
    });
    expect(revokedRead.status).toBe(401);

    const logout = await request(
      env,
      "/api/v1/auth/logout",
      post({ refreshToken: desktop.refreshToken }),
    );
    expect(logout.status).toBe(200);
    const desktopRefresh = await request(
      env,
      "/api/v1/auth/refresh",
      post({ refreshToken: desktop.refreshToken }),
    );
    expect(desktopRefresh.status).toBe(401);
  });
});

describe("Bangumi binding", () => {
  it("reports staging identity and advertises only the configured preview app", async () => {
    const { env } = createEnv();
    env.WYNIME_ENVIRONMENT = "staging";
    const health = await request(env, "/healthz");
    await expect(health.json()).resolves.toMatchObject({ ok: true, environment: "staging" });

    const unconfigured = await request(env, "/.well-known/assetlinks.json");
    await expect(unconfigured.json()).resolves.toEqual([]);

    env.ANDROID_APP_PACKAGES = "com.wynime.app.debug2";
    env.ANDROID_APP_SHA256_CERT_FINGERPRINTS = "test-preview-certificate";
    const configured = await request(env, "/.well-known/assetlinks.json");
    await expect(configured.json()).resolves.toEqual([{
      relation: ["delegate_permission/common.handle_all_urls"],
      target: {
        namespace: "android_app",
        package_name: "com.wynime.app.debug2",
        sha256_cert_fingerprints: ["test-preview-certificate"],
      },
    }]);
  });

  it("does not fall back to the production app link on staging", async () => {
    const { env } = createEnv();
    env.WYNIME_ENVIRONMENT = "staging";
    delete env.APP_LINK_REDIRECT_URI;
    const session = await login(env, "staging@example.com");
    const start = await request(
      env,
      "/api/v1/account/bangumi/link/start",
      post({ state: "staging-state-1234567890" }, session.accessToken),
    );
    expect(start.status).toBe(503);
    await expect(start.json()).resolves.toEqual({ error: "app_link_not_configured" });
  });

  it.each(["owner", "other", "login"])("checks link ticket recipient and purpose (%s)", async (recipient) => {
    const { env, markerStorage, collectionStorages } = createEnv();
    const legacy = new MemoryStorage();
    collectionStorages.set("bangumi:42", legacy);
    await legacy.put("record:subject:3", { kind: "subject", subjectId: 3, revision: 1,
      fields: { collectionType: { value: "WISH", modifiedAt: 1, mutationId: "legacy" } } });
    await legacy.put("pending:legacy", { mutationId: "legacy", deviceId: "old", kind: "subject",
      subjectId: 3, collectionType: "WISH", changedFields: ["collectionType"], modifiedAt: 1 });
    let pulls = 0;
    const session = await login(env, "link@example.com");
    const desktop = await login(env, "link@example.com", "desktop");
    const collections = async (token: string, changes: object[] = [], mode = "fast", fullSnapshot = false) => {
      const result = await request(env, "/api/v1/collections/sync",
        post({ deviceId: "test", cursor: 0, mode, changes, fullSnapshot }, token));
      expect(result.status).toBe(200);
      return result.json() as Promise<any>;
    };
    const change = { mutationId: "before", deviceId: "phone", kind: "subject", subjectId: 1,
      modifiedAt: 100, changedFields: ["collectionType"], collectionType: "DONE" };
    await collections(session.accessToken, [change]);
    const other = await login(env, "other@example.com");
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        if (url.includes("/v0/users/tester/collections?")) {
          if (++pulls === 1) return new Response(null, { status: 503 });
          if (pulls > 2) {
            const offset = Number(new URL(url).searchParams.get("offset"));
            const rows = Array.from({ length: 370 }, (_, i) => ({ subject_id: i + 1, type: 2 }));
            return Response.json({ total: rows.length, data: rows.slice(offset, offset + 50) });
          }
          return Response.json({ total: 2, data: [
            { subject_id: 1, type: 1 }, { subject_id: 4, type: 3 },
          ] });
        }
        if (url.includes("/v0/users/-/collections/")) return new Response(null, { status: 204 });
        if (url.endsWith("/access_token")) {
          return new Response(
            JSON.stringify({
              access_token: "bangumi-access",
              refresh_token: "bangumi-refresh",
              expires_in: 3600,
            }),
            { status: 200 },
          );
        }
        if (url.endsWith("/v0/me")) {
          return new Response(JSON.stringify({ id: 42, username: "tester" }), { status: 200 });
        }
        throw new Error("unexpected upstream URL: " + url);
      }),
    );

    const start = await request(
      env,
      "/api/v1/account/bangumi/link/start",
      post({ state: "link-state-1234567890" }, session.accessToken),
    );
    expect(start.status).toBe(200);

    const callback = await request(
      env,
      "/api/v1/oauth/bangumi/callback?state=link-state-1234567890&code=auth-code",
    );
    expect(callback.status).toBe(200);
    const completionPage = await callback.text();
    expect(completionPage).toContain("登入完成");
    expect(completionPage).not.toContain("ani://");
    const result = await request(
      env,
      "/api/v1/oauth/bangumi/result?state=link-state-1234567890",
    );
    const ticket = ((await result.json()) as { ticket: string }).ticket;
    expect(ticket).toBeTruthy();

    if (recipient !== "owner") {
      const path = recipient === "login" ? "/api/v1/oauth/bangumi/ticket/exchange" : "/api/v1/account/bangumi/link/complete";
      const rejected = await request(env, path, post({ ticket }, other.accessToken));
      expect(rejected.status).toBe(403);
      return;
    }
    const complete = await request(
      env,
      "/api/v1/account/bangumi/link/complete",
      post({ ticket }, session.accessToken),
    );
    expect(complete.status).toBe(200);
    await expect(complete.json()).resolves.toMatchObject({
      bangumiLinked: true,
      bangumiUserKey: "bangumi:42",
      legacyDataAdopted: true,
    });

    const status = await request(env, "/api/v1/account/bangumi/status", {
      headers: { authorization: "Bearer " + session.accessToken },
    });
    await expect(status.json()).resolves.toMatchObject({ bangumiLinked: true });

    const access = await request(
      env,
      "/api/v1/account/bangumi/access-token",
      post({}, session.accessToken),
    );
    await expect(access.json()).resolves.toMatchObject({
      bangumiAccessToken: "bangumi-access",
    });

    const sync = await request(
      env,
      "/api/v1/playback/sync",
      post(
        {
          deviceId: "phone",
          cursor: 0,
          changes: [
            {
              subjectId: 10,
              episodeId: 20,
              positionMs: 1000,
              durationMs: 10000,
              completed: false,
              lastPlayedAt: 100,
              baseRevision: 0,
            },
          ],
        },
        session.accessToken,
      ),
    );
    expect(sync.status).toBe(200);
    expect(
      [...markerStorage.values.keys()].some((key) =>
        key.startsWith("playback-record:" + encodeURIComponent("account:" + session.accountId) + ":"),
      ),
    ).toBe(true);

    const linked = await collections(desktop.accessToken, [{ ...change, subjectId: 2, mutationId: "during" }]);
    expect(linked.records.map((r: any) => r.subjectId).sort()).toEqual([1, 2, 3]);
    const failed = await collections(desktop.accessToken, [], "reconcile");
    expect(failed).toMatchObject({ pendingCount: 3, upstreamStatus: "unavailable" });
    const imported = await collections(desktop.accessToken, [], "reconcile");
    expect(imported).toMatchObject({ pendingCount: 0, upstreamStatus: "synced" });
    expect(imported.records).toHaveLength(4);
    expect(imported.records).toContainEqual(expect.objectContaining({ subjectId: 1, collectionType: "DONE" }));
    expect(imported.records).toContainEqual(expect.objectContaining({ subjectId: 4, collectionType: "DOING" }));
    await collections(desktop.accessToken, [], "reconcile");
    expect(pulls).toBe(2);
    const refreshed = await collections(desktop.accessToken, [], "reconcile", true);
    expect(refreshed.records).toHaveLength(370);
    expect(refreshed.records).toContainEqual(expect.objectContaining({ subjectId: 370, collectionType: "DONE" }));
    expect(refreshed.records).toContainEqual(expect.objectContaining({ subjectId: 4, collectionType: "DOING" }));
    expect(pulls).toBe(10);
    await collections(desktop.accessToken, [], "reconcile");
    expect(pulls).toBe(10);
    const unlink = await request(
      env,
      "/api/v1/account/bangumi/unlink",
      post({}, session.accessToken),
    );
    expect(unlink.status).toBe(200);
    const retained = await collections(session.accessToken, [change], "reconcile");
    expect(retained.records).toEqual(refreshed.records);
    expect(retained.pendingCount).toBe(0);
    const offline = await collections(session.accessToken, [{ ...change, subjectId: 5, mutationId: "unlinked" }], "reconcile");
    expect(offline.pendingCount).toBe(1);
    expect(offline.upstreamStatus).toBe("unavailable");
    const playback = await request(env, "/api/v1/playback/sync",
      post({ deviceId: "desktop", cursor: 0, changes: [] }, desktop.accessToken));
    await expect(playback.json()).resolves.toMatchObject({ serverChanges: [{ positionMs: 1000 }] });
    expect((await collections(other.accessToken)).records).toEqual([]);
    const statusAfter = await request(env, "/api/v1/account/bangumi/status", {
      headers: { authorization: "Bearer " + session.accessToken },
    });
    await expect(statusAfter.json()).resolves.toMatchObject({ bangumiLinked: false });
  });
});

describe("account deletion", () => {
  it("deletes the account with its data", async () => {
    const { env, markerStorage, collectionStorages } = createEnv();
    const session = await login(env, "old@example.com");

    const sync = await request(
      env,
      "/api/v1/playback/sync",
      post(
        {
          deviceId: "phone",
          cursor: 0,
          changes: [
            {
              subjectId: 1,
              episodeId: 2,
              positionMs: 5,
              durationMs: 10,
              completed: false,
              lastPlayedAt: 1,
              baseRevision: 0,
            },
          ],
        },
        session.accessToken,
      ),
    );
    expect(sync.status).toBe(200);

    const deleted = await request(
      env,
      "/api/v1/account/delete",
      post({ email: "old@example.com" }, session.accessToken),
    );
    expect(deleted.status).toBe(200);

    const profile = await request(env, "/api/v1/account", {
      headers: { authorization: "Bearer " + session.accessToken },
    });
    expect(profile.status).toBe(401);
    const refresh = await request(
      env,
      "/api/v1/auth/refresh",
      post({ refreshToken: session.refreshToken }),
    );
    expect(refresh.status).toBe(401);
    expect(
      [...markerStorage.values.keys()].filter((key) => key.startsWith("playback-record:")),
    ).toEqual([]);
    expect(
      collectionStorages.get("account:" + session.accountId)?.values.size ?? 0,
    ).toBe(0);
  });
});
