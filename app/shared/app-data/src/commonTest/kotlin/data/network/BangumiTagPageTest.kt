package com.wynime.app.data.network

import com.wynime.app.data.persistent.MemoryDataStore
import com.wynime.app.data.repository.RepositoryServiceUnavailableException
import com.wynime.app.data.repository.user.TokenRepository
import com.wynime.app.data.repository.user.TokenSave
import com.wynime.utils.ktor.asScopedHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class BangumiTagPageTest {
    @Test
    fun readsOnlyAnimeRowsAndAdvancesToTheNextPage() = runTest {
        val client = HttpClient(MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("bgm.tv", request.url.host)
            assertEquals("/anime/tag/%E5%A5%87%E5%B9%BB", request.url.encodedPath)
            assertEquals("collects", request.url.parameters["sort"])
            assertEquals("2", request.url.parameters["page"])
            respond(TAG_PAGE, HttpStatusCode.OK, headersOf("Content-Type", "text/html; charset=utf-8"))
        })
        try {
            val api = BangumiApiProvider(client.asScopedHttpClient(), TokenRepository(MemoryDataStore(TokenSave.Initial)))
            val page = api.browseAnimeByTag("奇幻", 2)
            val item = page.items.single()
            assertEquals(400602L, item.subjectId)
            assertEquals("葬送的芙莉蓮", item.subjectNameCn)
            assertEquals("葬送のフリーレン", item.subjectName)
            assertEquals("https://lain.bgm.tv/pic/cover.jpg", item.imageUrl)
            assertEquals("奇幻", item.desc1)
            assertEquals(3, page.nextOffset)
        } finally {
            client.close()
        }
    }

    @Test
    fun distinguishesAnUnknownTagFromAnUnexpectedPage() {
        val empty = parseBangumiTagPage("<p class='text'>数据库中没有查询到这个 Tag</p>", "奇幻", 1)
        assertEquals(emptyList(), empty.items)
        assertNull(empty.nextOffset)
        assertFailsWith<RepositoryServiceUnavailableException> {
            parseBangumiTagPage("<h1>Service unavailable</h1>", "奇幻", 1)
        }
    }

    private companion object {
        const val TAG_PAGE = """
            <a href="/subject/999">Unrelated sidebar link</a>
            <ul id="browserItemList">
              <li id="item_400602">
                <a class="subjectCover" href="/subject/400602">
                  <img src="//lain.bgm.tv/pic/cover.jpg" />
                </a>
                <h3><a class="l" href="/subject/400602">葬送的芙莉蓮</a>
                <small class="grey">葬送のフリーレン</small></h3>
              </li>
            </ul>
            <div class="page_inner"><a class="p" href="?sort=collects&amp;page=3">3</a></div>
        """
    }
}
