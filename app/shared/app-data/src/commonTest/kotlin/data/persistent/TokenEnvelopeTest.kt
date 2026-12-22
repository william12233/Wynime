package com.wynime.app.data.persistent

import com.wynime.app.data.repository.user.TokenSave
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Fake cipher with an integrity check, so tampering is detected the same
 * way AEAD/DPAPI failures surface: as [TokenCipherException].
 */
internal class FakeTokenCipher : TokenCipher {
    var failEncrypt: Boolean = false
    var failDecrypt: Boolean = false

    override fun encrypt(plaintext: ByteArray): ByteArray {
        if (failEncrypt) throw TokenCipherException("fake encrypt failure")
        val body = ByteArray(plaintext.size) { i -> (plaintext[i].toInt() xor KEY).toByte() }
        return HEADER + body + byteArrayOf(checksum(body))
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        if (failDecrypt) throw TokenCipherException("fake decrypt failure")
        if (ciphertext.size <= HEADER.size ||
            !ciphertext.copyOfRange(0, HEADER.size).contentEquals(HEADER)
        ) {
            throw TokenCipherException("fake integrity failure")
        }
        val body = ciphertext.copyOfRange(HEADER.size, ciphertext.size - 1)
        if (ciphertext.last() != checksum(body)) {
            throw TokenCipherException("fake integrity failure")
        }
        return ByteArray(body.size) { i -> (body[i].toInt() xor KEY).toByte() }
    }

    private fun checksum(body: ByteArray): Byte =
        body.fold(0) { acc, byte -> acc xor byte.toInt() }.toByte()

    private companion object {
        val HEADER = "FAKE".encodeToByteArray()
        const val KEY = 0x5A
    }
}

class TokenEnvelopeTest {
    private val cipher = FakeTokenCipher()
    private val json = """{"refreshToken":"secret-refresh-token"}""".encodeToByteArray()

    @Test
    fun encodeProducesPrefixedEnvelopeWithoutPlaintext() {
        val stored = TokenEnvelope.encode(cipher, json).decodeToString()
        assertTrue(stored.startsWith(TokenEnvelope.PREFIX))
        assertFalse(stored.contains("secret-refresh-token"))
        assertFalse(stored.contains("refreshToken"))
    }

    @Test
    fun envelopeRoundTrips() {
        val decoded = TokenEnvelope.decode(cipher, TokenEnvelope.encode(cipher, json))
        assertFalse(decoded.wasPlaintext)
        assertContentEquals(json, decoded.json)
    }

    @Test
    fun legacyPlaintextIsDetectedForMigration() {
        val decoded = TokenEnvelope.decode(cipher, json)
        assertTrue(decoded.wasPlaintext)
        assertContentEquals(json, decoded.json)
    }

    @Test
    fun tamperedCiphertextIsRejected() {
        val stored = TokenEnvelope.encode(cipher, json).decodeToString()
        // Flip a character inside the Base64 payload.
        val index = TokenEnvelope.PREFIX.length + 4
        val replacement = if (stored[index] == 'A') 'B' else 'A'
        val tampered = stored.substring(0, index) + replacement + stored.substring(index + 1)
        assertFailsWith<TokenCipherException> {
            TokenEnvelope.decode(cipher, tampered.encodeToByteArray())
        }
    }

    @Test
    fun malformedBase64IsRejected() {
        assertFailsWith<TokenCipherException> {
            TokenEnvelope.decode(cipher, (TokenEnvelope.PREFIX + "!!!not-base64!!!").encodeToByteArray())
        }
    }

    @Test
    fun unknownEnvelopeVersionIsRejectedNotParsedAsPlaintext() {
        assertFailsWith<TokenCipherException> {
            TokenEnvelope.decode(cipher, "wynime-enc-v99:AAAA".encodeToByteArray())
        }
    }

    @Test
    fun encryptFailurePropagatesAndProducesNothing() {
        cipher.failEncrypt = true
        assertFailsWith<TokenCipherException> { TokenEnvelope.encode(cipher, json) }
    }

    @Test
    fun decryptFailurePropagates() {
        val stored = TokenEnvelope.encode(cipher, json)
        cipher.failDecrypt = true
        assertFailsWith<TokenCipherException> { TokenEnvelope.decode(cipher, stored) }
    }

    @Test
    fun migrationTriggersOnlyAfterPlaintextReadAndResets() = runTest {
        val state = PlaintextDetectionState()
        val migration = PlaintextTokenMigration(state)
        val session = TokenSave(refreshToken = "session")
        assertFalse(migration.shouldMigrate(session))

        state.plaintextDetected = true
        assertTrue(migration.shouldMigrate(session.copy(legacyPlaintext = true)))
        assertEquals(session, migration.migrate(session.copy(legacyPlaintext = true)))

        migration.cleanUp()
        assertFalse(migration.shouldMigrate(session))
    }
}
