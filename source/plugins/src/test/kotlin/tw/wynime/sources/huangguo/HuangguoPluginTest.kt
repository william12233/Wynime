package tw.wynime.sources.huangguo

import com.wynime.source.plugin.api.ResolvedMediaFormat
import com.wynime.source.plugin.api.SourceBrowseRequest
import com.wynime.source.plugin.api.SourceConnectionState
import com.wynime.source.plugin.api.SourceCoverTransform
import com.wynime.source.plugin.api.SourceHttpClient
import com.wynime.source.plugin.api.SourceHttpRequest
import com.wynime.source.plugin.api.SourceHttpResponse
import com.wynime.source.plugin.api.SourcePluginCapability
import com.wynime.source.plugin.api.SourcePluginContext
import com.wynime.source.plugin.api.SourcePluginLogger
import com.wynime.source.plugin.api.SourcePluginPlatform
import com.wynime.source.plugin.api.SourceResolveRequest
import com.wynime.source.plugin.api.SourceSearchRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import tw.wynime.sources.shared.SourceSiteException

class HuangguoPluginTest {
    @Test
    fun `metadata declares mature browse plugin on api 4`() = runBlocking {
        val plugin = HuangguoEntryPoint().create(FixtureContext { LIST_PAGE })
        try {
            assertEquals("huangguo", plugin.metadata.id)
            assertEquals(4, plugin.metadata.pluginApiVersion)
            assertTrue(plugin.metadata.mature)
            assertEquals(
                setOf(SourcePluginCapability.BROWSE, SourcePluginCapability.CATEGORIES),
                plugin.metadata.capabilities,
            )
            assertEquals("https://huangguoai.com", plugin.metadata.website)
            assertEquals(SourceConnectionState.CONNECTED, plugin.checkConnection().state)
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `search parses items with encrypted cover declaration`() = runBlocking {
        val requests = mutableListOf<SourceHttpRequest>()
        val plugin = HuangguoEntryPoint().create(FixtureContext { request ->
            requests += request
            SEARCH_PAGE
        })
        try {
            val subject = plugin.search(SourceSearchRequest("測試劇")).single()

            assertEquals("12", subject.id)
            assertEquals("測試短劇 第一季", subject.title)
            assertEquals("https://huangguoai.com/video/12/", subject.detailUrl)
            assertEquals(21, subject.episodeCount)
            assertEquals(0.75f, subject.coverAspectRatio)
            val transform = subject.coverTransform as SourceCoverTransform.AesCbc
            assertEquals(16, transform.key.length)
            assertEquals(16, transform.iv.length)
            assertTrue(requests.single().url.contains("/api/search?q="))
            assertTrue(requests.single().url.contains("type=video"))
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `browse home builds ranked and category sections`() = runBlocking {
        val plugin = HuangguoEntryPoint().create(FixtureContext { request ->
            when {
                request.url.contains("/api/ranks/hot") -> RANK_PAGE
                request.url.contains("/api/videos/category/ai-duanju") -> LIST_PAGE
                request.url.contains("/api/videos/category/ai-manju") -> LIST_PAGE
                request.url.contains("/api/videos?") -> LIST_PAGE
                else -> error("unexpected ${request.url}")
            }
        })
        try {
            val home = plugin.browseHome()!!
            assertEquals(listOf("hot", "latest", "ai-duanju", "ai-manju"), home.sections.map { it.id })
            assertEquals("99", home.sections.first().items.single().id)
            assertEquals("all", home.sections[1].categoryId)
            assertEquals("2", home.sections[1].nextCursor)
            assertEquals(
                listOf("all", "ai-duanju", "ai-manju"),
                plugin.listCategories().map { it.id },
            )
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `browse pages by opaque cursor and stops at last page`() = runBlocking {
        val requests = mutableListOf<String>()
        val plugin = HuangguoEntryPoint().create(FixtureContext { request ->
            requests += request.url
            if (request.url.contains("page=2")) LAST_PAGE else LIST_PAGE
        })
        try {
            val first = plugin.browse(SourceBrowseRequest(categoryId = "ai-duanju", limit = 2))!!
            assertEquals("2", first.nextCursor)
            val second = plugin.browse(
                SourceBrowseRequest(categoryId = "ai-duanju", cursor = first.nextCursor, limit = 2),
            )!!
            assertNull(second.nextCursor)
            assertTrue(requests[0].contains("/api/videos/category/ai-duanju?page=1&size=2"))
            assertTrue(requests[1].contains("/api/videos/category/ai-duanju?page=2&size=2"))

            // The all category lists through the plain videos endpoint.
            plugin.browse(SourceBrowseRequest(categoryId = "all"))
            assertTrue(requests.last().contains("/api/videos?page=1"))
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `subject detail maps episodes description and tags`() = runBlocking {
        val plugin = HuangguoEntryPoint().create(FixtureContext { DETAIL })
        try {
            val details = plugin.getSubject("12")
            val channel = details.channels.single()

            assertEquals("main", channel.channel.id)
            assertEquals(listOf("1", "2"), channel.episodes.map { it.id })
            assertEquals(listOf(1f, 2f), channel.episodes.map { it.episodeSort })
            assertEquals("測試簡介", details.description)
            assertEquals(listOf("都市", "奇幻"), details.tags)
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `resolve prefers main stream and forwards cdn auth header`() = runBlocking {
        val requests = mutableListOf<SourceHttpRequest>()
        val plugin = HuangguoEntryPoint().create(FixtureContext { request ->
            requests += request
            PLAYBACK
        })
        try {
            val resolved = plugin.resolve(SourceResolveRequest("12", "main", "1"))

            assertEquals("https://cdn.example/main/index.m3u8", resolved.url)
            assertEquals(ResolvedMediaFormat.HLS, resolved.format)
            assertEquals("fixture-auth", resolved.requestHeaders()["x-cdn-auth"])
            assertEquals("https://huangguoai.com/", resolved.requestHeaders()["Referer"])
            assertEquals("POST", requests.single().method)
            assertTrue(requests.single().url.endsWith("/api/videos/12/episodes/1/playback"))
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `resolve falls back to play endpoint when playback has no stream`() = runBlocking {
        val plugin = HuangguoEntryPoint().create(FixtureContext { request ->
            when {
                request.url.contains("/playback") -> """{"status":0,"msg":"unavailable","data":[]}"""
                request.url.contains("/play?ep=1") -> PLAY_FALLBACK
                else -> error("unexpected ${request.url}")
            }
        })
        try {
            val resolved = plugin.resolve(SourceResolveRequest("12", "main", "1"))
            assertEquals("https://cdn.example/fallback/index.m3u8", resolved.url)
            assertEquals(ResolvedMediaFormat.HLS, resolved.format)
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `resolve fails when neither endpoint returns media`() = runBlocking {
        val plugin = HuangguoEntryPoint().create(FixtureContext {
            """{"status":1,"msg":"","data":{"video_url":"","video_url_hevc":""}}"""
        })
        try {
            assertFailsWith<SourceSiteException> {
                plugin.resolve(SourceResolveRequest("12", "main", "1"))
            }
            Unit
        } finally {
            plugin.close()
        }
    }

    private class FixtureContext(
        handler: (SourceHttpRequest) -> String,
    ) : SourcePluginContext {
        override val pluginId: String = "huangguo"
        override val hostVersion: String = "4.9.0-dev"
        override val platform: SourcePluginPlatform = SourcePluginPlatform.DESKTOP
        override val http: SourceHttpClient = object : SourceHttpClient {
            override suspend fun execute(request: SourceHttpRequest): SourceHttpResponse = SourceHttpResponse(
                statusCode = 200,
                finalUrl = request.url,
                body = handler(request).encodeToByteArray(),
            )
        }
        override val logger: SourcePluginLogger = SilentLogger
    }

    private object SilentLogger : SourcePluginLogger {
        override fun debug(message: String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String, throwable: Throwable?) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }

    private companion object {
        const val ITEM = """
            {"id":12,"title":"測試短劇 第一季","cover":"https://pic.example/cover.jpg?auth_key=fixture",
             "episode_count":21,"total_episodes":21,"is_finished":true,"score":9.5,
             "author":{"id":777,"name":"作者"},"tags":["都市","奇幻"],"description":"測試簡介"}
        """
        const val LIST_PAGE = """
            {"status":1,"msg":"","data":{"items":[$ITEM],
             "pagination":{"page":1,"pages":3,"size":2,"total":5}}}
        """
        const val LAST_PAGE = """
            {"status":1,"msg":"","data":{"items":[$ITEM],
             "pagination":{"page":2,"pages":2,"size":2,"total":3}}}
        """
        const val SEARCH_PAGE = """
            {"status":1,"msg":"","data":{"engine":"vector","keyword":"測試劇","type":"video",
             "items":[$ITEM],"pagination":{"page":1,"pages":1,"size":20,"total":1}}}
        """
        const val RANK_PAGE = """
            {"status":1,"msg":"","data":{"type":"hot","items":[
             {"rank":1,"video_id":99,"title":"熱門測試劇","cover":"https://pic.example/rank.jpg",
              "episode_count":30,"cate_name":"短劇","tags":[]}]}}
        """
        const val DETAIL = """
            {"status":1,"msg":"","data":{"id":12,"title":"測試短劇 第一季",
             "cover":"https://pic.example/cover.jpg?auth_key=fixture","description":"測試簡介",
             "tags":["都市","奇幻"],"total_episodes":2,"episode_count":2,
             "episodes":[{"ep_num":1,"title":"第1集","duration":207,"status":1},
                         {"ep_num":2,"title":"第2集","duration":181,"status":1}]}}
        """
        const val PLAYBACK = """
            {"status":1,"msg":"","data":{"id":"12","ep":1,
             "cdn":{"m3u8Enabled":"True","authKey":"x-cdn-auth","authValue":"fixture-auth"},
             "streams":{"main":"https://cdn.example/main/index.m3u8",
                        "hevc":"https://cdn.example/hevc/index.m3u8",
                        "preview":"https://cdn.example/main/index.m3u8"}}}
        """
        const val PLAY_FALLBACK = """
            {"status":1,"msg":"","data":{"id":"12","ep_num":1,
             "video_url":"https://cdn.example/fallback/index.m3u8","video_url_hevc":""}}
        """
    }
}
