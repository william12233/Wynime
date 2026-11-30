package com.wynime.app.domain.episode

import com.wynime.app.data.models.subject.SubjectCollectionCounts
import com.wynime.app.data.network.BatchSubjectRelations
import com.wynime.app.data.network.RecommendationPage
import com.wynime.app.data.network.SubjectRecommendationMetadata
import com.wynime.app.data.network.SubjectService
import com.wynime.app.data.repository.RepositoryRateLimitedException
import com.wynime.app.data.repository.RepositoryServiceUnavailableException
import com.wynime.datasources.bangumi.models.BangumiSubjectCollectionType
import com.wynime.models.SubjectCollectionDto
import com.wynime.models.SubjectRecommendationDto
import com.wynime.models.UpdateSubjectCollectionRequestDto
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class EpisodeTagRecommendationTest {
    @Test
    fun retainsOneMatchingSequelAlongsideOtherSeries() = runTest {
        val service = FakeService().apply {
            api = { _, _ ->
                RecommendationPage(
                    listOf(sequel, oad, film, work(400602, "葬送的芙莉蓮"), work(325585, "迷宮飯")),
                    nextOffset = 5,
                )
            }
        }
        val search = EpisodeRecommendationSearch(service, BLACK_CLOVER) { null }

        val first = checkNotNull(search.load(0))
        assertEquals(listOf(400602L, 567896L, 325585L), first.items.map { it.subjectId })
        assertEquals(listOf("热血", "战斗"), service.searchedTags.single())
        service.api = { _, offset ->
            assertEquals(5, offset)
            RecommendationPage(listOf(sequel, work(203526, "盾之勇者成名錄")))
        }
        val next = checkNotNull(search.load(checkNotNull(first.nextOffset)))
        assertEquals(listOf(203526L), next.items.map { it.subjectId })
    }

    @Test
    fun switchesFromUnavailableApiToTheSameTagOnThePublicSite() = runTest {
        val service = FakeService().apply {
            api = { _, _ -> throw RepositoryServiceUnavailableException("HTTP 502") }
            browse = { tag, page ->
                assertEquals("热血", tag)
                if (page == 1) RecommendationPage(listOf(oad, work(269235, "鬼滅之刃")), nextOffset = 2)
                else RecommendationPage(listOf(work(34325, "獵人")))
            }
        }
        val search = EpisodeRecommendationSearch(service, BLACK_CLOVER) { null }

        val first = checkNotNull(search.load(0))
        assertEquals(listOf(269235L, 567896L), first.items.map { it.subjectId })
        val next = checkNotNull(search.load(checkNotNull(first.nextOffset)))
        assertEquals(listOf(34325L), next.items.map { it.subjectId })
        assertEquals(listOf("热血" to 1, "热血" to 2), service.browsedPages)
        assertEquals(1, service.searchedTags.size)
    }

    @Test
    fun aLaterWebPageFailureTriesTheSameTagOnTheRecoveredApi() = runTest {
        val service = FakeService().apply {
            api = { _, _ -> throw RepositoryServiceUnavailableException("HTTP 502") }
            browse = { _, page ->
                if (page == 1) RecommendationPage(listOf(work(269235, "鬼滅之刃")), nextOffset = 2)
                else throw RepositoryServiceUnavailableException("HTTP 502")
            }
        }
        val search = EpisodeRecommendationSearch(service, BLACK_CLOVER) { null }
        val first = checkNotNull(search.load(0))
        service.api = { tags, offset ->
            assertEquals(listOf("热血"), tags)
            assertEquals(0, offset)
            RecommendationPage(listOf(work(34325, "獵人")))
        }

        val next = search.load(checkNotNull(first.nextOffset))
        assertEquals(listOf(34325L), next?.items?.map { it.subjectId })
        assertEquals(listOf("热血" to 1, "热血" to 2), service.browsedPages)
    }

    @Test
    fun relationshipTimeoutUsesTitleFallbackAndNeverAddsAnUnverifiedSequel() = runTest {
        val service = FakeService().apply {
            relations = { awaitCancellation() }
            api = { _, _ -> RecommendationPage(listOf(sequel, oad, film, work(400602, "葬送的芙莉蓮"))) }
        }
        val search = EpisodeRecommendationSearch(service, BLACK_CLOVER) { null }

        assertEquals(listOf(400602L), search.load(0)?.items?.map { it.subjectId })
    }

    @Test
    fun unrelatedTagOnASequelDoesNotQualifyIt() = runTest {
        val service = FakeService().apply {
            sequelTags = listOf("校园")
            api = { _, _ -> RecommendationPage(listOf(sequel, work(400602, "葬送的芙莉蓮"))) }
        }
        val search = EpisodeRecommendationSearch(service, BLACK_CLOVER) { null }

        assertEquals(listOf(400602L), search.load(0)?.items?.map { it.subjectId })
    }

    @Test
    fun propagatesFailureWhenNeitherTagEndpointWorksAndKeepsTheCursorForRetry() = runTest {
        val service = FakeService().apply {
            api = { _, _ -> throw RepositoryServiceUnavailableException("HTTP 502") }
            browse = { _, _ -> throw RepositoryServiceUnavailableException("HTTP 503") }
        }
        val search = EpisodeRecommendationSearch(service, BLACK_CLOVER) { null }

        assertFailsWith<RepositoryServiceUnavailableException> { search.load(0) }
        service.browse = { _, _ -> RecommendationPage(listOf(work(400602, "葬送的芙莉蓮"))) }
        assertEquals(listOf(400602L, 567896L), search.load(0)?.items?.map { it.subjectId })
        assertEquals(listOf("热血" to 1, "热血" to 1), service.browsedPages)
    }

    @Test
    fun respectsRateLimitsAndSkipsSearchingWhenOnlyCatalogTagsExist() = runTest {
        val service = FakeService().apply {
            api = { _, _ -> throw RepositoryRateLimitedException("HTTP 429") }
        }
        val search = EpisodeRecommendationSearch(service, BLACK_CLOVER) { null }
        assertFailsWith<RepositoryRateLimitedException> { search.load(0) }
        assertEquals(emptyList(), service.browsedPages)

        service.currentTags = listOf("TV", "漫画改", "2017年10月", "黑色五叶草", "StudioPierrot")
        assertNull(EpisodeRecommendationSearch(service, BLACK_CLOVER) { null }.load(0))
        assertEquals(1, service.searchedTags.size)
    }

    private class FakeService : SubjectService {
        val searchedTags = mutableListOf<List<String>>()
        val browsedPages = mutableListOf<Pair<String, Int>>()
        var currentTags = listOf("热血", "漫画改", "2017年10月", "战斗", "TV", "黑色五叶草", "奇幻", "StudioPierrot")
        var sequelTags = listOf("奇幻")
        var relations: suspend () -> List<SubjectRecommendationDto> = { listOf(sequel, oad, film) }
        var api: suspend (List<String>, Int) -> RecommendationPage<SubjectRecommendationDto> =
            { _, _ -> RecommendationPage(emptyList()) }
        var browse: suspend (String, Int) -> RecommendationPage<SubjectRecommendationDto> =
            { _, _ -> error("Unexpected browser fallback") }

        override suspend fun getSubjectRecommendationRelations(subjectId: Int) = relations()
        override suspend fun getSubjectRecommendationMetadata(subjectId: Int) =
            if (subjectId == BLACK_CLOVER) {
                SubjectRecommendationMetadata("ブラッククローバー", "黑色五叶草", currentTags)
            } else {
                SubjectRecommendationMetadata(sequel.subjectName, sequel.subjectNameCn, sequelTags)
            }

        override suspend fun searchSubjectRecommendations(tags: List<String>, limit: Int, offset: Int):
            RecommendationPage<SubjectRecommendationDto> {
            assertEquals(5, limit)
            searchedTags.add(tags)
            return api(tags, offset)
        }

        override suspend fun browseSubjectRecommendations(tag: String, page: Int):
            RecommendationPage<SubjectRecommendationDto> {
            browsedPages.add(tag to page)
            return browse(tag, page)
        }

        override suspend fun getSubjectCollections(type: BangumiSubjectCollectionType?, offset: Int, limit: Int) =
            emptyList<SubjectCollectionDto>()
        override suspend fun getSubjectCollection(subjectId: Int): SubjectCollectionDto? = null
        override suspend fun getSubjectRelations(subjectId: Int, withCharacterActors: Boolean): BatchSubjectRelations =
            error("Unexpected subject-details request")
        override fun subjectCollectionById(subjectId: Int) = emptyFlow<SubjectCollectionDto?>()
        override suspend fun patchSubjectCollection(subjectId: Int, payload: UpdateSubjectCollectionRequestDto) = Unit
        override fun subjectCollectionCountsFlow() = emptyFlow<SubjectCollectionCounts>()
        override suspend fun performBangumiFullSync() = Unit
        override suspend fun getBangumiFullSyncState() = null
    }

    private companion object {
        const val BLACK_CLOVER = 202880
        val sequel = work(567896, "黑色五叶草 第二季", "续集")
        val oad = work(190910, "黑色五叶草 OAD", "不同演绎")
        val film = work(331759, "电影 黑色五叶草 魔法帝之剑", "番外篇")

        fun work(id: Long, name: String, relationship: String = "") =
            SubjectRecommendationDto(name, "", "", relationship, "", id)
    }
}
