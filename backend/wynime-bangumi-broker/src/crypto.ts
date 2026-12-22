const textEncoder = new TextEncoder();

/**
 * Key material for encryptJson/decryptJson. A plain string is a single
 * current key at version 1. A ring carries the current key plus the previous
 * key kept during rotation: new ciphertexts are written with `current` and
 * stamped with `version`, older ciphertexts decrypt with `previous`.
 *
 * Ciphertext format: `v<version>.<base64url(iv || ciphertext)>`.
 * Ciphertexts written before versioning have no prefix; they decrypt with
 * `previous` when one is configured (the key they were written with, once
 * rotation has moved it there) and with `current` otherwise.
 */
export interface EncryptionKeyRing {
  current: string;
  previous?: string;
  version?: number;
}

export interface EncryptOptions {
  /** Additional authenticated data binding the ciphertext to a purpose/owner. */
  aad?: string;
}

export function randomToken(byteLength = 32): string {
  const bytes = new Uint8Array(byteLength);
  crypto.getRandomValues(bytes);
  return encodeBase64Url(bytes);
}

export async function hashToken(value: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", textEncoder.encode(value));
  return encodeBase64Url(new Uint8Array(digest));
}

export async function encryptJson(
  value: unknown,
  secret: string | EncryptionKeyRing,
  options: EncryptOptions = {},
): Promise<string> {
  const ring = normalizeRing(secret);
  const version = ring.version ?? 1;
  const key = await deriveKey(ring.current);
  const iv = new Uint8Array(12);
  crypto.getRandomValues(iv);
  const plaintext = textEncoder.encode(JSON.stringify(value));
  const ciphertext = new Uint8Array(
    await crypto.subtle.encrypt(
      { name: "AES-GCM", iv, additionalData: aadBytes(version, options.aad) },
      key,
      plaintext,
    ),
  );
  const payload = new Uint8Array(iv.length + ciphertext.length);
  payload.set(iv);
  payload.set(ciphertext, iv.length);
  return "v" + version + "." + encodeBase64Url(payload);
}

export async function decryptJson<T>(
  payload: string,
  secret: string | EncryptionKeyRing,
  options: EncryptOptions = {},
): Promise<T> {
  const ring = normalizeRing(secret);
  const currentVersion = ring.version ?? 1;
  const match = /^v(\d+)\.([A-Za-z0-9_-]+)$/.exec(payload);
  if (!match) {
    // Legacy unversioned ciphertext: no AAD was bound at write time, so a
    // caller expecting AAD binding must not accept it.
    if (options.aad) throw new Error("invalid encrypted payload");
    return decryptWith<T>(payload, ring.previous ?? ring.current, undefined);
  }
  const version = Number(match[1]);
  let keySecret: string | undefined;
  if (version === currentVersion) keySecret = ring.current;
  else if (version === currentVersion - 1) keySecret = ring.previous;
  if (!keySecret) throw new Error("unknown encryption key version");
  return decryptWith<T>(match[2], keySecret, aadBytes(version, options.aad));
}

/**
 * Envelope encryption: a random per-record data key encrypts the value and
 * is itself wrapped by the caller's key-encryption key. Rotating the KEK
 * only requires re-wrapping; the AAD binds both layers to owner/purpose.
 */
export interface EnvelopeCiphertext {
  keyVersion: number;
  wrappedKey: string;
  ciphertext: string;
}

export async function encryptEnvelopeJson(
  value: unknown,
  kek: string | EncryptionKeyRing,
  aad: string,
): Promise<EnvelopeCiphertext> {
  const ring = normalizeRing(kek);
  const dataKey = randomToken(32);
  const ciphertext = await encryptJson(value, dataKey, { aad });
  const wrappedKey = await encryptJson(dataKey, ring, { aad: aad + ":wrap" });
  return { keyVersion: ring.version ?? 1, wrappedKey, ciphertext };
}

export async function decryptEnvelopeJson<T>(
  envelope: EnvelopeCiphertext,
  kek: string | EncryptionKeyRing,
  aad: string,
): Promise<T> {
  const dataKey = await decryptJson<string>(envelope.wrappedKey, kek, { aad: aad + ":wrap" });
  return decryptJson<T>(envelope.ciphertext, dataKey, { aad });
}

async function decryptWith<T>(
  payload: string,
  secret: string,
  additionalData: Uint8Array<ArrayBuffer> | undefined,
): Promise<T> {
  const bytes = decodeBase64Url(payload);
  if (bytes.length <= 12) throw new Error("invalid encrypted payload");
  const key = await deriveKey(secret);
  const plaintext = await crypto.subtle.decrypt(
    { name: "AES-GCM", iv: bytes.slice(0, 12), additionalData },
    key,
    bytes.slice(12),
  );
  return JSON.parse(new TextDecoder().decode(plaintext)) as T;
}

function aadBytes(version: number, aad?: string): Uint8Array<ArrayBuffer> {
  return textEncoder.encode(aad ? "v" + version + ":" + aad : "v" + version);
}

function normalizeRing(secret: string | EncryptionKeyRing): EncryptionKeyRing {
  return typeof secret === "string" ? { current: secret } : secret;
}

export function encodeBase64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

export function decodeBase64Url(value: string): Uint8Array {
  const normalized = value.replaceAll("-", "+").replaceAll("_", "/");
  const padded = normalized + "=".repeat((4 - (normalized.length % 4)) % 4);
  const binary = atob(padded);
  return Uint8Array.from(binary, (character) => character.charCodeAt(0));
}

async function deriveKey(secret: string): Promise<CryptoKey> {
  if (secret.trim().length < 32) {
    throw new Error("SESSION_ENCRYPTION_KEY must be at least 32 characters");
  }
  const digest = await crypto.subtle.digest("SHA-256", textEncoder.encode(secret));
  return crypto.subtle.importKey(
    "raw",
    digest,
    { name: "AES-GCM" },
    false,
    ["encrypt", "decrypt"],
  );
}
