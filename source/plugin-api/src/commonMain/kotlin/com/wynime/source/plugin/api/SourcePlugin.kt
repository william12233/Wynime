package com.wynime.source.plugin.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/**
 * Plugin API version policy.
 *
 * API 4 is additive over API 3: optional browse/catalog methods with default
 * implementations, the [SourcePluginMetadata.mature] flag, plugin capabilities,
 * cover transforms and the [SourcePluginException] failure type. Every changed
 * data type keeps its API 3 constructor, so a plugin compiled against API 3
 * loads and runs unchanged on an API 4 host.
 *
 * A host accepts a plugin when its declared `pluginApiVersion` is within
 * [MIN_SUPPORTED_VERSION]..[CURRENT_VERSION]. A plugin that uses API 4
 * features must declare 4, so older hosts reject it instead of loading it
 * without the matching host support (for example mature-content filtering).
 */
object SourcePluginApi {
    const val CURRENT_VERSION: Int = 4
    const val MIN_SUPPORTED_VERSION: Int = 3

    fun isCompatible(pluginApiVersion: Int): Boolean =
        pluginApiVersion in MIN_SUPPORTED_VERSION..CURRENT_VERSION
}

@Serializable
enum class SourcePluginCapability {
    /** The plugin provides home-page sections through [SourcePlugin.browseHome]. */
    @SerialName("browse")
    BROWSE,

    /** The plugin provides a category list and paged category browsing. */
    @SerialName("categories")
    CATEGORIES,
}

@Serializable
data class SourcePluginMetadata(
    val id: String,
    val displayName: String,
    val version: String,
    val website: String,
    val description: String = "",
    val iconUrl: String? = null,
    val pluginApiVersion: Int,
    val minHostVersion: String,
    val supportedPlatforms: Set<SourcePluginPlatform>,

    val defaultSubtitleLanguageIds: List<String> = listOf("zh-Hans"),

    /**
     * True when the source serves age-restricted content. The host only
     * surfaces mature plugins inside its mature mode and never registers them
     * for general search or source selection.
     */
    val mature: Boolean = false,
    val capabilities: Set<SourcePluginCapability> = emptySet(),
) {

    @Deprecated("Legacy Plugin API constructor", level = DeprecationLevel.WARNING)
    constructor(
        id: String,
        displayName: String,
        version: String,
        website: String,
        description: String = "",
        iconUrl: String? = null,
        pluginApiVersion: Int,
        minHostVersion: String,
        supportedPlatforms: Set<SourcePluginPlatform>,
        defaultSubtitleLanguageIds: List<String> = listOf("zh-Hans"),
    ) : this(
        id,
        displayName,
        version,
        website,
        description,
        iconUrl,
        pluginApiVersion,
        minHostVersion,
        supportedPlatforms,
        defaultSubtitleLanguageIds,
        mature = false,
        capabilities = emptySet(),
    )
}

@Serializable
enum class SourcePluginPlatform {
    @SerialName("android")
    ANDROID,
    @SerialName("desktop")
    DESKTOP,
    @SerialName("ios")
    IOS,
}

/**
 * How the host image pipeline must transform the bytes fetched from
 * [SourceSubject.coverUrl] before decoding them as an image. The plugin only
 * declares the transform; fetching, caching and decoding stay with the host.
 */
@Serializable
sealed interface SourceCoverTransform {

    /**
     * AES in CBC mode. [key] and [iv] are the site's public client parameters
     * as text; the host uses their UTF-8 bytes directly (key length selects
     * AES-128/192/256, [iv] must be 16 bytes).
     */
    @Serializable
    @SerialName("aes-cbc")
    data class AesCbc(
        val key: String,
        val iv: String,
        val padding: SourceCoverPadding = SourceCoverPadding.PKCS7,
    ) : SourceCoverTransform {
        init {
            require(key.encodeToByteArray().size in setOf(16, 24, 32)) {
                "AES key must be 16, 24 or 32 UTF-8 bytes"
            }
            require(iv.encodeToByteArray().size == 16) {
                "AES-CBC IV must be 16 UTF-8 bytes"
            }
        }
    }
}

@Serializable
enum class SourceCoverPadding {
    @SerialName("pkcs7")
    PKCS7,

    @SerialName("none")
    NONE,
}

@Serializable
data class SourceSubject(
    val id: String,
    val title: String,
    val alternativeTitles: List<String> = emptyList(),
    val detailUrl: String? = null,
    val coverUrl: String? = null,

    /** Transform the host must apply to the cover bytes, if any. */
    val coverTransform: SourceCoverTransform? = null,

    /** Cover width / height ratio declared by the source, when known. */
    val coverAspectRatio: Float? = null,

    /** Total episode count declared by the source, when known. */
    val episodeCount: Int? = null,
) {

    @Deprecated("Legacy Plugin API constructor", level = DeprecationLevel.WARNING)
    constructor(
        id: String,
        title: String,
        alternativeTitles: List<String> = emptyList(),
        detailUrl: String? = null,
        coverUrl: String? = null,
    ) : this(id, title, alternativeTitles, detailUrl, coverUrl, null, null, null)
}

@Serializable
data class SourceChannel(
    val id: String,
    val displayName: String,
)

@Serializable
data class SourceEpisode(
    val id: String,
    val displayName: String,
    val episodeSort: Float? = null,
    val episodeEp: String? = null,
    val playPageUrl: String? = null,
    val resourceId: String? = null,
)

@Serializable
data class SourceChannelEpisodes(
    val channel: SourceChannel,
    val episodes: List<SourceEpisode>,
)

@Serializable
data class SourceSubjectDetails(
    val subject: SourceSubject,
    val channels: List<SourceChannelEpisodes>,

    val description: String? = null,
    val tags: List<String> = emptyList(),
) {

    @Deprecated("Legacy Plugin API constructor", level = DeprecationLevel.WARNING)
    constructor(
        subject: SourceSubject,
        channels: List<SourceChannelEpisodes>,
    ) : this(subject, channels, null, emptyList())
}

/** A browsable category declared by a plugin with the categories capability. */
@Serializable
data class SourceCategory(
    val id: String,
    val displayName: String,
)

/**
 * One home-page section. When [categoryId] is set, the host can open the full
 * category list through [SourcePlugin.browse]; [nextCursor] continues this
 * section's own list when the plugin supports paging it directly.
 */
@Serializable
data class SourceBrowseSection(
    val id: String,
    val title: String,
    val items: List<SourceSubject> = emptyList(),
    val categoryId: String? = null,
    val nextCursor: String? = null,
)

@Serializable
data class SourceBrowseHome(
    val sections: List<SourceBrowseSection> = emptyList(),
)

/**
 * A paged category request. [cursor] is opaque to the host: it passes back
 * the [SourceBrowsePage.nextCursor] of the previous page unchanged, and uses
 * null for the first page. A null [categoryId] means the plugin's default
 * (all-content) list.
 */
@Serializable
data class SourceBrowseRequest(
    val categoryId: String? = null,
    val cursor: String? = null,
    val limit: Int = 30,
)

@Serializable
data class SourceBrowsePage(
    val items: List<SourceSubject> = emptyList(),

    /** Cursor for the next page, or null when the list is exhausted. */
    val nextCursor: String? = null,
)

@Serializable
enum class SourceTracePhase {
    DISCOVERY_START,
    SEARCH_REQUEST,
    SEARCH_RESPONSE,
    MATCH_RESULT,
    SUBJECT_RESOLVE,
    EPISODE_FETCH,
    EPISODE_MATCH,
    PLAY_RESOLVE,
    FINAL_MEDIA_CHECK,
    DOWNLOAD_RESOLVE,
    PLAYBACK_RESULT,
}

@Serializable
enum class SourceResultStatus {
    SUCCESS,
    SUBJECT_NO_MATCH,
    EPISODE_NO_MATCH,
    TIMEOUT,
    NETWORK_ERROR,
    HTTP_ERROR,
    BLOCKED_BY_CHALLENGE,
    AUTH_REQUIRED,
    PARSE_ERROR,
    RESOLVE_ERROR,
    MEDIA_UNREACHABLE,
    PLAYBACK_ERROR,
    PLUGIN_ERROR,
}

/**
 * Classified plugin failure. A plugin throws this (or a subclass) when it can
 * name why an operation failed; the host reads [status] to decide how to
 * surface the failure and whether a blind retry can help, instead of
 * flattening every plugin failure into [SourceResultStatus.RESOLVE_ERROR].
 *
 * The type lives in the plugin API and is provided by the host classloader,
 * so the host and the plugin see the same class. Plugins that never throw it
 * keep working: the host classifies their failures from the exception it
 * receives, as before. [status] must describe a failure, so
 * [SourceResultStatus.SUCCESS] is not a valid value; hosts treat it as
 * [SourceResultStatus.RESOLVE_ERROR].
 *
 * [httpStatusCode] carries the upstream HTTP status when [status] is
 * [SourceResultStatus.HTTP_ERROR] or [SourceResultStatus.AUTH_REQUIRED], so
 * the host can tell a retryable 5xx/408/425/429 apart from a permanent 4xx.
 */
open class SourcePluginException(
    val status: SourceResultStatus,
    message: String? = null,
    cause: Throwable? = null,
    val httpStatusCode: Int? = null,
) : Exception(message, cause)

@Serializable
data class SourceDiagnostics(
    val traceId: String,
    val provider: String,
    val entryPoint: String,
    val query: String? = null,
    val url: String? = null,
    val domain: String? = null,
    val statusCode: Int? = null,
    val contentType: String? = null,
    val redirectCount: Int? = null,
    val elapsedMillis: Long? = null,
    val responseCategory: SourceResultStatus,
    val userAgentProfile: String? = null,
    val refererPresent: Boolean? = null,
    val cookieNames: List<String> = emptyList(),
    val challengeDetected: String? = null,
    val parserResultCount: Int? = null,
    val matcherScore: Int? = null,
    val failureReason: String? = null,
)

@Serializable
data class SourceSearchRequest(
    val query: String,
    val limit: Int = 20,
    val traceId: String = "",
    val entryPoint: String = "search",
) {

    @Deprecated("Legacy Plugin API constructor", level = DeprecationLevel.WARNING)
    constructor(
        query: String,
        limit: Int = 20,
    ) : this(query, limit, "", "search")
}

@Serializable
data class SourceResolveRequest(
    val subjectId: String,
    val channelId: String,
    val episodeId: String,
    val episodeSort: Float? = null,
    val episodeEp: String? = null,

    val pluginId: String = "",
    val traceId: String = "",
    val entryPoint: String = "resolve",
) {

    @Deprecated("Legacy Plugin API constructor", level = DeprecationLevel.WARNING)
    constructor(
        subjectId: String,
        channelId: String,
        episodeId: String,
        episodeSort: Float? = null,
        episodeEp: String? = null,
        pluginId: String = "",
    ) : this(subjectId, channelId, episodeId, episodeSort, episodeEp, pluginId, "", "resolve")
}

@Serializable
data class SourceConnectionStatus(
    val state: SourceConnectionState,
    val message: String? = null,
)

@Serializable
enum class SourceConnectionState {
    CONNECTED,
    AUTH_REQUIRED,
    BLOCKED,
    FAILED,
}

@Serializable
data class SourceMediaIdentity(
    val pluginId: String,
    val subjectId: String,
    val channelId: String,
    val episodeId: String,
) {
    init {
        require(pluginId.isNotBlank()) { "pluginId must not be blank" }
        require(subjectId.isNotBlank()) { "subjectId must not be blank" }
        require(channelId.isNotBlank()) { "channelId must not be blank" }
        require(episodeId.isNotBlank()) { "episodeId must not be blank" }
    }

    fun asStableId(): String = buildString {
        appendComponent(pluginId)
        appendComponent(subjectId)
        appendComponent(channelId)
        appendComponent(episodeId)
    }

    private fun StringBuilder.appendComponent(value: String) {
        append(value.length).append(':').append(value)
    }
}

fun SourceResolveRequest.mediaIdentity(pluginId: String): SourceMediaIdentity = SourceMediaIdentity(
    pluginId = pluginId,
    subjectId = subjectId,
    channelId = channelId,
    episodeId = episodeId,
)

@Serializable
enum class ResolvedMediaFormat {
    HLS,
    MP4,
    WEB,
    UNKNOWN,
}

@Serializable
data class SourceMediaRequestContext(
    val headers: Map<String, String> = emptyMap(),
    val cookies: Map<String, String> = emptyMap(),
    val referrer: String? = null,
    val origin: String? = null,
) {
    fun toHeaders(): Map<String, String> = buildMap {
        putAll(headers)
        if (referrer != null && keys.none { it.equals("Referer", ignoreCase = true) }) {
            put("Referer", referrer)
        }
        if (origin != null && keys.none { it.equals("Origin", ignoreCase = true) }) {
            put("Origin", origin)
        }
        if (cookies.isNotEmpty() && keys.none { it.equals("Cookie", ignoreCase = true) }) {
            put("Cookie", cookies.entries.joinToString("; ") { (name, value) -> "$name=$value" })
        }
    }
}

@Serializable
data class ResolvedMedia(
    val stableIdentity: String,
    val url: String,
    val format: ResolvedMediaFormat,
    val headers: Map<String, String> = emptyMap(),
    val originalPageUrl: String? = null,
    val expiresAt: Instant? = null,
    val mimeType: String? = null,

    val requestContext: SourceMediaRequestContext = SourceMediaRequestContext(headers = headers),
) {
    init {
        require(stableIdentity.isNotBlank()) { "stableIdentity must not be blank" }
        require(url.isNotBlank()) { "url must not be blank" }
    }

    fun requestHeaders(): Map<String, String> = buildMap {
        putAll(headers)
        putAll(requestContext.toHeaders())
    }
}

interface SourcePluginContext {
    val pluginId: String
    val hostVersion: String
    val platform: SourcePluginPlatform
    val http: SourceHttpClient
    val logger: SourcePluginLogger
}

interface SourcePluginLogger {
    fun debug(message: String)
    fun info(message: String)
    fun warn(message: String, throwable: Throwable? = null)
    fun error(message: String, throwable: Throwable? = null)
}

interface SourceHttpClient {
    suspend fun execute(request: SourceHttpRequest): SourceHttpResponse
}

data class SourceHttpRequest(
    val method: String = "GET",
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val traceId: String = "",
    val entryPoint: String = "http",
) {

    @Deprecated("Legacy Plugin API constructor", level = DeprecationLevel.WARNING)
    constructor(
        method: String = "GET",
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
    ) : this(method, url, headers, body, "", "http")
}

data class SourceHttpResponse(
    val statusCode: Int,
    val finalUrl: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray = ByteArray(0),
    val elapsedMillis: Long? = null,
    val redirectCount: Int? = null,
    val contentType: String? = null,
) {

    @Deprecated("Legacy Plugin API constructor", level = DeprecationLevel.WARNING)
    constructor(
        statusCode: Int,
        finalUrl: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray = ByteArray(0),
    ) : this(statusCode, finalUrl, headers, body, null, null, null)

    fun bodyAsText(): String = body.decodeToString()
}

sealed interface SourceWebResourceMatch {
    data object Continue : SourceWebResourceMatch

    data object LoadPage : SourceWebResourceMatch

    data class Matched(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
    ) : SourceWebResourceMatch
}

interface SourcePluginEntryPoint {
    fun create(context: SourcePluginContext): SourcePlugin
}

interface SourcePlugin : AutoCloseable {
    val metadata: SourcePluginMetadata

    suspend fun checkConnection(): SourceConnectionStatus

    suspend fun search(request: SourceSearchRequest): List<SourceSubject>

    suspend fun getSubject(subjectId: String): SourceSubjectDetails

    suspend fun resolve(request: SourceResolveRequest): ResolvedMedia

    /**
     * Home-page sections for plugins declaring [SourcePluginCapability.BROWSE].
     * The default returns null, meaning the plugin has no browse home; plugins
     * compiled against API 3 inherit this default unchanged.
     */
    suspend fun browseHome(): SourceBrowseHome? = null

    /**
     * Categories for plugins declaring [SourcePluginCapability.CATEGORIES].
     * The default returns an empty list.
     */
    suspend fun listCategories(): List<SourceCategory> = emptyList()

    /**
     * One page of a category list. The default returns null, meaning paged
     * browsing is not supported.
     */
    suspend fun browse(request: SourceBrowseRequest): SourceBrowsePage? = null

    fun matchWebResource(url: String): SourceWebResourceMatch = SourceWebResourceMatch.Continue

    override fun close()
}
