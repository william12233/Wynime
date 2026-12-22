package com.wynime.app.data.repository.subject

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

abstract class SubjectCollectionRepository(
    defaultDispatcher: CoroutineContext = Dispatchers.Default
) : Repository(defaultDispatcher) {

    // A missing flow indicates a legacy client. A null emission means a signed-out Wynime client.
    internal open val wynimeAccountIds: Flow<String?>? = null

    abstract fun subjectCollectionCountsFlow(): Flow<SubjectCollectionCounts?>

    abstract fun subjectCollectionFlow(subjectId: Int): Flow<SubjectCollectionInfo>

    abstract fun subjectCollectionsPager(
        query: CollectionsFilterQuery = CollectionsFilterQuery.Empty,
        pagingConfig: PagingConfig = PagingConfig(
            pageSize = 30,
            prefetchDistance = 30,
        ),
    ): Flow<PagingData<SubjectCollectionInfo>>

    abstract fun cachedValidSubjectIds(): Flow<List<Int>>

    abstract suspend fun updateRecentlyUpdatedSubjectCollections(
        limit: Int,
        type: UnifiedCollectionType?,
        offset: Int = 0,
    )

    abstract fun mostRecentlyUpdatedSubjectCollectionsFlow(
        limit: Int,
        types: List<UnifiedCollectionType>? = null,
    ): Flow<List<SubjectCollectionInfo>>

    abstract suspend fun updateRating(
        subjectId: Int,
        score: Int? = null,
        comment: String? = null,
        tags: List<String>? = null,
        isPrivate: Boolean? = null,
    )

    abstract suspend fun setSubjectCollectionTypeOrDelete(
        subjectId: Int,
        type: UnifiedCollectionType?,
    )

    abstract fun getSubjectCollectionTypeOffline(subjectId: Int): Flow<UnifiedCollectionType?>

    abstract fun getSubjectDisplayInfoOffline(subjectId: Int): Flow<OfflineSubjectDisplayInfo?>

    abstract suspend fun getSubjectIdsByCollectionType(types: List<UnifiedCollectionType>): Flow<List<Int>>

    abstract suspend fun getSubjectNamesCnByCollectionType(types: List<UnifiedCollectionType>): Flow<List<String>>

    abstract suspend fun performBangumiFullSync()

    abstract suspend fun getBangumiFullSyncState(): BangumiSyncState?

    open suspend fun getBangumiFullSyncSummary(): BangumiFullSyncSummary? = null

    abstract suspend fun invalidateCache(subjectIds: List<Int>)

    abstract suspend fun invalidateAllCaches()

    private val _collectionsInvalidated = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    val collectionsInvalidated: SharedFlow<Unit> = _collectionsInvalidated.asSharedFlow()

    @TestOnly
    val collectionsInvalidatedSubscriptionCount: StateFlow<Int>
        get() = _collectionsInvalidated.subscriptionCount

    protected fun notifyCollectionsInvalidated() {
        _collectionsInvalidated.tryEmit(Unit)
    }
}

data class BangumiFullSyncSummary(
    val savedSubjectCount: Int,
    val expectedSubjectCount: Int?,
    val episodeCount: Int,
    val watchedEpisodeCount: Int,
    val episodeSnapshotCount: Int,
    val failedSubjectIds: List<Int>,
    val elapsedMillis: Long,
)

class SubjectCollectionRepositoryImpl(
    private val subjectService: SubjectService,
    private val subjectCollectionDao: SubjectCollectionDao,
    private val subjectRelationsDao: SubjectRelationsDao,
    private val episodeCollectionRepository: EpisodeCollectionRepository,
    private val episodeService: EpisodeService,
    private val episodeCollectionDao: EpisodeCollectionDao,
    private val sessionManager: SessionStateProvider,
    private val nsfwModeSettingsFlow: Flow<NsfwMode>,
    private val getCurrentDate: () -> PackedDate = { PackedDate.now() },
    private val getEpisodeTypeFiltersUseCase: GetEpisodeTypeFiltersUseCase,
    defaultDispatcher: CoroutineContext = Dispatchers.Default,
    private val cacheExpiry: Duration = 1.hours,
    private val trackingMetadataRepository: BangumiTrackingMetadataRepository? = null,
    private val trackingSyncEnqueuer: BangumiTrackingSyncEnqueuer? = null,
    private val trackingSyncSettingsStore: BangumiTrackingSyncSettingsStore? = null,
    private val collectionSyncEnqueuer: BangumiCollectionSyncEnqueuer? = null,
    private val collectionSyncCoordinator: BangumiCollectionSyncCoordinator? = null,
    private val syncCoordinator: BangumiSyncCoordinator = BangumiSyncCoordinator(),
    private val database: WynimeDatabase? = null,
    internal override val wynimeAccountIds: Flow<String?>? = null,
) : SubjectCollectionRepository(defaultDispatcher) {
    private val bangumiFullSyncMutex = Mutex()
    private val fullSyncScope = CoroutineScope(SupervisorJob() + defaultDispatcher)
    private val fullSyncJobMutex = Mutex()
    private var runningFullSync: Deferred<Unit>? = null
    private val bangumiFullSyncState = MutableStateFlow<BangumiSyncState?>(null)
    private val bangumiFullSyncSummary = MutableStateFlow<BangumiFullSyncSummary?>(null)
    private val backgroundRefreshScope = CoroutineScope(SupervisorJob() + defaultDispatcher)
    private val backgroundRefreshMutex = Mutex()
    private val backgroundRefreshJobs = mutableMapOf<CollectionsFilterQuery, Job>()

    override fun subjectCollectionCountsFlow(): Flow<SubjectCollectionCounts?> {
        return combine(
            subjectCollectionDao.countCollected(UnifiedCollectionType.WISH),
            subjectCollectionDao.countCollected(UnifiedCollectionType.DOING),
            subjectCollectionDao.countCollected(UnifiedCollectionType.DONE),
            subjectCollectionDao.countCollected(UnifiedCollectionType.ON_HOLD),
            subjectCollectionDao.countCollected(UnifiedCollectionType.DROPPED),
        ) { wish, doing, done, onHold, dropped ->
            SubjectCollectionCounts(
                wish = wish,
                doing = doing,
                done = done,
                onHold = onHold,
                dropped = dropped,
                total = wish + doing + done + onHold + dropped,
            )
        }.flowOn(defaultDispatcher)
    }

    private fun SubjectCollectionEntity.isExpired(): Boolean {
        return (currentTimeMillis() - lastFetched).milliseconds > cacheExpiry
    }

    override fun subjectCollectionFlow(
        subjectId: Int
    ): Flow<SubjectCollectionInfo> = getEpisodeTypeFiltersUseCase().flatMapLatest { epTypes ->
        channelFlow {
            var refresh: Job? = null
            subjectCollectionDao.findById(subjectId).collect { existing ->
                if (existing != null) send(existing)
                if (refresh?.isActive != true) {
                    val needsRefresh = existing == null || existing.isExpired() || !existing.aliasesFetched ||
                        episodeCollectionDao.listIdBySubjectId(subjectId).first().size != existing.totalEpisodes
                    if (needsRefresh) {
                        refresh = launch {
                            if (existing == null) refetchSubjectCollection(subjectId)
                            else tryRefetchKeepingCachedSubject(subjectId)
                        }
                    }
                }
            }
        }.restartOnNewLogin(sessionManager, startImmediately = true)
            .combine(
                episodeCollectionDao
                    .filterBySubjectId(subjectId, epTypes)
                    .map { list -> list.map { it.toEpisodeCollectionInfo() } }
                    .distinctUntilChanged(),
                nsfwModeSettingsFlow,
            ) { entity, episodes, nsfwModeSettings ->
                entity.toSubjectCollectionInfo(
                    episodes = episodes,
                    currentDate = getCurrentDate(),
                    nsfwModeSettings = nsfwModeSettings,
                )
            }
    }.flowOn(defaultDispatcher)

    private suspend fun refetchSubjectCollection(subjectId: Int): SubjectCollectionDto? {
        val subject = subjectService.getSubjectCollection(subjectId) ?: return null
        val lastFetched = currentTimeMillis()
        val existingSubject = subjectCollectionDao.findById(subjectId).first()
        val remoteEntity = subject.toEntity(lastFetched = lastFetched)
        // Public metadata cannot override the user's cloud/local collection or revive a deletion.
        val subjectEntity = if (wynimeAccountIds != null) {
            remoteEntity.copy(
                collectionType = existingSubject?.collectionType ?: UnifiedCollectionType.NOT_COLLECTED,
                selfRatingInfo = existingSubject?.selfRatingInfo ?: SelfRatingInfo.Empty,
                lastUpdated = existingSubject?.lastUpdated ?: 0L,
            )
        } else existingSubject.mergeRemoteCollectionState(remoteEntity)
        val tombstone = trackingMetadataRepository?.find(subjectId)
        if (tombstone?.localDeletedAt != null && remoteEntity.lastUpdated <= tombstone.localDeletedAt) {
            val protectedEntity = existingSubject
                ?.copy(
                    lastUpdated = maxOf(tombstone.localDeletedAt, subjectEntity.lastUpdated),
                    lastFetched = lastFetched,
                )
                ?: subjectEntity.copy(
                    lastUpdated = tombstone.localDeletedAt,
                )
            subjectCollectionDao.upsert(protectedEntity)
            saveEpisodeEntities(subjectId, subject.episodes, lastFetched)
            return subject
        }
        if (wynimeAccountIds == null && tombstone?.localDeletedAt != null && remoteEntity.lastUpdated > tombstone.localDeletedAt) {
            trackingMetadataRepository.clearTombstone(subjectId, remoteEntity.lastUpdated)
        }
        subjectCollectionDao.upsert(subjectEntity)
        saveEpisodeEntities(subjectId, subject.episodes, lastFetched)
        return subject
    }

    private suspend fun tryRefetchKeepingCachedSubject(subjectId: Int): SubjectCollectionDto? {
        return try {
            refetchSubjectCollection(subjectId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logger.warn(e) {
                "Failed to refresh cached subject $subjectId; continuing with local data"
            }
            null
        }
    }

    private suspend fun saveEpisodeEntities(
        subjectId: Int,
        episodes: List<EpisodeCollectionDto>,
        lastFetched: Long,
    ) {
        val existingEpisodes = episodeCollectionDao.listBySubjectIds(listOf(subjectId)).associateBy { it.episodeId }
        val episodeEntities = episodes.map {
            it.toEntity1(subjectId, lastFetched = lastFetched).preserveLocalCollectionType(existingEpisodes[it.episodeId.toInt()])
        }
        episodeCollectionDao.upsert(episodeEntities)
        val returnedIds = episodeEntities.mapTo(mutableSetOf()) { it.episodeId }
        val oldIds = existingEpisodes.values.filter {
            it.episodeId !in returnedIds &&
                (wynimeAccountIds == null || it.selfCollectionType == UnifiedCollectionType.NOT_COLLECTED)
        }.map { it.episodeId }
        if (oldIds.isNotEmpty()) episodeCollectionDao.deleteAllByEpisodeIds(subjectId, oldIds)
    }

    override fun mostRecentlyUpdatedSubjectCollectionsFlow(
        limit: Int,
        types: List<UnifiedCollectionType>?,
    ): Flow<List<SubjectCollectionInfo>> = subjectCollectionDao.filterMostRecentUpdated(types, limit)
        .restartOnNewLogin(sessionManager, startImmediately = true)
        .combine(nsfwModeSettingsFlow, getEpisodeTypeFiltersUseCase()) { list, nsfwModeSettings, episodeTypes ->
            Triple(list, nsfwModeSettings, episodeTypes)
        }
        .flatMapLatest { (list, nsfwModeSettings, episodeTypes) ->
            if (list.isEmpty()) {
                return@flatMapLatest flowOfEmptyList()
            }
            combine(
                list.map { entity ->
                    episodeCollectionDao.filterBySubjectId(entity.subjectId, episodeTypes).map { episodes ->
                        entity.toSubjectCollectionInfo(
                            episodes = episodes.map { it.toEpisodeCollectionInfo() },
                            currentDate = getCurrentDate(),
                            nsfwModeSettings = nsfwModeSettings,
                        )
                    }
                },
            ) {
                it.toList()
            }
        }
        .flowOn(defaultDispatcher)

    override fun subjectCollectionsPager(
        query: CollectionsFilterQuery,
        pagingConfig: PagingConfig,
    ): Flow<PagingData<SubjectCollectionInfo>> =
        combine(getEpisodeTypeFiltersUseCase(), nsfwModeSettingsFlow) { epTypes, nsfwModeSettings ->
            epTypes to nsfwModeSettings
        }.restartOnNewLogin(sessionManager, startImmediately = true).flatMapLatest { (epTypes, nsfwModeSettings) ->
            Pager(
                config = pagingConfig,
                initialKey = 0,
                remoteMediator = if (wynimeAccountIds == null) {
                    SubjectCollectionRemoteMediator(query, pagingConfig.pageSize)
                } else null,
                pagingSourceFactory = {
                    subjectCollectionDao.filterByCollectionTypePaging(
                        query.type,
                        includeNsfw = nsfwModeSettings != NsfwMode.HIDE,
                    )
                },
            ).flow.map { data ->
                data.map { (entity, episodesOfAnyType) ->
                    val date = getCurrentDate()
                    entity.toSubjectCollectionInfo(
                        episodes = episodesOfAnyType
                            .asSequence()
                            .let { sequence ->
                                sequence.filter { it.episodeType in epTypes }
                            }
                            .map { it.toEpisodeCollectionInfo() }
                            .toList(),
                        currentDate = date,
                        nsfwModeSettings = nsfwModeSettings,
                    )
                }
            }
        }.flowOn(defaultDispatcher)

    override fun cachedValidSubjectIds(): Flow<List<Int>> {
        return subjectCollectionDao.subjectIdsWithValidEpisodeCollection().flowOn(defaultDispatcher)
    }

    private val updateRecentlyUpdatedSubjectCollectionsMutex = Mutex()
    override suspend fun updateRecentlyUpdatedSubjectCollections(
        limit: Int,
        type: UnifiedCollectionType?,
        offset: Int
    ) {
        // The foreground syncer already pulls on launch, sign-in and account changes.
        if (wynimeAccountIds != null) return
        try {
            withContext(defaultDispatcher) {

                updateRecentlyUpdatedSubjectCollectionsMutex.withLock {
                    val accountKey = trackingMetadataRepository?.accountKey()
                    fetchAndSaveSubjectCollectionsWithEpisodes(type, limit, offset, accountKey)
                }
            }
        } catch (e: Exception) {
            throw RepositoryException.wrapOrThrowCancellation(e)
        }
    }

    private suspend fun fetchAndSaveSubjectCollectionsWithEpisodes(
        type: UnifiedCollectionType?,
        limit: Int,
        offset: Int,
        accountKey: String?,
    ): SubjectCollectionPage {
        require(type != UnifiedCollectionType.NOT_COLLECTED) { "type must not be NOT_COLLECTED" }
        require(limit > 0) { "limit must be positive" }

        sessionManager.checkAccessBangumiApiNow()
        ensureCollectionAccount(accountKey)
        val requestedAt = currentTimeMillis()
        val page = subjectService.getSubjectCollectionsPage(
            type = type?.toSubjectCollectionType(),
            offset = offset,
            limit = limit,
        )
        logger.debug {
            "Bangumi collection page type=$type offset=$offset raw=${page.sourceItemCount} " +
                "hydrated=${page.items.size} total=${page.total} omitted=${page.omittedSubjectIds.size} " +
                "subjectWorkers=3"
        }
        if (page.omittedSubjectIds.isNotEmpty()) {
            throw RepositoryRequestError(
                "收藏頁資料不完整，缺少 subject：${page.omittedSubjectIds.joinToString()}",
            )
        }
        page.total?.let { total ->
            if (total == 0 && page.sourceItemCount != 0) {
                throw RepositoryRequestError(
                    "收藏頁 total=0 但回傳了 ${page.sourceItemCount} 筆資料：offset=$offset",
                )
            }
            if (offset < total && page.items.isEmpty()) {
                throw RepositoryRequestError("收藏頁 offset=$offset 為空，但 total=$total")
            }
            if (offset + page.sourceItemCount < total && page.sourceItemCount < limit) {
                throw RepositoryRequestError(
                    "收藏頁提前結束：offset=$offset，取得 ${page.items.size}，total=$total",
                )
            }
        }

        if (page.sourceItemCount != page.items.size || page.items.distinctBy { it.id }.size != page.items.size) {
            throw RepositoryRequestError("收藏頁 subject ID 重複或數量不一致：offset=$offset")
        }

        ensureCollectionAccount(accountKey)
        writeCollections {
            saveSubjectCollectionsWithEpisodes(page.items, currentTimeMillis(), accountKey, requestedAt)
        }
        return page
    }

    private suspend fun ensureCollectionAccount(expected: String?) {
        if (trackingMetadataRepository?.accountKey() != expected) {
            throw RepositoryAuthorizationException("Bangumi account changed during collection refresh")
        }
    }

    private suspend fun <T> writeCollections(block: suspend () -> T): T {
        val database = database ?: return block()
        return database.useWriterConnection { writer -> writer.immediateTransaction { block() } }
    }

    private suspend fun saveSubjectCollectionsWithEpisodes(
        items: List<SubjectCollectionDto>,
        lastFetched: Long,
        accountKey: String?,
        requestedAt: Long,
    ) {
        if (items.isEmpty()) return

        val subjectIds = items.map { it.id.toInt() }.distinct()
        val existingSubjects = subjectCollectionDao
            .listByIds(subjectIds)
            .associateBy { it.subjectId }
        val applicableItems = items.filter { (existingSubjects[it.id.toInt()]?.lastFetched ?: 0) <= requestedAt }
        val entities = ArrayList<SubjectCollectionEntity>(applicableItems.size)
        for (item in applicableItems) {
            val remoteEntity = item.toEntity(lastFetched = lastFetched)
            val entity = existingSubjects[remoteEntity.subjectId].mergeRemoteCollectionState(remoteEntity)
            val tombstone = trackingMetadataRepository?.find(entity.subjectId, accountKey)
            if (tombstone?.localDeletedAt != null && remoteEntity.lastUpdated <= tombstone.localDeletedAt) {

                entities += entity.copy(
                    collectionType = existingSubjects[entity.subjectId]?.collectionType
                        ?: entity.collectionType,
                    lastUpdated = maxOf(tombstone.localDeletedAt, entity.lastUpdated),
                )
            } else {
                if (tombstone?.localDeletedAt != null) {
                    trackingMetadataRepository.clearTombstone(entity.subjectId, remoteEntity.lastUpdated, expectedAccountKey = accountKey)
                }
                entities += entity
            }
        }

        val changedEntities = entities.filter { entity ->
            val existing = existingSubjects[entity.subjectId]
            existing == null || !existing.hasSameCachedContent(entity)
        }
        if (changedEntities.isNotEmpty()) {
            subjectCollectionDao.upsert(changedEntities)
        }

        val existingEpisodes = episodeCollectionDao
            .listBySubjectIds(subjectIds)
            .associateBy { it.episodeId }
        val episodeEntities = applicableItems
            .flatMap { it.episodes }
            .map { episode ->
                val remoteEpisode = episode.toEntity1(
                    subjectId = episode.subjectId.toInt(),
                    lastFetched = lastFetched,
                )
                remoteEpisode.preserveLocalCollectionType(existingEpisodes[remoteEpisode.episodeId])
            }
        if (episodeEntities.isNotEmpty()) {
            val changedEpisodes = episodeEntities.filter { episode ->
                val existing = existingEpisodes[episode.episodeId]
                existing == null || !existing.hasSameCachedContent(episode)
            }
            if (changedEpisodes.isNotEmpty()) {
                episodeCollectionDao.upsert(changedEpisodes)
            }
        }

        val existingEpisodesBySubject = existingEpisodes.values.groupBy { it.subjectId }
        applicableItems.forEach { item ->
            val subjectId = item.id.toInt()
            val newEpisodeIds = item.episodes.mapTo(HashSet()) { it.episodeId.toInt() }
            val oldEpisodeIds = existingEpisodesBySubject[subjectId].orEmpty().map { it.episodeId }
            val staleEpisodeIds = oldEpisodeIds.filterNot(newEpisodeIds::contains)
            if (staleEpisodeIds.isNotEmpty()) {
                episodeCollectionDao.deleteAllByEpisodeIds(subjectId, staleEpisodeIds)
            }
        }
    }

    override suspend fun updateRating(
        subjectId: Int,
        score: Int?,
        comment: String?,
        tags: List<String>?,
        isPrivate: Boolean?,
    ) {
        withContext(defaultDispatcher) {
            val modifiedAt = currentTimeMillis()
            val changedFields = buildList {
                if (score != null) add("rate")
                if (comment != null) add("comment")
                if (tags != null) add("tags")
                if (isPrivate != null) add("private")
            }
            if (collectionSyncEnqueuer == null) {
                // Legacy 直連：partial update 先與本機現值合併，未變更欄位送現值，
                // 不以 score=0/tags=空/private=false 覆寫 Bangumi 端資料。
                val current = subjectCollectionDao.findById(subjectId).firstOrNull()?.selfRatingInfo
                val merged = mergeRatingPartialUpdate(current, score, comment, tags, isPrivate)
                subjectService.patchSubjectCollection(
                    subjectId,
                    UpdateSubjectCollectionRequestDto(
                        selfRating = SelfRatingInfoDto(
                            score = merged.score,
                            comment = merged.comment,
                            tags = merged.tags,
                            isPrivate = merged.isPrivate,
                        ),
                    ),
                )
            }
            // Cloud 模式只走同步佇列（欄位級 changedFields），不直連 Bangumi，
            // 避免直連 partial update 與佇列分歧或清空 tags。

            subjectCollectionDao.updateRating(
                subjectId = subjectId,
                score = score,
                comment = comment,
                tags = tags,
                private = isPrivate,
                lastUpdated = modifiedAt,
                lastFetched = modifiedAt,
            )
            if (collectionSyncEnqueuer != null && changedFields.isNotEmpty()) {
                collectionSyncEnqueuer.enqueueSubject(BangumiSubjectCollectionChange(
                    subjectId = subjectId,
                    modifiedAt = modifiedAt,
                    changedFields = changedFields,
                    rate = score,
                    comment = comment,
                    tags = tags,
                    `private` = isPrivate,
                ))
            }
        }
    }

    private inner class SubjectCollectionRemoteMediator<T : Any>(
        private val query: CollectionsFilterQuery,
        private val pageSize: Int,
    ) : RemoteMediator<Int, T>() {
        private var refreshOriginalIds: Set<Int> = emptySet()
        private var refreshAccount: String? = null
        private var refreshAccountCaptured = false
        private val refreshSeenIds = mutableSetOf<Int>()

        override suspend fun initialize(): InitializeAction = withContext(defaultDispatcher) {
            val hasCachedCollections = subjectCollectionDao.hasCachedCollections(query.type)
            if (!hasCachedCollections) {
                InitializeAction.LAUNCH_INITIAL_REFRESH
            } else {
                val lastFetched = subjectCollectionDao.lastFetched(query.type)
                if ((currentTimeMillis() - lastFetched).milliseconds > cacheExpiry) {
                    scheduleBackgroundRefresh(query, pageSize)
                }
                InitializeAction.SKIP_INITIAL_REFRESH
            }
        }

        override suspend fun load(
            loadType: LoadType,
            state: PagingState<Int, T>,
        ): MediatorResult = try {
            withContext(defaultDispatcher) {
                val (offset, limit) = calculateIndexBasedLoadInfo(loadType, state)
                    ?: return@withContext MediatorResult.Success(endOfPaginationReached = true)
                logger.debug { "$loadType, Loading $offset, limit=$limit" }

                if (!refreshAccountCaptured || loadType == LoadType.REFRESH) {
                    refreshAccount = trackingMetadataRepository?.accountKey()
                    refreshAccountCaptured = true
                }
                if (loadType == LoadType.REFRESH || offset == 0) {
                    refreshOriginalIds = subjectCollectionDao.listAll()
                        .asSequence()
                        .filter { entity ->
                            entity.collectionType != UnifiedCollectionType.NOT_COLLECTED &&
                                (query.type == null || entity.collectionType == query.type)
                        }
                        .map { it.subjectId }
                        .toSet()
                    refreshSeenIds.clear()
                }
                val page = fetchAndSaveSubjectCollectionsWithEpisodes(query.type, limit, offset, refreshAccount)
                refreshSeenIds += page.items.map { it.id.toInt() }
                val endOfPaginationReached = page.total?.let { offset + page.sourceItemCount >= it }
                    ?: (page.sourceItemCount < limit)
                if (endOfPaginationReached && refreshOriginalIds.any { it !in refreshSeenIds }) {
                    scheduleBackgroundRefresh(query, pageSize)
                }
                MediatorResult.Success(endOfPaginationReached = endOfPaginationReached)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            val hasCachedCollections = withContext(defaultDispatcher) {
                subjectCollectionDao.hasCachedCollections(query.type)
            }
            if (hasCachedCollections) {
                // Paging already has usable local rows; keep them visible and retry the full refresh later.
                scheduleBackgroundRefresh(query, pageSize)
                MediatorResult.Success(endOfPaginationReached = true)
            } else {
                MediatorResult.Error(RepositoryException.wrapOrThrowCancellation(e))
            }
        }
    }

    private suspend fun deleteStaleSubjectCollections(
        subjectIds: Collection<Int>,
        queryType: UnifiedCollectionType?,
        accountKey: String?,
        refreshStartedAt: Long,
    ) {
        if (subjectIds.isEmpty()) return
        ensureCollectionAccount(accountKey)
        val resolved = subjectIds.associateWith { subjectId ->
            if (queryType == null) null else subjectService.getSubjectCollection(subjectId)
        }
        ensureCollectionAccount(accountKey)
        writeCollections {
            val rows = subjectCollectionDao.listByIds(subjectIds.toList())
            val eligible = rows.filter { row ->
                val metadata = trackingMetadataRepository?.find(row.subjectId, accountKey)
                row.lastUpdated <= refreshStartedAt && row.lastFetched <= refreshStartedAt &&
                    row.collectionType != UnifiedCollectionType.NOT_COLLECTED &&
                    (queryType == null || row.collectionType == queryType) &&
                    metadata?.pendingOperation == null && metadata?.pendingType == null && metadata?.localDeletedAt == null
            }
            val deletable = eligible.filter { resolved[it.subjectId]?.collectionType == null }.map { it.subjectId }
            if (deletable.isNotEmpty()) subjectCollectionDao.deleteByIds(deletable)
            val moved = eligible.mapNotNull { resolved[it.subjectId] }.filter { current ->
                current.collectionType?.toUnifiedCollectionType() != queryType && current.collectionType != null
            }
            saveSubjectCollectionsWithEpisodes(moved, currentTimeMillis(), accountKey, refreshStartedAt)
        }
    }

    override suspend fun setSubjectCollectionTypeOrDelete(
        subjectId: Int,
        type: UnifiedCollectionType?,
    ) {
        return withContext(defaultDispatcher) {
            val now = currentTimeMillis()
            if (type == null || type == UnifiedCollectionType.NOT_COLLECTED) {
                trackingMetadataRepository?.markLocalDeletion(subjectId, now)
                if (collectionSyncEnqueuer != null) {
                    subjectCollectionDao.updateType(
                        subjectId = subjectId,
                        collectionType = UnifiedCollectionType.NOT_COLLECTED,
                        lastUpdated = now,
                        lastFetched = now,
                    )
                }
            } else {
                val updated = subjectCollectionDao.updateType(
                    subjectId = subjectId,
                    collectionType = type,
                    lastUpdated = now,
                    lastFetched = now,
                )
                if (updated == 0) {

                    refetchSubjectCollection(subjectId)
                    subjectCollectionDao.updateType(
                        subjectId = subjectId,
                        collectionType = type,
                        lastUpdated = now,
                        lastFetched = now,
                    )
                }
                trackingMetadataRepository?.markLocalChange(subjectId, type, now)
                trackingMetadataRepository?.let { metadataRepository ->
                    if (metadataRepository.find(subjectId)?.localDeletedAt != null) {
                        metadataRepository.clearTombstone(subjectId)
                    }
                }
            }
            collectionSyncEnqueuer?.enqueueSubject(
                BangumiSubjectCollectionChange(
                    subjectId = subjectId,
                    modifiedAt = now,
                    changedFields = listOf("collectionType"),
                    collectionType = type?.name ?: UnifiedCollectionType.NOT_COLLECTED.name,
                ),
            )
            if (collectionSyncEnqueuer == null && trackingSyncSettingsStore?.flow?.first()?.autoSyncTracking == true) {
                trackingSyncEnqueuer?.enqueueLocalChange(subjectId)
            }
        }
    }

    override fun getSubjectCollectionTypeOffline(subjectId: Int): Flow<UnifiedCollectionType?> {
        return subjectCollectionDao.findById(subjectId).map { it?.collectionType }
    }

    override fun getSubjectDisplayInfoOffline(subjectId: Int): Flow<OfflineSubjectDisplayInfo?> {
        return subjectCollectionDao.findById(subjectId).map { entity ->
            entity?.run {
                OfflineSubjectDisplayInfo(
                    subjectId = this.subjectId,
                    displayName = nameCn.ifEmpty { name },
                    imageLarge = imageLarge,
                    imageThumb = imageThumb.ifEmpty { imageLarge },
                    totalEpisodes = totalEpisodes,
                )
            }
        }
    }

    override suspend fun getSubjectIdsByCollectionType(types: List<UnifiedCollectionType>): Flow<List<Int>> {
        return subjectCollectionDao.subjectIdsByCollectionType(types).flowOn(defaultDispatcher)
    }

    override suspend fun getSubjectNamesCnByCollectionType(types: List<UnifiedCollectionType>): Flow<List<String>> {
        return subjectCollectionDao.subjectNamesCnByCollectionType(types).flowOn(defaultDispatcher)
    }

    override suspend fun performBangumiFullSync() {
        val deferred = fullSyncJobMutex.withLock {
            runningFullSync ?: fullSyncScope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                performBangumiFullSyncInternal()
            }.also { runningFullSync = it }
        }
        try {
            deferred.await()
        } finally {
            fullSyncJobMutex.withLock {
                if (runningFullSync === deferred && deferred.isCompleted) {
                    runningFullSync = null
                }
            }
        }
    }

    private suspend fun performBangumiFullSyncInternal() {
        var savedCount = 0
        try {
            if (wynimeAccountIds != null) {
                bangumiFullSyncSummary.value = null
                bangumiFullSyncState.value = BangumiSyncState.Preparing
                check(wynimeAccountIds.first() != null) { "請先登入 Wynime 帳號" }
                val result = checkNotNull(collectionSyncCoordinator).syncNow(reconcile = true)
                val message = when {
                    !result.cloudSynced -> "Wynime 同步未完成，請稍後重試"
                    result.upstreamStatus == BangumiCollectionUpstreamStatus.UNAVAILABLE ->
                        "Wynime 已同步，Bangumi 暫時無法同步，請檢查授權"
                    result.pendingCount > 0 || result.upstreamStatus == BangumiCollectionUpstreamStatus.PENDING ->
                        "仍有變更等待同步"
                    else -> null
                }
                bangumiFullSyncState.value = BangumiSyncState.Finished(result.appliedRecordCount, null, message)
                return
            }
            collectionSyncCoordinator?.prepareForCurrentAccount()
            syncCoordinator.withExclusive(BangumiSyncOperation.COLLECTION_REFRESH) {
                withContext(defaultDispatcher) {
                    bangumiFullSyncMutex.withLock {
                        bangumiFullSyncSummary.value = null
                        sessionManager.checkAccessBangumiApiNow()
                        bangumiFullSyncState.value = BangumiSyncState.Preparing
                        val accountKey = trackingMetadataRepository?.accountKey()
                        val syncStartedAt = currentTimeMillis()
                        val pageSize = 100
                        val remoteCollections = ArrayList<SubjectCollectionDto>()
                        val remoteEpisodeCounts = mutableMapOf<Int, Int>()
                        val failedSubjectIds = mutableListOf<Int>()
                        val failureMessages = mutableListOf<String>()
                        val seenSourceSubjectIds = mutableSetOf<Int>()
                        var expectedSubjectCount: Int? = null
                        var offset = 0

                        while (true) {
                            val page = subjectService.getSubjectCollectionsPage(
                                type = null,
                                offset = offset,
                                limit = pageSize,
                                hydrateItems = false,
                            )
                            if (page.omittedSubjectIds.isNotEmpty()) {
                                failedSubjectIds += page.omittedSubjectIds
                                failureMessages += "收藏頁缺少 subject：${page.omittedSubjectIds.joinToString()}"
                            }
                            logger.info {
                                "Bangumi lightweight sync offset=$offset raw=${page.sourceItemCount} " +
                                    "items=${page.items.size} total=${page.total} " +
                                    "omitted=${page.omittedSubjectIds.size}"
                            }
                            val pageSubjectIds = page.items.map { it.id.toInt() } + page.omittedSubjectIds
                            if (page.sourceItemCount != pageSubjectIds.size ||
                                pageSubjectIds.size != pageSubjectIds.toSet().size ||
                                pageSubjectIds.any { !seenSourceSubjectIds.add(it) }
                            ) {
                                throw RepositoryRequestError("收藏頁 subject ID 重複或數量不一致：offset=$offset")
                            }
                            page.total?.let { total ->
                                if (expectedSubjectCount != null && expectedSubjectCount != total) {
                                    throw RepositoryRequestError("收藏頁 total 在分頁間不一致：$expectedSubjectCount/$total")
                                }
                                expectedSubjectCount = total
                            }
                            remoteCollections += page.items
                            remoteEpisodeCounts.putAll(page.episodeCounts)
                            bangumiFullSyncState.value = BangumiSyncState.FetchingSubjects(
                                fetchedCount = remoteCollections.size,
                                totalCount = expectedSubjectCount,
                            )
                            syncCoordinator.report(
                                operation = BangumiSyncOperation.COLLECTION_REFRESH,
                                phase = BangumiSyncPhase.FETCHING_COLLECTIONS,
                                current = remoteCollections.size,
                                total = expectedSubjectCount,
                            )
                            val reachedEnd = page.total?.let { total ->
                                if (total == 0 && page.sourceItemCount != 0) {
                                    throw RepositoryRequestError(
                                        "收藏頁 total=0 但回傳了 ${page.sourceItemCount} 筆資料：offset=$offset",
                                    )
                                }
                                if (offset < total && page.sourceItemCount == 0) {
                                    throw RepositoryRequestError(
                                        "收藏頁 offset=$offset 為空，但 total=$total",
                                    )
                                }
                                offset + page.sourceItemCount >= total
                            } ?: (page.sourceItemCount < pageSize)
                            if (reachedEnd) break
                            if (page.sourceItemCount <= 0) {
                                throw RepositoryRequestError("收藏頁 offset=$offset 未前進")
                            }
                            offset += page.sourceItemCount
                        }

                        ensureCollectionAccount(accountKey)
                        val existing = subjectCollectionDao.listAll()
                            .associateBy { it.subjectId }
                        val remoteById = remoteCollections.associateBy { it.id.toInt() }
                        val protectedLocalIds = existing.values
                            .asSequence()
                            .filter {
                                it.subjectId !in remoteById && (it.lastUpdated > syncStartedAt || it.lastFetched > syncStartedAt)
                            }
                            .map { it.subjectId }
                            .toSet()
                        val tombstoneIds = existing.values.asSequence()
                            .filter { it.collectionType == UnifiedCollectionType.NOT_COLLECTED }
                            .map { it.subjectId }
                            .toSet()
                        val pendingSyncIds = trackingMetadataRepository?.let { metadataRepository ->
                            metadataRepository.metadataFor(checkNotNull(accountKey))
                                .asSequence()
                                .filter { metadata ->
                                    metadata.pendingOperation != null ||
                                        metadata.pendingType != null ||
                                        metadata.localDeletedAt != null
                                }
                                .map { it.subjectId }
                                .toSet()
                        }.orEmpty()
                        val staleIds = existing.keys - remoteById.keys - protectedLocalIds - tombstoneIds - pendingSyncIds
                        val cachedEpisodes = episodeCollectionDao.all().first()
                        val episodeCount = remoteById.keys.sumOf { remoteEpisodeCounts[it] ?: 0 }
                        val watchedEpisodeCount = cachedEpisodes.count {
                            it.subjectId in remoteById &&
                                it.selfCollectionType == UnifiedCollectionType.DONE
                        }
                        val episodeSnapshotCount = cachedEpisodes.count { it.subjectId in remoteById }

                        bangumiFullSyncState.value = BangumiSyncState.Inserting(0, remoteById.size)
                        val lastFetched = currentTimeMillis()
                        val entitiesToUpsert = ArrayList<SubjectCollectionEntity>(remoteById.size)
                        val upstreamCollectionChanges = ArrayList<BangumiSubjectCollectionChange>()
                        remoteById.forEach { (subjectId, remote) ->
                            val local = existing[subjectId]
                            val fetchedEntity = remote.toLightweightEntity(
                                existing = local,
                                episodeCount = remoteEpisodeCounts[subjectId],
                                lastFetched = lastFetched,
                            )
                            val remoteEntity = local.mergeRemoteCollectionState(fetchedEntity)
                            if (local != null && fetchedEntity.lastUpdated > local.lastUpdated) {
                                val changedFields = buildList {
                                    if (fetchedEntity.collectionType != local.collectionType) add("collectionType")
                                    if (fetchedEntity.selfRatingInfo.score != local.selfRatingInfo.score) add("rate")
                                    if (fetchedEntity.selfRatingInfo.comment != local.selfRatingInfo.comment) add("comment")
                                    if (fetchedEntity.selfRatingInfo.tags != local.selfRatingInfo.tags) add("tags")
                                    if (fetchedEntity.selfRatingInfo.isPrivate != local.selfRatingInfo.isPrivate) add("private")
                                }
                                if (changedFields.isNotEmpty() && collectionSyncEnqueuer != null) {
                                    upstreamCollectionChanges += BangumiSubjectCollectionChange(
                                        subjectId = subjectId,
                                        modifiedAt = fetchedEntity.lastUpdated,
                                        fieldModifiedAt = changedFields.associateWith { fetchedEntity.lastUpdated },
                                        changedFields = changedFields,
                                        collectionType = fetchedEntity.collectionType.name,
                                        rate = fetchedEntity.selfRatingInfo.score,
                                        comment = fetchedEntity.selfRatingInfo.comment,
                                        tags = fetchedEntity.selfRatingInfo.tags,
                                        `private` = fetchedEntity.selfRatingInfo.isPrivate,
                                    )
                                }
                            }
                            try {
                                val tombstone = trackingMetadataRepository?.find(subjectId, accountKey)
                                if (tombstone?.localDeletedAt != null &&
                                    remoteEntity.lastUpdated <= tombstone.localDeletedAt
                                ) {
                                    if (local != null) {
                                        entitiesToUpsert += remoteEntity.copy(
                                            collectionType = local.collectionType,
                                            lastUpdated = tombstone.localDeletedAt,
                                        )
                                    }
                                } else {
                                    if (local == null || local.lastUpdated <= remoteEntity.lastUpdated) {
                                        entitiesToUpsert += remoteEntity
                                        savedCount++
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failedSubjectIds += subjectId
                                e.message?.let(failureMessages::add)
                            }
                            bangumiFullSyncState.value = BangumiSyncState.Inserting(savedCount, remoteById.size)
                            syncCoordinator.report(
                                operation = BangumiSyncOperation.COLLECTION_REFRESH,
                                phase = BangumiSyncPhase.APPLYING_LOCAL,
                                current = savedCount,
                                total = remoteById.size,
                                failedCount = failedSubjectIds.size,
                            )
                        }
                        ensureCollectionAccount(accountKey)
                        val committed = writeCollections {
                            val current = subjectCollectionDao.listAll().associateBy { it.subjectId }
                            val committed = entitiesToUpsert.mapNotNull { candidate ->
                                val id = candidate.subjectId
                                val latest = current[id]
                                val remote = remoteById.getValue(id).toLightweightEntity(latest, remoteEpisodeCounts[id], lastFetched)
                                val tombstone = trackingMetadataRepository?.find(id, accountKey)?.localDeletedAt
                                if (tombstone != null && remote.lastUpdated <= tombstone) return@mapNotNull null
                                if (tombstone != null) {
                                    trackingMetadataRepository.clearTombstone(id, remote.lastUpdated, expectedAccountKey = accountKey)
                                }
                                latest.mergeRemoteCollectionState(remote)
                            }
                            if (committed.isNotEmpty()) subjectCollectionDao.upsert(committed)
                            if (failedSubjectIds.isEmpty()) {
                                val deletable = staleIds.filter { id ->
                                    val row = current[id] ?: return@filter false
                                    val metadata = trackingMetadataRepository?.find(id, accountKey)
                                    row.lastUpdated <= syncStartedAt && row.lastFetched <= syncStartedAt &&
                                        row.collectionType != UnifiedCollectionType.NOT_COLLECTED &&
                                        metadata?.pendingOperation == null && metadata?.pendingType == null && metadata?.localDeletedAt == null
                                }
                                if (deletable.isNotEmpty()) subjectCollectionDao.deleteByIds(deletable)
                            }
                            committed.associateBy { it.subjectId }
                        }
                        for (change in upstreamCollectionChanges) {
                            if (committed[change.subjectId]?.lastUpdated == change.modifiedAt) {
                                collectionSyncEnqueuer?.enqueueSubject(change)
                            }
                        }

                        if (failedSubjectIds.isNotEmpty()) {
                            val detail = "${failedSubjectIds.size} 個條目同步失敗"
                            bangumiFullSyncState.value = BangumiSyncState.Finished(
                                savedCount,
                                null,
                                detail + failureMessages.distinct().joinToString(prefix = "："),
                            )
                            syncCoordinator.partialFailure(
                                operation = BangumiSyncOperation.COLLECTION_REFRESH,
                                failedCount = failedSubjectIds.size,
                                detail = detail,
                            )
                            bangumiFullSyncSummary.value = BangumiFullSyncSummary(
                                savedSubjectCount = savedCount,
                                expectedSubjectCount = expectedSubjectCount,
                                episodeCount = episodeCount,
                                watchedEpisodeCount = watchedEpisodeCount,
                                episodeSnapshotCount = episodeSnapshotCount,
                                failedSubjectIds = failedSubjectIds.distinct().sorted(),
                                elapsedMillis = currentTimeMillis() - syncStartedAt,
                            )
                            notifyCollectionsInvalidated()
                            throw RepositoryRequestError(detail)
                        }

                        bangumiFullSyncState.value = BangumiSyncState.Finishing(savedCount, remoteById.size)
                        syncCoordinator.report(
                            operation = BangumiSyncOperation.COLLECTION_REFRESH,
                            phase = BangumiSyncPhase.RELOADING,
                            current = savedCount,
                            total = remoteById.size,
                        )
                        bangumiFullSyncState.value = BangumiSyncState.Finished(savedCount, null)
                        bangumiFullSyncSummary.value = BangumiFullSyncSummary(
                            savedSubjectCount = savedCount,
                            expectedSubjectCount = expectedSubjectCount,
                            episodeCount = episodeCount,
                            watchedEpisodeCount = watchedEpisodeCount,
                            episodeSnapshotCount = episodeSnapshotCount,
                            failedSubjectIds = emptyList(),
                            elapsedMillis = currentTimeMillis() - syncStartedAt,
                        )
                        logger.info {
                            "Bangumi lightweight sync completed subjects=$savedCount " +
                                "episodes=$episodeCount cachedEpisodes=$episodeSnapshotCount " +
                                "watched=$watchedEpisodeCount " +
                                "elapsedMs=${currentTimeMillis() - syncStartedAt}"
                        }
                        notifyCollectionsInvalidated()
                    }
                }
            }
            collectionSyncCoordinator?.let { coordinator ->
                val result = coordinator.syncNow(reconcile = true)
                if (!result.cloudSynced || result.upstreamStatus == BangumiCollectionUpstreamStatus.UNAVAILABLE) {
                    val error = result.error
                    if (error != null) {
                        logger.warn(error) {
                            "Bangumi collection Cloud sync is incomplete; local Bangumi refresh remains authoritative " +
                                "pending=${result.pendingCount}"
                        }
                    } else {
                        logger.warn {
                            "Bangumi collection Cloud sync is incomplete; local Bangumi refresh remains authoritative " +
                                "pending=${result.pendingCount}"
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (bangumiFullSyncState.value !is BangumiSyncState.Finished) {
                bangumiFullSyncState.value = BangumiSyncState.Finished(
                    savedCount,
                    null,
                    e.message ?: e::class.simpleName,
                )
            }
            throw RepositoryException.wrapOrThrowCancellation(e)
        }
    }

    override suspend fun getBangumiFullSyncState(): BangumiSyncState? {
        return bangumiFullSyncState.value
    }

    override suspend fun getBangumiFullSyncSummary(): BangumiFullSyncSummary? {
        return bangumiFullSyncSummary.value
    }

    override suspend fun invalidateCache(subjectIds: List<Int>) {
        if (subjectIds.isEmpty()) return
        withContext(defaultDispatcher) {
            coroutineScope {

                val semaphore = Semaphore(INVALIDATE_REFETCH_PARALLELISM)

                val failed = atomic(false)
                subjectIds.distinct().map { subjectId ->
                    async {
                        semaphore.withPermit {
                            if (failed.value) return@withPermit
                            val fetched = try {
                                refetchSubjectCollection(subjectId)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {

                                failed.value = true
                                logger.warn(e) { "Failed to refetch subject collection $subjectId after invalidation, keeping the cached row and skipping the remaining refetches" }
                                return@withPermit
                            }
                            if (wynimeAccountIds == null && (fetched == null || fetched.collectionType == null)) {
                                val tombstone = trackingMetadataRepository?.find(subjectId)
                                if (tombstone?.localDeletedAt != null) {

                                    subjectCollectionDao.updateType(
                                        subjectId = subjectId,
                                        collectionType = subjectCollectionDao.findById(subjectId).first()?.collectionType
                                            ?: UnifiedCollectionType.NOT_COLLECTED,
                                        lastUpdated = tombstone.localDeletedAt,
                                        lastFetched = currentTimeMillis(),
                                    )
                                } else {

                                    subjectCollectionDao.delete(subjectId)
                                }
                            }
                        }
                    }
                }.awaitAll()
            }

            subjectCollectionDao.resetAllLastFetched()
        }
        notifyCollectionsInvalidated()
    }

    override suspend fun invalidateAllCaches() {
        withContext(defaultDispatcher) {
            subjectCollectionDao.resetAllLastFetched()
        }
        notifyCollectionsInvalidated()
    }

    private fun scheduleBackgroundRefresh(query: CollectionsFilterQuery, pageSize: Int) {
        backgroundRefreshScope.launch {
            val job = currentCoroutineContext()[Job] ?: return@launch
            val accepted = backgroundRefreshMutex.withLock {
                if (backgroundRefreshJobs[query]?.isActive == true) {
                    false
                } else {
                    backgroundRefreshJobs[query] = job
                    true
                }
            }
            if (!accepted) return@launch

            try {
                refreshCollectionsInBackground(query, pageSize)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(e) { "Background collection refresh failed for type=${query.type}" }
                backgroundRefreshScope.launch {
                    delay(BACKGROUND_REFRESH_RETRY_DELAY)
                    scheduleBackgroundRefresh(query, pageSize)
                }
            } finally {
                backgroundRefreshMutex.withLock {
                    if (backgroundRefreshJobs[query] === job) {
                        backgroundRefreshJobs.remove(query)
                    }
                }
            }
        }
    }

    private suspend fun refreshCollectionsInBackground(query: CollectionsFilterQuery, pageSize: Int) {
        withContext(defaultDispatcher) {
            val accountKey = trackingMetadataRepository?.accountKey()
            val startedAt = currentTimeMillis()
            val cachedSubjectIds = subjectCollectionDao.listAll()
                .asSequence()
                .filter { entity ->
                    entity.collectionType != UnifiedCollectionType.NOT_COLLECTED &&
                        (query.type == null || entity.collectionType == query.type)
                }
                .map { it.subjectId }
                .toSet()
            val seenSubjectIds = mutableSetOf<Int>()
            var offset = 0
            var expectedTotal: Int? = null

            while (true) {
                val page = fetchAndSaveSubjectCollectionsWithEpisodes(
                    type = query.type,
                    limit = pageSize,
                    offset = offset,
                    accountKey = accountKey,
                )
                if (page.items.any { !seenSubjectIds.add(it.id.toInt()) }) {
                    throw RepositoryRequestError("背景收藏更新有重複的 subject ID：offset=$offset")
                }
                page.total?.let { total ->
                    if (expectedTotal != null && expectedTotal != total) {
                        throw RepositoryRequestError("背景收藏更新的總數在分頁間不一致")
                    }
                    expectedTotal = total
                }
                val endOfPaginationReached = page.total?.let { total ->
                    offset + page.sourceItemCount >= total
                } ?: (page.sourceItemCount < pageSize)
                if (endOfPaginationReached) {
                    if (expectedTotal != null && expectedTotal != seenSubjectIds.size) {
                        throw RepositoryRequestError("背景收藏更新的分頁不完整")
                    }
                    deleteStaleSubjectCollections(
                        cachedSubjectIds.filterNot(seenSubjectIds::contains),
                        query.type,
                        accountKey,
                        startedAt,
                    )
                    break
                }
                if (page.sourceItemCount <= 0) {
                    throw RepositoryRequestError("收藏頁 offset=$offset 未前進")
                }
                offset += page.sourceItemCount
            }
        }
    }

    private companion object {
        private val logger = logger<SubjectCollectionRepository>()

        private const val INVALIDATE_REFETCH_PARALLELISM = 4
        private val BACKGROUND_REFRESH_RETRY_DELAY = 30.seconds
    }
}

private fun SubjectCollectionEntity.hasSameCachedContent(other: SubjectCollectionEntity): Boolean {
    return copy(
        lastFetched = 0L,
        cachedStaffUpdated = 0L,
        cachedCharactersUpdated = 0L,
    ) == other.copy(
        lastFetched = 0L,
        cachedStaffUpdated = 0L,
        cachedCharactersUpdated = 0L,
    )
}

/**
 * Bangumi's v0 collection payload may carry an item `updated_at` that does not
 * change when a personal collection field changes. Keep newer local personal
 * fields in that case; cloud collection records are the source of truth for
 * those fields.
 */
private fun SubjectCollectionEntity?.mergeRemoteCollectionState(
    remote: SubjectCollectionEntity,
): SubjectCollectionEntity {
    val local = this ?: return remote
    return if (local.lastUpdated > 0L &&
        (remote.lastUpdated <= 0L || local.lastUpdated > remote.lastUpdated)
    ) {
        remote.copy(
            collectionType = local.collectionType,
            selfRatingInfo = local.selfRatingInfo,
            lastUpdated = local.lastUpdated,
        )
    } else {
        remote
    }
}

private fun EpisodeCollectionEntity.preserveLocalCollectionType(
    local: EpisodeCollectionEntity?,
): EpisodeCollectionEntity = local?.let { copy(selfCollectionType = it.selfCollectionType) } ?: this

private fun EpisodeCollectionEntity.hasSameCachedContent(other: EpisodeCollectionEntity): Boolean {
    return copy(lastFetched = 0L) == other.copy(lastFetched = 0L)
}

data class CollectionsFilterQuery(
    val type: UnifiedCollectionType?,
) {
    companion object {
        val Empty = CollectionsFilterQuery(null)
    }
}

private fun SubjectCollectionEntity.toSubjectInfo(): SubjectInfo {
    return SubjectInfo(
        subjectId = subjectId,
        subjectType = SubjectType.ANIME,
        name = name,
        nameCn = nameCn,
        summary = summary,
        nsfw = nsfw,
        imageLarge = imageLarge,
        imageThumb = imageThumb,
        totalEpisodes = totalEpisodes,
        airDate = airDate,
        tags = tags,
        aliases = aliases,
        ratingInfo = ratingInfo,
        collectionStats = collectionStats,
        completeDate = completeDate,
        tmdbArt = tmdbArt,
    )
}

private fun SubjectCollectionEntity.toSubjectCollectionInfo(
    episodes: List<EpisodeCollectionInfo>,
    currentDate: PackedDate,
    nsfwModeSettings: NsfwMode,
): SubjectCollectionInfo {
    val subjectInfo = toSubjectInfo()
    return SubjectCollectionInfo(
        collectionType = collectionType,
        subjectInfo = subjectInfo,
        selfRatingInfo = selfRatingInfo,
        episodes = episodes,
        airingInfo = SubjectAiringInfo.computeFromEpisodeList(
            episodes.map { it.episodeInfo },
            airDate,
            recurrence,
        ),
        progressInfo = SubjectProgressInfo.compute(subjectInfo, episodes, currentDate, recurrence),

        recurrence = recurrence,
        cachedStaffUpdated = cachedStaffUpdated,
        cachedCharactersUpdated = cachedCharactersUpdated,
        lastUpdated = lastUpdated,
        nsfwMode = if (nsfw) nsfwModeSettings else NsfwMode.DISPLAY,
        relations = relations ?: SubjectRelations.Empty,
    )
}

data class LoadInfo(
    val offset: Int,
    val limit: Int,
)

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

private fun SubjectCollectionDto.toLightweightEntity(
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
