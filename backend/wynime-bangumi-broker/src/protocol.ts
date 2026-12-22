export interface Env {
  WYNIME_ENVIRONMENT?: "staging";
  REPLAY_MARKERS: DurableObjectNamespace;
  COLLECTION_STORES: DurableObjectNamespace;
  MATURE_LIBRARY_STORES: DurableObjectNamespace;
  BANGUMI_CLIENT_ID: string;
  BANGUMI_CLIENT_SECRET: string;
  SESSION_ENCRYPTION_KEY: string;
  BANGUMI_AUTHORIZE_URL?: string;
  BANGUMI_TOKEN_URL?: string;
  BANGUMI_API_BASE_URL?: string;
  BANGUMI_CALLBACK_URL?: string;
  APP_LINK_REDIRECT_URI?: string;
  CUSTOM_SCHEME_REDIRECT_URI?: string;
  ANDROID_APP_PACKAGE?: string;
  ANDROID_APP_SHA256_CERT_FINGERPRINT?: string;
  ANDROID_APP_PACKAGES?: string;
  ANDROID_APP_SHA256_CERT_FINGERPRINTS?: string;
  GOOGLE_CLIENT_ID?: string;
  GOOGLE_CLIENT_IDS?: string;
  GOOGLE_CLIENT_SECRET?: string;
  GOOGLE_TOKEN_URL?: string;
  GOOGLE_TOKENINFO_URL?: string;
  GOOGLE_CALLBACK_URL?: string;
  SESSION_ENCRYPTION_KEY_PREVIOUS?: string;
  ENCRYPTION_KEY_VERSION?: string;
  BANGUMI_WEB_BASE_URL?: string;
  CORS_ALLOWED_ORIGINS?: string;
}

export interface PlaybackChange {
  subjectId: number;
  episodeId: number;
  positionMs: number;
  durationMs: number;
  completed: boolean;
  lastPlayedAt: number;
  baseRevision: number;
  deleted?: boolean;
}

export interface PlaybackServerChange {
  subjectId: number;
  episodeId: number;
  positionMs: number;
  durationMs: number;
  completed: boolean;
  lastPlayedAt: number;
  revision: number;
  deleted: boolean;
}

export interface PlaybackSyncRequest {
  deviceId: string;
  cursor: number;
  changes: PlaybackChange[];
}

export interface PlaybackSyncResponse {
  cursor: number;
  serverChanges: PlaybackServerChange[];
  accepted: Array<{
    subjectId: number;
    episodeId: number;
    revision: number;
  }>;
}

export interface OAuthStateRecord {
  redirectUri: string;
  expiresAt: number;
  status: "pending" | "complete" | "error";
  ticketHash?: string;
  error?: string;
  purpose?: "login" | "link";
  accountId?: string;
  provider?: "google" | "bangumi";
  codeChallenge?: string;
  deviceId?: string;
  deviceName?: string;
}

export interface OAuthTicketRecord {
  expiresAt: number;
  payloadCiphertext: string;
}

export interface SessionRecord {
  linked?: boolean;
  userKey: string;
  expiresAt: number;
  payloadCiphertext: string;
}

export interface BangumiGrant {
  userKey: string;
  accessToken: string;
  refreshToken: string;
  expiresAt: number;
}

export type CollectionSyncMode = "fast" | "reconcile";
export type CollectionRecordKind = "subject" | "episode";

export interface CollectionSyncMutation {
  mutationId: string;
  deviceId: string;
  kind: CollectionRecordKind;
  subjectId: number;
  episodeId?: number;
  modifiedAt: number;
  fieldModifiedAt?: Record<string, number>;
  changedFields: string[];
  collectionType?: string | null;
  rate?: number | null;
  comment?: string | null;
  tags?: string[] | null;
  private?: boolean | null;
  episodeStatus?: number | null;
  volumeStatus?: number | null;
}

export interface CollectionSyncRequest {
  deviceId: string;
  cursor: number;
  mode: CollectionSyncMode;
  fullSnapshot?: boolean;
  subjectIds?: number[];
  includeEpisodes?: boolean;
  changes: CollectionSyncMutation[];
}

export interface CollectionSyncRecord {
  kind: CollectionRecordKind;
  subjectId: number;
  episodeId?: number;
  collectionType?: string | null;
  rate?: number | null;
  comment?: string | null;
  tags?: string[] | null;
  private?: boolean | null;
  episodeStatus?: number | null;
  volumeStatus?: number | null;
  deleted: boolean;
  fieldModifiedAt: Record<string, number>;
  revision: number;
}

export interface CollectionSyncResponse {
  cursor: number;
  records: CollectionSyncRecord[];
  accepted: Array<{
    mutationId: string;
    revision: number;
    changed: boolean;
  }>;
  upstreamStatus: "not_requested" | "pending" | "unavailable" | "synced";
  pendingCount: number;
}

export interface CollectionStoreSyncResponse extends CollectionSyncResponse {
  /** Internal queue contents used by the worker's reconciliation pass. */
  pendingChanges: CollectionSyncMutation[];
}

export interface CollectionStoreMarkSyncedResponse {
  pendingCount: number;
}

export interface CollectionStorageProbeResponse {
  ok: true;
  storageLatencyMs: number;
}

export interface AccountBangumiLink {
  userKey: string;
  payloadCiphertext: string;
  linkedAt: number;
  legacyDataAdoptedAt: number;
}

export interface AccountRecord {
  accountId: string;
  googleSub: string;
  email?: string;
  displayName?: string;
  avatarUrl?: string;
  createdAt: number;
  bangumi?: AccountBangumiLink;
}

export interface AccountDeviceRecord {
  deviceId: string;
  deviceName?: string;
  familyId: string;
  sessionHash: string;
  createdAt: number;
  lastUsedAt: number;
  expiresAt: number;
}

export interface AccountSessionRecord {
  accountId: string;
  deviceId: string;
  familyId: string;
  createdAt: number;
  lastUsedAt: number;
  expiresAt: number;
}

export interface AccountAccessTokenPayload {
  typ: "account-access";
  familyId: string;
  accountId: string;
  deviceId: string;
  expiresAt: number;
}

export type MatureKind = "favorite" | "history";

export interface MatureCoverTransform {
  kind: string;
  keyBase64?: string | null;
  ivBase64?: string | null;
}

/** Display snapshot synced for a mature favorite/history record. */
export interface MaturePayload {
  title: string;
  coverUrl?: string | null;
  coverTransform?: MatureCoverTransform | null;
  addedAt?: number;
  episodeId?: string | null;
  episodeTitle?: string | null;
  positionMs?: number;
  durationMs?: number;
}

export interface MatureChange {
  mutationId: string;
  kind: MatureKind;
  pluginId: string;
  subjectId: string;
  modifiedAt: number;
  deleted: boolean;
  payload?: MaturePayload | null;
}

export interface MatureSyncRequest {
  deviceId: string;
  cursor: number;
  changes: MatureChange[];
}

export interface MatureSyncRecord {
  kind: MatureKind;
  pluginId: string;
  subjectId: string;
  modifiedAt: number;
  deleted: boolean;
  revision: number;
  payload: MaturePayload | null;
}

export interface MatureSyncResponse {
  cursor: number;
  records: MatureSyncRecord[];
  accepted: Array<{
    mutationId: string;
    revision: number;
  }>;
}

/** Internal stored form: payload is ciphertext, ordering fields plaintext. */
export interface MatureStoredRecord {
  kind: MatureKind;
  pluginId: string;
  subjectId: string;
  modifiedAt: number;
  deviceId: string;
  deleted: boolean;
  revision: number;
  payloadCiphertext: string | null;
}

export type RemovalJobStatus =
  | "queued"
  | "running"
  | "awaiting_auth"
  | "failed"
  | "confirmed"
  | "cancelled";

export interface RemovalJob {
  jobId: string;
  accountId: string;
  bangumiUserKey: string;
  subjectId: number;
  mutationId: string | null;
  status: RemovalJobStatus;
  attempts: number;
  nextAttemptAt: number;
  createdAt: number;
  updatedAt: number;
  lastError: string | null;
  confirmedAt: number | null;
}

export interface BangumiWebSessionStatus {
  authorized: boolean;
  status: "active" | "invalid" | "missing";
  cookieNames: string[];
  userAgent: string | null;
  expiresAtMillis: number | null;
  lastVerifiedAtMillis: number | null;
  updatedAtMillis: number | null;
}
