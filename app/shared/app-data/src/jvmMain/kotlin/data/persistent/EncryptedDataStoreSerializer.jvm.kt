package com.wynime.app.data.persistent

import com.wynime.app.data.repository.user.TokenSave
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream

internal actual fun KSerializer<TokenSave>.asEncryptedDataStoreSerializer(
    defaultValue: () -> TokenSave,
    cipher: TokenCipher,
    plaintextState: PlaintextDetectionState,
    format: Json,
): DataStoreSerializer<TokenSave> {
    val serializer = this
    return object : Serializer<TokenSave> {
        override val defaultValue: TokenSave by lazy(defaultValue)

        override suspend fun readFrom(input: InputStream): TokenSave {
            val stored = input.readBytes()
            if (stored.isEmpty()) {
                throw CorruptionException("Empty token store file")
            }
            val decoded = try {
                TokenEnvelope.decode(cipher, stored)
            } catch (e: TokenCipherException) {
                // Key invalidated, ciphertext tampered, or file copied
                // from another device/user: the corruption handler resets
                // to a logged-out session instead of crashing startup.
                throw CorruptionException("Failed to decrypt token store", e)
            }
            if (decoded.wasPlaintext) {
                plaintextState.plaintextDetected = true
            }
            return try {
                format.decodeFromString(serializer, decoded.json.decodeToString()).copy(legacyPlaintext = decoded.wasPlaintext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw CorruptionException("Failed to decode token store", e)
            }
        }

        override suspend fun writeTo(t: TokenSave, output: OutputStream) {
            val json = format.encodeToString(serializer, t).encodeToByteArray()
            // TokenCipherException propagates unwrapped: DataStore writes
            // via a temp file, so the previous file stays intact and no
            // plaintext is ever written as a fallback.
            output.write(TokenEnvelope.encode(cipher, json))
            output.flush()
        }
    }
}
