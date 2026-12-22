package com.wynime.app.data.repository.subject

// Pure DTO/entity mappers split out of SubjectCollectionRepository.kt (phase 5/6).
import androidx.paging.LoadType
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import androidx.paging.map
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retry
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import com.wynime.app.data.models.bangumi.BangumiSyncState
import com.wynime.app.data.models.episode.EpisodeCollectionInfo
import com.wynime.app.data.models.episode.EpisodeInfo
import com.wynime.app.data.models.preference.NsfwMode
import com.wynime.app.data.models.subject.RatingCounts
import com.wynime.app.data.models.subject.RatingInfo
import com.wynime.app.data.models.subject.SelfRatingInfo
import com.wynime.app.data.models.subject.SubjectAiringInfo
import com.wynime.app.data.models.subject.SubjectCollectionCounts
import com.wynime.app.data.models.subject.SubjectCollectionInfo
import com.wynime.app.data.models.subject.SubjectCollectionStats
import com.wynime.app.data.models.subject.SubjectInfo
import com.wynime.app.data.models.subject.SubjectProgressInfo
import com.wynime.app.data.models.subject.SubjectRecurrence
import com.wynime.app.data.models.subject.SubjectTmdbArt
import com.wynime.app.data.models.subject.Tag
import com.wynime.app.data.models.subject.TmdbImage
import com.wynime.app.data.network.EpisodeService
import com.wynime.app.data.network.SubjectService
import com.wynime.app.data.network.SubjectCollectionPage
import com.wynime.app.data.persistent.database.WynimeDatabase
import com.wynime.app.data.persistent.database.dao.EpisodeCollectionDao
import com.wynime.app.data.persistent.database.dao.EpisodeCollectionEntity
import com.wynime.app.data.persistent.database.dao.SubjectCollectionDao
import com.wynime.app.data.persistent.database.dao.SubjectCollectionEntity
import com.wynime.app.data.persistent.database.dao.SubjectRelations
import com.wynime.app.data.persistent.database.dao.SubjectRelationsDao
import com.wynime.app.data.persistent.database.dao.deleteAll
import com.wynime.app.data.persistent.database.dao.filterMostRecentUpdated
import com.wynime.app.data.repository.Repository
import com.wynime.app.data.repository.RepositoryAuthorizationException
import com.wynime.app.data.repository.RepositoryException
import com.wynime.app.data.repository.RepositoryRequestError
import com.wynime.app.data.repository.episode.EpisodeCollectionRepository
import com.wynime.app.data.repository.episode.toEpisodeCollectionInfo
import com.wynime.app.data.repository.shouldRetry
import com.wynime.app.domain.search.SubjectType
import com.wynime.app.domain.session.SessionStateProvider
import com.wynime.app.domain.session.checkAccessBangumiApiNow
import com.wynime.app.domain.session.restartOnNewLogin
import com.wynime.models.AnimeRecurrenceDto
import com.wynime.models.CollectionTypeDto
import com.wynime.models.EpisodeCollectionDto
import com.wynime.models.EpisodeCollectionTypeDto
import com.wynime.models.EpisodeTypeDto
import com.wynime.models.FavouriteDto
import com.wynime.models.SelfRatingInfoDto
import com.wynime.models.SubjectCollectionDto
import com.wynime.models.SubjectRelationsDto
import com.wynime.models.TagDto
import com.wynime.models.TmdbImageDto
import com.wynime.models.TmdbSubjectArtDto
import com.wynime.models.UpdateSubjectCollectionRequestDto
import com.wynime.datasources.api.EpisodeSort
import com.wynime.datasources.api.EpisodeType
import com.wynime.datasources.api.PackedDate
import com.wynime.datasources.api.topic.UnifiedCollectionType
import com.wynime.datasources.bangumi.processing.toSubjectCollectionType
import com.wynime.utils.coroutines.combine
import com.wynime.utils.coroutines.flows.flowOfEmptyList
import com.wynime.utils.logging.debug
import com.wynime.utils.logging.info
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn
import com.wynime.utils.platform.annotations.TestOnly
import com.wynime.utils.platform.currentTimeMillis
import com.wynime.utils.serialization.BigNum
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

fun <T : Any> calculateIndexBasedLoadInfo(
    loadType: LoadType,
    state: PagingState<Int, T>
): LoadInfo? {
    return when (loadType) {
        LoadType.REFRESH -> {
            LoadInfo(0, state.config.pageSize)
        }

        LoadType.PREPEND -> {
            val firstLoadedPage = state.pages.firstOrNull()
            if (firstLoadedPage != null) {
                if (firstLoadedPage.itemsBefore == 0) {

                    return null
                }
                val offset = firstLoadedPage.itemsBefore - state.config.pageSize
                if (offset >= 0) {
                    LoadInfo(
                        offset,
                        state.config.pageSize,
                    )
                } else {
                    LoadInfo(
                        0,
                        (state.config.pageSize + offset).coerceAtLeast(1),
                    )
                }
            } else {
                LoadInfo(
                    0,
                    state.config.pageSize,
                )
            }
        }

        LoadType.APPEND -> {
            val lastLoadedPage = state.pages.lastOrNull()

            val offset = if (lastLoadedPage != null) {
                lastLoadedPage.itemsBefore + lastLoadedPage.data.size
            } else {
                0
            }
            LoadInfo(
                offset,
                state.config.pageSize,
            )
        }
    }
}

fun SubjectCollectionDto.toEntity(
    lastFetched: Long,
    aliasesFetched: Boolean = true,
): SubjectCollectionEntity {
    return SubjectCollectionEntity(
        subjectId = id.toInt(),
        name = name,
        nameCn = nameCn,
        summary = summary,
        nsfw = nsfw,
        imageLarge = imageLarge,
        imageThumb = imageThumb,
        totalEpisodes = episodes.size,
        airDate = PackedDate.parseFromDate(airDate),
        aliases = aliases,
        aliasesFetched = aliasesFetched,
        tags = tags.map { it.toTag() },
        collectionStats = favorite.toSubjectCollectionStats(),
        ratingInfo = RatingInfo(
            rank = rank ?: 0,
            total = scoreDetails.values.sum(),
            count = RatingCounts(
                s1 = scoreDetails["1"] ?: 0,
                s2 = scoreDetails["2"] ?: 0,
                s3 = scoreDetails["3"] ?: 0,
                s4 = scoreDetails["4"] ?: 0,
                s5 = scoreDetails["5"] ?: 0,
                s6 = scoreDetails["6"] ?: 0,
                s7 = scoreDetails["7"] ?: 0,
                s8 = scoreDetails["8"] ?: 0,
                s9 = scoreDetails["9"] ?: 0,
                s10 = scoreDetails["10"] ?: 0,
            ),
            score = score ?: "0",
        ),
        completeDate = PackedDate.Invalid,
        selfRatingInfo = selfRating.toSelfRatingInfo(),
        collectionType = collectionType.toUnifiedCollectionType(),
        recurrence = airingInfo?.recurrence?.toSubjectRecurrence(),
        relations = relations.toSubjectRelationsEntity(),
        tmdbArt = tmdbArt?.toSubjectTmdbArt(),
        lastUpdated = updatedAt?.let { Instant.parse(it) }?.toEpochMilliseconds() ?: 0,
        lastFetched = lastFetched,
        cachedStaffUpdated = 0,
        cachedCharactersUpdated = 0,
    )
}

internal fun SubjectCollectionDto.toLightweightEntity(
    existing: SubjectCollectionEntity?,
    episodeCount: Int?,
    lastFetched: Long,
): SubjectCollectionEntity {
    val remote = toEntity(lastFetched, aliasesFetched = false)
    if (existing == null) {
        return remote.copy(totalEpisodes = episodeCount ?: remote.totalEpisodes)
    }
    return remote.copy(
        name = name.ifBlank { existing.name },
        nameCn = nameCn.ifBlank { existing.nameCn },
        summary = summary.ifBlank { existing.summary },
        nsfw = existing.nsfw,
        imageLarge = imageLarge.ifBlank { existing.imageLarge },
        imageThumb = imageThumb.ifBlank { existing.imageThumb },
        totalEpisodes = episodeCount?.takeIf { it > 0 } ?: existing.totalEpisodes,
        airDate = if (airDate.isBlank()) existing.airDate else remote.airDate,
        aliases = aliases.ifEmpty { existing.aliases },
        aliasesFetched = existing.aliasesFetched,
        tags = tags.map { it.toTag() }.ifEmpty { existing.tags },
        collectionStats = existing.collectionStats,
        ratingInfo = existing.ratingInfo.copy(
            score = remote.ratingInfo.score.takeUnless { it == "0" } ?: existing.ratingInfo.score,
        ),
        completeDate = existing.completeDate,
        recurrence = existing.recurrence,
        relations = existing.relations,
        tmdbArt = existing.tmdbArt,
        cachedStaffUpdated = existing.cachedStaffUpdated,
        cachedCharactersUpdated = existing.cachedCharactersUpdated,
    )
}

private fun TmdbSubjectArtDto.toSubjectTmdbArt(): SubjectTmdbArt = SubjectTmdbArt(
    backdrops = backdrops.map { it.toTmdbImage() },
    posters = posters.mapValues { it.value.toTmdbImage() },
    logos = logos.mapValues { it.value.toTmdbImage() },
)

private fun TmdbImageDto.toTmdbImage(): TmdbImage = TmdbImage(medium = medium, large = large, vector = vector)

data class OfflineSubjectDisplayInfo(
    val subjectId: Int,
    val displayName: String,
    val imageLarge: String,

    val imageThumb: String,
    val totalEpisodes: Int,
)

fun SubjectRelationsDto.toSubjectRelationsEntity(): SubjectRelations {
    return SubjectRelations(
        seriesMainSubjectIds,
        seriesMainSubjectNames,
        sequelSubjects,
        sequelSubjectNames,
    )
}

fun TagDto.toTag(): Tag = Tag(
    name = name,
    count = count,
)

fun FavouriteDto.toSubjectCollectionStats(): SubjectCollectionStats {
    return SubjectCollectionStats(
        wish = wish,
        doing = doing,
        done = done,
        onHold = onHold,
        dropped = dropped,
    )
}

fun AnimeRecurrenceDto.toSubjectRecurrence(): SubjectRecurrence? {
    return SubjectRecurrence(
        Instant.parse(startTime),
        interval = intervalMillis.milliseconds,
    )
}

fun CollectionTypeDto?.toUnifiedCollectionType(): UnifiedCollectionType {
    return when (this) {
        CollectionTypeDto.WISH -> UnifiedCollectionType.WISH
        CollectionTypeDto.DOING -> UnifiedCollectionType.DOING
        CollectionTypeDto.DONE -> UnifiedCollectionType.DONE
        CollectionTypeDto.ON_HOLD -> UnifiedCollectionType.ON_HOLD
        CollectionTypeDto.DROPPED -> UnifiedCollectionType.DROPPED
        null -> UnifiedCollectionType.NOT_COLLECTED
    }
}

fun EpisodeCollectionDto.toEntity1(
    subjectId: Int,
    lastFetched: Long,
): EpisodeCollectionEntity {
    return EpisodeCollectionEntity(
        subjectId = subjectId,
        episodeId = episodeId.toInt(),
        episodeType = type.toEpisodeType(),
        name = name,
        nameCn = nameCn,
        airDate = airdate?.let { PackedDate.parseFromDate(it) } ?: PackedDate.Invalid,
        comment = 0,
        desc = description,
        sort = EpisodeSort(BigNum(sort), type.toEpisodeType()),
        ep = ep?.let { EpisodeSort(BigNum(it), type.toEpisodeType()) },
        sortNumber = sort.toFloatOrNull() ?: 0f,
        imageMedium = imageMedium,
        imageLarge = imageLarge,
        selfCollectionType = collectionType.toUnifiedCollectionType(),
        lastFetched = lastFetched,
    )
}

fun EpisodeTypeDto.toEpisodeType(): EpisodeType? {
    return when (this) {
        EpisodeTypeDto.MAIN -> EpisodeType.MainStory
        EpisodeTypeDto.SPECIAL -> EpisodeType.SP
        EpisodeTypeDto.OP -> EpisodeType.OP
        EpisodeTypeDto.ED -> EpisodeType.ED
        EpisodeTypeDto.TRAILER -> EpisodeType.PV
        EpisodeTypeDto.MAD -> EpisodeType.MAD
        EpisodeTypeDto.OTHER -> null
    }
}

fun EpisodeCollectionTypeDto?.toUnifiedCollectionType(): UnifiedCollectionType {
    return when (this) {
        null -> UnifiedCollectionType.NOT_COLLECTED
        EpisodeCollectionTypeDto.DONE -> UnifiedCollectionType.DONE
    }
}

fun SelfRatingInfoDto.toSelfRatingInfo(): SelfRatingInfo {
    return SelfRatingInfo(
        score = score, comment = comment, tags = tags, isPrivate = isPrivate,
    )
}

fun UnifiedCollectionType.toWynimeSubjectCollectionType(): CollectionTypeDto? {
    return when (this) {
        UnifiedCollectionType.WISH -> CollectionTypeDto.WISH
        UnifiedCollectionType.DOING -> CollectionTypeDto.DOING
        UnifiedCollectionType.DONE -> CollectionTypeDto.DONE
        UnifiedCollectionType.ON_HOLD -> CollectionTypeDto.ON_HOLD
        UnifiedCollectionType.DROPPED -> CollectionTypeDto.DROPPED
        UnifiedCollectionType.NOT_COLLECTED -> null
    }
}


/**
 * 評分 partial update 合併：null 代表未變更，保留現值。
 * 直連 Bangumi 時送合併結果，未變更的 tags/score/private 不被預設值清空。
 */
internal fun mergeRatingPartialUpdate(
    current: SelfRatingInfo?,
    score: Int?,
    comment: String?,
    tags: List<String>?,
    isPrivate: Boolean?,
): SelfRatingInfo = SelfRatingInfo(
    score = score ?: current?.score ?: 0,
    comment = comment ?: current?.comment,
    tags = tags ?: current?.tags.orEmpty(),
    isPrivate = isPrivate ?: current?.isPrivate ?: false,
)
