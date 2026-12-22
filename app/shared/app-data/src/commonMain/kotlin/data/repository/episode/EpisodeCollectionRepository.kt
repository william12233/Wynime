package com.wynime.app.data.repository.episode

import androidx.paging.*
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.wynime.app.data.models.episode.EpisodeCollectionInfo
import com.wynime.app.data.models.episode.EpisodeInfo
import com.wynime.app.data.network.EpisodeService
import com.wynime.app.data.network.toBangumiEpType
import com.wynime.app.data.persistent.database.dao.EpisodeCollectionDao
import com.wynime.app.data.persistent.database.dao.EpisodeCollectionEntity
import com.wynime.app.data.persistent.database.dao.SubjectCollectionDao
import com.wynime.app.data.persistent.database.dao.SubjectCollectionEntity
import com.wynime.app.data.repository.Repository
import com.wynime.app.data.repository.RepositoryException
import com.wynime.app.data.repository.RepositoryRequestError
import com.wynime.app.data.repository.subject.GetEpisodeTypeFiltersUseCase
import com.wynime.app.data.repository.subject.SubjectCollectionRepository
import com.wynime.app.data.repository.subject.toEpisodeType
import com.wynime.app.data.repository.subject.toUnifiedCollectionType
import com.wynime.app.domain.episode.EpisodeCollections
import com.wynime.models.EpisodeCollectionDto
import com.wynime.datasources.api.EpisodeSort
import com.wynime.datasources.api.PackedDate
import com.wynime.datasources.api.topic.UnifiedCollectionType
import com.wynime.datasources.api.topic.isDoneOrDropped
import com.wynime.utils.logging.warn
import com.wynime.utils.platform.currentTimeMillis
import com.wynime.utils.serialization.BigNum
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

class EpisodeCollectionRepository(
    private val subjectDao: SubjectCollectionDao,
    private val episodeCollectionDao: EpisodeCollectionDao,
    private val episodeService: EpisodeService,
    subjectCollectionRepository: Lazy<SubjectCollectionRepository>,
    private val getEpisodeTypeFiltersUseCase: GetEpisodeTypeFiltersUseCase,
    defaultDispatcher: CoroutineContext = Dispatchers.Default,
    private val cacheExpiry: Duration = 1.hours,
    private val pendingSyncEnqueuer: EpisodeCollectionSyncEnqueuer? = null,
    private val episodeCatalogRepository: EpisodeCatalogRepository? = null,
) : Repository(defaultDispatcher) {

    private val subjectCollectionRepository by subjectCollectionRepository

    data class CachedCatalog(val episodes: List<EpisodeCollectionInfo>, val isComplete: Boolean)

    private val episodeChangeMutex = Mutex()

    fun cachedCatalogFlow(subjectId: Int): Flow<CachedCatalog> =
        combine(episodeCollectionDao.filterBySubjectId(subjectId), subjectDao.findById(subjectId)) { episodes, subject ->
            CachedCatalog(
                episodes = episodes.map { it.toEpisodeCollectionInfo() },
                isComplete = subject != null && subject.totalEpisodes > 0 &&
                    episodes.count { it.lastFetched > 0 } == subject.totalEpisodes,
            )
        }.distinctUntilChanged().flowOn(defaultDispatcher)

    private fun EpisodeCollectionEntity.isExpired(): Boolean {
        return (currentTimeMillis() - lastFetched).milliseconds > cacheExpiry
    }

    private fun SubjectCollectionEntity.isExpired(): Boolean {
        return (currentTimeMillis() - lastFetched).milliseconds > cacheExpiry
    }

    fun episodeCollectionInfoFlow(subjectId: Int, episodeId: Int): Flow<EpisodeCollectionInfo> = channelFlow {
        var refresh: Job? = null
        val hasUsableEpisode = atomic(false)
        val catalog = episodeCatalogRepository?.catalogFlow(subjectId) ?: flowOf(null)
        combine(episodeCollectionDao.findByEpisodeId(episodeId), catalog) { entity, catalogSnapshot ->
            entity?.takeIf { it.subjectId == subjectId } to catalogSnapshot?.episodes?.firstOrNull { it.episodeId == episodeId }
        }.collect { (local, publicInfo) ->
            val cached = local?.toEpisodeCollectionInfo()
                ?: publicInfo?.let { EpisodeCollectionInfo(it, UnifiedCollectionType.NOT_COLLECTED) }
            if (cached != null) {
                hasUsableEpisode.value = true
                send(cached)
            }
            if ((local == null || local.isExpired()) && refresh?.isActive != true) {
                refresh = launch {
                    try {
                        val publicEpisode = if (!hasUsableEpisode.value) {
                            try {
                                episodeService.getEpisodeInfoById(subjectId, episodeId)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                logger.warn(e) { "Initial episode info load failed for subject $subjectId episode $episodeId" }
                                null
                            }?.also { info ->
                                val initial = EpisodeCollectionInfo(info, UnifiedCollectionType.NOT_COLLECTED)
                                hasUsableEpisode.value = true
                                send(initial)
                            }
                        } else null
                        val remote = episodeService.getEpisodeCollectionById(subjectId, episodeId, publicEpisode)
                        if (remote == null) {
                            if (!hasUsableEpisode.value) throw NoSuchElementException("Episode $episodeId not found")
                            return@launch
                        }
                        episodeChangeMutex.withLock {
                            val current = episodeCollectionDao.findByEpisodeId(episodeId).first()
                            if (current != null && current.subjectId != subjectId) return@withLock
                            val updated = remote.copy(collectionType = current?.selfCollectionType ?: remote.collectionType)
                            episodeCollectionDao.upsert(updated.toEntity(subjectId))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (!hasUsableEpisode.value) throw e
                        logger.warn(e) { "Failed to refresh episode $episodeId; continuing with local data" }
                    }
                }
            }
        }
    }.distinctUntilChanged().flowOn(defaultDispatcher)

    fun subjectEpisodeCollectionInfosFlow(
        subjectId: Int,
    ): Flow<List<EpisodeCollectionInfo>> = subjectCollectionRepository.subjectCollectionFlow(subjectId).map {
        it.episodes
    }.flowOn(defaultDispatcher)

    private suspend fun shouldUseCache(
        allowCached: Boolean,
        cachedEpisodes: List<EpisodeCollectionEntity>,
        subjectId: Int,
    ): Boolean {
        if (!allowCached) return false
        if (cachedEpisodes.isEmpty()) {
            subjectDao.findById(subjectId).first()
                ?.takeIf { !it.isExpired() }
                ?.totalEpisodes
                ?:
                return false

            return false
        }

        val lastUpdated = cachedEpisodes.maxOf { it.lastFetched }
        return (currentTimeMillis() - lastUpdated).milliseconds <= cacheExpiry
    }

    fun subjectEpisodeCollectionsPager(
        subjectId: Int,
        pagingConfig: PagingConfig = defaultPagingConfig,
    ): Flow<PagingData<EpisodeCollectionInfo>> = Pager(
        config = pagingConfig,
        remoteMediator = EpisodeCollectionsRemoteMediator(
            episodeCollectionDao, episodeService,
            subjectId,
        ),
        pagingSourceFactory = {
            episodeCollectionDao.filterBySubjectIdPaging(subjectId)
        },
    ).flow.map { data ->
        data.map {
            it.toEpisodeCollectionInfo()
        }
    }.flowOn(defaultDispatcher)

    suspend fun setAllEpisodesWatched(subjectId: Int) = withContext(defaultDispatcher) {
        val subject = subjectDao.findById(subjectId).first()
        if (subject == null || subject.collectionType == UnifiedCollectionType.NOT_COLLECTED) {
            logger.warn { "User has not yet collected subject $subjectId when setting all episodes watched." }
            return@withContext
        }
        val episodeIds = subjectEpisodeCollectionInfosFlow(subjectId)
            .first()
            .map { it.episodeId }

        if (episodeIds.isEmpty()) return@withContext
        episodeCollectionDao.setAllEpisodesWatched(subjectId)
        val pending = episodeIds.map { episodeId ->
            EpisodeCollectionPendingChange(
                subjectId = subjectId,
                episodeId = episodeId,
                collectionType = UnifiedCollectionType.DONE,
                modifiedAt = currentTimeMillis(),
            )
        }
        if (pendingSyncEnqueuer != null) {
            pendingSyncEnqueuer.enqueue(pending)
        } else {
            val updated = episodeService.setEpisodeCollection(subjectId, episodeIds, UnifiedCollectionType.DONE)
            if (!updated) {
                throw RepositoryRequestError("Bangumi 沒有接受條目進度更新：subject=$subjectId")
            }
        }
    }

    suspend fun setEpisodeCollectionType(
        subjectId: Int,
        episodeId: Int,
        collectionType: UnifiedCollectionType,
    ) = withContext(defaultDispatcher) {
        episodeChangeMutex.withLock {
            if (isCollected(subjectId)) {
                updateEpisodeCollectionType(subjectId, episodeId, collectionType)
            }
        }
    }

    suspend fun changeKnownEpisodeCollectionType(
        subjectId: Int,
        episode: EpisodeInfo,
        collectionType: UnifiedCollectionType,
    ): Boolean = changeKnownEpisode(subjectId, episode) { collectionType }

    suspend fun toggleEpisodeWatched(subjectId: Int, episode: EpisodeInfo): Boolean =
        changeKnownEpisode(subjectId, episode) { current ->
            if (current.isDoneOrDropped()) UnifiedCollectionType.NOT_COLLECTED else UnifiedCollectionType.DONE
        }

    private suspend fun changeKnownEpisode(
        subjectId: Int,
        episode: EpisodeInfo,
        collectionType: (UnifiedCollectionType) -> UnifiedCollectionType,
    ): Boolean = withContext(defaultDispatcher) {
        episodeChangeMutex.withLock {
            if (!isCollected(subjectId)) return@withLock false
            episodeCollectionDao.insertIfAbsent(
                EpisodeCollectionInfo(episode, UnifiedCollectionType.NOT_COLLECTED).toEntity(subjectId, lastFetched = 0),
            )
            val current = episodeCollectionDao.findByEpisodeId(episode.episodeId).first()
            if (current?.subjectId != subjectId) return@withLock false
            val updated = collectionType(current.selfCollectionType)
            if (current.selfCollectionType != updated) {
                withContext(NonCancellable) {
                    updateEpisodeCollectionType(subjectId, episode.episodeId, updated)
                }
            }
            true
        }
    }

    private suspend fun isCollected(subjectId: Int): Boolean {
        val subject = subjectDao.findById(subjectId).first()
        return subject != null && subject.collectionType != UnifiedCollectionType.NOT_COLLECTED
    }

    private suspend fun updateEpisodeCollectionType(
        subjectId: Int,
        episodeId: Int,
        collectionType: UnifiedCollectionType,
    ) {
        episodeCollectionDao.updateSelfCollectionType(subjectId, episodeId, collectionType)
        val pending = EpisodeCollectionPendingChange(
            subjectId = subjectId,
            episodeId = episodeId,
            collectionType = collectionType,
            modifiedAt = currentTimeMillis(),
        )
        if (pendingSyncEnqueuer != null) {
            pendingSyncEnqueuer.enqueue(listOf(pending))
        } else {
            val updated = episodeService.setEpisodeCollection(subjectId, listOf(episodeId), collectionType)
            if (!updated) {
                throw RepositoryRequestError(
                    "Bangumi 沒有接受條目進度更新：subject=$subjectId episode=$episodeId",
                )
            }
        }
    }

    suspend fun getEpisodeCollectionType(
        subjectId: Int,
        episodeId: Int,
        allowNetwork: Boolean,
    ): UnifiedCollectionType? = withContext(defaultDispatcher) {
        try {
            val local = episodeCollectionDao.findByEpisodeId(episodeId).first()

            if (!allowNetwork || (local != null && !local.isExpired())) {
                return@withContext local?.selfCollectionType
            }
            episodeService.getEpisodeCollectionById(subjectId, episodeId)?.collectionType
        } catch (e: Throwable) {
            throw RepositoryException.wrapOrThrowCancellation(e)
        }
    }

    fun subjectCompletedFlow(subjectId: Int): Flow<Boolean> {
        return subjectEpisodeCollectionInfosFlow(subjectId)
            .combine(subjectCollectionRepository.subjectCollectionFlow(subjectId)) { epCollection, subject ->
                EpisodeCollections.isSubjectCompleted(epCollection.map { it.episodeInfo }, subject.recurrence)
            }
    }

    private inner class EpisodeCollectionsRemoteMediator<T : Any>(
        private val episodeCollectionDao: EpisodeCollectionDao,
        private val episodeService: EpisodeService,
        val subjectId: Int,
    ) : RemoteMediator<Int, T>() {
        private var nextOffset: Int? = null
        private var refreshOriginalIds: Set<Int>? = null
        private val refreshSeenIds = mutableSetOf<Int>()

        override suspend fun initialize(): InitializeAction {
            return withContext(defaultDispatcher) {
                if ((currentTimeMillis() - episodeCollectionDao.lastFetched(subjectId)).milliseconds > cacheExpiry) {
                    InitializeAction.LAUNCH_INITIAL_REFRESH
                } else {
                    InitializeAction.SKIP_INITIAL_REFRESH
                }
            }
        }

        override suspend fun load(
            loadType: LoadType,
            state: PagingState<Int, T>,
        ): MediatorResult = withContext(defaultDispatcher) {
            if (subjectDao.findById(subjectId).first()?.collectionType == UnifiedCollectionType.NOT_COLLECTED) {
                return@withContext MediatorResult.Success(endOfPaginationReached = true)
            }

            val episodeTypes = getEpisodeTypeFiltersUseCase().first()
            val offset = when (loadType) {
                LoadType.REFRESH -> {
                    nextOffset = 0
                    refreshSeenIds.clear()
                    val cached = episodeCollectionDao.filterBySubjectId(subjectId).first()
                    val selectedIds = cached
                        .filter { episodeTypes.isEmpty() || it.episodeType in episodeTypes }
                        .mapTo(HashSet()) { it.episodeId }
                    refreshOriginalIds = selectedIds
                    0
                }
                LoadType.PREPEND -> return@withContext MediatorResult.Success(endOfPaginationReached = true)
                LoadType.APPEND -> nextOffset ?: state.pages.sumOf { it.data.size }.also { nextOffset = it }
            }

            try {
                val episodes = episodeService.getEpisodeCollectionInfosPaged(
                    subjectId,

                    episodeType = episodeTypes.singleOrNull()?.toBangumiEpType(),
                    offset = offset,
                    limit = state.config.pageSize,
                )
                if (episodes.page.isEmpty() && episodes.hasMore) {
                    throw RepositoryRequestError("Bangumi 集數分頁 offset=$offset 未前進")
                }
                val selectedEpisodes = episodes.page.filter {
                    episodeTypes.isEmpty() || it.episodeInfo.type in episodeTypes
                }
                refreshSeenIds += selectedEpisodes.map { it.episodeId }
                selectedEpisodes.takeIf { it.isNotEmpty() }?.let { list ->
                    episodeCollectionDao.upsert(
                        list.map { it.toEntity(subjectId) },
                    )
                }

                val endOfPaginationReached = !episodes.hasMore
                nextOffset = offset + episodes.page.size
                if (endOfPaginationReached) {
                    val staleIds = refreshOriginalIds.orEmpty().filterNot(refreshSeenIds::contains)
                    if (staleIds.isNotEmpty()) {
                        episodeCollectionDao.deleteAllByEpisodeIds(subjectId, staleIds)
                    }
                    refreshOriginalIds = null
                    refreshSeenIds.clear()
                    nextOffset = null
                }

                MediatorResult.Success(endOfPaginationReached = endOfPaginationReached)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (episodeCollectionDao.filterBySubjectId(subjectId).first().isNotEmpty()) {
                    return@withContext MediatorResult.Success(endOfPaginationReached = true)
                }
                return@withContext MediatorResult.Error(RepositoryException.wrapOrThrowCancellation(e))
            }

        }
    }
}

suspend inline fun EpisodeCollectionRepository.setEpisodeWatched(subjectId: Int, episodeId: Int, watched: Boolean) =
    setEpisodeCollectionType(
        subjectId,
        episodeId,
        if (watched) UnifiedCollectionType.DONE else UnifiedCollectionType.WISH,
    )

fun EpisodeCollectionInfo.toEntity(
    subjectId: Int,
    lastFetched: Long = currentTimeMillis(),
): EpisodeCollectionEntity {
    return EpisodeCollectionEntity(
        subjectId = subjectId,
        episodeId = episodeId,
        episodeType = episodeInfo.type,
        name = episodeInfo.name,
        nameCn = episodeInfo.nameCn,
        airDate = episodeInfo.airDate,
        comment = episodeInfo.comment,
        desc = episodeInfo.desc,
        sort = episodeInfo.sort,
        sortNumber = episodeInfo.sort.number ?: Float.MAX_VALUE,
        ep = episodeInfo.ep,
        imageMedium = episodeInfo.imageMedium,
        imageLarge = episodeInfo.imageLarge,
        selfCollectionType = collectionType,
        lastFetched = lastFetched,
    )
}

fun EpisodeCollectionEntity.toEpisodeCollectionInfo() =
    EpisodeCollectionInfo(
        episodeInfo = toEpisodeInfo(),
        collectionType = selfCollectionType,
    )

fun EpisodeCollectionDto.toEpisodeCollectionInfo() =
    EpisodeCollectionInfo(
        episodeInfo = toEpisodeInfo(),
        collectionType = collectionType.toUnifiedCollectionType(),
    )

private fun EpisodeCollectionEntity.toEpisodeInfo(): EpisodeInfo {
    return EpisodeInfo(
        episodeId = this.episodeId,
        type = this.episodeType,
        name = this.name,
        nameCn = this.nameCn,
        airDate = this.airDate,
        comment = this.comment,
        desc = this.desc,
        sort = this.sort,
        ep = this.ep,
        imageMedium = this.imageMedium,
        imageLarge = this.imageLarge,
    )
}

private fun EpisodeCollectionDto.toEpisodeInfo(): EpisodeInfo {
    return EpisodeInfo(
        episodeId = this.episodeId.toInt(),
        type = this.type.toEpisodeType(),
        name = this.name,
        nameCn = this.nameCn,
        airDate = this.airdate?.let { PackedDate.parseFromDate(it) } ?: PackedDate.Invalid,
        comment = 0,
        desc = this.description,
        sort = EpisodeSort(BigNum(this.sort), this.type.toEpisodeType()),
        ep = this.ep?.let { EpisodeSort(BigNum(it), this.type.toEpisodeType()) },
        imageMedium = this.imageMedium,
        imageLarge = this.imageLarge,
    )
}
