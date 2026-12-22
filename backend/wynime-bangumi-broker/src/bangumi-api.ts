import type { EncryptionKeyRing } from "./crypto";
import type { Env } from "./protocol";

const DEFAULT_TOKEN_URL = "https://bgm.tv/oauth/access_token";

export function encryptionKeyRing(env: Env): EncryptionKeyRing {
  const version = Number(env.ENCRYPTION_KEY_VERSION);
  return {
    current: env.SESSION_ENCRYPTION_KEY,
    previous: env.SESSION_ENCRYPTION_KEY_PREVIOUS?.trim()
      ? env.SESSION_ENCRYPTION_KEY_PREVIOUS
      : undefined,
    version: Number.isSafeInteger(version) && version >= 1 ? version : 1,
  };
}

/** Key ring with purpose/owner-separated key material derived from the master secret. */
export function derivedEncryptionKey(env: Env, suffix: string): EncryptionKeyRing {
  const ring = encryptionKeyRing(env);
  return {
    current: ring.current + suffix,
    previous: ring.previous ? ring.previous + suffix : undefined,
    version: ring.version,
  };
}

export async function fetchWithTimeout(url: string, init: RequestInit, timeoutMs = 5_000): Promise<Response> {
  const response = await fetchResponseWithTimeout(url, init, timeoutMs);
  if (!response.ok) throw new Error(`bangumi_http_${response.status}`);
  return response;
}

export async function fetchResponseWithTimeout(url: string, init: RequestInit, timeoutMs = 5_000): Promise<Response> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    return await fetch(url, { ...init, signal: controller.signal });
  } finally {
    clearTimeout(timer);
  }
}

export async function exchangeBangumiToken(
  env: Env,
  fields: Record<string, string>,
): Promise<{ accessToken: string; refreshToken: string; expiresAt: number }> {
  const body = new URLSearchParams({
    client_id: env.BANGUMI_CLIENT_ID,
    client_secret: env.BANGUMI_CLIENT_SECRET,
    ...fields,
  });
  const response = await fetch(env.BANGUMI_TOKEN_URL || DEFAULT_TOKEN_URL, {
    method: "POST",
    headers: {
      accept: "application/json",
      "content-type": "application/x-www-form-urlencoded",
    },
    body,
  });
  if (!response.ok) throw new Error("Bangumi token exchange failed");
  const payload = (await response.json()) as Record<string, unknown>;
  const accessToken = typeof payload.access_token === "string" ? payload.access_token : "";
  const refreshToken = typeof payload.refresh_token === "string" ? payload.refresh_token : "";
  if (!accessToken) throw new Error("Bangumi token response is incomplete");
  const expiresIn = Number(payload.expires_in);
  const expiresAt = Date.now() + (Number.isFinite(expiresIn) && expiresIn > 0 ? expiresIn * 1000 : 30 * 86400000);
  return { accessToken, refreshToken, expiresAt };
}
