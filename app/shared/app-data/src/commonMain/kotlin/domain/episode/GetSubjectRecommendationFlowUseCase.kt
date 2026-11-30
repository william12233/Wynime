package com.wynime.app.domain.episode

import androidx.paging.PagingData
import androidx.paging.map
import com.wynime.app.data.models.subject.CanonicalTagKind
import com.wynime.app.data.models.subject.SubjectCollectionInfo
import com.wynime.app.data.network.RecommendationPage
import com.wynime.app.data.network.SubjectRecommendationMetadata
import com.wynime.app.data.network.SubjectService
import com.wynime.app.data.network.recommendationPagingFlow
import com.wynime.app.data.network.simplifyChineseOrOriginal
import com.wynime.app.data.repository.RepositoryException
import com.wynime.app.data.repository.RepositoryNetworkException
import com.wynime.app.data.repository.RepositoryServiceUnavailableException
import com.wynime.app.domain.usecase.UseCase
import com.wynime.models.SubjectRecommendationDto
import com.wynime.utils.platform.Uuid
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.serialization.ContentConvertException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlin.time.Duration.Companion.seconds

class SubjectRecommendation(
    val subjectId: Long?,
    val name: String,
    val nameCn: String?,
    val desc1: String,
    val desc2: String,
    val imageUrl: String,
    val uri: String?,
) {
    val uniqueId: String = Uuid.randomString()
}

fun SubjectRecommendation.preferredDisplayName(useOriginalTitle: Boolean): String =
    if (useOriginalTitle) {
        name.ifBlank { nameCn.orEmpty() }
    } else {
        nameCn.takeIf { !it.isNullOrBlank() } ?: name
    }

fun interface GetSubjectRecommendationUseCase : UseCase {
    operator fun invoke(
        subjectId: Int,
        cachedSubject: () -> SubjectCollectionInfo?,
    ): Flow<PagingData<SubjectRecommendation>>
}

class GetSubjectRecommendationUseCaseImpl(private val service: SubjectService) : GetSubjectRecommendationUseCase {
    override fun invoke(
        subjectId: Int,
        cachedSubject: () -> SubjectCollectionInfo?,
    ): Flow<PagingData<SubjectRecommendation>> = flow {
        val search = EpisodeRecommendationSearch(service, subjectId, cachedSubject)
        emitAll(
            recommendationPagingFlow(
                RECOMMENDATION_PAGE_SIZE,
                RECOMMENDATION_LIMIT,
                { item: SubjectRecommendationDto -> checkNotNull(item.subjectId) },
                search::load,
            ).map { data -> data.map { it.toSubjectRecommendation() } },
        )
    }
}

internal class EpisodeRecommendationSearch(
    private val service: SubjectService,
    private val subjectId: Int,
    private val cachedSubject: () -> SubjectCollectionInfo?,
) {
    private var metadata: SubjectRecommendationMetadata? = null
    private var series: RecommendationSeries? = null
    private var cursor = TagCursor()
    private var sequelShown = false

    suspend fun load(offset: Int): RecommendationPage<SubjectRecommendationDto>? = coroutineScope {
        val cached = cachedSubject()
        val subject = metadata ?: loadMetadata(cached).also { metadata = it }
        val tags = recommendationTags(subject.tags)
        if (tags.isEmpty()) return@coroutineScope null
        val queries = if (tags.size > 1) listOf(tags.take(2)) + tags.map(::listOf) else listOf(tags)
        val seriesRequest = async { series ?: loadSeries(cached, tags) }

        val (page, next) = search(queries, cursor)
        val knownSeries = seriesRequest.await().also { series = it }
        val titles = listOf(subject.name, subject.nameCn).map(::seriesTitle).filter(String::isNotEmpty)
        val otherSeries = page.items.filter { item ->
            val id = item.subjectId ?: return@filter false
            id != subjectId.toLong() && id !in knownSeries.ids &&
                listOf(item.subjectName, item.subjectNameCn).none { name -> matchesSeriesTitle(name, titles) }
        }

        val sequel = knownSeries.sequel?.takeIf { otherSeries.isNotEmpty() && !sequelShown }
        val displayed = if (sequel != null) {
            sequelShown = true
            // Keep an anime from another series ahead of the sequel, even in the first batch.
            otherSeries.take(1) + sequel + otherSeries.drop(1)
        } else {
            otherSeries
        }
        if (next != null) cursor = next
        RecommendationPage(displayed, (offset + 1).takeIf { next != null })
    }

    private suspend fun loadMetadata(cached: SubjectCollectionInfo?): SubjectRecommendationMetadata {
        val local = cached?.subjectInfo
        if (local != null && recommendationTags(local.tags.map { it.name }).isNotEmpty()) {
            return SubjectRecommendationMetadata(local.name, local.nameCn, local.tags.map { it.name })
        }
        return withTimeoutOrNull(4.seconds) {
            service.getSubjectRecommendationMetadata(subjectId)
                ?: SubjectRecommendationMetadata(local?.name.orEmpty(), local?.nameCn.orEmpty(), emptyList())
        } ?: throw RepositoryNetworkException("Bangumi recommendation metadata timed out")
    }

    private suspend fun loadSeries(cached: SubjectCollectionInfo?, tags: List<String>): RecommendationSeries {
        val remote = optionalRequest { service.getSubjectRecommendationRelations(subjectId) }.orEmpty()
        val ids = buildSet {
            cached?.relations?.seriesMainSubjectIds.orEmpty().mapTo(this) { it.toLong() }
            cached?.relations?.sequelSubjects.orEmpty().mapTo(this) { it.toLong() }
            remote.mapNotNullTo(this) { it.subjectId }
        }
        val sequel = remote.firstOrNull { it.desc1.trim().lowercase() in SEQUEL_RELATIONS }
            ?.takeIf { it.subjectId != subjectId.toLong() }
            ?.let { item ->
                val id = item.subjectId?.toInt() ?: return@let null
                val details = optionalRequest { service.getSubjectRecommendationMetadata(id) }
                val matchingTags = details?.tags.orEmpty().map(::simplifyChineseOrOriginal).toSet()
                item.takeIf { tags.any(matchingTags::contains) }
            }
        return RecommendationSeries(ids, sequel)
    }

    private suspend fun search(queries: List<List<String>>, current: TagCursor): TagSearchResult {
        if (current.browseFirst) {
            return try {
                browse(queries, current)
            } catch (e: Exception) {
                e.requireTagServiceFallback()
                searchApi(queries, current)
            }
        }
        return try {
            searchApi(queries, current)
        } catch (e: Exception) {
            e.requireTagServiceFallback()
            val tagPage = if (queries[current.query].size > 1) TagCursor(current.query + 1) else current
            browse(queries, tagPage)
        }
    }

    private suspend fun searchApi(queries: List<List<String>>, current: TagCursor): TagSearchResult {
        val page = withTimeoutOrNull(4.seconds) {
            service.searchSubjectRecommendations(queries[current.query], RECOMMENDATION_PAGE_SIZE, current.apiOffset)
        } ?: throw RepositoryNetworkException("Bangumi tag search timed out")
        val next = page.nextOffset
            ?.takeIf { it > current.apiOffset && it < RECOMMENDATION_CANDIDATE_LIMIT }
            ?.let { current.copy(apiOffset = it, browseFirst = false) }
            ?: nextQuery(queries, current.query, browseFirst = false)
        return TagSearchResult(page, next)
    }

    private suspend fun browse(queries: List<List<String>>, current: TagCursor): TagSearchResult {
        val page = withTimeoutOrNull(5.seconds) {
            service.browseSubjectRecommendations(queries[current.query].single(), current.webPage)
        } ?: throw RepositoryNetworkException("Bangumi tag page timed out")
        val next = page.nextOffset
            ?.takeIf { it > current.webPage && it <= MAX_TAG_BROWSE_PAGES }
            ?.let { current.copy(webPage = it, browseFirst = true) }
            ?: nextQuery(queries, current.query, browseFirst = true)
        return TagSearchResult(page, next)
    }

    private fun nextQuery(queries: List<List<String>>, index: Int, browseFirst: Boolean): TagCursor? =
        (index + 1).takeIf { it < queries.size }?.let { TagCursor(it, browseFirst = browseFirst) }

    private suspend fun <T> optionalRequest(load: suspend () -> T): T? =
        try {
            withTimeoutOrNull(2.seconds) { load() }
        } catch (e: Exception) {
            RepositoryException.wrapOrThrowCancellation(e)
            null
        }

    private data class RecommendationSeries(val ids: Set<Long>, val sequel: SubjectRecommendationDto?)

    private data class TagCursor(
        val query: Int = 0,
        val apiOffset: Int = 0,
        val webPage: Int = 1,
        val browseFirst: Boolean = false,
    )

    private data class TagSearchResult(val page: RecommendationPage<SubjectRecommendationDto>, val next: TagCursor?)
}

private fun Exception.requireTagServiceFallback() {
    val wrapped = RepositoryException.wrapOrThrowCancellation(this)
    if (wrapped is RepositoryNetworkException || wrapped is RepositoryServiceUnavailableException ||
        this is ContentConvertException || this is NoTransformationFoundException || this is SerializationException
    ) {
        return
    }
    throw wrapped
}

internal fun recommendationTags(tags: List<String>): List<String> =
    tags.asSequence()
        .map { simplifyChineseOrOriginal(it.trim()) }
        .filter { tag ->
            when (CanonicalTagKind.matchOrNull(tag)) {
                CanonicalTagKind.Genre, CanonicalTagKind.Setting, CanonicalTagKind.Emotion, CanonicalTagKind.Character -> true
                else -> tag in ADDITIONAL_THEME_TAGS
            }
        }
        .distinct()
        .take(3)
        .toList()

private fun seriesTitle(name: String): String = simplifyChineseOrOriginal(name.trim()).lowercase()
    .replace(SERIES_SUFFIX, "")
    .filter(Char::isLetterOrDigit)

private fun matchesSeriesTitle(name: String, titles: List<String>): Boolean {
    val candidate = seriesTitle(name)
    return candidate.isNotEmpty() && titles.any { candidate == it || (it.length >= 4 && it in candidate) }
}

private val SERIES_SUFFIX = Regex(
    """(?:第[0-9一二三四五六七八九十]+[季期部]|[0-9]+(?:st|nd|rd|th)\s+season|season\s+[0-9]+)\s*$""",
)
private val SEQUEL_RELATIONS = setOf("续集", "續集", "sequel")
private val ADDITIONAL_THEME_TAGS = setOf("魔法", "动作", "搞笑", "励志", "公路片", "悬疑推理")
private const val RECOMMENDATION_PAGE_SIZE = 5
private const val RECOMMENDATION_LIMIT = 15
private const val RECOMMENDATION_CANDIDATE_LIMIT = 50
private const val MAX_TAG_BROWSE_PAGES = 3

private fun SubjectRecommendationDto.toSubjectRecommendation() = SubjectRecommendation(
    subjectId = subjectId,
    name = subjectName,
    nameCn = subjectNameCn,
    desc1 = desc1,
    desc2 = desc2,
    imageUrl = imageUrl,
    uri = uri,
)
