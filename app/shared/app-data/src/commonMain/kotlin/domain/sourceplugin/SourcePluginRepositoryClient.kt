package com.wynime.app.domain.sourceplugin

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import io.ktor.http.Url
import com.wynime.source.plugin.api.SourceHttpClient
import com.wynime.source.plugin.api.SourceHttpRequest
import com.wynime.source.plugin.api.SourceHttpResponse
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn

/**
 * 插件索引/manifest/artifact 的抓取與驗證。
 *
 * 信任範圍以 [baseUrl] 為準：官方索引是寫死的 raw repo 路徑，第三方索引
 * 則以使用者確認加入的 https URL 為 base，manifest/artifact 必須同 host
 * 且在 base 路徑範圍內（官方 raw 另允許同 repo 的不可變 ref 路徑）。
 * redirect 後的 finalUrl 必須維持 https、同 host，官方 raw 還必須留在
 * 同一 owner/repo 路徑內，防止跳出信任範圍或 https 降級。
 */
class SourcePluginRepositoryClient(
    private val http: SourceHttpClient,
    private val baseUrl: String = SourcePluginRepositoryDefaults.rawBaseUrl,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = false
    },
    private val trustedKeys: List<TrustedIndexKey> = SourcePluginIndexTrust.officialTrustedKeys,
    private val signatureVerifier: IndexSignatureVerifier = PlatformIndexSignatureVerifier,
) {
    private val logger = logger<SourcePluginRepositoryClient>()

    /** 此 client 的索引來源 URL，供安裝記錄與商店顯示。 */
    val indexUrl: String = "${baseUrl.trimEnd('/')}/${SourcePluginRepositoryDefaults.indexPath}"

    val isOfficialIndex: Boolean = baseUrl.trimEnd('/') ==
        SourcePluginRepositoryDefaults.rawBaseUrl.trimEnd('/')

    suspend fun fetchIndex(): SourcePluginRepositoryIndex = fetchIndex(SourcePluginRepositoryCache()).index

    suspend fun fetchIndex(cache: SourcePluginRepositoryCache): SourcePluginIndexFetchResult {
        val response = get(
            SourcePluginRepositoryDefaults.indexPath,
            headers = cache.etag?.let { mapOf("If-None-Match" to it) }.orEmpty(),
            acceptedStatus = setOf(304) + (200..299).toSet(),
            maxBytes = SourcePluginLimits.MAX_INDEX_BYTES,
        )
        if (response.statusCode == 304) {
            val index = cache.index ?: throw SourcePluginRepositoryException(
                "Plugin repository returned 304 without a cached index",
            )
            // 快取沿用前重新驗證條目，避免舊版寫入的快取繞過現行檢查。
            validateIndex(index)
            return SourcePluginIndexFetchResult(
                index = index,
                etag = cache.etag,
                fromCache = true,
                trust = if (cache.signerFingerprint != null) {
                    IndexTrustResult.Verified(cache.signerKeyId ?: "cached", cache.signerFingerprint)
                } else {
                    IndexTrustResult.UnsignedDegraded("沿用未簽章快取索引")
                },
            )
        }
        val indexBytes = response.body
        val signature = fetchIndexSignature()
        val trust = evaluateIndexTrust(indexBytes, signature, trustedKeys, signatureVerifier)
        if (trust is IndexTrustResult.Rejected) {
            throw SourcePluginRepositoryException("Plugin index rejected: ${trust.reason}")
        }
        if (trust is IndexTrustResult.UnsignedDegraded) {
            logger.warn { "Plugin index $indexUrl is unsigned: ${trust.reason}" }
        }
        val index = parse<SourcePluginRepositoryIndex>(indexBytes.decodeToString())
        validateIndex(index)
        return SourcePluginIndexFetchResult(
            index = index,
            etag = response.headers.headerValue("ETag") ?: cache.etag,
            fromCache = false,
            trust = trust,
        )
    }

    private suspend fun fetchIndexSignature(): SourcePluginIndexSignature? {
        // 未設定公鑰時簽章檔不存在是預期狀態，抓取失敗降級為未簽章；
        // 已設定公鑰時 evaluateIndexTrust 會因缺失而拒絕。
        return try {
            val response = get(
                SourcePluginIndexTrust.SIGNATURE_PATH,
                acceptedStatus = setOf(404) + (200..299).toSet(),
                maxBytes = SourcePluginLimits.MAX_SIGNATURE_BYTES,
            )
            if (response.statusCode == 404) {
                null
            } else {
                parse<SourcePluginIndexSignature>(response.bodyAsText())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logger.warn(e) { "Failed to fetch plugin index signature for $indexUrl" }
            null
        }
    }

    private fun validateIndex(index: SourcePluginRepositoryIndex) {
        if (index.schemaVersion > SOURCE_PLUGIN_REPOSITORY_SCHEMA_VERSION) {
            throw UnsupportedSourcePluginException(
                "Plugin repository schema ${index.schemaVersion} requires a newer host",
            )
        }
        if (index.pluginApiVersion !in SUPPORTED_SOURCE_PLUGIN_APIS) {
            throw UnsupportedSourcePluginException(
                "Plugin repository plugin API ${index.pluginApiVersion} requires a newer host",
            )
        }
        val ids = HashSet<String>()
        for (entry in index.plugins) {
            require(entry.id.isSafePluginId()) { "Invalid plugin id in repository index: ${entry.id}" }
            require(ids.add(entry.id)) { "Duplicate plugin id in repository index: ${entry.id}" }
            require(entry.displayName.isNotBlank() &&
                entry.displayName.length <= SourcePluginLimits.MAX_DISPLAY_NAME_LENGTH) {
                "Plugin ${entry.id} display name is blank or too long"
            }
            require(isValidSourcePluginVersion(entry.version)) {
                "Plugin ${entry.id} has invalid version ${entry.version}"
            }
            entry.pluginApiVersion?.let { entryApi ->
                if (entryApi !in SUPPORTED_SOURCE_PLUGIN_APIS) {
                    throw UnsupportedSourcePluginException(
                        "Plugin ${entry.id} requires plugin API $entryApi",
                    )
                }
            }
            require(entry.platforms.isNotEmpty()) { "Plugin ${entry.id} has no supported platform" }
            require(entry.website.isHttpsUrl()) { "Plugin ${entry.id} website must use HTTPS" }
            entry.icon?.let { require(it.isHttpsUrl()) { "Plugin ${entry.id} icon must use HTTPS" } }
            require(entry.manifest.isRepositoryReference()) {
                "Manifest path must be relative and must not escape the repository"
            }
        }
    }

    suspend fun fetchManifest(entry: SourcePluginIndexEntry): SourcePluginManifest {
        if (entry.mature && entry == PreviewCatalog.entry) {
            return PreviewCatalog.manifest.also { validateSourcePluginManifest(it, entry) }
        }
        require(entry.id.isNotBlank()) { "Plugin id must not be blank" }
        require(entry.manifest.isRepositoryReference()) {
            "Manifest path must be relative and must not escape the repository"
        }
        val manifestReference = resolveUrl(entry.manifest)
        val manifest = parse<SourcePluginManifest>(
            get(manifestReference, maxBytes = SourcePluginLimits.MAX_MANIFEST_BYTES).bodyAsText(),
        ).withResolvedArtifactUrls(manifestReference)
        validateSourcePluginManifest(manifest, entry)
        manifest.artifacts.values.forEach { resolveUrl(it.url) }
        return manifest
    }

    suspend fun downloadArtifact(artifact: SourcePluginArtifact): ByteArray {
        artifact.sha256.requireSha256()
        val response = get(artifact.url, maxBytes = SourcePluginLimits.MAX_ARTIFACT_BYTES)
        return response.body
    }

    private suspend fun get(
        pathOrUrl: String,
        headers: Map<String, String> = emptyMap(),
        acceptedStatus: Set<Int> = (200..299).toSet(),
        maxBytes: Int,
    ): SourceHttpResponse {
        val requestUrl = resolveUrl(pathOrUrl)
        val response = http.execute(
            SourceHttpRequest(
                method = "GET",
                url = requestUrl,
                headers = mapOf("Accept" to "application/json, application/octet-stream") + headers,
            ),
        )
        if (response.statusCode !in acceptedStatus) {
            throw SourcePluginRepositoryException(
                "Plugin repository request failed with HTTP ${response.statusCode}",
            )
        }
        require(response.body.size <= maxBytes) {
            "Plugin repository document exceeds $maxBytes bytes: $requestUrl"
        }
        validateFinalUrl(requestUrl, response.finalUrl)
        return response
    }

    /** redirect 不得降級 https、不得跳出請求 host；官方 raw 還須留在同一 repo。 */
    private fun validateFinalUrl(requestUrl: String, finalUrl: String) {
        if (finalUrl.isBlank() || finalUrl == requestUrl) return
        val requested = Url(requestUrl)
        val final = runCatching { Url(finalUrl) }.getOrElse {
            throw SourcePluginRepositoryException("Plugin repository redirected to an invalid URL")
        }
        require(final.protocol.name == "https") {
            "Plugin repository redirect downgraded from HTTPS: $finalUrl"
        }
        require(final.host == requested.host) {
            "Plugin repository redirect left the trusted host: $finalUrl"
        }
        if (final.host == "raw.githubusercontent.com") {
            val repoPrefix = "/${SourcePluginRepositoryDefaults.owner}/" +
                "${SourcePluginRepositoryDefaults.repository}/"
            require(final.encodedPath.startsWith(repoPrefix)) {
                "Plugin repository redirect left the official repository: $finalUrl"
            }
        }
    }

    private inline fun <reified T> parse(text: String): T = try {
        json.decodeFromString<T>(text)
    } catch (e: SerializationException) {
        throw SourcePluginRepositoryException("Invalid plugin repository document", e)
    }

    private fun resolveUrl(pathOrUrl: String): String {
        if (pathOrUrl.contains("://")) {
            val url = runCatching { Url(pathOrUrl) }.getOrElse {
                throw SourcePluginRepositoryException("Invalid repository URL", it)
            }
            val baseUrlObject = Url(baseUrl)
            require(url.protocol.name == "https") {
                "Repository URLs must use HTTPS"
            }
            require(url.host == baseUrlObject.host) {
                "Repository URL host is outside the configured repository"
            }
            val configuredPath = baseUrlObject.encodedPath.trimEnd('/')
            val requestedPath = url.encodedPath
            val immutableRepositoryPath = "/${SourcePluginRepositoryDefaults.owner}/" +
                "${SourcePluginRepositoryDefaults.repository}/"
            require(
                configuredPath.isEmpty() ||
                    requestedPath == configuredPath ||
                    requestedPath.startsWith("$configuredPath/") ||
                    (isOfficialIndex && url.host == "raw.githubusercontent.com" &&
                        requestedPath.startsWith(immutableRepositoryPath)),
            ) {
                "Repository URL path is outside the configured repository"
            }
            return url.toString()
        }
        require(pathOrUrl.isSafeRepositoryPath()) {
            "Repository path must be relative and must not escape the repository"
        }
        return "${baseUrl.trimEnd('/')}/${pathOrUrl.trimStart('/')}"
    }

    private fun SourcePluginManifest.withResolvedArtifactUrls(manifestUrl: String): SourcePluginManifest {
        // 相對 artifact 路徑以 manifest 所在目錄的上層（索引根）解析：
        // 官方佈局為 <root>/manifests/x.json + artifacts/y.jar。
        val manifestDir = manifestUrl.substringBeforeLast('/', manifestUrl)
        val repositoryRoot = manifestDir.substringBeforeLast('/', manifestDir) + "/"
        return copy(
            artifacts = artifacts.mapValues { (_, artifact) ->
                if (artifact.url.contains("://")) {
                    artifact
                } else {
                    artifact.copy(url = "$repositoryRoot${artifact.url.trimStart('/')}")
                }
            },
        )
    }

    private fun String.isRepositoryReference(): Boolean =
        if (contains("://")) {
            runCatching { Url(this) }.getOrNull()?.let { url ->
                url.protocol.name == "https" && url.host == Url(baseUrl).host &&
                    runCatching { resolveUrl(this) }.isSuccess
            } == true
        } else {
            isSafeRepositoryPath()
        }
}

data class SourcePluginIndexFetchResult(
    val index: SourcePluginRepositoryIndex,
    val etag: String?,
    val fromCache: Boolean,
    val trust: IndexTrustResult = IndexTrustResult.UnsignedDegraded("未評估簽章"),
)

private fun Map<String, String>.headerValue(name: String): String? = entries
    .firstOrNull { it.key.equals(name, ignoreCase = true) }
    ?.value

private fun String.isSafeRepositoryPath(): Boolean {
    if (isBlank() || startsWith('/') || startsWith('\\') || contains(':')) return false
    return split('/', '\\').none { it == ".." || it == "." || it.isBlank() }
}

private fun String.isSafePluginId(): Boolean = matches(Regex("[a-z0-9][a-z0-9._-]{1,63}"))

private fun String.requireSha256() {
    require(matches(Regex("[0-9a-fA-F]{64}"))) { "Invalid SHA-256 value" }
}
