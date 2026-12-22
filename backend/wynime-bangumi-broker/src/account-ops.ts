import { clearRemovalJobsForAccount } from "./removal-jobs";
import type {
  AccountDeviceRecord,
  AccountRecord,
  AccountSessionRecord,
} from "./protocol";

interface UsedSessionRecord {
  accountId: string;
  deviceId: string;
  familyId: string;
  usedAt: number;
}

export type AccountCommand =
  | {
      op: "getOrCreateGoogleAccount";
      googleSub: string;
      googleSubHash: string;
      accountId: string;
      email?: string;
      displayName?: string;
      avatarUrl?: string;
      now: number;
    }
  | { op: "getAccount"; accountId: string; deviceId: string; familyId: string }
  | {
      op: "createAccountSession";
      sessionHash: string;
      record: AccountSessionRecord;
      deviceName?: string;
    }
  | {
      op: "rotateAccountSession";
      oldSessionHash: string;
      newSessionHash: string;
      now: number;
      expiresAt: number;
    }
  | { op: "listAccountDevices"; accountId: string; now: number }
  | { op: "revokeAccountDevice"; accountId: string; deviceId: string }
  | { op: "revokeAccountSession"; sessionHash: string }
  | {
      op: "linkBangumi";
      accountId: string;
      userKey: string;
      payloadCiphertext: string;
      now: number;
    }
  | { op: "updateBangumiGrant"; previous: string; accountId: string; payloadCiphertext: string }
  | { op: "unlinkBangumi"; accountId: string }
  | { op: "deleteAccount"; accountId: string; googleSubHash: string };

type AccountStorage = DurableObjectStorage | DurableObjectTransaction;

export async function executeAccountCommand(
  storage: DurableObjectStorage,
  command: AccountCommand,
): Promise<unknown> {
  switch (command.op) {
    case "getOrCreateGoogleAccount":
      return getOrCreateGoogleAccount(storage, command);
    case "getAccount":
      return storage.transaction(async (tx) => {
        const devices = await readDevices(tx, command.accountId);
        if (!devices.some(d => d.deviceId === command.deviceId &&
            d.familyId === command.familyId && d.expiresAt > Date.now())) return null;
        return await tx.get<AccountRecord>(accountKey(command.accountId)) ?? null;
      });
    case "createAccountSession":
      return createAccountSession(storage, command);
    case "rotateAccountSession":
      return rotateAccountSession(storage, command);
    case "listAccountDevices":
      return listAccountDevices(storage, command.accountId, command.now);
    case "revokeAccountDevice":
      return revokeAccountDevice(storage, command.accountId, command.deviceId);
    case "revokeAccountSession":
      return revokeAccountSession(storage, command.sessionHash);
    case "linkBangumi":
      return linkBangumi(storage, command);
    case "updateBangumiGrant":
      return updateBangumiGrant(storage, command.accountId, command.payloadCiphertext, command.previous);
    case "unlinkBangumi":
      return unlinkBangumi(storage, command.accountId);
    case "deleteAccount":
      return deleteAccount(storage, command.accountId, command.googleSubHash);
  }
}

async function getOrCreateGoogleAccount(
  storage: DurableObjectStorage,
  command: Extract<AccountCommand, { op: "getOrCreateGoogleAccount" }>,
) {
  return storage.transaction(async (tx) => {
    const existingId = await tx.get<string>(accountGoogleKey(command.googleSubHash));
    if (existingId) {
      const account = await tx.get<AccountRecord>(accountKey(existingId));
      if (account) {
        const next: AccountRecord = {
          ...account,
          email: command.email ?? account.email,
          displayName: command.displayName ?? account.displayName,
          avatarUrl: command.avatarUrl ?? account.avatarUrl,
        };
        await tx.put(accountKey(account.accountId), next);
        return { account: next, created: false };
      }
    }
    const account: AccountRecord = {
      accountId: command.accountId,
      googleSub: command.googleSub,
      email: command.email,
      displayName: command.displayName,
      avatarUrl: command.avatarUrl,
      createdAt: command.now,
    };
    await tx.put(accountKey(account.accountId), account);
    await tx.put(accountGoogleKey(command.googleSubHash), account.accountId);
    return { account, created: true };
  });
}

async function createAccountSession(
  storage: DurableObjectStorage,
  command: Extract<AccountCommand, { op: "createAccountSession" }>,
) {
  return storage.transaction(async (tx) => {
    const devices = await readDevices(tx, command.record.accountId);
    const replaced = devices.filter((device) => device.deviceId === command.record.deviceId);
    for (const device of replaced) {
      await tx.delete(accountSessionKey(device.sessionHash));
    }
    await tx.put(accountSessionKey(command.sessionHash), command.record);
    const nextDevices = devices.filter((device) => device.deviceId !== command.record.deviceId);
    nextDevices.push({
      deviceId: command.record.deviceId,
      deviceName: command.deviceName,
      familyId: command.record.familyId,
      sessionHash: command.sessionHash,
      createdAt: command.record.createdAt,
      lastUsedAt: command.record.lastUsedAt,
      expiresAt: command.record.expiresAt,
    });
    await tx.put(accountDevicesKey(command.record.accountId), nextDevices);
    return { ok: true as const };
  });
}

async function rotateAccountSession(
  storage: DurableObjectStorage,
  command: Extract<AccountCommand, { op: "rotateAccountSession" }>,
) {
  return storage.transaction(async (tx) => {
    const current = await tx.get<AccountSessionRecord>(accountSessionKey(command.oldSessionHash));
    if (!current) {
      const used = await tx.get<UsedSessionRecord>(usedSessionKey(command.oldSessionHash));
      if (used) {
        await revokeDeviceFamily(tx, used.accountId, used.familyId);
        return { ok: false as const, error: "reuse_detected" as const };
      }
      return { ok: false as const, error: "session_not_found" as const };
    }
    if (current.expiresAt <= command.now) {
      await tx.delete(accountSessionKey(command.oldSessionHash));
      await removeDevice(tx, current.accountId, current.deviceId);
      return { ok: false as const, error: "session_expired" as const };
    }
    const next: AccountSessionRecord = {
      ...current,
      lastUsedAt: command.now,
      expiresAt: command.expiresAt,
    };
    await tx.delete(accountSessionKey(command.oldSessionHash));
    await tx.put(usedSessionKey(command.oldSessionHash), {
      accountId: current.accountId,
      deviceId: current.deviceId,
      familyId: current.familyId,
      usedAt: command.now,
    } satisfies UsedSessionRecord);
    await tx.put(accountSessionKey(command.newSessionHash), next);
    await pruneUsedSessions(tx, command.now);
    const devices = await readDevices(tx, current.accountId);
    await tx.put(
      accountDevicesKey(current.accountId),
      devices.map((device) =>
        device.familyId === current.familyId
          ? {
              ...device,
              sessionHash: command.newSessionHash,
              lastUsedAt: command.now,
              expiresAt: command.expiresAt,
            }
          : device,
      ),
    );
    return {
      ok: true as const,
      accountId: current.accountId,
      deviceId: current.deviceId,
      familyId: current.familyId,
    };
  });
}

async function listAccountDevices(
  storage: DurableObjectStorage,
  accountId: string,
  now: number,
): Promise<AccountDeviceRecord[]> {
  const devices = await readDevices(storage, accountId);
  return devices
    .filter((device) => device.expiresAt > now)
    .sort((left, right) => right.lastUsedAt - left.lastUsedAt);
}

async function revokeAccountDevice(
  storage: DurableObjectStorage,
  accountId: string,
  deviceId: string,
) {
  return storage.transaction(async (tx) => {
    const devices = await readDevices(tx, accountId);
    const target = devices.find((device) => device.deviceId === deviceId);
    if (target) await tx.delete(accountSessionKey(target.sessionHash));
    await tx.put(
      accountDevicesKey(accountId),
      devices.filter((device) => device.deviceId !== deviceId),
    );
    return { ok: true as const, revoked: Boolean(target) };
  });
}

async function revokeAccountSession(storage: DurableObjectStorage, sessionHash: string) {
  return storage.transaction(async (tx) => {
    const session = await tx.get<AccountSessionRecord>(accountSessionKey(sessionHash));
    await tx.delete(accountSessionKey(sessionHash));
    if (session) await removeDevice(tx, session.accountId, session.deviceId);
    return { ok: true as const };
  });
}

async function linkBangumi(
  storage: DurableObjectStorage,
  command: Extract<AccountCommand, { op: "linkBangumi" }>,
) {
  return storage.transaction(async (tx) => {
    const account = await tx.get<AccountRecord>(accountKey(command.accountId));
    if (!account) return { ok: false as const, error: "account_not_found" as const };
    if (account.bangumi && account.bangumi.userKey !== command.userKey) {
      return { ok: false as const, error: "bangumi_already_linked" as const };
    }
    const linkedAccountId = await tx.get<string>(bangumiLinkKey(command.userKey));
    if (linkedAccountId && linkedAccountId !== command.accountId) {
      return { ok: false as const, error: "bangumi_linked_elsewhere" as const };
    }
    const source = "playback-record:" + encodeURIComponent(command.userKey) + ":";
    const target = encodeURIComponent("account:" + command.accountId);
    const cursorKey = "playback-cursor:" + target;
    let cursor = await tx.get<number>(cursorKey) ?? 0;
    for (const [key, record] of await tx.list<{ cursor: number }>({ prefix: source })) {
      const destination = "playback-record:" + target + ":" + key.slice(source.length);
      if (!await tx.get(destination)) await tx.put(destination, { ...record, cursor: ++cursor });
    }
    await tx.put(cursorKey, cursor);
    const next: AccountRecord = {
      ...account,
      bangumi: {
        userKey: command.userKey,
        payloadCiphertext: command.payloadCiphertext,
        linkedAt: account.bangumi?.linkedAt ?? command.now,
        legacyDataAdoptedAt: account.bangumi?.legacyDataAdoptedAt ?? command.now,
      },
    };
    await tx.put(accountKey(command.accountId), next);
    await tx.put(bangumiLinkKey(command.userKey), command.accountId);
    return { ok: true as const, account: next };
  });
}

async function updateBangumiGrant(
  storage: DurableObjectStorage,
  accountId: string,
  payloadCiphertext: string,
  previous: string,
) {
  return storage.transaction(async (tx) => {
    const account = await tx.get<AccountRecord>(accountKey(accountId));
    if (!account?.bangumi || account.bangumi.payloadCiphertext !== previous) return { ok: false as const, error: "bangumi_not_linked" as const };
    const next: AccountRecord = {
      ...account,
      bangumi: { ...account.bangumi, payloadCiphertext },
    };
    await tx.put(accountKey(accountId), next);
    return { ok: true as const, account: next };
  });
}

async function unlinkBangumi(storage: DurableObjectStorage, accountId: string) {
  return storage.transaction(async (tx) => {
    const account = await tx.get<AccountRecord>(accountKey(accountId));
    if (!account) return { ok: false as const, error: "account_not_found" as const };
    if (account.bangumi) await tx.delete(bangumiLinkKey(account.bangumi.userKey));
    // The web session and its queued deletions belong to the unlinked
    // Bangumi account; they must not run against a later link.
    await clearRemovalJobsForAccount(tx, accountId, Date.now(), false);
    const { bangumi: _removed, ...rest } = account;
    await tx.put(accountKey(accountId), rest);
    return { ok: true as const, account: rest as AccountRecord };
  });
}

async function deleteAccount(storage: DurableObjectStorage, accountId: string, googleSubHash: string) {
  return storage.transaction(async (tx) => {
    const account = await tx.get<AccountRecord>(accountKey(accountId));
    if (!account) return { ok: false as const, error: "account_not_found" as const };
    const devices = await readDevices(tx, accountId);
    for (const device of devices) {
      await tx.delete(accountSessionKey(device.sessionHash));
    }
    await tx.delete(accountDevicesKey(accountId));
    if (account.bangumi) await tx.delete(bangumiLinkKey(account.bangumi.userKey));
    await deleteByPrefix(tx, "playback-record:" + encodeURIComponent("account:" + accountId) + ":");
    await tx.delete("playback-cursor:" + encodeURIComponent("account:" + accountId));
    if (account.bangumi) {
      await deleteByPrefix(tx, "playback-record:" + encodeURIComponent(account.bangumi.userKey) + ":");
      await tx.delete("playback-cursor:" + encodeURIComponent(account.bangumi.userKey));
      await deleteByPrefix(
        tx,
        "collection-removal:" + encodeURIComponent(account.bangumi.userKey) + ":",
      );
    }
    await clearRemovalJobsForAccount(tx, accountId, Date.now(), true);
    await deleteUsedSessionsForAccount(tx, accountId);
    await deleteByPrefix(
      tx,
      "collection-removal:" + encodeURIComponent("account:" + accountId) + ":",
    );
    await tx.delete(accountGoogleKey(googleSubHash));
    await tx.delete(accountKey(accountId));
    return {
      ok: true as const,
      bangumiUserKey: account.bangumi?.userKey,
    };
  });
}

const USED_SESSION_RETENTION_MS = 180 * 24 * 60 * 60 * 1000;

/**
 * Reuse markers only need to outlive the refresh token they came from.
 * Pruning is bounded to one page per rotation.
 */
async function pruneUsedSessions(storage: AccountStorage, now: number) {
  const page = await storage.list<UsedSessionRecord>({
    prefix: "account-session-used:",
    limit: 128,
  });
  const expired = [...page.entries()]
    .filter(([, record]) => record.usedAt < now - USED_SESSION_RETENTION_MS)
    .map(([key]) => key);
  if (expired.length) await storage.delete(expired);
}

async function deleteUsedSessionsForAccount(storage: AccountStorage, accountId: string) {
  let startAfter: string | undefined;
  for (let pageIndex = 0; pageIndex < 50; pageIndex++) {
    const page = await storage.list<UsedSessionRecord>({
      prefix: "account-session-used:",
      startAfter,
      limit: 128,
    });
    if (page.size === 0) break;
    const keys = [...page.entries()]
      .filter(([, record]) => record.accountId === accountId)
      .map(([key]) => key);
    if (keys.length) await storage.delete(keys);
    startAfter = [...page.keys()].pop();
    if (page.size < 128) break;
  }
}

async function revokeDeviceFamily(
  storage: AccountStorage,
  accountId: string,
  familyId: string,
) {
  const devices = await readDevices(storage, accountId);
  for (const device of devices.filter((item) => item.familyId === familyId)) {
    await storage.delete(accountSessionKey(device.sessionHash));
  }
  await storage.put(
    accountDevicesKey(accountId),
    devices.filter((device) => device.familyId !== familyId),
  );
}

async function removeDevice(
  storage: AccountStorage,
  accountId: string,
  deviceId: string,
) {
  const devices = await readDevices(storage, accountId);
  await storage.put(
    accountDevicesKey(accountId),
    devices.filter((device) => device.deviceId !== deviceId),
  );
}

async function readDevices(
  storage: AccountStorage,
  accountId: string,
): Promise<AccountDeviceRecord[]> {
  return (await storage.get<AccountDeviceRecord[]>(accountDevicesKey(accountId))) ?? [];
}

async function deleteByPrefix(storage: AccountStorage, prefix: string) {
  const entries = await storage.list({ prefix });
  const keys = [...entries.keys()];
  for (let offset = 0; offset < keys.length; offset += 128) {
    await storage.delete(keys.slice(offset, offset + 128));
  }
}

function accountKey(accountId: string): string {
  return "account:" + accountId;
}

function accountGoogleKey(googleSubHash: string): string {
  return "account-google:" + googleSubHash;
}

function accountSessionKey(sessionHash: string): string {
  return "account-session:" + sessionHash;
}

function usedSessionKey(sessionHash: string): string {
  return "account-session-used:" + sessionHash;
}

function accountDevicesKey(accountId: string): string {
  return "account-devices:" + accountId;
}

function bangumiLinkKey(userKey: string): string {
  return "bangumi-link:" + encodeURIComponent(userKey);
}
