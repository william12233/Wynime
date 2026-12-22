package com.wynime.app.domain.sourceplugin

import java.io.File
import java.io.FileOutputStream
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import com.wynime.app.data.persistent.MemoryDataStore
import com.wynime.app.domain.foundation.DefaultHttpClientProvider
import com.wynime.app.domain.settings.NoProxyProvider
import com.wynime.app.platform.Context
import com.wynime.source.plugin.api.SourceHttpClient
import com.wynime.source.plugin.api.SourceHttpRequest
import com.wynime.source.plugin.api.SourceHttpResponse
import com.wynime.source.plugin.api.SourcePluginPlatform
import com.wynime.source.plugin.api.SourcePluginContext
import com.wynime.source.plugin.api.SourcePluginLogger
import com.wynime.utils.io.SystemPaths
import com.wynime.utils.io.absolutePath
import com.wynime.utils.io.createTempDirectory
import com.wynime.utils.io.deleteRecursively
import com.wynime.utils.io.exists
import com.wynime.utils.io.inSystem
import com.wynime.utils.io.resolve
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertSame

class SourcePluginInstallerTest {
    private val root = SystemPaths.createTempDirectory("source-plugin-installer-test")

    @AfterTest
    fun cleanup() {
        preparePluginPackageForDeletion(root)
        root.deleteRecursively()
    }

    @Test
    fun `install stages, verifies, loads, and records a real desktop jar`() = runTest {
        val artifact = createFixtureArtifact()
        val entry = fixtureEntry("1.0.0")
        val repository = InstalledSourcePluginRepository(MemoryDataStore(InstalledSourcePlugins.Empty))
        val installer = createInstaller(repository, entry, artifact)
        var validated = false

        val installed = installer.install(entry, validateLoaded = { candidate ->
            validated = true
            assertTrue(File(candidate.artifactPath).isFile)
            val loaded = createSourcePluginLoader(object : Context() {}).load(
                artifact = Path(candidate.artifactPath).inSystem,
                entryClass = candidate.manifest.entryClass,
                context = fixtureContext(),
            )
            try {
                assertEquals("fixture", loaded.plugin.metadata.id)
            } finally {
                loaded.close()
            }
        })

        assertTrue(validated)
        assertEquals("fixture", repository.snapshot().plugins.single().id)
        assertEquals(installed.version, repository.snapshot().plugins.single().version)
        assertTrue(File(installed.artifactPath).isFile)
        assertTrue(root.resolve("installed").resolve("fixture").exists())
        assertTrue(File(root.resolve("staging").absolutePath).listFiles().orEmpty().isEmpty())

        installer.uninstall("fixture")
        assertTrue(repository.snapshot().plugins.isEmpty())
        assertFalse(root.resolve("installed").resolve("fixture").resolve("1.0.0").exists())
    }

    @Test
    fun `search waits for the initial plugin load and reloads keep unchanged sources`() = runTest {
        val artifact = createFixtureArtifact()
        val entry = fixtureEntry("1.0.0")
        val repository = InstalledSourcePluginRepository(MemoryDataStore(InstalledSourcePlugins.Empty))
        val installer = createInstaller(repository, entry, artifact)
        installer.install(entry)
        val registry = SourcePluginRegistry(
            installedRepository = repository,
            installer = installer,
            loader = createSourcePluginLoader(object : Context() {}),
            contextFactory = SourcePluginContextFactory(
                DefaultHttpClientProvider(NoProxyProvider, backgroundScope),
                platform = SourcePluginPlatform.DESKTOP,
            ),
        )
        try {
            val waiting = async { registry.mediaSources.first() }
            runCurrent()
            assertFalse(waiting.isCompleted)

            registry.loadInstalled()
            val source = waiting.await().single()
            assertEquals("fixture", source.mediaSourceId)
            registry.loadInstalled()
            assertSame(source, registry.mediaSources.first().single())

            registry.setEnabled("fixture", enabled = false)
            assertTrue(registry.mediaSources.first().isEmpty())
        } finally {
            registry.close()
        }
    }

    @Test
    fun `hash failure removes staging and never records a plugin`() = runTest {
        val artifact = createFixtureArtifact()
        val entry = fixtureEntry("1.0.0")
        val repository = InstalledSourcePluginRepository(MemoryDataStore(InstalledSourcePlugins.Empty))
        val installer = createInstaller(repository, entry, artifact, manifestSha256 = "0".repeat(64))

        assertFailsWith<IllegalStateException> { installer.install(entry) }

        assertTrue(repository.snapshot().plugins.isEmpty())
        assertFalse(root.resolve("installed").resolve("fixture").exists())
        assertTrue(File(root.resolve("staging").absolutePath).listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `same-version failed validation is repaired from a fresh artifact`() = runTest {
        val artifact = createFixtureArtifact()
        val entry = fixtureEntry("1.0.0")
        val repository = InstalledSourcePluginRepository(MemoryDataStore(InstalledSourcePlugins.Empty))
        val first = createInstaller(repository, entry, artifact).install(entry)
        var validationCalls = 0

        val repaired = createInstaller(repository, entry, artifact).install(entry, validateLoaded = { candidate ->
            validationCalls++
            if (validationCalls == 1) {
                assertEquals(first.artifactPath, candidate.artifactPath)
                error("fixture load validation failed")
            }
            assertTrue(candidate.artifactPath.contains("staging"))
        })

        assertEquals(2, validationCalls)
        assertEquals("1.0.0", repaired.version)
        assertTrue(File(repaired.artifactPath).isFile)
        assertTrue(File(root.resolve("staging").absolutePath).listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `failed update preserves the previous installed version`() = runTest {
        val artifact = createFixtureArtifact()
        val repository = InstalledSourcePluginRepository(MemoryDataStore(InstalledSourcePlugins.Empty))
        val first = fixtureEntry("1.0.0")
        val firstInstaller = createInstaller(repository, first, artifact)
        val previous = firstInstaller.install(first)
        val update = fixtureEntry("1.0.1")
        val updateInstaller = createInstaller(repository, update, artifact)

        assertFailsWith<IllegalStateException> {
            updateInstaller.install(update, validateLoaded = { error("fixture load validation failed") })
        }

        val current = repository.snapshot().plugins.single()
        assertEquals("1.0.0", current.version)
        assertTrue(File(previous.artifactPath).isFile)
        assertFalse(root.resolve("installed").resolve("fixture").resolve("1.0.1").exists())
        assertTrue(File(root.resolve("staging").absolutePath).listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `bundled ABI upgrade works offline and preserves disabled state`() = runTest {
        val artifact = createFixtureArtifact()
        val entry = fixtureEntry("1.0.0")
        val repository = InstalledSourcePluginRepository(MemoryDataStore(InstalledSourcePlugins.Empty))
        val installer = createInstaller(repository, entry, artifact)
        val previous = installer.install(entry)
        repository.upsert(previous.copy(enabled = false, manifest = previous.manifest.copy(pluginApiVersion = 2)))
        val manifest = previous.manifest.copy(version = "1.0.1")
        val installed = installer.installBundled(manifest, { artifact }) { candidate ->
            val loaded = createSourcePluginLoader(object : Context() {}).load(
                Path(candidate.artifactPath).inSystem, candidate.manifest.entryClass, fixtureContext(),
            )
            loaded.close()
        }
        assertFalse(installed.enabled)
        assertEquals(3, repository.snapshot().plugins.single().manifest.pluginApiVersion)
        assertTrue(File(installed.artifactPath).isFile)
        assertTrue(File(previous.artifactPath).isFile)
    }

    @Test
    fun `corrupt bundled upgrade retains the old installation for retry`() = runTest {
        val artifact = createFixtureArtifact()
        val entry = fixtureEntry("1.0.0")
        val repository = InstalledSourcePluginRepository(MemoryDataStore(InstalledSourcePlugins.Empty))
        val installer = createInstaller(repository, entry, artifact)
        val previous = installer.install(entry)
        val old = previous.copy(manifest = previous.manifest.copy(pluginApiVersion = 2))
        repository.upsert(old)
        val manifest = previous.manifest.copy(version = "1.0.1")
        assertFailsWith<IllegalStateException> {
            installer.installBundled(manifest, { byteArrayOf(1, 2, 3) })
        }
        assertEquals(old, repository.snapshot().plugins.single())
        assertTrue(File(previous.artifactPath).readBytes().contentEquals(artifact))
        val installed = installer.installBundled(manifest, { artifact })
        assertEquals("1.0.1", installed.version)
    }

    @Test
    fun `bundled candidate load failure preserves the old ABI and files`() = runTest {
        val artifact = createFixtureArtifact()
        val entry = fixtureEntry("1.0.0")
        val repository = InstalledSourcePluginRepository(MemoryDataStore(InstalledSourcePlugins.Empty))
        val installer = createInstaller(repository, entry, artifact)
        val previous = installer.install(entry)
        val old = previous.copy(manifest = previous.manifest.copy(pluginApiVersion = 2))
        repository.upsert(old)
        assertFailsWith<LinkageError> {
            installer.installBundled(previous.manifest.copy(version = "1.0.1"), { artifact }) {
                throw LinkageError("incompatible entry point")
            }
        }
        assertEquals(old, repository.snapshot().plugins.single())
        assertTrue(File(previous.artifactPath).readBytes().contentEquals(artifact))
        assertFalse(root.resolve("installed").resolve("fixture").resolve("1.0.1").exists())
    }

    @Test
    fun previewArtifactsMatchManifestAndDesktopLoads() = runTest {
        val rootDir = generateSequence(File(".").canonicalFile) { it.parentFile }
            .first { it.resolve("source/plugins/artifacts").isDirectory }
        val artifacts = rootDir.resolve("source/plugins/artifacts")
        val manifest = PreviewCatalog.manifest
        for ((platform, artifact) in manifest.artifacts) {
            val suffix = if (platform == SourcePluginPlatform.ANDROID) "-android" else ""
            val jar = artifacts.resolve("source-${manifest.id}$suffix.jar")
            val payload = jar.readBytes()
            assertEquals(artifact.sha256, sha256Hex(payload))
            val http = FakeSourceHttpClient(mapOf(
                artifact.url to ArrayDeque(listOf(SourceHttpResponse(200, artifact.url, body = payload))),
            ))
            val store = SourcePluginInstaller(
                repositoryClient = SourcePluginRepositoryClient(http),
                installedRepository = InstalledSourcePluginRepository(MemoryDataStore(InstalledSourcePlugins.Empty)),
                storage = SourcePluginStorage(root),
                platform = platform,
                hostVersion = "3.0.4",
            )
            val downloaded = store.install(PreviewCatalog.entry)
            assertTrue(downloaded.manifest.mature)
            assertEquals(artifact.sha256, sha256Hex(File(downloaded.artifactPath).readBytes()))
            store.uninstall(downloaded.id)
        }
        val bytes = artifacts.resolve("source-${manifest.id}.jar").readBytes()
        val repo = InstalledSourcePluginRepository(MemoryDataStore(InstalledSourcePlugins.Empty))
        val installer = createInstaller(repo, fixtureEntry("1.0.0"), bytes)
        val installed = installer.installBundled(manifest, { bytes }) { candidate ->
            val loaded = createSourcePluginLoader(object : Context() {}).load(
                Path(candidate.artifactPath).inSystem, candidate.manifest.entryClass, fixtureContext(manifest.id),
            )
            try {
                assertTrue(loaded.plugin.metadata.mature)
                assertEquals(manifest.pluginApiVersion, loaded.plugin.metadata.pluginApiVersion)
                assertTrue(loaded.plugin.listCategories().isNotEmpty())
            } finally {
                loaded.close()
            }
        }
        assertTrue(File(installed.artifactPath).isFile)
        installer.uninstall(installed.id)
        assertFalse(File(installed.artifactPath).exists())
    }

    @Test
    fun `tampered installed artifact is refused at load`() = runTest {
        val artifact = createFixtureArtifact()
        val entry = fixtureEntry("1.0.0")
        val repository = InstalledSourcePluginRepository(MemoryDataStore(InstalledSourcePlugins.Empty))
        val installer = createInstaller(repository, entry, artifact)
        val installed = installer.install(entry)

        val file = File(installed.artifactPath)
        file.setWritable(true, false)
        file.appendBytes(byteArrayOf(0x7f))

        val registry = SourcePluginRegistry(
            installedRepository = repository,
            installer = installer,
            loader = createSourcePluginLoader(object : Context() {}),
            contextFactory = SourcePluginContextFactory(
                DefaultHttpClientProvider(NoProxyProvider, backgroundScope),
                platform = SourcePluginPlatform.DESKTOP,
            ),
        )
        try {
            registry.loadInstalled()
            val state = registry.states.value.single()
            assertTrue(state.errorMessage?.contains("SHA-256") == true)
            assertTrue(registry.mediaSources.first().isEmpty())
        } finally {
            registry.close()
        }
    }

    private fun createInstaller(
        repository: InstalledSourcePluginRepository,
        entry: SourcePluginIndexEntry,
        artifact: ByteArray,
        manifestSha256: String = sha256Hex(artifact),
    ): SourcePluginInstaller {
        val http = FakeSourceHttpClient(
            mapOf(
                "https://repo.example/manifests/fixture.json" to ArrayDeque(
                    listOf(response(manifestJson(entry, manifestSha256))),
                ),
                "https://repo.example/artifacts/fixture.jar" to ArrayDeque(
                    listOf(SourceHttpResponse(200, "https://repo.example/artifacts/fixture.jar", body = artifact)),
                ),
            ),
        )
        return SourcePluginInstaller(
            repositoryClient = SourcePluginRepositoryClient(http, baseUrl = "https://repo.example"),
            installedRepository = repository,
            storage = SourcePluginStorage(root),
            platform = SourcePluginPlatform.DESKTOP,
            hostVersion = "3.0.4",
        )
    }

    private fun fixtureEntry(version: String) =
        SourcePluginIndexEntry(
            id = "fixture",
            displayName = "Fixture plugin",
            version = version,
            website = "https://fixture.invalid",
            platforms = setOf(SourcePluginPlatform.DESKTOP),
            manifest = "manifests/fixture.json",
        )

    private fun manifestJson(entry: SourcePluginIndexEntry, artifactSha256: String): String =
        """
        {
          "id":"${entry.id}","name":"Fixture plugin","version":"${entry.version}",
          "pluginApiVersion":3,"minHostVersion":"1.0.0",
          "entryClass":"fixture.sourceplugin.LoaderFixtureEntryPoint",
          "website":"https://fixture.invalid","platforms":["desktop"],
          "artifacts":{"desktop":{"url":"artifacts/fixture.jar","sha256":"$artifactSha256","format":"jar"}}
        }
        """.trimIndent().replace("\n", "")

    private fun response(body: String) = SourceHttpResponse(
        statusCode = 200,
        finalUrl = "https://repo.example/manifests/fixture.json",
        body = body.encodeToByteArray(),
    )

    private fun createFixtureArtifact(): ByteArray {
        val artifact = root.resolve("fixture.jar")
        JarOutputStream(FileOutputStream(File(artifact.absolutePath))).use { output ->
            listOf(
                "fixture/sourceplugin/LoaderFixtureEntryPoint.class",
                "fixture/sourceplugin/LoaderFixturePlugin.class",
            ).forEach { resource ->
                output.putNextEntry(JarEntry(resource))
                javaClass.classLoader.getResourceAsStream(resource).use { input ->
                    checkNotNull(input) { "Missing test fixture class $resource" }.copyTo(output)
                }
                output.closeEntry()
            }
        }
        return File(artifact.absolutePath).readBytes()
    }

    private fun fixtureContext(id: String = "fixture") = object : SourcePluginContext {
        override val pluginId = id
        override val hostVersion = "3.0.4"
        override val platform = SourcePluginPlatform.DESKTOP
        override val http: SourceHttpClient = object : SourceHttpClient {
            override suspend fun execute(request: SourceHttpRequest): SourceHttpResponse =
                error("HTTP is not used by the installer fixture")
        }
        override val logger: SourcePluginLogger = object : SourcePluginLogger {
            override fun debug(message: String) = Unit
            override fun info(message: String) = Unit
            override fun warn(message: String, throwable: Throwable?) = Unit
            override fun error(message: String, throwable: Throwable?) = Unit
        }
    }

    private class FakeSourceHttpClient(
        responses: Map<String, ArrayDeque<SourceHttpResponse>>,
    ) : SourceHttpClient {
        private val responses = responses.toMutableMap()

        override suspend fun execute(request: SourceHttpRequest): SourceHttpResponse =
            responses[request.url]?.removeFirstOrNull()
                ?: error("No fake response for ${request.url}")
    }
}
