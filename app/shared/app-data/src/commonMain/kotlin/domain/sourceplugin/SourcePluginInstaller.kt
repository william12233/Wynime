package com.wynime.app.domain.sourceplugin

import kotlinx.coroutines.CancellationException
import kotlinx.io.files.Path
import com.wynime.source.plugin.api.SourcePluginPlatform
import com.wynime.utils.io.SystemPath
import com.wynime.utils.io.createDirectories
import com.wynime.utils.io.deleteRecursively
import com.wynime.utils.io.exists
import com.wynime.utils.io.inSystem
import com.wynime.utils.io.isRegularFile
import com.wynime.utils.io.readBytes
import com.wynime.utils.io.absolutePath
import com.wynime.utils.io.resolve
import com.wynime.utils.io.writeBytes
import com.wynime.utils.logging.info
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn

class SourcePluginInstaller(
    private val repositoryClient: SourcePluginRepositoryClient,
    private val installedRepository: InstalledSourcePluginRepository,
    private val storage: SourcePluginStorage,
    private val platform: SourcePluginPlatform,
    private val hostVersion: String,
) {
    private val logger = logger<SourcePluginInstaller>()

    suspend fun install(
        entry: SourcePluginIndexEntry,
        validateLoaded: suspend (InstalledSourcePlugin) -> Unit = {},
        signerFingerprint: String? = null,
        client: SourcePluginRepositoryClient = repositoryClient,
    ): InstalledSourcePlugin {
        val manifest = client.fetchManifest(entry)
        return installManifest(
            manifest,
            { artifact -> client.downloadArtifact(artifact) },
            validateLoaded,
            signerFingerprint = signerFingerprint,
            sourceIndexUrl = client.indexUrl,
        )
    }

    suspend fun installBundled(
        manifest: SourcePluginManifest,
        readArtifact: suspend (SourcePluginArtifact) -> ByteArray,
        validateLoaded: suspend (InstalledSourcePlugin) -> Unit = {},
    ): InstalledSourcePlugin = installManifest(
        manifest, readArtifact, validateLoaded,
        signerFingerprint = null,
        sourceIndexUrl = LOCAL_IMPORT_SOURCE,
    )

    private suspend fun installManifest(
        manifest: SourcePluginManifest,
        readArtifact: suspend (SourcePluginArtifact) -> ByteArray,
        validateLoaded: suspend (InstalledSourcePlugin) -> Unit,
        signerFingerprint: String?,
        sourceIndexUrl: String?,
    ): InstalledSourcePlugin {
        validateManifest(manifest)
        val artifact = manifest.artifacts[platform]
            ?: throw UnsupportedSourcePluginException("Plugin ${manifest.id} has no $platform artifact")

        val existing = installedRepository.snapshot().plugins.firstOrNull { it.id == manifest.id }
        require(existing == null || existing.manifest.mature == manifest.mature)
        if (existing != null && compareSourcePluginVersions(manifest.version, existing.version) < 0) {
            throw SourcePluginRepositoryException(
                "Plugin ${manifest.id} ${manifest.version} is older than installed " +
                    "${existing.version}; downgrade is not allowed",
            )
        }
        val existingArtifact = existing?.manifest?.artifacts?.get(platform)
        if (existing != null && existing.version == manifest.version &&
            existingArtifact != null && existingArtifact.sha256.lowercase() != artifact.sha256.lowercase()
        ) {
            throw SourcePluginRepositoryException(
                "Plugin ${manifest.id} version ${manifest.version} is already installed with a different artifact",
            )
        }
        val reusable = existing?.takeIf {
            it.version == manifest.version &&
                it.artifactPath.isUsableArtifact() &&
                it.hasIntactArtifact(artifact) &&
                it.manifest.artifacts[platform]?.sha256.equals(artifact.sha256, ignoreCase = true) &&
                it.manifest.artifacts[platform]?.format == artifact.format
        }
        if (reusable != null) {
            try {
                validateLoaded(reusable)
                return reusable
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logger.warn(e) {
                    "Installed source plugin ${reusable.id} ${reusable.version} failed validation; reinstalling"
                }
            }
        }

        val storage = this.storage.forManifest(manifest)
        storage.ensureRootDirectories()
        val staging = storage.newStagingDirectory(manifest.id, manifest.version)
        var committed: SystemPath? = null
        try {
            staging.createDirectories()
            val archiveBytes = readArtifact(artifact)
            require(archiveBytes.size <= SourcePluginLimits.MAX_ARTIFACT_BYTES) {
                "Plugin ${manifest.id} artifact exceeds ${SourcePluginLimits.MAX_ARTIFACT_BYTES} bytes"
            }
            val expectedHash = artifact.sha256.lowercase()
            require(expectedHash.matches(HEX_SHA256)) { "Invalid SHA-256 for ${manifest.id}" }
            check(sha256Hex(archiveBytes).equals(expectedHash, ignoreCase = true)) {
                "SHA-256 mismatch for plugin ${manifest.id}"
            }

            val archive = staging.resolve("artifact.${artifact.format.name.lowercase()}")
            archive.writeBytes(archiveBytes)
            val extracted = extractSourcePluginPackage(
                archive = archive,
                format = artifact.format,
                destination = staging.resolve("package"),
            )
            check(extracted.exists() && extracted.isRegularFile()) {
                "Plugin ${manifest.id} package did not contain a loadable artifact"
            }

            val staged = InstalledSourcePlugin(
                id = manifest.id,
                version = manifest.version,
                manifest = manifest,
                artifactPath = extracted.absolutePath,
                enabled = existing?.enabled ?: true,
                signerFingerprint = signerFingerprint,
                sourceIndexUrl = sourceIndexUrl,
                artifactSha256 = sha256Hex(extracted.readBytes()),
            )
            validateLoaded(staged)

            committed = storage.commit(staging, manifest.id, manifest.version)
            val installed = staged.copy(
                artifactPath = extractedPathAfterCommit(extracted, staging, committed),
            )
            installedRepository.upsert(installed)
            if (existing != null && existing.version != installed.version) {
                logger.info {
                    "Activated source plugin ${installed.id} ${installed.version}; " +
                        "retaining ${existing.version} for rollback"
                }
            }
            return installed
        } catch (e: CancellationException) {
            committed?.let {
                if (it.exists()) it.deleteRecursively()
            }
            storage.deleteStaging(staging)
            throw e
        } catch (e: Throwable) {
            committed?.let {
                if (it.exists()) it.deleteRecursively()
            }
            storage.deleteStaging(staging)
            throw e
        }
    }

    suspend fun uninstall(pluginId: String) {
        val installed = installedRepository.snapshot().plugins.firstOrNull { it.id == pluginId } ?: return

        storage.forManifest(installed.manifest).deleteInstalled(installed)
        installedRepository.remove(pluginId)
    }

    private fun validateManifest(manifest: SourcePluginManifest) {
        validateSourcePluginManifest(manifest)
        SourcePluginCompatibilityResolver.requireCompatible(manifest, platform, hostVersion)
    }

    /** 重用已安裝套件前重算載入檔 hash，與安裝記錄（或 jar 的 manifest hash）比對。 */
    private fun InstalledSourcePlugin.hasIntactArtifact(artifact: SourcePluginArtifact): Boolean {
        val expected = artifactSha256
            ?: artifact.sha256.takeIf { artifact.format == SourcePluginArtifactFormat.JAR }
            ?: return false
        return runCatching {
            sha256Hex(Path(artifactPath).inSystem.readBytes()).equals(expected, ignoreCase = true)
        }.getOrDefault(false)
    }

    private fun extractedPathAfterCommit(
        extracted: SystemPath,
        staging: SystemPath,
        committed: SystemPath,
    ): String {
        val prefix = staging.absolutePath.trimEnd('\\', '/')
        val extractedPath = extracted.absolutePath
        require(extractedPath.startsWith(prefix)) { "Extracted artifact escaped staging directory" }
        return committed.resolve(extractedPath.removePrefix(prefix).trimStart('\\', '/')).absolutePath
    }

    private fun String.isUsableArtifact(): Boolean = isNotBlank() && runCatching {
        val path = Path(this).inSystem
        path.exists() && path.isRegularFile()
    }.getOrDefault(false)

    companion object {
        const val LOCAL_IMPORT_SOURCE = "local-import"
        private val HEX_SHA256 = Regex("[0-9a-fA-F]{64}")
    }
}
