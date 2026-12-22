package tw.wynime.sources.huangguo

import com.wynime.source.plugin.api.ResolvedMedia
import com.wynime.source.plugin.api.ResolvedMediaFormat
import com.wynime.source.plugin.api.SourceBrowseHome
import com.wynime.source.plugin.api.SourceBrowsePage
import com.wynime.source.plugin.api.SourceBrowseRequest
import com.wynime.source.plugin.api.SourceBrowseSection
import com.wynime.source.plugin.api.SourceCategory
import com.wynime.source.plugin.api.SourceChannel
import com.wynime.source.plugin.api.SourceChannelEpisodes
import com.wynime.source.plugin.api.SourceConnectionState
import com.wynime.source.plugin.api.SourceConnectionStatus
import com.wynime.source.plugin.api.SourceCoverTransform
import com.wynime.source.plugin.api.SourceEpisode
import com.wynime.source.plugin.api.SourceHttpRequest
import com.wynime.source.plugin.api.SourceMediaRequestContext
import com.wynime.source.plugin.api.SourcePlugin
import com.wynime.source.plugin.api.SourcePluginCapability
import com.wynime.source.plugin.api.SourcePluginContext
import com.wynime.source.plugin.api.SourcePluginEntryPoint
import com.wynime.source.plugin.api.SourcePluginException
import com.wynime.source.plugin.api.SourcePluginMetadata
import com.wynime.source.plugin.api.SourcePluginPlatform
import com.wynime.source.plugin.api.SourceResolveRequest
import com.wynime.source.plugin.api.SourceResultStatus
import com.wynime.source.plugin.api.SourceSearchRequest
import com.wynime.source.plugin.api.SourceSubject
import com.wynime.source.plugin.api.SourceSubjectDetails
import com.wynime.source.plugin.api.SourceWebResourceMatch
import com.wynime.source.plugin.api.mediaIdentity
import java.net.URLEncoder
import kotlin.coroutines.cancellation.CancellationException
import tw.wynime.sources.shared.SourceSiteException
import tw.wynime.sources.shared.cleanText
import tw.wynime.sources.shared.conservativeMediaExpiry
import tw.wynime.sources.shared.isHttpUrl
import tw.wynime.sources.shared.mediaFormat
import tw.wynime.sources.shared.sourceHttpErrorStatus

class HuangguoEntryPoint : SourcePluginEntryPoint {
    override fun create(context: SourcePluginContext): SourcePlugin = HuangguoPlugin(context)
}

/**
 * Huangguo （黃果） short-drama source, backed by the site's public JSON API on
 * the main host. Mirror-host discovery is not implemented; every request goes
 * to [ROOT_URL]. Cover images are AES-128-CBC encrypted by the site and are
 * declared through [SourceCoverTransform] for the host image pipeline.
 */
internal class HuangguoPlugin(
    private val context: SourcePluginContext,
) : SourcePlugin {
    override val metadata = SourcePluginMetadata(
        id = "huangguo",
        displayName = "黃果",
        version = PLUGIN_VERSION,
        website = ROOT_URL,
        description = "黃果 AI 短劇與漫劇來源",
        iconUrl = "$ROOT_URL/favicon.ico",
        pluginApiVersion = 4,
        minHostVersion = "0.1.3",
        supportedPlatforms = setOf(SourcePluginPlatform.DESKTOP, SourcePluginPlatform.ANDROID),
        mature = true,
        capabilities = setOf(SourcePluginCapability.BROWSE, SourcePluginCapability.CATEGORIES),
    )

    override suspend fun checkConnection(): SourceConnectionStatus = try {
        requestJson("/api/videos?page=1&size=1")
        SourceConnectionStatus(SourceConnectionState.CONNECTED)
    } catch (error: SourcePluginException) {
        SourceConnectionStatus(
            when (error.status) {
                SourceResultStatus.AUTH_REQUIRED -> SourceConnectionState.AUTH_REQUIRED
                SourceResultStatus.BLOCKED_BY_CHALLENGE -> SourceConnectionState.BLOCKED
                else -> SourceConnectionState.FAILED
            },
            error.message,
        )
    } catch (error: CancellationException) {
        throw error
    } catch (error: LinkageError) {
        throw error
    } catch (error: Error) {
        throw error
    } catch (error: Throwable) {
        SourceConnectionStatus(SourceConnectionState.FAILED, error.message)
    }

    override suspend fun search(request: SourceSearchRequest): List<SourceSubject> {
        val limit = request.limit.coerceIn(1, MAX_PAGE_SIZE)
        val data = requestData(
            "/api/search?q=${urlEncode(request.query)}&type=video&page=1&size=$limit",
            traceId = request.traceId,
            entryPoint = request.entryPoint,
        )
        return data["items"].asArray().mapNotNull { parseSubject(it.asObject()) }
            .distinctBy { it.id }
            .take(limit)
    }

    override suspend fun browseHome(): SourceBrowseHome {
        val sections = mutableListOf<SourceBrowseSection>()
        runCatchingSection {
            val data = requestData("/api/ranks/hot")
            val items = data["items"].asArray().mapNotNull { parseRankedSubject(it.asObject()) }
            if (items.isNotEmpty()) {
                sections += SourceBrowseSection(id = "hot", title = "熱門榜單", items = items)
            }
        }
        for ((sectionId, title, categoryId) in HOME_SECTIONS) {
            runCatchingSection {
                val page = browse(SourceBrowseRequest(categoryId = categoryId, limit = HOME_SECTION_SIZE))
                if (page.items.isNotEmpty()) {
                    sections += SourceBrowseSection(
                        id = sectionId,
                        title = title,
                        items = page.items,
                        categoryId = categoryId,
                        nextCursor = page.nextCursor,
                    )
                }
            }
        }
        if (sections.isEmpty()) {
            throw SourceSiteException("黃果首頁沒有回傳任何分區")
        }
        return SourceBrowseHome(sections)
    }

    override suspend fun listCategories(): List<SourceCategory> = CATEGORIES

    override suspend fun browse(request: SourceBrowseRequest): SourceBrowsePage {
        val categoryId = request.categoryId?.takeIf { it.isNotBlank() } ?: CATEGORY_ALL
        require(CATEGORIES.any { it.id == categoryId }) { "未知的黃果分類: $categoryId" }
        val page = request.cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val size = request.limit.coerceIn(1, MAX_PAGE_SIZE)
        val path = if (categoryId == CATEGORY_ALL) {
            "/api/videos?page=$page&size=$size"
        } else {
            "/api/videos/category/$categoryId?page=$page&size=$size"
        }
        val data = requestData(path)
        val items = data["items"].asArray().mapNotNull { parseSubject(it.asObject()) }
        val pages = data["pagination"].asObject()["pages"].asInt() ?: page
        return SourceBrowsePage(
            items = items,
            nextCursor = if (page < pages && items.isNotEmpty()) (page + 1).toString() else null,
        )
    }

    override suspend fun getSubject(subjectId: String): SourceSubjectDetails {
        val data = requestData("/api/videos/${urlEncode(subjectId)}")
        val subject = parseSubject(data) ?: throw SourceSiteException(
            "黃果沒有回傳作品詳情: $subjectId",
            SourceResultStatus.SUBJECT_NO_MATCH,
        )
        val episodes = data["episodes"].asArray()
            .map { it.asObject() }
            .mapNotNull { episode ->
                val epNum = episode["ep_num"].asInt()?.takeIf { it > 0 } ?: return@mapNotNull null
                SourceEpisode(
                    id = epNum.toString(),
                    displayName = episode["title"].asString()?.let(::cleanText)?.ifBlank { null }
                        ?: "第${epNum}集",
                    episodeSort = epNum.toFloat(),
                    episodeEp = epNum.toString(),
                    playPageUrl = subject.detailUrl,
                )
            }
            .distinctBy { it.id }
            .sortedBy { it.episodeSort }
        return SourceSubjectDetails(
            subject = subject,
            channels = if (episodes.isEmpty()) {
                emptyList()
            } else {
                listOf(SourceChannelEpisodes(SourceChannel(CHANNEL_ID, "主線"), episodes))
            },
            description = data["description"].asString()?.let(::cleanText)?.ifBlank { null },
            tags = data["tags"].asArray().mapNotNull { it.asString() },
        )
    }

    override suspend fun resolve(request: SourceResolveRequest): ResolvedMedia {
        val episode = request.episodeId.toIntOrNull()?.takeIf { it > 0 }
            ?: throw SourceSiteException(
                "黃果集數 ID 無效: ${request.episodeId}",
                SourceResultStatus.EPISODE_NO_MATCH,
            )
        val detailUrl = detailUrl(request.subjectId)
        val playback = try {
            requestData(
                path = "/api/videos/${urlEncode(request.subjectId)}/episodes/$episode/playback",
                method = "POST",
                body = "{}",
                traceId = request.traceId,
                entryPoint = request.entryPoint,
            )
        } catch (error: SourcePluginException) {
            // Auth/challenge classification must reach the host; other
            // classified failures keep the /play fallback below.
            if (error.status == SourceResultStatus.AUTH_REQUIRED ||
                error.status == SourceResultStatus.BLOCKED_BY_CHALLENGE
            ) {
                throw error
            }
            null
        } catch (error: CancellationException) {
            throw error
        } catch (error: LinkageError) {
            throw error
        } catch (error: Error) {
            throw error
        } catch (_: Throwable) {
            null
        }
        val streams = playback?.get("streams").asObject()
        // Only URLs whose path classifies as HLS/MP4 count as media; an
        // unclassifiable http URL (HTML/API page) is not a playable result,
        // so it falls through to the next candidate instead of succeeding
        // as UNKNOWN.
        val streamUrl = listOf(streams["main"], streams["hevc"])
            .firstNotNullOfOrNull { it.asString()?.takeIf(::isClassifiableMediaUrl) }
        if (streamUrl != null) {
            return resolvedMedia(request, detailUrl, streamUrl, playbackCdnHeaders(playback))
        }
        val fallback = requestData(
            path = "/api/videos/${urlEncode(request.subjectId)}/play?ep=$episode",
            traceId = request.traceId,
            entryPoint = request.entryPoint,
        )
        val fallbackUrl = listOf(fallback["video_url"], fallback["video_url_hevc"])
            .firstNotNullOfOrNull { it.asString()?.takeIf(::isClassifiableMediaUrl) }
            ?: throw SourceSiteException(
                "黃果找不到可播放的媒體: ${request.subjectId}/${request.channelId}/${request.episodeId}",
            )
        return resolvedMedia(request, detailUrl, fallbackUrl, emptyMap())
    }

    override fun matchWebResource(url: String): SourceWebResourceMatch = when {
        Regex("(?i)\\.(?:m3u8|mp4|m4v)(?:[?#]|$)").containsMatchIn(url) ->
            SourceWebResourceMatch.Matched(url)
        else -> SourceWebResourceMatch.Continue
    }

    override fun close() = Unit

    private fun resolvedMedia(
        request: SourceResolveRequest,
        detailUrl: String,
        url: String,
        extraHeaders: Map<String, String>,
    ): ResolvedMedia {
        val headers = buildMap {
            put("User-Agent", USER_AGENT)
            put("Accept", "*/*")
            put("Referer", "$ROOT_URL/")
            put("Origin", ROOT_URL)
            putAll(extraHeaders)
        }
        val format = mediaFormat(url)
        if (format == ResolvedMediaFormat.UNKNOWN) {
            throw SourceSiteException(
                "黃果回傳的媒體 URL 無法辨識格式: $url",
                SourceResultStatus.PARSE_ERROR,
            )
        }
        return ResolvedMedia(
            stableIdentity = request.mediaIdentity(metadata.id).asStableId(),
            url = url,
            format = format,
            headers = headers,
            originalPageUrl = detailUrl,
            // The CDN auth header is short-lived (see playbackCdnHeaders)
            // and the fallback URL may be signed the same way; neither
            // discloses a lifetime, so assume a conservative one.
            expiresAt = conservativeMediaExpiry(),
            requestContext = SourceMediaRequestContext(
                headers = headers,
                referrer = "$ROOT_URL/",
                origin = ROOT_URL,
            ),
        )
    }

    private fun isClassifiableMediaUrl(url: String): Boolean =
        isHttpUrl(url) && mediaFormat(url) != ResolvedMediaFormat.UNKNOWN

    /**
     * The playback response carries a short-lived CDN auth header that segment
     * requests must present; forward it exactly as issued by the site.
     */
    private fun playbackCdnHeaders(playback: Map<String, Any?>?): Map<String, String> {
        val cdn = playback?.get("cdn").asObject()
        val name = cdn["authKey"].asString() ?: return emptyMap()
        val value = cdn["authValue"].asString() ?: return emptyMap()
        return mapOf(name to value)
    }

    private fun parseSubject(item: Map<String, Any?>): SourceSubject? {
        val id = item["id"].asInt()?.toString() ?: item["id"].asString() ?: return null
        val title = item["title"].asString()?.let(::cleanText)?.ifBlank { null } ?: return null
        return subject(id, title, item)
    }

    private fun parseRankedSubject(item: Map<String, Any?>): SourceSubject? {
        val id = item["video_id"].asInt()?.toString() ?: item["video_id"].asString() ?: return null
        val title = item["title"].asString()?.let(::cleanText)?.ifBlank { null } ?: return null
        return subject(id, title, item)
    }

    private fun subject(id: String, title: String, item: Map<String, Any?>): SourceSubject {
        val coverUrl = item["cover"].asString()?.takeIf(::isHttpUrl)
        return SourceSubject(
            id = id,
            title = title,
            detailUrl = detailUrl(id),
            coverUrl = coverUrl,
            coverTransform = if (coverUrl == null) null else COVER_TRANSFORM,
            coverAspectRatio = COVER_ASPECT_RATIO,
            episodeCount = item["total_episodes"].asInt() ?: item["episode_count"].asInt(),
        )
    }

    private fun detailUrl(subjectId: String): String = "$ROOT_URL/video/$subjectId/"

    private suspend fun runCatchingSection(block: suspend () -> Unit) {
        try {
            block()
        } catch (error: SourcePluginException) {
            // Auth/challenge classification must reach the host instead of
            // silently emptying every home section.
            if (error.status == SourceResultStatus.AUTH_REQUIRED ||
                error.status == SourceResultStatus.BLOCKED_BY_CHALLENGE
            ) {
                throw error
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: LinkageError) {
            throw error
        } catch (error: Error) {
            throw error
        } catch (_: Throwable) {
            // One failing home section must not hide the sections that loaded.
        }
    }

    private suspend fun requestData(
        path: String,
        method: String = "GET",
        body: String? = null,
        traceId: String = "",
        entryPoint: String = "http",
    ): Map<String, Any?> {
        val root = HuangguoJson.parse(
            requestJson(path, method, body, traceId, entryPoint),
        ).asObject()
        val data = root["data"].asObject()
        if (data.isEmpty()) {
            val message = root["msg"].asString()
            throw SourceSiteException(
                "黃果 API 沒有回傳資料: $path" + if (message == null) "" else " ($message)",
            )
        }
        return data
    }

    private suspend fun requestJson(
        path: String,
        method: String = "GET",
        body: String? = null,
        traceId: String = "",
        entryPoint: String = "http",
    ): String {
        val response = context.http.execute(
            SourceHttpRequest(
                method = method,
                url = ROOT_URL + path,
                headers = buildMap {
                    put("Accept", "application/json, text/plain, */*")
                    put("Accept-Language", "zh-TW,zh;q=0.9,en;q=0.7")
                    put("User-Agent", USER_AGENT)
                    put("Referer", "$ROOT_URL/")
                    if (body != null) put("Content-Type", "application/json")
                },
                body = body?.encodeToByteArray(),
                traceId = traceId,
                entryPoint = entryPoint,
            ),
        )
        if (response.statusCode !in 200..399) {
            throw SourceSiteException(
                "黃果回應 HTTP ${response.statusCode}: $path",
                sourceHttpErrorStatus(response.statusCode),
                httpStatusCode = response.statusCode,
            )
        }
        return response.bodyAsText()
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private companion object {
        const val ROOT_URL = "https://huangguoai.com"
        const val CHANNEL_ID = "main"
        const val CATEGORY_ALL = "all"
        const val MAX_PAGE_SIZE = 60
        const val HOME_SECTION_SIZE = 18
        const val COVER_ASPECT_RATIO = 3f / 4f
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/128.0 Safari/537.36"

        // Public client parameters the site ships to every browser for cover
        // decryption (crypto-image protocol script on the main host).
        val COVER_TRANSFORM = SourceCoverTransform.AesCbc(
            key = "f5d965df75336270",
            iv = "97b60394abc2fbe1",
        )

        val CATEGORIES = listOf(
            SourceCategory(CATEGORY_ALL, "全部"),
            SourceCategory("ai-duanju", "AI短劇"),
            SourceCategory("ai-manju", "AI漫劇"),
        )

        val HOME_SECTIONS = listOf(
            Triple("latest", "最新上線", CATEGORY_ALL),
            Triple("ai-duanju", "AI短劇", "ai-duanju"),
            Triple("ai-manju", "AI漫劇", "ai-manju"),
        )
    }
}
