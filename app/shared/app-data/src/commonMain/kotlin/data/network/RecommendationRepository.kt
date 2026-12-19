package com.wynime.app.data.network

import androidx.paging.PagingData
import com.wynime.app.data.models.preference.NsfwMode
import com.wynime.app.data.models.recommend.RecommendedItemInfo
import com.wynime.app.data.models.recommend.RecommendedSubjectInfo
import com.wynime.app.data.models.recommend.id
import com.wynime.app.data.models.trending.TrendingSubjectInfo
import com.wynime.app.data.persistent.database.dao.SubjectCollectionDao
import com.wynime.app.data.repository.RepositoryException
import com.wynime.app.data.repository.subject.BangumiTrackingMetadataRepository
import com.wynime.app.data.repository.user.SettingsRepository
import com.wynime.app.data.repository.user.TokenRepository
import com.wynime.datasources.api.topic.UnifiedCollectionType
import com.wynime.datasources.bangumi.models.BangumiSubjectType
import com.wynime.utils.coroutines.IO_
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlin.coroutines.CoroutineContext
import kotlin.math.ln

class RecommendationRepository(
    private val trendsRepository: TrendsRepository,
    private val settingsRepository: SettingsRepository,
    private val calendarRepository: BangumiCalendarRepository,
    private val tokenRepository: TokenRepository,
    private val trackingMetadata: BangumiTrackingMetadataRepository,
    private val subjectCollectionDao: SubjectCollectionDao,
    private val ioDispatcher: CoroutineContext = Dispatchers.IO_,
) {
    private val logger = logger<RecommendationRepository>()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendedSubjectsPager(): Flow<PagingData<RecommendedItemInfo>> {
        val account = combine(tokenRepository.refreshToken, tokenRepository.session) { _, _ ->
            trackingMetadata.accountKey()
        }.distinctUntilChanged()
        val nsfw = settingsRepository.uiSettings.flow.map { it.searchSettings.effectiveNsfwMode }.distinctUntilChanged()
        return combine(account, nsfw, ::Pair).flatMapLatest { (accountKey, nsfwMode) ->
            flow {
                val preferences = try {
                    withContext(ioDispatcher) { localPreferences(accountKey) }
                } catch (e: Exception) {
                    val failure = RepositoryException.wrapOrThrowCancellation(e)
                    logger.warn(failure) { "Could not read cached Bangumi collection preferences" }
                    RecommendationPreferences()
                }
                var calendar: List<RecommendedSubjectInfo>? = null
                emitAll(
                    recommendationPagingFlow<RecommendedItemInfo>(
                        PAGE_SIZE,
                        RECOMMENDATION_LIMIT,
                        { it.id },
                        { offset ->
                            val page = trendsRepository.getRecommendationPage(offset)
                            RecommendationPage(
                                rank(page.items.mapIndexed { index, item -> item.toCandidate(index) }, preferences, nsfwMode),
                                page.nextOffset?.takeIf { it < TRENDING_CANDIDATE_LIMIT },
                            )
                        },
                        { offset ->
                            val items = calendar ?: rank(
                                calendarRepository.getCalendarDays()
                                    .flatMap { it.items }
                                    .filter { it.type == BangumiSubjectType.Anime.value }
                                    .mapIndexed { index, item -> item.toCandidate(index) },
                                preferences,
                                nsfwMode,
                            ).also { calendar = it }
                            val end = minOf(offset + PAGE_SIZE, items.size)
                            RecommendationPage(items.subList(offset, end), end.takeIf { it < items.size })
                        },
                    ),
                )
            }
        }
    }

    private suspend fun localPreferences(accountKey: String): RecommendationPreferences {
        val ids = trackingMetadata.metadataFor(accountKey).asSequence()
            .filter {
                it.localDeletedAt == null &&
                    (it.pendingType ?: it.lastSyncedType) != UnifiedCollectionType.NOT_COLLECTED.name
            }
            .sortedByDescending { maxOf(it.lastLocalModifiedAt, it.remoteUpdatedAt ?: 0L) }
            .map { it.subjectId }
            .toList()
        if (ids.isEmpty()) return RecommendationPreferences()

        val recent = subjectCollectionDao.listByIds(ids.take(PREFERENCE_TAG_LIMIT))
        val collectedIds = ids.toMutableSet()
        val preferredTags = mutableSetOf<String>()
        for (entry in recent) {
            if (entry.collectionType == UnifiedCollectionType.NOT_COLLECTED) {
                collectedIds.remove(entry.subjectId)
            } else {
                preferredTags.addAll(entry.selfRatingInfo.tags)
                entry.tags.mapTo(preferredTags) { it.name }
            }
        }
        return RecommendationPreferences(
            collectedIds = collectedIds,
            tags = preferredTags.map(String::trim).filter(String::isNotEmpty).toSet(),
        )
    }

    private fun rank(
        candidates: List<BangumiRecommendationCandidate>,
        preferences: RecommendationPreferences,
        nsfwMode: NsfwMode,
    ): List<RecommendedSubjectInfo> =
        rankBangumiRecommendations(candidates, preferences, nsfwMode, RECOMMENDATION_LIMIT)
            .map { candidate ->
                RecommendedSubjectInfo(
                    bangumiId = candidate.id,
                    nameCn = candidate.nameCn,
                    name = candidate.name,
                    imageLarge = candidate.imageLarge,
                    nsfw = candidate.nsfw,
                    score = candidate.score,
                    scoreCount = candidate.scoreCount,
                    airDate = candidate.airDate,
                )
            }

    private fun TrendingSubjectInfo.toCandidate(sourceOrder: Int) = BangumiRecommendationCandidate(
        id = bangumiId,
        name = name,
        nameCn = nameCn,
        imageLarge = imageLarge,
        nsfw = nsfw,
        score = score,
        scoreCount = scoreCount,
        rank = rank,
        tags = tags,
        airDate = airDate,
        trendingCount = trendingCount,
        sourceOrder = sourceOrder,
    )

    private fun BangumiCalendarEntry.toCandidate(sourceOrder: Int) = BangumiRecommendationCandidate(
        id = id,
        name = name,
        nameCn = nameCn,
        imageLarge = imageLarge,
        nsfw = nsfw,
        airDate = airDate,
        sourceOrder = sourceOrder,
    )

    private companion object {
        const val PAGE_SIZE = 12
        const val RECOMMENDATION_LIMIT = 50
        const val PREFERENCE_TAG_LIMIT = 100
        const val TRENDING_CANDIDATE_LIMIT = 60
    }
}

internal data class RecommendationPreferences(
    val collectedIds: Set<Int> = emptySet(),
    val tags: Set<String> = emptySet(),
)

internal data class BangumiRecommendationCandidate(
    val id: Int,
    val name: String,
    val nameCn: String,
    val imageLarge: String,
    val nsfw: Boolean = false,
    val score: Double = 0.0,
    val scoreCount: Int = 0,
    val rank: Int = 0,
    val tags: List<String> = emptyList(),
    val airDate: LocalDate? = null,
    val trendingCount: Int = 0,
    val sourceOrder: Int = 0,
)

internal fun rankBangumiRecommendations(
    candidates: List<BangumiRecommendationCandidate>,
    preferences: RecommendationPreferences,
    nsfwMode: NsfwMode,
    limit: Int,
): List<BangumiRecommendationCandidate> {
    return candidates
        .asSequence()
        .filter { nsfwMode != NsfwMode.HIDE || !it.nsfw }
        .filterNot { it.id in preferences.collectedIds }
        .distinctBy { it.id }
        .map { candidate ->
            val tagOverlap = candidate.tags.count { it in preferences.tags }
            val airingBonus = if (candidate.airDate != null) 4.0 else 0.0
            val ratingBonus = candidate.score.coerceIn(0.0, 10.0) * 2.0
            val ratingConfidence = ln((candidate.scoreCount + 1).toDouble()).coerceAtMost(8.0)
            val rankBonus = if (candidate.rank > 0) 2.0 / candidate.rank.coerceAtLeast(1) else 0.0
            val trendingBonus = ln((candidate.trendingCount + 1).toDouble())
            val personalizationBonus = tagOverlap * 5.0
            ScoredBangumiRecommendation(
                candidate = candidate,
                score = ratingBonus + ratingConfidence + rankBonus + trendingBonus + airingBonus + personalizationBonus,
            )
        }
        .sortedWith(
            compareByDescending<ScoredBangumiRecommendation> { it.score }
                .thenBy { it.candidate.sourceOrder }
                .thenBy { it.candidate.id },
        )
        .take(limit.coerceAtLeast(0))
        .map { it.candidate }
        .toList()
}

private data class ScoredBangumiRecommendation(
    val candidate: BangumiRecommendationCandidate,
    val score: Double,
)
