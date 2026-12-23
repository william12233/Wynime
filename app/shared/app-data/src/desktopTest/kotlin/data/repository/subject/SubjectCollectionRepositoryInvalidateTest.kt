package com.wynime.app.data.repository.subject

import androidx.paging.LoadState
import androidx.paging.PagingDataEvent
import androidx.paging.PagingDataPresenter
import app.cash.turbine.test
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import com.wynime.app.data.models.bangumi.BangumiSyncState
import com.wynime.app.data.models.episode.EpisodeCollectionInfo
import com.wynime.app.data.models.preference.NsfwMode
import com.wynime.app.data.models.subject.RatingInfo
import com.wynime.app.data.models.subject.SelfRatingInfo
import com.wynime.app.data.models.subject.SubjectCollectionCounts
import com.wynime.app.data.models.subject.SubjectCollectionInfo
import com.wynime.app.data.models.subject.SubjectCollectionStats
import com.wynime.app.data.network.BatchSubjectRelations
import com.wynime.app.data.network.BangumiApiProvider
import com.wynime.app.data.network.EpisodeServiceImpl
import com.wynime.app.data.network.EpisodeService
import com.wynime.app.data.network.SubjectService
import com.wynime.app.data.persistent.MemoryDataStore
import com.wynime.app.data.persistent.database.WynimeDatabase
import com.wynime.app.data.persistent.database.createTestWynimeDatabase
import com.wynime.app.data.persistent.database.dao.EpisodeCollectionEntity
import com.wynime.app.data.persistent.database.dao.SubjectCollectionDao
import com.wynime.app.data.persistent.database.dao.SubjectCollectionEntity
import com.wynime.app.data.repository.episode.EpisodeCollectionRepository
import com.wynime.app.data.repository.user.TokenRepository
import com.wynime.app.data.repository.user.TokenSave
import com.wynime.app.data.persistent.createTestPreferencesDataStore
import com.wynime.app.domain.session.SessionEvent
import com.wynime.app.domain.session.SessionState
import com.wynime.app.domain.session.SessionStateProvider
import com.wynime.models.CollectionTypeDto
import com.wynime.models.EpisodeCollectionDto
import com.wynime.models.EpisodeCollectionTypeDto
import com.wynime.models.EpisodeTypeDto
import com.wynime.models.FavouriteDto
import com.wynime.models.SelfRatingInfoDto
import com.wynime.models.SubjectCollectionDto
import com.wynime.models.SubjectRecommendationDto
import com.wynime.models.SubjectRelationsDto
import com.wynime.models.SubjectTypeDto
import com.wynime.models.UpdateSubjectCollectionRequestDto
import com.wynime.datasources.api.EpisodeSort
import com.wynime.datasources.api.EpisodeType
import com.wynime.datasources.api.PackedDate
import com.wynime.datasources.api.paging.Paged
import com.wynime.datasources.api.topic.UnifiedCollectionType
import com.wynime.datasources.bangumi.models.BangumiEpType
import com.wynime.datasources.bangumi.models.BangumiSubjectCollectionType
import com.wynime.utils.ktor.asScopedHttpClient
import com.wynime.utils.platform.currentTimeMillis
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.wynime.app.data.models.episode.EpisodeInfo
import com.wynime.app.data.repository.episode.EpisodeCollectionPendingChange
import com.wynime.app.data.repository.episode.EpisodeCollectionSyncEnqueuer
import kotlin.test.assertFalse
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration.Companion.seconds

class SubjectCollectionRepositoryInvalidateTest {

    internal fun cloudMetadata(ids: IntRange, unavailable: Set<Int>): SubjectService {
        val service = FakeSubjectService()
        return object : SubjectService by service {
            override suspend fun getCloudSubjectMetadata(subjectId: Int): SubjectCollectionDto? =
                if (subjectId in ids && subjectId !in unavailable) serverSubject(subjectId, type = null) else null
        }
    }

    private class FakeSubjectService : SubjectService {

        val serverSubjects = mutableMapOf<Int, SubjectCollectionDto>()

        val patchedSubjectIds = mutableListOf<Int>()
        val deletedSubjectIds = mutableListOf<Int>()

        val failingSubjectIds = mutableSetOf<Int>()

        val fetchedSubjectIds = CopyOnWriteArrayList<Int>()
        val firstFetch = CompletableDeferred<Int>()

        @Volatile
        var gate: CompletableDeferred<Unit>? = null

        @Volatile
        var collectionPageGate: CompletableDeferred<Unit>? = null

        val collectionPageFetches = AtomicInteger(0)

        @Volatile
        var failFirstFetchGate: CompletableDeferred<Unit>? = null

        @Volatile
        var failedSubjectId: Int? = null

        val started = AtomicInteger(0)
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)

        override suspend fun getSubjectCollection(subjectId: Int): SubjectCollectionDto? {
            fetchedSubjectIds += subjectId
            val index = started.incrementAndGet()
            firstFetch.complete(subjectId)
            val current = inFlight.incrementAndGet()
            maxInFlight.updateAndGet { maxOf(it, current) }
            try {
                val failGate = failFirstFetchGate
                if (index == 1 && failGate != null) {
                    failedSubjectId = subjectId
                    failGate.await()
                    throw IllegalStateException("network down")
                }
                gate?.await()
                if (subjectId in failingSubjectIds) throw IllegalStateException("network down")
                return serverSubjects[subjectId]
            } finally {
                inFlight.decrementAndGet()
            }
        }

        override suspend fun getSubjectCollections(
            type: BangumiSubjectCollectionType?,
            offset: Int,
            limit: Int,
        ): List<SubjectCollectionDto> {
            val gate = collectionPageGate
            collectionPageFetches.incrementAndGet()
            gate?.await()
            return serverSubjects.values
                .filter { it.collectionType != null }
                .sortedByDescending { it.id }
                .drop(offset)
                .take(limit)
        }

        override suspend fun getSubjectRelations(
            subjectId: Int,
            withCharacterActors: Boolean,
        ): BatchSubjectRelations = throw UnsupportedOperationException()

        override fun subjectCollectionById(subjectId: Int): Flow<SubjectCollectionDto?> =
            throw UnsupportedOperationException()

        override suspend fun patchSubjectCollection(subjectId: Int, payload: UpdateSubjectCollectionRequestDto) {
            patchedSubjectIds += subjectId
        }

        override suspend fun getSubjectRecommendationRelations(subjectId: Int): List<SubjectRecommendationDto> =
            throw UnsupportedOperationException()

        override fun subjectCollectionCountsFlow(): Flow<SubjectCollectionCounts> =
            throw UnsupportedOperationException()

        override suspend fun performBangumiFullSync() = throw UnsupportedOperationException()

        override suspend fun getBangumiFullSyncState(): BangumiSyncState? = throw UnsupportedOperationException()
    }

    private val unusedEpisodeService: EpisodeService = EpisodeServiceImpl(
        bangumiApi = BangumiApiProvider(
            client = HttpClient(MockEngine { error("EpisodeService not expected in tests") }).asScopedHttpClient(),
            tokenRepository = TokenRepository(MemoryDataStore(TokenSave.Initial)),
        ),
    )

    private class FakeSessionStateProvider : SessionStateProvider {
        override val stateFlow: Flow<SessionState> = MutableStateFlow(SessionState.Valid(bangumiConnected = true))
        override val eventFlow: Flow<SessionEvent> = emptyFlow()
    }

    private class Fixture(
        val database: WynimeDatabase,
        val service: FakeSubjectService,
        val repository: SubjectCollectionRepository,
        val tokenRepository: TokenRepository,
        val enqueuedSubjectIds: MutableList<Int>,
    ) {
        val dao: SubjectCollectionDao get() = database.subjectCollection()
    }

    @Test
    fun continueWatchingFollowsWynimeLoginAndLogout() = runBlocking {
        flowOf(null, "user", "user", null).continueWatchingState().test {
            val login = FollowedSubjectsState.Error(com.wynime.app.domain.foundation.LoadError.RequiresLogin)
            assertEquals(login, awaitItem())
            assertEquals(FollowedSubjectsState.Content(emptyList()), awaitItem())
            assertEquals(login, awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun wynimeRefreshKeepsLocalRowsWithoutLegacyLogin() {
        var calls = 0
        val cloud = object : BangumiCollectionSyncCoordinator {
            override suspend fun prepareForCurrentAccount() = Unit
            override suspend fun syncNow(reconcile: Boolean): BangumiCollectionSyncResult {
                assertTrue(reconcile)
                calls++
                return BangumiCollectionSyncResult(calls > 1, BangumiCollectionUpstreamStatus.UNAVAILABLE, 1)
            }
        }
        runRepositoryTest(cloud = cloud) {
            dao.upsert(subject(42, 100))
            repository.updateRecentlyUpdatedSubjectCollections(30, UnifiedCollectionType.DOING)
            assertEquals(0, calls)
            val (probe, job) = collectDoingPager()
            try {
                probe.awaitItems { items -> items.singleOrNull()?.subjectId == 42 }
                dao.upsert(subject(43, 100))
                probe.awaitItems { items -> items.map { it.subjectId }.toSet() == setOf(42, 43) }
                assertEquals(0, service.collectionPageFetches.get())
            } finally {
                job.cancel()
            }
            repeat(2) {
                repository.performBangumiFullSync()
                val state = repository.getBangumiFullSyncState() as com.wynime.app.data.models.bangumi.BangumiSyncState.Finished
                assertTrue(assertNotNull(state.localError).contains(if (it == 0) "未完成" else "檢查授權"))
                assertEquals(UnifiedCollectionType.DOING, dao.findById(42).first()?.collectionType)
            }
            assertEquals(2, calls)
            assertTrue(service.fetchedSubjectIds.isEmpty())
        }
    }

    @Test
    fun publicMetadataCannotEraseWynimeCollectionOrWatchedEpisodes() = runRepositoryTest(
        cloud = object : BangumiCollectionSyncCoordinator {
            override suspend fun prepareForCurrentAccount() = Unit
            override suspend fun syncNow(reconcile: Boolean): BangumiCollectionSyncResult = error("unexpected sync")
        },
    ) {
        dao.upsert(listOf(subject(1, 100, score = 3), subject(2, 100)))
        database.episodeCollection().upsert(listOf(episode(1, 11, 1, 100)))
        service.serverSubjects[1] = serverSubject(1, type = null, score = 9, episodeIds = emptyList())
        repository.invalidateCache(listOf(1, 2))
        val row = assertNotNull(dao.findById(1).first())
        assertEquals("条目 1 (服务端)", row.nameCn)
        assertEquals(3, row.selfRatingInfo.score)
        assertEquals(UnifiedCollectionType.DOING, row.collectionType)
        assertNotNull(dao.findById(2).first())
        assertEquals(listOf(11), database.episodeCollection().listIdBySubjectId(1).first())
    }

    private fun runRepositoryTest(
        autoSync: Boolean = false,
        sessionStateProvider: SessionStateProvider = FakeSessionStateProvider(),
        cloud: BangumiCollectionSyncCoordinator? = null,
        block: suspend Fixture.() -> Unit,
    ) = runBlocking {
        val database = createTestWynimeDatabase()
        try {
            val service = FakeSubjectService()
            val episodeService = unusedEpisodeService
            val getEpisodeTypeFiltersUseCase = GetEpisodeTypeFiltersUseCase { flowOf(EpisodeType.entries) }
            val trackingSettingsStore = BangumiTrackingSyncSettingsStore(createTestPreferencesDataStore())
            val enqueuedSubjectIds = mutableListOf<Int>()
            val tokenRepository = TokenRepository(MemoryDataStore(TokenSave.Initial))
            val trackingMetadataRepository = BangumiTrackingMetadataRepository(
                dao = database.bangumiTrackingMetadataDao(),
                tokenRepository = tokenRepository,
            )
            lateinit var repository: SubjectCollectionRepositoryImpl
            val episodeCollectionRepository = EpisodeCollectionRepository(
                subjectDao = database.subjectCollection(),
                episodeCollectionDao = database.episodeCollection(),
                episodeService = episodeService,
                subjectCollectionRepository = lazy { repository },
                getEpisodeTypeFiltersUseCase = getEpisodeTypeFiltersUseCase,
            )
            repository = SubjectCollectionRepositoryImpl(
                subjectService = service,
                subjectCollectionDao = database.subjectCollection(),
                subjectRelationsDao = database.subjectRelations(),
                episodeCollectionRepository = episodeCollectionRepository,
                episodeService = episodeService,
                episodeCollectionDao = database.episodeCollection(),
                sessionManager = sessionStateProvider,
                nsfwModeSettingsFlow = flowOf(NsfwMode.DISPLAY),
                getEpisodeTypeFiltersUseCase = getEpisodeTypeFiltersUseCase,
                trackingMetadataRepository = trackingMetadataRepository,
                trackingSyncEnqueuer = if (!autoSync) null else object : BangumiTrackingSyncEnqueuer {
                    override fun enqueueLocalChange(subjectId: Int) {
                        enqueuedSubjectIds += subjectId
                    }
                },
                trackingSyncSettingsStore = trackingSettingsStore,
                wynimeAccountIds = cloud?.let { flowOf("wynime-user") },
                collectionSyncCoordinator = cloud,
                database = database,
            )
            Fixture(database, service, repository, tokenRepository, enqueuedSubjectIds).block()
        } finally {
            database.close()
        }
    }

    private fun subject(
        subjectId: Int,
        lastFetched: Long,
        type: UnifiedCollectionType = UnifiedCollectionType.DOING,
        score: Int = 0,
    ) = SubjectCollectionEntity(
        subjectId = subjectId,
        name = "subject-$subjectId",
        nameCn = "条目 $subjectId",
        summary = "",
        nsfw = false,
        imageLarge = "",
        totalEpisodes = 12,
        airDate = PackedDate.Invalid,
        aliases = emptyList(),
        aliasesFetched = true,
        tags = emptyList(),
        collectionStats = SubjectCollectionStats.Zero,
        ratingInfo = RatingInfo.Empty,
        completeDate = PackedDate.Invalid,
        selfRatingInfo = SelfRatingInfo(score = score, comment = null, tags = emptyList(), isPrivate = false),
        collectionType = type,
        recurrence = null,
        lastUpdated = subjectId.toLong(),
        lastFetched = lastFetched,
        cachedStaffUpdated = 0,
        cachedCharactersUpdated = 0,
    )

    @Test
    fun downloadedEpisodeWatchStatusIsWrittenAndEnqueuedForCollectedSubjects() = runRepositoryTest {
        val enqueued = mutableListOf<EpisodeCollectionPendingChange>()
        val episodeRepository = EpisodeCollectionRepository(
            subjectDao = dao,
            episodeCollectionDao = database.episodeCollection(),
            episodeService = unusedEpisodeService,
            subjectCollectionRepository = lazy { repository },
            getEpisodeTypeFiltersUseCase = GetEpisodeTypeFiltersUseCase { flowOf(EpisodeType.entries) },
            pendingSyncEnqueuer = object : EpisodeCollectionSyncEnqueuer {
                override suspend fun enqueue(changes: Collection<EpisodeCollectionPendingChange>) {
                    enqueued += changes
                }
            },
        )
        val first = EpisodeInfo(101, EpisodeType.MainStory, "Cached first episode", sort = EpisodeSort(1))
        dao.upsert(subject(20, lastFetched = 100, type = UnifiedCollectionType.NOT_COLLECTED))
        assertNull(episodeRepository.getEpisodeCollectionType(20, 101, allowNetwork = false))
        assertFalse(episodeRepository.toggleEpisodeWatched(20, first))
        assertTrue(episodeRepository.cachedCatalogFlow(20).first().episodes.isEmpty())
        assertTrue(enqueued.isEmpty())

        dao.upsert(subject(20, lastFetched = 100))
        assertTrue(episodeRepository.toggleEpisodeWatched(20, first))
        val watched = episodeRepository.cachedCatalogFlow(20).first()
        assertEquals(UnifiedCollectionType.DONE, watched.episodes.single().collectionType)
        assertFalse(watched.isComplete)

        assertTrue(episodeRepository.toggleEpisodeWatched(20, first))
        assertEquals(UnifiedCollectionType.NOT_COLLECTED, episodeRepository.cachedCatalogFlow(20).first().episodes.single().collectionType)
        assertEquals(listOf(UnifiedCollectionType.DONE, UnifiedCollectionType.NOT_COLLECTED), enqueued.map { it.collectionType })
    }

    private fun serverSubject(
        subjectId: Int,
        type: CollectionTypeDto? = CollectionTypeDto.DOING,
        score: Int = 0,
        episodeIds: List<Int> = emptyList(),
    ) = SubjectCollectionDto(
        id = subjectId.toLong(),
        type = SubjectTypeDto.ANIME,
        name = "subject-$subjectId",
        nameCn = "条目 $subjectId (服务端)",
        summary = "",
        nsfw = false,
        airDate = "2024-01-01",
        aliases = emptyList(),
        favorite = FavouriteDto(wish = 0, done = 0, doing = 0, onHold = 0, dropped = 0),
        tags = emptyList(),
        metaTags = emptyList(),
        scoreDetails = emptyMap(),
        selfRating = SelfRatingInfoDto(score = score, tags = emptyList(), isPrivate = false, comment = null),
        episodes = episodeIds.mapIndexed { index, episodeId ->
            EpisodeCollectionDto(
                episodeId = episodeId.toLong(),
                subjectId = subjectId.toLong(),
                sort = (index + 1).toString(),
                type = EpisodeTypeDto.MAIN,
                name = "ep",
                nameCn = "第 ${index + 1} 集",
                description = "",
                collectionType = EpisodeCollectionTypeDto.DONE,
            )
        },
        relations = SubjectRelationsDto(subjectId.toLong(), emptyList(), emptyList(), emptyList(), emptyList()),
        imageLarge = "",
        imageThumb = "",
        collectionType = type,
        updatedAt = "2024-01-02T00:00:00Z",
    )

    private class PagerProbe(context: CoroutineContext) : PagingDataPresenter<SubjectCollectionInfo>(mainContext = context) {

        val events = AtomicInteger(0)

        override suspend fun presentPagingDataEvent(event: PagingDataEvent<SubjectCollectionInfo>) {
            events.incrementAndGet()
        }

        val items: List<SubjectCollectionInfo> get() = snapshot().items

        suspend fun awaitItems(predicate: (List<SubjectCollectionInfo>) -> Boolean): List<SubjectCollectionInfo> =
            withTimeout(10.seconds) {
                var current = items
                while (!predicate(current)) {
                    delay(20)
                    current = items
                }
                current
            }

        suspend fun awaitEventsAfter(before: Int) = withTimeout(10.seconds) {
            while (events.get() <= before) delay(20)
        }
    }

    private suspend fun FakeSubjectService.awaitStarted(count: Int) = withTimeout(10.seconds) {
        while (started.get() < count) delay(10)
    }

    private suspend fun Fixture.collectDoingPager(): Pair<PagerProbe, Job> {

        val probe = PagerProbe(coroutineContext.minusKey(Job))
        val job = CoroutineScope(coroutineContext).launch {
            repository.subjectCollectionsPager(CollectionsFilterQuery(UnifiedCollectionType.DOING))
                .collectLatest { probe.collectFrom(it) }
        }
        return probe to job
    }

    @Suppress("DEPRECATION")
    private fun episode(
        subjectId: Int,
        episodeId: Int,
        sort: Int,
        lastFetched: Long,
    ) = EpisodeCollectionEntity(
        subjectId = subjectId,
        episodeId = episodeId,
        episodeType = EpisodeType.MainStory,
        name = "ep",
        nameCn = "第 $sort 集",
        airDate = PackedDate.Invalid,
        comment = 0,
        desc = "",
        sort = EpisodeSort(sort),
        sortNumber = sort.toFloat(),
        selfCollectionType = UnifiedCollectionType.DONE,
        lastFetched = lastFetched,
    )

    @Test
    fun `INV-01 服务端没有该条目 (404) 时 invalidateCache 删除本地行并保留其他条目`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now), subject(2, now), subject(3, now)))

        repository.invalidateCache(listOf(1, 3))

        assertNull(dao.findById(1).first())
        assertNull(dao.findById(3).first())
        assertNotNull(dao.findById(2).first())

        assertNull(repository.getSubjectCollectionTypeOffline(1).first())
        assertEquals(UnifiedCollectionType.DOING, repository.getSubjectCollectionTypeOffline(2).first())
        assertNull(repository.getSubjectDisplayInfoOffline(3).first())
    }

    @Test
    fun `INV-02 invalidateCache 将剩余条目的 lastFetched 置 0 但保留其他字段`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now, type = UnifiedCollectionType.DONE, score = 8), subject(2, now)))

        repository.invalidateCache(listOf(2))

        val remaining = assertNotNull(dao.findById(1).first())
        assertEquals(0, remaining.lastFetched)
        assertEquals(UnifiedCollectionType.DONE, remaining.collectionType)
        assertEquals(8, remaining.selfRatingInfo.score)
        assertEquals("条目 1", remaining.nameCn)
        assertEquals(1L, remaining.lastUpdated)

        assertEquals(0, dao.lastFetched(null))
        assertEquals(0, dao.lastFetched(UnifiedCollectionType.DONE))
    }

    @Test
    fun `INV-03 invalidateCache 级联删除被删条目的剧集缓存, 保留其他条目的剧集`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now), subject(2, now)))
        database.episodeCollection().upsert(
            listOf(
                episode(1, 11, sort = 1, lastFetched = now),
                episode(1, 12, sort = 2, lastFetched = now),
                episode(2, 21, sort = 1, lastFetched = now),
            ),
        )

        repository.invalidateCache(listOf(1))

        assertEquals(emptyList(), database.episodeCollection().listIdBySubjectId(1).first())
        assertEquals(listOf(21), database.episodeCollection().listIdBySubjectId(2).first())
    }

    @Test
    fun `INV-04 invalidateCache 空列表不做任何事`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now), subject(2, now)))

        repository.invalidateCache(emptyList())

        assertEquals(now, assertNotNull(dao.findById(1).first()).lastFetched)
        assertEquals(now, assertNotNull(dao.findById(2).first()).lastFetched)
        assertEquals(now, dao.lastFetched(null))
    }

    @Test
    fun `INV-05 invalidateCache 未知 id 不报错, 仍重置 lastFetched`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now)))

        repository.invalidateCache(listOf(999))

        assertEquals(0, assertNotNull(dao.findById(1).first()).lastFetched)
    }

    @Test
    fun `INV-06 invalidateCache 可重复调用`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now), subject(2, now)))

        repository.invalidateCache(listOf(1))
        repository.invalidateCache(listOf(1))
        repository.invalidateCache(listOf(2))

        assertNull(dao.findById(1).first())
        assertNull(dao.findById(2).first())
        assertEquals(0, dao.lastFetched(null))
    }

    @Test
    fun `INV-12 服务端仍有收藏时用服务端的值覆盖本地行与剧集, 不删除`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now, type = UnifiedCollectionType.DOING, score = 3), subject(2, now)))
        database.episodeCollection().upsert(
            listOf(
                episode(1, 11, sort = 1, lastFetched = now),
                episode(1, 12, sort = 2, lastFetched = now),
            ),
        )
        service.serverSubjects[1] = serverSubject(1, type = CollectionTypeDto.DONE, score = 9, episodeIds = listOf(11, 13))

        repository.invalidateCache(listOf(1))

        val row = assertNotNull(dao.findById(1).first(), "row must be refetched, not deleted")
        assertEquals(UnifiedCollectionType.DONE, row.collectionType)
        assertEquals(9, row.selfRatingInfo.score)
        assertEquals("条目 1 (服务端)", row.nameCn)

        assertEquals(0, row.lastFetched)

        assertEquals(listOf(11, 13), database.episodeCollection().listIdBySubjectId(1).first().sorted())

        val untouched = assertNotNull(dao.findById(2).first())
        assertEquals(UnifiedCollectionType.DOING, untouched.collectionType)
        assertEquals(0, untouched.lastFetched)
        assertEquals(listOf(1), service.fetchedSubjectIds)
    }

    @Test
    fun `INV-13 服务端条目存在但未收藏时删除本地行`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now), subject(2, now)))
        database.episodeCollection().upsert(listOf(episode(1, 11, sort = 1, lastFetched = now)))
        service.serverSubjects[1] = serverSubject(1, type = null)

        repository.invalidateCache(listOf(1))

        assertNull(dao.findById(1).first())
        assertEquals(emptyList(), database.episodeCollection().listIdBySubjectId(1).first())
        assertEquals(0, assertNotNull(dao.findById(2).first()).lastFetched)
        assertEquals(listOf(1), service.fetchedSubjectIds)
    }

    @Test
    fun `INV-14 网络失败时保留本地行, 只将 lastFetched 置 0`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now, type = UnifiedCollectionType.DONE, score = 8), subject(2, now)))
        database.episodeCollection().upsert(listOf(episode(1, 11, sort = 1, lastFetched = now)))
        service.serverSubjects[1] = serverSubject(1, score = 9)
        service.failingSubjectIds += 1

        repository.invalidateCache(listOf(1))

        val row = assertNotNull(dao.findById(1).first(), "row must never be deleted on failure")
        assertEquals(0, row.lastFetched)
        assertEquals(UnifiedCollectionType.DONE, row.collectionType)
        assertEquals(8, row.selfRatingInfo.score)
        assertEquals(listOf(11), database.episodeCollection().listIdBySubjectId(1).first())
        assertEquals(0, assertNotNull(dao.findById(2).first()).lastFetched)
        assertEquals(listOf(1), service.fetchedSubjectIds)
    }

    @Test
    fun `INV-15 部分条目失败不影响已在途的其他条目的重新拉取`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now), subject(2, now), subject(3, now)))
        service.serverSubjects[1] = serverSubject(1, score = 9)
        service.serverSubjects[2] = serverSubject(2, score = 7)
        service.failingSubjectIds += 1

        val gate = CompletableDeferred<Unit>()
        service.gate = gate

        val job = CoroutineScope(coroutineContext).launch { repository.invalidateCache(listOf(1, 2, 3)) }
        service.awaitStarted(3)
        gate.complete(Unit)
        job.join()

        assertEquals(0, assertNotNull(dao.findById(1).first()).selfRatingInfo.score)
        assertEquals(7, assertNotNull(dao.findById(2).first()).selfRatingInfo.score)
        assertNull(dao.findById(3).first())
        assertEquals(setOf(1, 2, 3), service.fetchedSubjectIds.toSet())
        assertEquals(0, dao.lastFetched(null))
    }

    @Test
    fun `INV-21 重新拉取并行进行, 并行度不超过 4`() = runRepositoryTest {
        val now = currentTimeMillis()
        val ids = (1..8).toList()
        dao.upsert(ids.map { subject(it, now) })
        ids.forEach { service.serverSubjects[it] = serverSubject(it, score = 9) }
        val gate = CompletableDeferred<Unit>()
        service.gate = gate

        val job = CoroutineScope(coroutineContext).launch { repository.invalidateCache(ids) }
        service.awaitStarted(4)

        delay(200)
        assertEquals(4, service.started.get())
        assertEquals(4, service.inFlight.get())

        gate.complete(Unit)
        job.join()
        assertEquals(8, service.started.get())
        assertEquals(4, service.maxInFlight.get())
        assertEquals(ids.toSet(), service.fetchedSubjectIds.toSet())
        for (id in ids) {
            val row = assertNotNull(dao.findById(id).first())
            assertEquals(9, row.selfRatingInfo.score)
            assertEquals(0, row.lastFetched)
        }
    }

    @Test
    fun `INV-22 首次拉取失败后不再发起新的拉取, 已在途的照常完成, 未拉取的行保留并置 0`() = runRepositoryTest {
        val now = currentTimeMillis()
        val ids = (1..8).toList()
        dao.upsert(ids.map { subject(it, now) })
        ids.forEach { service.serverSubjects[it] = serverSubject(it, score = 9) }
        val gate = CompletableDeferred<Unit>()
        val failGate = CompletableDeferred<Unit>()
        service.gate = gate
        service.failFirstFetchGate = failGate

        val job = CoroutineScope(coroutineContext).launch { repository.invalidateCache(ids) }

        service.awaitStarted(4)

        failGate.complete(Unit)
        delay(200)
        assertEquals(4, service.started.get())

        gate.complete(Unit)
        job.join()
        assertEquals(4, service.started.get(), "no new fetch after the first failure")
        val failedId = assertNotNull(service.failedSubjectId)
        val fetched = service.fetchedSubjectIds.toSet()
        assertEquals(4, fetched.size)
        assertTrue(failedId in fetched)
        for (id in ids) {
            val row = assertNotNull(dao.findById(id).first(), "row $id must be kept")
            assertEquals(0, row.lastFetched)

            assertEquals(if (id in fetched && id != failedId) 9 else 0, row.selfRatingInfo.score, "subject $id")
        }
    }

    @Test
    fun `INV-07 invalidateAllCaches 保留所有条目与剧集, 只将 lastFetched 置 0`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(
            listOf(
                subject(1, now, type = UnifiedCollectionType.WISH),
                subject(2, now, type = UnifiedCollectionType.DOING, score = 7),
                subject(3, now - 1000, type = UnifiedCollectionType.DONE),
            ),
        )
        database.episodeCollection().upsert(
            listOf(
                episode(1, 11, sort = 1, lastFetched = now),
                episode(1, 12, sort = 2, lastFetched = now),
            ),
        )

        repository.invalidateAllCaches()

        for (id in listOf(1, 2, 3)) {
            val entity = assertNotNull(dao.findById(id).first(), "subject $id should be kept")
            assertEquals(0, entity.lastFetched)
        }
        assertEquals(UnifiedCollectionType.WISH, assertNotNull(dao.findById(1).first()).collectionType)
        assertEquals(7, assertNotNull(dao.findById(2).first()).selfRatingInfo.score)
        assertEquals(listOf(11, 12), database.episodeCollection().listIdBySubjectId(1).first())

        assertEquals(0, dao.lastFetched(null))
        assertEquals(0, dao.lastFetched(UnifiedCollectionType.WISH))
        assertEquals(0, dao.lastFetched(UnifiedCollectionType.DOING))
        assertEquals(0, dao.lastFetched(UnifiedCollectionType.DONE))
    }

    @Test
    fun `INV-08 invalidateAllCaches 空表不报错`() = runRepositoryTest {
        repository.invalidateAllCaches()

        assertEquals(0, dao.lastFetched(null))
        assertNull(dao.findById(1).first())
    }

    @Test
    fun `COL-01 existing local row updates collection type without refetch`() = runRepositoryTest {
        dao.upsert(subject(1, currentTimeMillis(), type = UnifiedCollectionType.WISH))

        repository.setSubjectCollectionTypeOrDelete(1, UnifiedCollectionType.DOING)

        assertEquals(UnifiedCollectionType.DOING, assertNotNull(dao.findById(1).first()).collectionType)
        assertTrue(service.patchedSubjectIds.isEmpty(), "local tracking must not make a remote request when auto sync is disabled")
        assertTrue(service.fetchedSubjectIds.isEmpty())
        assertTrue(enqueuedSubjectIds.isEmpty())
    }

    @Test
    fun `COL-02 successful first collection hydrates a missing local row`() = runRepositoryTest {
        service.serverSubjects[2] = serverSubject(2, type = CollectionTypeDto.DOING, episodeIds = listOf(201))

        repository.setSubjectCollectionTypeOrDelete(2, UnifiedCollectionType.DOING)

        val cached = assertNotNull(dao.findById(2).first())
        assertEquals(UnifiedCollectionType.DOING, cached.collectionType)
        assertEquals(listOf(201), database.episodeCollection().listIdBySubjectId(2).first())
        assertTrue(service.patchedSubjectIds.isEmpty(), "local tracking must not make a remote request when auto sync is disabled")
        assertEquals(listOf(2), service.fetchedSubjectIds)
    }

    @Test
    fun `COL-03 pending cancel preserves known collection without remote delete`() = runRepositoryTest {
        dao.upsert(subject(3, currentTimeMillis(), type = UnifiedCollectionType.DROPPED))

        repository.setSubjectCollectionTypeOrDelete(3, null)

        assertEquals(UnifiedCollectionType.DROPPED, assertNotNull(dao.findById(3).first()).collectionType)
        assertTrue(service.deletedSubjectIds.isEmpty())
        assertTrue(service.patchedSubjectIds.isEmpty())
    }

    @Test
    fun `COL-04 pending cancel retains known collection across refetch and its account scoped operation`() = runRepositoryTest {
        dao.upsert(subject(4, currentTimeMillis(), type = UnifiedCollectionType.DOING))
        service.serverSubjects[4] = serverSubject(4, type = CollectionTypeDto.DOING)

        repository.setSubjectCollectionTypeOrDelete(4, null)

        val tombstone = assertNotNull(
            database.bangumiTrackingMetadataDao().find(BangumiTrackingMetadataRepository.GUEST_ACCOUNT_KEY, 4),
        )
        assertNotNull(tombstone.localDeletedAt)
        assertEquals(UnifiedCollectionType.DOING, assertNotNull(dao.findById(4).first()).collectionType)

        repository.invalidateCache(listOf(4))

        assertEquals(UnifiedCollectionType.DOING, assertNotNull(dao.findById(4).first()).collectionType)
        assertTrue(service.deletedSubjectIds.isEmpty())
        assertTrue(service.patchedSubjectIds.isEmpty())
    }

    @Test
    fun `COL-05 reopening collection clears tombstone and makes it visible again`() = runRepositoryTest {
        dao.upsert(subject(5, currentTimeMillis(), type = UnifiedCollectionType.DOING))

        repository.setSubjectCollectionTypeOrDelete(5, null)
        assertNotNull(
            database.bangumiTrackingMetadataDao().find(BangumiTrackingMetadataRepository.GUEST_ACCOUNT_KEY, 5)
                ?.localDeletedAt,
        )

        repository.setSubjectCollectionTypeOrDelete(5, UnifiedCollectionType.WISH)

        assertEquals(UnifiedCollectionType.WISH, assertNotNull(dao.findById(5).first()).collectionType)
        assertNull(
            database.bangumiTrackingMetadataDao().find(BangumiTrackingMetadataRepository.GUEST_ACCOUNT_KEY, 5)
                ?.localDeletedAt,
        )
    }

    @Test
    fun `COL-06 auto sync enqueues after local state is committed`() = runRepositoryTest(autoSync = true) {
        dao.upsert(subject(6, currentTimeMillis(), type = UnifiedCollectionType.WISH))

        repository.setSubjectCollectionTypeOrDelete(6, UnifiedCollectionType.DONE)

        assertEquals(UnifiedCollectionType.DONE, assertNotNull(dao.findById(6).first()).collectionType)
        assertEquals(listOf(6), enqueuedSubjectIds)
    }

    @Test
    fun `INV-09 未失效的缓存不会触发网络拉取`() = runRepositoryTest {
        dao.upsert(subject(1, currentTimeMillis()).copy(totalEpisodes = 0))

        repository.subjectCollectionFlow(1).test {
            assertEquals(1, awaitItem().subjectId)
            delay(200)
            expectNoEvents()
            assertTrue(service.fetchedSubjectIds.isEmpty(), "unexpected fetch: ${service.fetchedSubjectIds}")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `INV-10 invalidateAllCaches 后条目页先展示缓存再从服务端重新拉取`() = runRepositoryTest {
        dao.upsert(subject(1, currentTimeMillis()))

        repository.invalidateAllCaches()

        repository.subjectCollectionFlow(1).test {

            assertEquals(1, awaitItem().subjectId)
            assertEquals(1, withTimeout(5.seconds) { service.firstFetch.await() })
            assertEquals(listOf(1), service.fetchedSubjectIds)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `INV-11 invalidateCache 后未被删除的条目也会重新拉取`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now), subject(2, now)))

        repository.invalidateCache(listOf(2))

        assertEquals(listOf(2), service.fetchedSubjectIds)

        repository.subjectCollectionFlow(1).test {
            assertEquals(1, awaitItem().subjectId)
            withTimeout(5.seconds) {
                while (service.fetchedSubjectIds.size < 2) delay(20)
            }
            assertEquals(listOf(2, 1), service.fetchedSubjectIds)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `INV-16 已在展示的分页器 - invalidateCache 后条目仍在列表中且为服务端的新值`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now, score = 3), subject(2, now)))
        service.serverSubjects[1] = serverSubject(1, type = CollectionTypeDto.DOING, score = 9, episodeIds = listOf(11))
        service.serverSubjects[2] = serverSubject(2)

        val (probe, job) = collectDoingPager()
        try {
            val before = probe.awaitItems { items -> items.map { it.subjectId }.toSet() == setOf(1, 2) }
            assertEquals(3, before.single { it.subjectId == 1 }.selfRatingInfo.score)

            repository.invalidateCache(listOf(1))

            val after = probe.awaitItems { items -> items.singleOrNull { it.subjectId == 1 }?.selfRatingInfo?.score == 9 }
            assertEquals(setOf(1, 2), after.map { it.subjectId }.toSet())
            assertEquals(UnifiedCollectionType.DOING, after.single { it.subjectId == 1 }.collectionType)
            assertEquals(listOf(11), after.single { it.subjectId == 1 }.episodes.map { it.episodeId })
            assertEquals(listOf(1), service.fetchedSubjectIds)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `INV-17 已在展示的分页器 - 服务端已无收藏时条目从列表中消失`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now), subject(2, now)))
        service.serverSubjects[1] = serverSubject(1, type = null)
        service.serverSubjects[2] = serverSubject(2)

        val (probe, job) = collectDoingPager()
        try {
            probe.awaitItems { items -> items.map { it.subjectId }.toSet() == setOf(1, 2) }

            repository.invalidateCache(listOf(1))

            val after = probe.awaitItems { items -> items.map { it.subjectId } == listOf(2) }
            assertEquals(listOf(2), after.map { it.subjectId })
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `INV-18 已在展示的分页器 - 网络失败时条目保留在列表中`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(listOf(subject(1, now, score = 3), subject(2, now)))
        service.failingSubjectIds += 1

        val (probe, job) = collectDoingPager()
        try {
            probe.awaitItems { items -> items.map { it.subjectId }.toSet() == setOf(1, 2) }
            val eventsBefore = probe.events.get()

            repository.invalidateCache(listOf(1))

            assertEquals(listOf(1), service.fetchedSubjectIds)
            probe.awaitEventsAfter(eventsBefore)
            assertEquals(setOf(1, 2), probe.items.map { it.subjectId }.toSet())
            assertEquals(3, probe.items.single { it.subjectId == 1 }.selfRatingInfo.score)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `INV-19 两种失效完成后都发出 collectionsInvalidated, 空列表不发出`() = runRepositoryTest {
        dao.upsert(subject(1, currentTimeMillis()))

        repository.collectionsInvalidated.test {
            repository.invalidateCache(listOf(1))
            awaitItem()

            repository.invalidateAllCaches()
            awaitItem()

            repository.invalidateCache(emptyList())
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `INV-20 重新拉取失败时仍发出 collectionsInvalidated`() = runRepositoryTest {
        val now = currentTimeMillis()
        dao.upsert(subject(1, now))
        service.failingSubjectIds += 1

        repository.collectionsInvalidated.test {
            repository.invalidateCache(listOf(1))
            awaitItem()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(0, assertNotNull(dao.findById(1).first()).lastFetched)
        assertEquals(0, dao.lastFetched(null))
    }

    @Test
    fun `cached subject emits before account status and alias refresh`() = runRepositoryTest(
        sessionStateProvider = object : SessionStateProvider {
            override val stateFlow: Flow<SessionState> = MutableSharedFlow()
            override val eventFlow: Flow<SessionEvent> = emptyFlow()
        },
    ) {
        dao.upsert(subject(1, 0).copy(aliasesFetched = false))
        service.gate = CompletableDeferred()
        service.failingSubjectIds += 1

        repository.subjectCollectionFlow(1).test {
            assertEquals(1, awaitItem().subjectId)
            assertEquals(1, withTimeout(10.seconds) { service.firstFetch.await() })
            dao.updateType(1, UnifiedCollectionType.WISH)
            assertEquals(UnifiedCollectionType.WISH, awaitItem().collectionType)
            service.gate?.complete(Unit)
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `collection paging can finish while a full sync is waiting for its first page`() = runRepositoryTest {
        val fullSyncGate = CompletableDeferred<Unit>()
        service.collectionPageGate = fullSyncGate
        val fullSync = CoroutineScope(coroutineContext).async { repository.performBangumiFullSync() }
        try {
            withTimeout(10.seconds) {
                while (service.collectionPageFetches.get() == 0) delay(10)
            }
            service.serverSubjects[1] = serverSubject(1)
            service.collectionPageGate = null
            val (probe, paging) = collectDoingPager()
            try {
                probe.awaitItems { it.singleOrNull()?.subjectId == 1 }
                assertFalse(fullSync.isCompleted)
            } finally {
                paging.cancel()
            }
        } finally {
            fullSyncGate.complete(Unit)
            fullSync.await()
        }
    }

    @Test
    fun `a page from the previous account cannot overwrite the new account cache`() = runRepositoryTest {
        tokenRepository.setRefreshToken("first-test-account")
        service.serverSubjects[1] = serverSubject(1)
        val gate = CompletableDeferred<Unit>()
        service.collectionPageGate = gate
        val (probe, paging) = collectDoingPager()
        try {
            withTimeout(10.seconds) {
                while (service.collectionPageFetches.get() == 0) delay(10)
                tokenRepository.setRefreshToken("second-test-account")
                gate.complete(Unit)
                probe.loadStateFlow.first { it?.mediator?.refresh is LoadState.Error }
            }
            assertNull(dao.findById(1).first())
        } finally {
            gate.complete(Unit)
            paging.cancel()
        }
    }

    @Test
    fun `INV-23 過期收藏先顯示本地快取, 背景同步後套用差異`() = runRepositoryTest {
        dao.upsert(subject(1, 0, score = 3))
        service.serverSubjects[1] = serverSubject(1, score = 9)
        service.collectionPageGate = CompletableDeferred()

        val (probe, job) = collectDoingPager()
        try {
            val cached = probe.awaitItems { items ->
                items.singleOrNull()?.selfRatingInfo?.score == 3
            }
            assertEquals(3, cached.single().selfRatingInfo.score)

            service.collectionPageGate?.complete(Unit)
            val refreshed = probe.awaitItems { items ->
                items.singleOrNull()?.selfRatingInfo?.score == 9
            }
            assertEquals(9, refreshed.single().selfRatingInfo.score)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `INV-24 背景同步沒有差異時不重寫收藏資料`() = runRepositoryTest {
        val cached = serverSubject(1).toEntity(lastFetched = 0)
        dao.upsert(cached)
        service.serverSubjects[1] = serverSubject(1)
        service.collectionPageGate = CompletableDeferred()

        val (probe, job) = collectDoingPager()
        try {
            probe.awaitItems { items -> items.singleOrNull()?.subjectId == 1 }
            val eventsBeforeSync = probe.events.get()

            service.collectionPageGate?.complete(Unit)
            withTimeout(10.seconds) {
                while (service.collectionPageFetches.get() < 1) delay(20)
            }
            delay(100)

            assertEquals(eventsBeforeSync, probe.events.get())
            assertEquals(cached, assertNotNull(dao.findById(1).first()))
        } finally {
            job.cancel()
        }
    }

}
