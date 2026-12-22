package com.wynime.app.data.persistent

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assumptions.assumeTrue
import com.wynime.app.data.repository.user.TokenSave
import com.wynime.app.platform.Context
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TokenCipherDesktopTest {
    private val isWindows: Boolean =
        System.getProperty("os.name")?.lowercase()?.contains("win") == true

    private fun platformCipher(storageName: String): TokenCipher =
        object : Context() {}.createTokenCipher(storageName)

    @Test
    fun dpapiRoundTrip() {
        assumeTrue(isWindows, "DPAPI is only available on Windows")
        val cipher = platformCipher("authSession-test")
        val plaintext = """{"refreshToken":"secret"}""".encodeToByteArray()
        val ciphertext = cipher.encrypt(plaintext)
        assertFalse(ciphertext.contentEquals(plaintext))
        assertContentEquals(plaintext, cipher.decrypt(ciphertext))
    }

    @Test
    fun dpapiBlobDoesNotDecryptUnderAnotherStorageName() {
        assumeTrue(isWindows, "DPAPI is only available on Windows")
        val ciphertext = platformCipher("authSession-test")
            .encrypt("secret".encodeToByteArray())
        assertFailsWith<TokenCipherException> {
            platformCipher("staging-authSession-test").decrypt(ciphertext)
        }
    }

    @Test
    fun nonWindowsDesktopIsExplicitlyUnavailable() {
        assumeTrue(!isWindows, "Only runs where DPAPI is unavailable")
        val cipher = platformCipher("authSession-test")
        assertFailsWith<TokenCipherUnavailableException> {
            cipher.encrypt("secret".encodeToByteArray())
        }
        assertFailsWith<TokenCipherUnavailableException> {
            cipher.decrypt(byteArrayOf(1, 2, 3))
        }
    }

    private fun createTokenStore(
        file: File,
        cipher: TokenCipher,
        scope: CoroutineScope,
    ): DataStore<TokenSave> {
        val plaintextState = PlaintextDetectionState()
        return DataStoreFactory.create(
            serializer = TokenSave.serializer().asEncryptedDataStoreSerializer(
                defaultValue = { TokenSave.Initial },
                cipher = cipher,
                plaintextState = plaintextState,
            ),
            corruptionHandler = ReplaceFileCorruptionHandler { TokenSave.Initial },
            migrations = listOf(PlaintextTokenMigration(plaintextState)),
            scope = scope,
            produceFile = { file },
        )
    }

    @Test
    fun legacyPlaintextFileIsMigratedToEncryptedWithSessionPreserved() {
        val dir = Files.createTempDirectory("wynime-token-migration-test").toFile()
        val file = File(dir, "authSession")
        val save = TokenSave(refreshToken = "secret-refresh-token", usesWynimeAccount = true)
        file.writeText(Json.encodeToString(TokenSave.serializer(), save))

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val store = createTokenStore(file, FakeTokenCipher(), scope)
            val loaded = runBlocking { store.data.first() }
            assertEquals(save, loaded)

            val stored = file.readText()
            assertTrue(stored.startsWith(TokenEnvelope.PREFIX))
            assertFalse(stored.contains("secret-refresh-token"))
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun tamperedEncryptedFileResetsToLoggedOutInsteadOfCrashing() {
        val dir = Files.createTempDirectory("wynime-token-tamper-test").toFile()
        val file = File(dir, "authSession")
        val cipher = FakeTokenCipher()
        val json = Json.encodeToString(
            TokenSave.serializer(),
            TokenSave(refreshToken = "secret-refresh-token"),
        )
        val stored = TokenEnvelope.encode(cipher, json.encodeToByteArray()).decodeToString()
        val index = TokenEnvelope.PREFIX.length + 4
        val replacement = if (stored[index] == 'A') 'B' else 'A'
        file.writeText(stored.substring(0, index) + replacement + stored.substring(index + 1))

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val store = createTokenStore(file, cipher, scope)
            assertEquals(TokenSave.Initial, runBlocking { store.data.first() })
            // The corruption handler rewrites the file through the
            // serializer, so the replacement is encrypted, never plaintext.
            assertTrue(file.readText().startsWith(TokenEnvelope.PREFIX))
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun encryptFailureOnWriteThrowsAndKeepsPreviousFile() {
        val dir = Files.createTempDirectory("wynime-token-write-failure-test").toFile()
        val file = File(dir, "authSession")
        val cipher = FakeTokenCipher()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val store = createTokenStore(file, cipher, scope)
            runBlocking {
                store.updateData { TokenSave(refreshToken = "first-token") }
            }
            val before = file.readBytes()
            assertTrue(before.decodeToString().startsWith(TokenEnvelope.PREFIX))

            cipher.failEncrypt = true
            assertFailsWith<TokenCipherException> {
                runBlocking {
                    store.updateData { TokenSave(refreshToken = "second-token") }
                }
            }
            assertContentEquals(before, file.readBytes())
            assertEquals(
                "first-token",
                runBlocking { store.data.first() }.refreshToken,
            )
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}
