package com.wynime.app.domain.episode

import androidx.paging.PagingData
import androidx.paging.map
import com.wynime.app.data.network.RecommendationPage
import com.wynime.app.data.network.SubjectService
import com.wynime.app.data.network.recommendationPagingFlow
import com.wynime.app.domain.usecase.UseCase
import com.wynime.models.SubjectRecommendationDto
import com.wynime.utils.platform.Uuid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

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
    operator fun invoke(subjectId: Int, cachedTags: () -> List<String>): Flow<PagingData<SubjectRecommendation>>
}

class GetSubjectRecommendationUseCaseImpl(private val service: SubjectService) : GetSubjectRecommendationUseCase {
    override fun invoke(
        subjectId: Int,
        cachedTags: () -> List<String>,
    ): Flow<PagingData<SubjectRecommendation>> = flow {
        var tags: List<String>? = null
        var related: List<SubjectRecommendationDto>? = null
        emitAll(
            recommendationPagingFlow(
                RECOMMENDATION_PAGE_SIZE,
                RECOMMENDATION_LIMIT,
                { item: SubjectRecommendationDto -> item.subjectId ?: item.uri ?: item.subjectName },
                { offset ->
                    val items = related ?: service.getSubjectRecommendations(subjectId, RECOMMENDATION_LIMIT + 1)
                        .also { related = it }
                    val end = minOf(offset + RECOMMENDATION_PAGE_SIZE, items.size)
                    RecommendationPage(items.subList(offset, end), end.takeIf { it < items.size })
                },
                { offset ->
                    val activeTags = tags ?: cachedTags()
                        .ifEmpty { service.getSubjectRecommendationTags(subjectId) }
                        .asSequence()
                        .map(String::trim)
                        .filter(String::isNotEmpty)
                        .distinct()
                        .take(2)
                        .toList()
                        .also { tags = it }
                    if (activeTags.isEmpty()) {
                        null
                    } else {
                        // The broader query starts after the primary query's offset range.
                        val broadSearch = offset >= RECOMMENDATION_CANDIDATE_LIMIT
                        val queryBase = if (broadSearch) RECOMMENDATION_CANDIDATE_LIMIT else 0
                        val queryTags = if (broadSearch) activeTags.take(1) else activeTags
                        val page = service.searchSubjectRecommendations(
                            queryTags,
                            RECOMMENDATION_PAGE_SIZE,
                            offset - queryBase,
                        )
                        val nextOffset = page.nextOffset?.takeIf { it < RECOMMENDATION_CANDIDATE_LIMIT }
                            ?.plus(queryBase)
                            ?: RECOMMENDATION_CANDIDATE_LIMIT.takeIf { !broadSearch && activeTags.size > 1 }
                        RecommendationPage(page.items, nextOffset)
                    }
                },
                filter = { it.subjectId != subjectId.toLong() },
            ).map { data -> data.map { it.toSubjectRecommendation() } },
        )
    }
}

private const val RECOMMENDATION_PAGE_SIZE = 5
private const val RECOMMENDATION_LIMIT = 15
private const val RECOMMENDATION_CANDIDATE_LIMIT = 50

private fun SubjectRecommendationDto.toSubjectRecommendation() = SubjectRecommendation(
    subjectId = subjectId,
    name = subjectName,
    nameCn = subjectNameCn,
    desc1 = desc1,
    desc2 = desc2,
    imageUrl = imageUrl,
    uri = uri,
)
