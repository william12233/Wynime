package com.wynime.app.ui.update

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import com.wynime.app.data.network.protocol.ReleaseClass
import com.wynime.utils.ktor.asScopedHttpClient
import com.wynime.utils.platform.Arch
import com.wynime.utils.platform.Platform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class UpdateCheckerTest {
    @Test
    fun `stable channel selects the newest stable release and matching Windows asset`() = runTest {
        val checker = checker(
            """
            [
              {"tag_name":"0.3-beta1","prerelease":true,"published_at":"2026-10-03T00:00:00Z","assets":[{"name":"wynime-0.3-beta1-windows-x86_64.zip","browser_download_url":"https://example.invalid/beta.zip"}]},
              {"tag_name":"0.2","prerelease":false,"published_at":"2026-10-04T00:00:00Z","body":"- stable","assets":[{"name":"wynime-0.2-windows-x86_64.zip","browser_download_url":"https://example.invalid/stable.zip","digest":"sha256:E0BEbfc7af9777bf532f356f3724797170db3577c92351f8300dc2c6e157b1ab","size":12345}]},
              {"tag_name":"0.1","prerelease":false,"published_at":"2026-10-01T00:00:00Z","assets":[{"name":"wynime-0.1-windows-x86_64.zip","browser_download_url":"https://example.invalid/old.zip"}]}
            ]
            """.trimIndent(),
            Platform.Windows(Arch.X86_64),
        )

        val result = checker.checkLatestVersion(ReleaseClass.STABLE, currentVersion = "0.1")

        assertEquals("0.2", result?.name)
        assertEquals(listOf("https://example.invalid/stable.zip"), result?.downloadUrlAlternatives)
        assertEquals("- stable", result?.changelogs?.single()?.changes)
        assertEquals(
            "e0bebfc7af9777bf532f356f3724797170db3577c92351f8300dc2c6e157b1ab",
            result?.expectedSha256,
        )
        assertEquals(12345L, result?.expectedSizeBytes)
        assertEquals(result?.expectedSha256, result?.packageDescriptor?.sha256)
        assertEquals(12345L, result?.packageDescriptor?.sizeBytes)
    }

    @Test
    fun `missing or malformed asset digest leaves the update unverifiable`() = runTest {
        val missing = checker(
            """[{"tag_name":"0.2","assets":[{"name":"wynime-0.2-windows-x86_64.zip","browser_download_url":"https://example.invalid/stable.zip"}]}]""",
            Platform.Windows(Arch.X86_64),
        ).checkLatestVersion(ReleaseClass.STABLE, currentVersion = "0.1")
        assertEquals(null, missing?.expectedSha256)
        assertEquals(null, missing?.packageDescriptor?.sha256)

        val malformed = checker(
            """[{"tag_name":"0.2","assets":[{"name":"wynime-0.2-windows-x86_64.zip","browser_download_url":"https://example.invalid/stable.zip","digest":"sha1:0fc7c10d0d0193c654b2654dba75c319bcdc6edb"}]}]""",
            Platform.Windows(Arch.X86_64),
        ).checkLatestVersion(ReleaseClass.STABLE, currentVersion = "0.1")
        assertEquals(null, malformed?.expectedSha256)
    }

    @Test
    fun `beta channel accepts stable release but excludes a missing asset`() = runTest {
        val checker = checker(
            """
            [
              {"tag_name":"0.2-beta1","prerelease":true,"assets":[]},
              {"tag_name":"0.2","prerelease":false,"assets":[]}
            ]
            """.trimIndent(),
            Platform.Android(Arch.ARMV8A),
        )

        assertNull(checker.checkLatestVersion(ReleaseClass.BETA, currentVersion = "0.1"))
    }

    @Test
    fun `android asset selection preserves the exact ABI filename`() = runTest {
        val assets = listOf(
            Arch.ARMV8A to "arm64-v8a",
            Arch.ARMV7A to "armeabi-v7a",
            Arch.X86_64 to "x86_64",
        )
        for ((arch, abi) in assets) {
            val version = "0.2"
            val filename = "wynime-$version-$abi.apk"
            val result = checker(
                """[{"tag_name":"$version","assets":[{"name":"$filename","browser_download_url":"https://example.invalid/$filename"}]}]""",
                Platform.Android(arch),
            ).checkLatestVersion(ReleaseClass.STABLE, currentVersion = "0.1")

            assertEquals(filename, result?.packageDescriptor?.filename)
            assertEquals(abi, result?.packageDescriptor?.abi)
            assertEquals("https://example.invalid/$filename", result?.packageDescriptor?.downloadUrl)
        }
    }

    @Test
    fun `release asset prefers direct browser download before GitHub API metadata URL`() = runTest {
        val result = checker(
            """
            [{"tag_name":"0.2","assets":[{"name":"wynime-0.2-windows-x86_64.zip","url":"https://api.github.com/repos/example/releases/assets/42","browser_download_url":"https://github.com/example/releases/download/v0.2/wynime-0.2-windows-x86_64.zip"}]}]
            """.trimIndent(),
            Platform.Windows(Arch.X86_64),
        ).checkLatestVersion(ReleaseClass.STABLE, currentVersion = "0.1")

        assertEquals(
            listOf(
                "https://github.com/example/releases/download/v0.2/wynime-0.2-windows-x86_64.zip",
                "https://api.github.com/repos/example/releases/assets/42",
            ),
            result?.downloadUrlAlternatives,
        )
        assertEquals(
            "https://github.com/example/releases/download/v0.2/wynime-0.2-windows-x86_64.zip",
            result?.packageDescriptor?.downloadUrl,
        )
    }

    @Test
    fun `non-success response and malformed JSON are reported as check failures`() = runTest {
        val notFound = checker("{}", Platform.Windows(Arch.X86_64), HttpStatusCode.NotFound)
        assertFailsWith<UpdateCheckException> {
            notFound.checkLatestVersion(ReleaseClass.STABLE, currentVersion = "0.1")
        }

        val malformed = checker("not-json", Platform.Windows(Arch.X86_64))
        assertFailsWith<UpdateCheckException> {
            malformed.checkLatestVersion(ReleaseClass.STABLE, currentVersion = "0.1")
        }
    }

    private fun checker(
        body: String,
        platform: Platform,
        status: HttpStatusCode = HttpStatusCode.OK,
    ): UpdateChecker {
        val client = HttpClient(MockEngine {
            respond(
                content = body,
                status = status,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })
        return UpdateChecker(
            client = client.asScopedHttpClient(),
            releasesUrl = "https://example.invalid/releases",
            platformProvider = { platform },
        )
    }
}
