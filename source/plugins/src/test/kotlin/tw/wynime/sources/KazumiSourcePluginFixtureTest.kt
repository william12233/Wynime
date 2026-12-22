package tw.wynime.sources

import kotlinx.coroutines.runBlocking
import com.wynime.source.plugin.api.ResolvedMediaFormat
import com.wynime.source.plugin.api.SourceHttpClient
import com.wynime.source.plugin.api.SourceHttpRequest
import com.wynime.source.plugin.api.SourceHttpResponse
import com.wynime.source.plugin.api.SourcePluginContext
import com.wynime.source.plugin.api.SourcePluginLogger
import com.wynime.source.plugin.api.SourcePluginException
import com.wynime.source.plugin.api.SourcePluginPlatform
import com.wynime.source.plugin.api.SourceResultStatus
import com.wynime.source.plugin.api.SourceResolveRequest
import com.wynime.source.plugin.api.SourceSearchRequest
import com.wynime.source.plugin.api.SourceWebResourceMatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import tw.wynime.sources.akianime.AkianimeEntryPoint
import tw.wynime.sources.baimao.BaimaoEntryPoint
import tw.wynime.sources.bfzy.BfzyEntryPoint
import tw.wynime.sources.mxdm.MxdmEntryPoint

class KazumiSourcePluginFixtureTest {
    @Test
    fun `baimao returns every channel and leaves playability to the host`() = runBlocking {
        val plugin = BaimaoEntryPoint().create(
            FixtureContext(
                pluginId = "baimao",
                responseHeaders = { request ->
                    if ("/play/42-" in request.url) {
                        mapOf("Set-Cookie" to "t1=1791599772393; Path=/, k1=38161845068; Path=/")
                    } else {
                        emptyMap()
                    }
                },
                responseStatus = { request ->
                    if ("unavailable.example" in request.url) 404 else 200
                },
                handler = { request ->
                    when {
                        "/s_all?" in request.url ->
                            "<a href=\"/show/42.html\"><h2>新网球王子 U-17 世界杯 半决赛</h2></a>"
                        "/show/42.html" in request.url -> BAIMAO_SUBJECT
                        "/time" in request.url -> "1791606027"
                        "/playinfo?" in request.url && "playindex=0" in request.url ->
                            "{\"vurl\":\"https://cdn.example/baimao.m3u8\"}"
                        "/playinfo?" in request.url && "playindex=1" in request.url ->
                            "{\"vurl\":\"https://unavailable.example/baimao.m3u8\"}"
                        "cdn.example/baimao.m3u8" in request.url -> "#EXTM3U\n#EXT-X-TARGETDURATION:6\n"
                        else -> "<html><body>ok</body></html>"
                    }
                },
            ),
        )
        try {
            val subject = plugin.search(SourceSearchRequest("新网球王子 U-17 世界杯 半决赛")).single()
            val details = plugin.getSubject(subject.id)
            val episode = details.channels.first().episodes.single()
            val resolved = plugin.resolve(SourceResolveRequest(subject.id, details.channels.first().channel.id, episode.id))

            assertEquals("42", subject.id)
            assertEquals("播放Ⅰ", details.channels.first().channel.displayName)
            // The second channel's media is unavailable in this fixture, but
            // getSubject does not probe channels: both are returned and the
            // host's playability verification decides which lines work.
            assertEquals(2, details.channels.size)
            assertEquals(
                listOf("播放Ⅰ", "播放Ⅱ"),
                details.channels.map { it.channel.displayName },
            )
            assertEquals("https://cdn.example/baimao.m3u8", resolved.url)
            assertEquals(ResolvedMediaFormat.HLS, resolved.format)
            assertTrue(resolved.expiresAt != null)
            assertEquals(SourceWebResourceMatch.Matched(resolved.url), plugin.matchWebResource(resolved.url))
            assertEquals(
                SourceWebResourceMatch.Matched("https://cdn.example/baimao.m3u8"),
                plugin.matchWebResource("https://cdn.example/baimao.m3u8"),
            )
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `akianime parses the u17 semifinal source and direct hls play page`() = runBlocking {
        val plugin = AkianimeEntryPoint().create(FixtureContext("akianime") { request ->
            when {
                "/bgmsearch/" in request.url ->
                    "<a href=\"/bgmdetail/xhcDDE.html\"><h3>新网球王子 U-17 世界杯 半决赛</h3></a>"
                "/bgmdetail/xhcDDE.html" in request.url -> AKIANIME_SUBJECT
                "/bgmplay/xhcDDE-1-1.html" in request.url -> AKIANIME_PLAY_PAGE
                else -> "<html><body>ok</body></html>"
            }
        })
        try {
            val subject = plugin.search(SourceSearchRequest("新网球王子 U-17 世界杯 半决赛")).single()
            val details = plugin.getSubject(subject.id)
            val episode = details.channels.single().episodes.single()
            val resolved = plugin.resolve(SourceResolveRequest(subject.id, details.channels.single().channel.id, episode.id))

            assertEquals("xhcDDE", subject.id)
            assertEquals("超高画三线", details.channels.single().channel.displayName)
            assertEquals("https://cdn.example/akianime.m3u8", resolved.url)
            assertEquals(ResolvedMediaFormat.HLS, resolved.format)
            assertEquals(
                "https://www.akianime.cc/bgmplay/xhcDDE-1-1.html",
                resolved.requestHeaders()["Referer"],
            )
            assertTrue(plugin.matchWebResource("https://cdn.example/akianime.mp4") is SourceWebResourceMatch.Matched)
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `akianime resolves the encrypted high quality line through the parser`() = runBlocking {
        val plugin = AkianimeEntryPoint().create(FixtureContext("akianime") { request ->
            when {
                "/bgmplay/high-1-1.html" in request.url ->
                    "<script>var player_aaaa={\"url\":\"Doki-fixture-token\",\"from\":\"YDY\"}</script>"
                "aniplayer.xn--gmqr9gevarqk8t.cn/?url=" in request.url ->
                    "<script>var config={\"url\":\"Doki-fixture-token\",\"key\":\"fixture-key\",\"time\":\"fixture-time\"}</script>"
                request.method == "POST" && "api_config.php" in request.url ->
                    "{\"code\":200,\"url\":\"https://cdn.example/akianime-high.mp4?token=one&part=two\"}"
                else -> "<html><body>ok</body></html>"
            }
        })
        try {
            val resolved = plugin.resolve(SourceResolveRequest("high", "1", "1"))

            assertEquals(
                "https://cdn.example/akianime-high.mp4?token=one&part=two",
                resolved.url,
            )
            assertEquals(ResolvedMediaFormat.MP4, resolved.format)
            assertEquals(
                "https://www.akianime.cc/bgmplay/high-1-1.html",
                resolved.requestHeaders()["Referer"],
            )
            assertTrue(resolved.requestHeaders()["User-Agent"]!!.contains("Chrome/128.0"))
            assertTrue(resolved.expiresAt != null)
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `baimao decrypts playinfo and returns the direct media url`() = runBlocking {
        val plugin = BaimaoEntryPoint().create(
            FixtureContext(
                pluginId = "baimao",
                handler = { request ->
                    when {
                        "/play/42-0-0.html" in request.url -> "<html>player</html>"
                        request.url.endsWith("/time") -> "1791606027"
                        "/playinfo?" in request.url -> BAIMAO_ENCRYPTED_PLAYINFO
                        else -> "<html><body>ok</body></html>"
                    }
                },
                responseHeaders = { request ->
                    if ("/play/42-0-0.html" in request.url) {
                        mapOf("Set-Cookie" to "t1=1791599772393; Path=/, k1=38161845068; Path=/")
                    } else {
                        emptyMap()
                    }
                },
            ),
        )
        try {
            val resolved = plugin.resolve(SourceResolveRequest("42", "0", "0"))

            assertEquals("https://cdn.example/baimao.m3u8", resolved.url)
            assertEquals(ResolvedMediaFormat.HLS, resolved.format)
            assertEquals(
                "https://www.bmddm.com/play/42-0-0.html",
                resolved.requestHeaders()["Referer"],
            )
            assertTrue(resolved.expiresAt != null)
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `akianime does not swallow a challenge classification from the doki parser`() = runBlocking {
        val plugin = AkianimeEntryPoint().create(FixtureContext("akianime") { request ->
            when {
                "/bgmplay/high-1-1.html" in request.url ->
                    "<script>var player_aaaa={\"url\":\"Doki-fixture-token\",\"from\":\"YDY\"}</script>"
                "aniplayer.xn--gmqr9gevarqk8t.cn" in request.url ->
                    throw SourcePluginException(
                        SourceResultStatus.BLOCKED_BY_CHALLENGE,
                        "challenge",
                    )
                else -> "<html><body>ok</body></html>"
            }
        })
        try {
            val error = assertFailsWith<SourcePluginException> {
                plugin.resolve(SourceResolveRequest("high", "1", "1"))
            }
            assertEquals(SourceResultStatus.BLOCKED_BY_CHALLENGE, error.status)
            Unit
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `mxdm keeps real channel ids and lets the site player resolve media`() = runBlocking {
        val plugin = MxdmEntryPoint().create(FixtureContext("mxdm") { request ->
            when {
                "/search/?" in request.url ->
                    "<a href=\"/detail/7202/\">黑子的篮球第二季</a>"
                "/detail/7202/" in request.url -> MXDM_SUBJECT
                else -> "<html><body>ok</body></html>"
            }
        })
        try {
            val subject = plugin.search(SourceSearchRequest("黑子的篮球第二季")).single()
            val details = plugin.getSubject(subject.id)
            val channel = details.channels.first()
            val resolved = plugin.resolve(SourceResolveRequest(subject.id, channel.channel.id, channel.episodes.first().id))

            assertEquals("7202", subject.id)
            assertEquals("3", channel.channel.id)
            assertEquals("高清", channel.channel.displayName)
            assertEquals("https://www.dcc3.com/play/7202-3-1/", resolved.url)
            assertEquals(ResolvedMediaFormat.WEB, resolved.format)
            assertEquals(SourceWebResourceMatch.LoadPage, plugin.matchWebResource(resolved.url))
        } finally {
            plugin.close()
        }
    }

    @Test
    fun `bfzy parses public m3u8 episodes and resolves the player page`() = runBlocking {
        val plugin = BfzyEntryPoint().create(FixtureContext("bfzy") { request ->
            when {
                "bfzyapi.com" in request.url && "ids=48096" in request.url -> BFZY_DETAIL
                "bfzyapi.com" in request.url -> BFZY_SEARCH
                else -> "<html><body>ok</body></html>"
            }
        })
        try {
            val subject = plugin.search(SourceSearchRequest("遮天动画版")).single()
            val details = plugin.getSubject(subject.id)
            val channel = details.channels.single()
            val resolved = plugin.resolve(SourceResolveRequest(subject.id, channel.channel.id, channel.episodes.single().id))

            assertEquals("48096", subject.id)
            assertEquals("bfzym3u8", channel.channel.displayName)
            assertEquals("https://cdn.example/bfzy.m3u8", resolved.url)
            assertEquals(ResolvedMediaFormat.HLS, resolved.format)
            assertEquals(SourceWebResourceMatch.Matched(resolved.url), plugin.matchWebResource(resolved.url))
        } finally {
            plugin.close()
        }
    }

    private class FixtureContext(
        override val pluginId: String,
        private val responseHeaders: (SourceHttpRequest) -> Map<String, String> = { emptyMap() },
        private val responseStatus: (SourceHttpRequest) -> Int = { 200 },
        handler: (SourceHttpRequest) -> String,
    ) : SourcePluginContext {
        override val hostVersion: String = "4.9.0-dev"
        override val platform: SourcePluginPlatform = SourcePluginPlatform.DESKTOP
        override val http: SourceHttpClient = object : SourceHttpClient {
            override suspend fun execute(request: SourceHttpRequest): SourceHttpResponse = SourceHttpResponse(
                statusCode = responseStatus(request),
                finalUrl = request.url,
                headers = responseHeaders(request),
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
        const val BAIMAO_SUBJECT = """
            <h1>新网球王子 U-17 世界杯 半决赛</h1>
            <ul id="menu0"><li>播放Ⅰ</li><li>播放Ⅱ</li></ul>
            <ul><li><a href="/play/42-0-0.html" title="第1集">第1集</a></li></ul>
            <ul><li><a href="/play/42-1-0.html" title="第1集">第1集</a></li></ul>
        """

        const val AKIANIME_SUBJECT = """
            <h3 class="slide-info-title hide">新网球王子 U-17 世界杯 半决赛</h3>
            <div class="anthology-tab nav-swiper b-b"><div class="swiper-wrapper">
                <a class="swiper-slide"><i>播放</i>&nbsp;超高画三线<span>13</span></a>
            </div></div>
            <ul class="anthology-list-play size">
                <li><a class="hide this-link" href="/bgmplay/xhcDDE-1-1.html">01</a></li>
            </ul>
        """

        const val AKIANIME_PLAY_PAGE = """
            <script>var player_aaaa={"url":"https://cdn.example/akianime.m3u8"}</script>
        """

        const val BAIMAO_ENCRYPTED_PLAYINFO = "23c7d4c5dcc3160d07bfc8bdd20ecb04c404f500fbf2f2bef3f9fcf8eb01edb5f4e9e7b2b1bbf3eff2f1e49db49be4e9ebeb969f94aedce1e3acd8d8ded196dfcbc9d2cc91d3c5d8bfc9cccfccba87c9bbceb5bfc280c4c2b2b57b6d846bb4b9bbb566be"

        const val MXDM_SUBJECT = """
            <h2>黑子的篮球第二季</h2>
            <div class="playlist">
                <div class="tabs"><a class="active">高清</a><a>非凡</a><a>量子</a></div>
                <div class="row"><ul><li><a href="/play/7202-3-1/">第01集</a></li></ul></div>
                <div class="row"><ul><li><a href="/play/7202-1-1/">第01集</a></li></ul></div>
                <div class="row"><ul><li><a href="/play/7202-2-1/">第01集</a></li></ul></div>
            </div>
        """

        const val BFZY_SEARCH = """
            {"list":[{"vod_id":48096,"vod_name":"遮天动画版"}]}
        """

        const val BFZY_DETAIL = """
            {"list":[{"vod_id":48096,"vod_name":"遮天动画版","vod_play_from":"bfzym3u8","vod_play_url":"第01集${'$'}https://cdn.example/bfzy.m3u8"}]}
        """
    }
}
