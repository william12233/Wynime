package com.wynime.app.data.persistent

import com.wynime.app.data.repository.user.TokenSave
import androidx.datastore.core.DataMigration
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import com.wynime.app.platform.Context
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Local encryption for the auth-session blob (`authSession` DataStore file).
 *
 * The whole TokenSave JSON is encrypted
 * as one blob before it reaches disk; the file name and location are
 * unchanged, so existing backup-exclusion rules for that file still apply.
 *
 * Platform backends:
 * - Android: AES-256-GCM with a non-exportable Android Keystore key
 *   (see TokenCipher.android.kt). Not bound to biometrics/lockscreen, so
 *   startup reads never prompt.
 * - Desktop (Windows): DPAPI user-scope via JNA Crypt32
 *   (see TokenCipher.desktop.kt). Non-Windows desktop has no backend and
 *   fails explicitly with [TokenCipherUnavailableException] instead of
 *   silently storing plaintext.
 *
 * Downgrade note: an older app version reading an encrypted `authSession`
 * file cannot parse the envelope as JSON, so its corruption handler resets
 * the session to logged-out. It does not crash and does not leak tokens;
 * the user simply has to log in again after downgrading. The same applies
 * in reverse for a future envelope version read by this version.
 */
interface TokenCipher {
    /** Encrypts [plaintext]; throws [TokenCipherException] on failure. */
    fun encrypt(plaintext: ByteArray): ByteArray

    /** Decrypts [ciphertext]; throws [TokenCipherException] on failure. */
    fun decrypt(ciphertext: ByteArray): ByteArray
}

/** Encryption/decryption failure. Never carries token material. */
open class TokenCipherException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** No encryption backend on this platform (e.g. non-Windows desktop). */
class TokenCipherUnavailableException(
    message: String,
) : TokenCipherException(message)

/**
 * Creates the platform [TokenCipher] for the store named [storageName]
 * (already staging-prefixed by the caller, so staging and production use
 * separate keys/entropy and cannot decrypt each other's files).
 */
internal expect fun Context.createTokenCipher(storageName: String): TokenCipher

/**
 * On-disk envelope: `wynime-enc-v1:` + Base64(ciphertext).
 *
 * Reads accept the legacy plaintext JSON (no prefix) exactly once so
 * existing installs keep their session; [PlaintextTokenMigration] then
 * forces DataStore to rewrite the file encrypted. Writes always produce
 * the envelope — there is no plaintext write path.
 */
@OptIn(ExperimentalEncodingApi::class)
internal object TokenEnvelope {
    const val PREFIX = "wynime-enc-v1:"
    private const val FAMILY_PREFIX = "wynime-enc-"

    class Decoded(
        val json: ByteArray,
        val wasPlaintext: Boolean,
    )

    fun encode(cipher: TokenCipher, json: ByteArray): ByteArray {
        // Encrypt fully in memory first: if this throws, nothing is
        // written and the previous file stays intact.
        val ciphertext = cipher.encrypt(json)
        return (PREFIX + Base64.encode(ciphertext)).encodeToByteArray()
    }

    fun decode(cipher: TokenCipher, stored: ByteArray): Decoded {
        val text = stored.decodeToString()
        return when {
            text.startsWith(PREFIX) -> {
                val payload = text.removePrefix(PREFIX).trim()
                val ciphertext = try {
                    Base64.decode(payload)
                } catch (e: IllegalArgumentException) {
                    throw TokenCipherException("Malformed encrypted token envelope", e)
                }
                Decoded(json = cipher.decrypt(ciphertext), wasPlaintext = false)
            }
            text.startsWith(FAMILY_PREFIX) -> throw TokenCipherException(
                "Unsupported token envelope version; treating session as corrupted",
            )
            else -> Decoded(json = stored, wasPlaintext = true)
        }
    }
}

/** Set by the serializer when a legacy plaintext file was read. */
internal class PlaintextDetectionState {
    @Volatile
    var plaintextDetected: Boolean = false
}

/**
 * Forces a rewrite of a legacy plaintext token file: DataStore writes the
 * migrated value back through the serializer, which always encrypts, so
 * after the first read on the new version the file bytes carry the
 * [TokenEnvelope.PREFIX] and the session is preserved.
 */
internal class PlaintextTokenMigration(
    private val state: PlaintextDetectionState,
) : DataMigration<TokenSave> {
    override suspend fun shouldMigrate(currentData: TokenSave): Boolean = state.plaintextDetected

    override suspend fun migrate(currentData: TokenSave): TokenSave = currentData.copy(legacyPlaintext = false)

    override suspend fun cleanUp() {
        state.plaintextDetected = false
    }
}

/**
 * Wraps this serializer so the stored form is the [TokenEnvelope] of the
 * JSON encoding. Decryption failure (key invalidated, ciphertext tampered,
 * file copied from another device/user) surfaces as a DataStore
 * CorruptionException, which the existing ReplaceFileCorruptionHandler
 * turns into a logged-out session — no crash, no plaintext fallback.
 * Encryption failure on write propagates as [TokenCipherException] and
 * leaves the previous file untouched.
 */
internal expect fun KSerializer<TokenSave>.asEncryptedDataStoreSerializer(
    defaultValue: () -> TokenSave,
    cipher: TokenCipher,
    plaintextState: PlaintextDetectionState,
    format: Json = DataStoreJson,
): DataStoreSerializer<TokenSave>
