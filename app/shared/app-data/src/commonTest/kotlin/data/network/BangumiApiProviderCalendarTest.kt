package com.wynime.app.data.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import com.wynime.app.data.persistent.MemoryDataStore
import com.wynime.app.data.repository.user.TokenRepository
import com.wynime.app.data.repository.user.TokenSave
import com.wynime.utils.ktor.asScopedHttpClient
import kotlin.test.Test
import kotlin.test.assertEquals

class BangumiApiProviderCalendarTest {
    @Test
    fun `calendar parser preserves weekday and all raw items`() = runBlocking {
        val requests = mutableListOf<String>()
        val response = """
            [
              {
                "weekday": {"id": 3},
                "items": [
                  {
                    "id": 101,
                    "type": 2,
                    "name": "Original",
                    "name_cn": "中文",
                    "images": {"large": "https://example.test/cover.jpg"}
                  },
                  {"id": 102, "type": 1, "name": "Book", "name_cn": "", "images": {}},
                  {"id": 103, "type": 2, "images": {"large": "http://lain.bgm.tv/pic/cover/l/a.jpg"}},
                  {"id": 104, "type": 2, "images": {"large": " ", "common": "http://lain.bgm.tv/pic/cover/c/b.jpg"}}
                ]
              }
            ]
        """.trimIndent()
        val httpClient = HttpClient(MockEngine { request ->
            requests += request.url.encodedPath
            respond(response, HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
        })
        try {
            val provider = BangumiApiProvider(
                client = httpClient.asScopedHttpClient(),
                tokenRepository = TokenRepository(MemoryDataStore(TokenSave.Initial)),
            )

            val days = provider.getCalendarDays()

            assertEquals(listOf("/calendar"), requests)
            assertEquals(1, days.size)
            assertEquals(3, days.single().weekdayId)
            assertEquals(listOf(101, 102, 103, 104), days.single().items.map { it.id })
            assertEquals("中文", days.single().items.first().nameCn)
            assertEquals(
                listOf(
                    "https://example.test/cover.jpg",
                    "",
                    "https://lain.bgm.tv/pic/cover/l/a.jpg",
                    "https://lain.bgm.tv/pic/cover/c/b.jpg",
                ),
                days.single().items.map { it.imageLarge },
            )
        } finally {
            httpClient.close()
        }
    }

    @Test
    fun `trending request uses the requested offset and preserves tags`() = runBlocking {
        val requests = mutableListOf<Triple<String, String, String>>()
        val httpClient = HttpClient(MockEngine { request ->
            requests += Triple(
                request.url.encodedPath,
                request.url.parameters["limit"].orEmpty(),
                request.url.parameters["offset"].orEmpty(),
            )
            respond(
                """{"data":[{"subject":{"id":101,"tags":[{"name":"科幻"},"冒險"]}},{}],"total":100}""",
                HttpStatusCode.OK,
                headersOf("Content-Type", "application/json"),
            )
        })
        try {
            val provider = BangumiApiProvider(
                client = httpClient.asScopedHttpClient(),
                tokenRepository = TokenRepository(MemoryDataStore(TokenSave.Initial)),
            )
            val page = provider.getTrendingSubjects(limit = 12, offset = 24)

            assertEquals(listOf(Triple("/p1/trending/subjects", "12", "24")), requests)
            assertEquals(2, page.receivedCount)
            assertEquals(listOf("科幻", "冒險"), page.subjects.single().tags)
        } finally {
            httpClient.close()
        }
    }
}
