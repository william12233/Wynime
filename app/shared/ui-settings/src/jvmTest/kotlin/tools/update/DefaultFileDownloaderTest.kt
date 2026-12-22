package com.wynime.app.tools.update

import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import com.wynime.utils.io.inSystem
import com.wynime.utils.io.toKtPath
import com.wynime.utils.ktor.asScopedHttpClient
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class DefaultFileDownloaderTest {

    private val fileContent = "Hello, this is a test file!"

    private val corruptedFileContent = "Corrupted content - not matching the checksum"

    // SHA-256 of fileContent, as a GitHub release asset digest would report.
    private val fileSha256 = "e0bebfc7af9777bf532f356f3724797170db3577c92351f8300dc2c6e157b1ab"

    @Test
    fun `test successful download`() = testApplication {
        setupRouting()

        val downloader = DefaultFileDownloader(
            createClient {
                expectSuccess = true
                install(HttpTimeout)
            }.asScopedHttpClient(),
        )
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()

        val targetFile = File(tempDir, "test-file.txt").apply { delete() }

        val succeeded = downloader.download(
            alternativeUrls = listOf("/file"),
            filenameProvider = { "test-file.txt" },
            saveDir = tempDir.toKtPath().inSystem,
            expectedSha256 = fileSha256,
            expectedSize = fileContent.encodeToByteArray().size.toLong(),
        )

        assertNotNull(succeeded, "Download method should return true for a fresh download.")

        val finalState = downloader.state.first { it is FileDownloaderState.Completed }
        when (finalState) {
            is FileDownloaderState.Succeed -> {
                assertTrue(targetFile.exists(), "File must exist after successful download.")

                assertEquals(fileContent, targetFile.readText(), "Downloaded file contents mismatch.")
                assertEquals(true, finalState.checked)
            }

            else -> fail("Expected Succeed but got $finalState")
        }

        targetFile.delete()
        tempDir.deleteRecursively()
    }

    @Test
    fun `test download without an expected digest is reported unchecked`() = testApplication {
        routing {
            get("/file") {
                call.respondText(fileContent, ContentType.Text.Plain)
            }
        }

        val downloader = DefaultFileDownloader(
            createClient {
                expectSuccess = true
                install(HttpTimeout)
            }.asScopedHttpClient(),
        )
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()

        val targetFile = File(tempDir, "test-file.txt").apply { delete() }

        val succeeded = downloader.download(
            alternativeUrls = listOf("/file"),
            filenameProvider = { "test-file.txt" },
            saveDir = tempDir.toKtPath().inSystem,
            expectedSha256 = fileSha256,
        )

        assertNotNull(succeeded, "Download method should return true for a fresh download.")

        val finalState = downloader.state.first { it is FileDownloaderState.Completed }
        when (finalState) {
            is FileDownloaderState.Succeed -> {
                assertTrue(targetFile.exists(), "File must exist after successful download.")

                assertEquals(fileContent, targetFile.readText(), "Downloaded file contents mismatch.")
                assertEquals(false, finalState.checked)
            }

            else -> fail("Expected Succeed but got $finalState")
        }

        targetFile.delete()
        tempDir.deleteRecursively()
    }

    @Test
    fun `GitHub API metadata response falls back to the direct asset URL`() = testApplication {
        routing {
            get("/repos/example/releases/assets/42") {
                call.respondText("{\"name\":\"asset.apk\"}", ContentType.Application.Json)
            }
            get("/download/asset.apk") {
                call.respond(byteArrayOf(0x50, 0x4b, 0x03, 0x04))
            }
        }

        val downloader = DefaultFileDownloader(
            createClient { expectSuccess = true }.asScopedHttpClient(),
        )
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()
        val target = downloader.download(
            alternativeUrls = listOf(
                "https://api.github.com/repos/example/releases/assets/42",
                "/download/asset.apk",
            ),
            filenameProvider = { "asset.apk" },
            saveDir = tempDir.toKtPath().inSystem,
            expectedSha256 = "8dcc7e601606217f3b754766511182a916b17e9a26a94c9d887104eba92e9bb2",
            expectedSize = 4,
        )

        assertNotNull(target)
        assertEquals(byteArrayOf(0x50, 0x4b, 0x03, 0x04).toList(), File(tempDir, "asset.apk").readBytes().toList())
        tempDir.deleteRecursively()
    }

    @Test
    fun `test sha256 mismatch falls through to the next URL`() = testApplication {
        setupRouting()
        val downloader = DefaultFileDownloader(
            createClient {
                expectSuccess = true
                install(HttpTimeout)
            }.asScopedHttpClient(),
        )
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()
        val targetFile = File(tempDir, "test-file.txt")

        val succeeded = downloader.download(
            alternativeUrls = listOf("/corrupted-file", "/file"),
            filenameProvider = { "test-file.txt" },
            saveDir = tempDir.toKtPath().inSystem,
            expectedSha256 = fileSha256,
        )

        assertNotNull(succeeded, "A mismatching copy must not stop the next URL from being tried.")
        assertEquals(fileContent, targetFile.readText())
        assertEquals(true, (downloader.state.value as FileDownloaderState.Succeed).checked)
        tempDir.deleteRecursively()
    }

    @Test
    fun `test malformed expected digest fails closed without downloading`() = testApplication {
        setupRouting()
        val downloader = DefaultFileDownloader(
            createClient {
                expectSuccess = true
                install(HttpTimeout)
            }.asScopedHttpClient(),
        )
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()

        val succeeded = downloader.download(
            alternativeUrls = listOf("/file"),
            filenameProvider = { "test-file.txt" },
            saveDir = tempDir.toKtPath().inSystem,
            expectedSha256 = "not-a-digest",
        )

        assertNull(succeeded)
        assertTrue(downloader.state.value is FileDownloaderState.Failed)
        assertTrue(!File(tempDir, "test-file.txt").exists())
        tempDir.deleteRecursively()
    }

    @Test
    fun `test reuse verifies the expected digest`() = testApplication {
        val downloader = DefaultFileDownloader(
            createClient { expectSuccess = true }.asScopedHttpClient(),
        )
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()
        val targetFile = File(tempDir, "test-file.txt").apply { writeText(fileContent) }
        val path = targetFile.toPath().toKtPath().inSystem

        assertTrue(
            !downloader.reuse(path, "/file", expectedSha256 = "0".repeat(64)),
            "Reuse must refuse a file that does not match the expected digest.",
        )
        assertTrue(downloader.reuse(path, "/file", expectedSha256 = fileSha256))
        assertEquals(true, (downloader.state.value as FileDownloaderState.Succeed).checked)

        assertTrue(downloader.reuse(path, "/file", checked = true))
        assertEquals(
            false,
            (downloader.state.value as FileDownloaderState.Succeed).checked,
            "A checked claim without a digest must not be trusted.",
        )
        tempDir.deleteRecursively()
    }

    private fun ApplicationTestBuilder.setupRouting() {
        routing {

            get("/file") {
                call.respondText(fileContent, ContentType.Text.Plain)
            }
            get("/corrupted-file") {
                call.respondText(corruptedFileContent, ContentType.Text.Plain)
            }
            get("/unavailable") {
                call.respond(HttpStatusCode.InternalServerError, "Internal Server Error")
            }
            get("/unavailable-checksum") {
                call.respondText(fileContent, ContentType.Text.Plain)
            }
            get("/unavailable-checksum.sha1") {
                call.respond(HttpStatusCode.GatewayTimeout, "Gateway Time-out")
            }
        }
    }

    @Test
    fun `test digest verification does not depend on a checksum file`() = testApplication {
        setupRouting()

        val downloader = DefaultFileDownloader(
            createClient {
                expectSuccess = true
                install(HttpTimeout)
            }.asScopedHttpClient(),
        )
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()
        val targetFile = File(tempDir, "unavailable-checksum.txt")

        val succeeded = downloader.download(
            alternativeUrls = listOf("/unavailable-checksum"),
            filenameProvider = { targetFile.name },
            saveDir = tempDir.toKtPath().inSystem,
            expectedSha256 = fileSha256,
        )

        assertNotNull(succeeded, "Verification uses the expected digest, not a checksum file.")
        assertEquals(fileContent, targetFile.readText())
        assertTrue(downloader.state.value is FileDownloaderState.Succeed)
        assertEquals(true, (downloader.state.value as FileDownloaderState.Succeed).checked)

        tempDir.deleteRecursively()
    }

    @Test
    fun `test falls back to the next download URL after a gateway failure`() = testApplication {
        routing {
            get("/broken") {
                call.respond(HttpStatusCode.GatewayTimeout, "Gateway Time-out")
            }
            get("/fallback") {
                call.respondText(fileContent, ContentType.Text.Plain)
            }
        }

        val downloader = DefaultFileDownloader(
            createClient {
                expectSuccess = true
                install(HttpTimeout)
            }.asScopedHttpClient(),
        )
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()
        val targetFile = File(tempDir, "fallback.txt")

        val succeeded = downloader.download(
            alternativeUrls = listOf("/broken", "/fallback"),
            filenameProvider = { targetFile.name },
            saveDir = tempDir.toKtPath().inSystem,
            expectedSha256 = fileSha256,
        )

        assertNotNull(succeeded)
        assertEquals(fileContent, targetFile.readText())
        assertEquals("/fallback", (downloader.state.value as FileDownloaderState.Succeed).url)
        assertTrue(!File(tempDir, "fallback.txt.part").exists())

        tempDir.deleteRecursively()
    }

    @Test
    fun `test skip download if file already exists and matches checksum`() = testApplication {
        setupRouting()

        val downloader = DefaultFileDownloader(
            createClient {
                expectSuccess = true
                install(HttpTimeout)
            }.asScopedHttpClient(),
        )
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()

        val targetFile = File(tempDir, "test-file.txt").apply {
            writeText(fileContent)
        }

        val succeeded = downloader.download(
            alternativeUrls = listOf("/file"),
            filenameProvider = { "test-file.txt" },
            saveDir = tempDir.toKtPath().inSystem,
            expectedSha256 = fileSha256,
        )

        assertNotNull(succeeded, "Should skip download for correct existing file.")

        val finalState = downloader.state.first { it is FileDownloaderState.Completed }
        assertTrue(finalState is FileDownloaderState.Succeed)

        assertEquals(fileContent, targetFile.readText(), "File content changed unexpectedly.")

        targetFile.delete()
        tempDir.deleteRecursively()
    }

    @Test
    fun `test re-download if local file is corrupted`() = testApplication {
        setupRouting()

        val downloader = DefaultFileDownloader(
            createClient {
                expectSuccess = true
                install(HttpTimeout)
            }.asScopedHttpClient(),
        )
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()
        val targetFile = File(tempDir, "test-file.txt").apply {

            writeText("Corrupted local content")
        }

        val succeeded = downloader.download(
            alternativeUrls = listOf("/file"),
            filenameProvider = { "test-file.txt" },
            saveDir = tempDir.toKtPath().inSystem,
            expectedSha256 = fileSha256,
        )
        assertNotNull(succeeded, "Download should succeed after re-downloading.")

        val finalState = downloader.state.first { it is FileDownloaderState.Completed }
        when (finalState) {
            is FileDownloaderState.Succeed -> {
                assertEquals(fileContent, targetFile.readText(), "File didn't get replaced with correct content.")
            }

            else -> fail("Expected Succeed but got $finalState")
        }

        targetFile.delete()
        tempDir.deleteRecursively()
    }

    @Test
    fun `test server corrupted file fails checksum`() = testApplication {
        setupRouting()
        val downloader = DefaultFileDownloader(
            createClient {
                expectSuccess = true
                install(HttpTimeout)
            }.asScopedHttpClient(),
        )
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()
        val targetFile = File(tempDir, "corrupted-file.txt")

        val succeeded = downloader.download(
            alternativeUrls = listOf("/corrupted-file"),
            filenameProvider = { "corrupted-file.txt" },
            saveDir = tempDir.toKtPath().inSystem,
            expectedSha256 = fileSha256,
        )

        assertNull(succeeded, "Should fail closed because the file's SHA-256 won't match.")

        val finalState = downloader.state.first { it is FileDownloaderState.Completed }
        assertTrue(finalState is FileDownloaderState.Failed, "Expected final state to be Failed.")

        assertTrue(!targetFile.exists(), "File should be deleted after checksum mismatch.")

        targetFile.delete()
        tempDir.deleteRecursively()
    }

    @Test
    fun `progress reporter does not outlive download attempt`() = testApplication {
        setupRouting()
        val client = createClient {
            expectSuccess = true
            install(HttpTimeout)
        }
        val downloader = DefaultFileDownloader(client.asScopedHttpClient())
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()

        val succeeded = downloader.download(
            alternativeUrls = listOf("/file"),
            filenameProvider = { "test-file-reporter.txt" },
            saveDir = tempDir.toKtPath().inSystem,
        )
        assertNotNull(succeeded)

        assertEquals(
            emptyList(),
            client.coroutineContext.job.children.filter { it.isActive }.toList(),
            "No coroutine should be left running in the HttpClient scope after download.",
        )

        tempDir.deleteRecursively()
    }

    @Test
    fun `test progress updates`() = testApplication {
        setupRouting()
        val downloader = DefaultFileDownloader(
            createClient {
                expectSuccess = true
                install(HttpTimeout)
            }.asScopedHttpClient(),
        )
        val tempDir = createTempDirectory(prefix = "file-downloader-test").toFile()
        val targetFile = File(tempDir, "test-file-progress.txt").apply { delete() }

        val progressValues = mutableListOf<Float>()

        coroutineScope {
            val job = launch {
                downloader.progress
                    .takeWhile { it < 1.0f }
                    .collect { progress ->
                        println(progress)
                        progressValues.add(progress)
                    }
            }

            val succeeded = downloader.download(
                alternativeUrls = listOf("/file"),
                filenameProvider = { "test-file-progress.txt" },
                saveDir = tempDir.toKtPath().inSystem,
            )

            val finalState = downloader.state.first { it is FileDownloaderState.Completed }
            job.join()

            assertNotNull(succeeded, "Progress test: download should succeed.")

            when (finalState) {
                is FileDownloaderState.Succeed -> {
                    assertTrue(progressValues.isNotEmpty(), "We should have collected some progress updates.")

                }

                else -> fail("Expected Succeed but got $finalState")
            }

            targetFile.delete()
            tempDir.deleteRecursively()
        }
    }
}
