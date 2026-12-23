package com.wynime.app.data.repository.subject

import com.wynime.app.data.models.bangumi.BangumiSyncState
import kotlinx.coroutines.flow.map
import com.wynime.app.data.repository.player.playbackAccountKey
import com.wynime.app.data.models.subject.RatingInfo
import com.wynime.app.data.models.subject.SelfRatingInfo
import com.wynime.app.data.models.subject.SubjectCollectionStats
import com.wynime.app.data.persistent.database.dao.SubjectCollectionEntity
import com.wynime.datasources.api.PackedDate
import com.wynime.datasources.api.topic.UnifiedCollectionType
import com.wynime.cloud.models.CollectionSyncRequest
import androidx.datastore.preferences.core.emptyPreferences
import com.wynime.app.data.network.WynimeCloudClient
import com.wynime.app.data.network.WynimePlaybackSyncRequest
import com.wynime.app.data.persistent.MemoryDataStore
import com.wynime.app.data.persistent.database.createTestWynimeDatabase
import com.wynime.app.data.persistent.database.dao.createMemoryPlaybackHistoryDao
import com.wynime.app.data.repository.player.EpisodeHistories
import com.wynime.app.data.repository.player.EpisodePlayHistoryRepositoryImpl
import com.wynime.app.data.repository.player.PlaybackHistorySyncer
import com.wynime.app.data.repository.user.PreferencesRepositoryImpl
import com.wynime.app.data.repository.user.TokenRepository
import com.wynime.app.data.repository.user.TokenSave
import com.wynime.app.domain.session.AccountSessionManager
import com.wynime.app.domain.session.SessionEvent
import com.wynime.app.domain.session.SessionState
import com.wynime.app.domain.session.SessionStateProvider
import com.wynime.utils.ktor.asScopedHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.wynime.app.domain.session.restartOnNewLogin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlin.test.assertFailsWith
import io.ktor.client.plugins.ServerResponseException

class WynimeCloudEventSyncTest {
    private val tokens = TokenRepository(MemoryDataStore(TokenSave(refreshToken = "cloud-session")))
    private val session = object : SessionStateProvider {
        override val stateFlow = MutableStateFlow<SessionState>(SessionState.Valid(bangumiConnected = true))
        override val eventFlow = MutableSharedFlow<SessionEvent>()
    }

    @Test
    fun `a hot session starts one initial load and restarts on a state change`() = runTest {
        var starts = 0
        backgroundScope.launch {
            flow { emit(++starts) }.restartOnNewLogin(session, startImmediately = true).collect {}
        }
        runCurrent()
        assertEquals(1, starts)
        session.stateFlow.value = SessionState.Valid(bangumiConnected = false)
        runCurrent()
        assertEquals(2, starts)
    }

    @Test
    fun `only an invalid Wynime refresh ends the account session`() = runTest {
        var failure = HttpStatusCode.ServiceUnavailable
        val client = mockCloud { request ->
            assertEquals("/api/v1/auth/refresh", request.url.encodedPath)
            respondJson("""{"error":"refresh_failed"}""", failure)
        }
        try {
            val manager = AccountSessionManager(tokens, WynimeCloudClient(client.asScopedHttpClient()))
            val saved = TokenSave.AccountSave(
                accountId = "user", accessToken = "expired", accessExpiresAtMillis = 0,
                refreshToken = "current", refreshExpiresAtMillis = Long.MAX_VALUE, deviceId = "device",
            )
            tokens.setAccountSave(saved)
            tokens.clearAccountIfCurrent("obsolete")
            assertFailsWith<ServerResponseException> { manager.validAccessToken() }
            assertEquals(saved, manager.account.first())
            failure = HttpStatusCode.Unauthorized
            assertEquals(null, manager.validAccessToken())
            assertEquals(null, manager.account.first())
            assertEquals(null, manager.syncToken())
        } finally {
            client.close()
        }
    }

    @Test
    fun `Wynime playback survives Bangumi expiry and never falls back after logout`() = runTest {
        tokens.setAccountSave(
            TokenSave.AccountSave(
                accountId = "one",
                accessToken = "account-access",
                accessExpiresAtMillis = Long.MAX_VALUE,
                refreshToken = "account-refresh",
                refreshExpiresAtMillis = Long.MAX_VALUE,
                deviceId = "phone",
            ),
        )
        session.stateFlow.value = SessionState.Valid(bangumiConnected = false)
        var calls = 0
        val client = mockCloud { request ->
            calls++
            assertEquals("Bearer account-access", request.headers[HttpHeaders.Authorization])
            respondJson("""{"cursor":1,"serverChanges":[]}""")
        }
        try {
            val (syncer, history) = playbackDevice(WynimeCloudClient(client.asScopedHttpClient()))
            syncer.syncOnce()
            assertEquals(1L, history.lastSyncAtMillisFlow.first())
            tokens.clear()
            assertEquals("account-access", tokens.currentSyncToken())
            tokens.setRefreshToken("old-session")
            tokens.setAccountSave(null)
            assertEquals(null, tokens.currentSyncToken())
            syncer.syncOnce()
            assertEquals(1, calls)
        } finally {
            client.close()
        }
    }

    @Test
    fun `computer uploads a change and an idle phone pulls it upon activation`() = runTest {
        var requests = 0
        var revision = 0
        var positionMillis = 0L
        val client = mockCloud { request ->
            assertEquals("/api/v1/playback/sync", request.url.encodedPath)
            requests += 1
            val body = Json.decodeFromString<WynimePlaybackSyncRequest>((request.body as TextContent).text)
            body.changes.singleOrNull()?.let {
                positionMillis = it.positionMs
                revision += 1
            }
            val changes = if (body.cursor < revision) {
                """[{"subjectId":10,"episodeId":2,"positionMs":$positionMillis,"durationMs":100000,
                    "completed":false,"lastPlayedAt":100,"revision":$revision}]"""
            } else "[]"
            respondJson("""{"cursor":$revision,"serverChanges":$changes}""")
        }

        try {
            val cloudClient = WynimeCloudClient(client.asScopedHttpClient())
            val (computer, computerHistory) = playbackDevice(cloudClient)
            val (phone, phoneHistory) = playbackDevice(cloudClient)
            computer.setForeground(true)
            runCurrent()
            assertEquals(1, requests)

            computerHistory.saveOrUpdate(episodeId = 2, positionMillis = 20_000, subjectId = 10, durationMillis = 100_000)
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(2, requests)
            assertEquals(emptyList(), computerHistory.pendingOpsFlow.first())
            assertEquals(null, phoneHistory.getPositionMillisByEpisodeId(2))

            phone.setForeground(true)
            runCurrent()
            assertEquals(3, requests)
            assertEquals(20_000L, phoneHistory.getPositionMillisByEpisodeId(2))

            advanceTimeBy(2 * 60 * 60 * 1_000L)
            runCurrent()
            assertEquals(3, requests)
        } finally {
            client.close()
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
    fun `manual snapshot repairs 368 of 370 and retries missing metadata across batches`() = runTest {
        tokens.setAccountSave(TokenSave.AccountSave(
            accountId = "one", accessToken = "account-access", accessExpiresAtMillis = Long.MAX_VALUE,
            refreshToken = "refresh", refreshExpiresAtMillis = Long.MAX_VALUE, deviceId = "desktop",
            bangumiLinked = true,
        ))
        var total = 370
        val unavailable = mutableSetOf<Int>()
        val client = mockCloud { request ->
            when (request.url.encodedPath) {
                "/healthz" -> respondJson("""{"ok":true,"apiVersion":1,"serverTimeMillis":100}""")
                "/api/v1/collections/sync" -> {
                    val body = Json.decodeFromString<CollectionSyncRequest>((request.body as TextContent).text)
                    assertTrue(body.changes.isEmpty())
                    val records = if (body.fullSnapshot == true) {
                        assertEquals(CollectionSyncRequest.Mode.reconcile, body.mode)
                        (1..total).joinToString { id ->
                            """{"kind":"subject","subjectId":$id,"collectionType":"DONE","deleted":false,"fieldModifiedAt":{"collectionType":0},"revision":1}"""
                        }
                    } else ""
                    respondJson("""{"cursor":42,"records":[$records],"accepted":[],"pendingCount":0,"upstreamStatus":"synced"}""")
                }
                else -> error("Unexpected URL ${request.url}")
            }
        }
        val database = createTestWynimeDatabase(StandardTestDispatcher(testScheduler))
        try {
            val dao = database.subjectCollection()
            dao.upsert((1..368).map { subject(it, 1, UnifiedCollectionType.DONE) })
            val store = MemoryDataStore(BangumiCollectionSyncState(
                accountKey = "account:one", cursor = 42, bootstrapCompleted = true,
            ))
            val syncer = BangumiCollectionSyncer(
                pendingStore = store,
                cloudClient = WynimeCloudClient(client.asScopedHttpClient()),
                tokenRepository = tokens,
                subjectCollectionDao = dao,
                episodeCollectionDao = database.episodeCollection(),
                deviceIdProvider = { "desktop" },
                scope = backgroundScope,
                sessionStateProvider = session,
                metadata = SubjectCollectionRepositoryInvalidateTest().cloudMetadata(369..390, unavailable),
            )
            val progress = mutableListOf<BangumiSyncState>()
            val first = syncer.refreshCollections { progress.add(it) }
            assertEquals(BangumiSyncState.Summary(2, 0, 0), first.summary)
            assertEquals(370, dao.countCollected(UnifiedCollectionType.DONE).first())
            assertTrue(BangumiSyncState.Hydrating(2, 2) in progress)
            total = 390
            unavailable.add(371)
            val partial = syncer.refreshCollections {}
            assertTrue(!partial.completed)
            assertEquals(BangumiSyncState.Summary(19, 0, 1), partial.summary)
            assertEquals(371, store.data.first().deferredRecords.single().subjectId)
            unavailable.clear()
            assertEquals(BangumiSyncState.Summary(1, 0, 0), syncer.refreshCollections {}.summary)
            assertEquals(BangumiSyncState.Summary(0, 0, 0), syncer.refreshCollections {}.summary)
            assertEquals(390, dao.countCollected(UnifiedCollectionType.DONE).first())
        } finally {
            database.close()
            client.close()
        }
    }

    @Test
    fun `foreground seeds local favorites only once and respects cloud removals`() = runTest {
        tokens.setAccountSave(TokenSave.AccountSave(
            accountId = "one", accessToken = "account-access", accessExpiresAtMillis = Long.MAX_VALUE,
            refreshToken = "refresh", refreshExpiresAtMillis = Long.MAX_VALUE, deviceId = "phone",
        ))
        val requests = mutableListOf<CollectionSyncRequest>()
        val client = mockCloud { request ->
            when (request.url.encodedPath) {
                "/healthz" -> respondJson("""{"ok":true,"apiVersion":1,"serverTimeMillis":100}""")
                "/api/v1/collections/sync" -> {
                    val body = Json.decodeFromString<CollectionSyncRequest>((request.body as TextContent).text)
                    requests.add(body)
                    val accepted = body.changes.joinToString { """{"mutationId":"${it.mutationId}","revision":2,"changed":true}""" }
                    val records = if (body.fullSnapshot == true) {
                        """[{"kind":"subject","subjectId":11,"deleted":true,"fieldModifiedAt":{"collectionType":100},"revision":1}]"""
                    } else "[]"
                    respondJson("""{"cursor":2,"records":$records,"accepted":[$accepted],"pendingCount":0,"upstreamStatus":"not_requested"}""")
                }
                else -> error("Unexpected URL ${request.url}")
            }
        }
        val database = createTestWynimeDatabase(StandardTestDispatcher(testScheduler))
        try {
            database.subjectCollection().upsert(listOf(subject(10, 1), subject(11, 1)))
            val store = MemoryDataStore(BangumiCollectionSyncState())
            val syncer = BangumiCollectionSyncer(
                pendingStore = store,
                cloudClient = WynimeCloudClient(client.asScopedHttpClient()),
                tokenRepository = tokens,
                subjectCollectionDao = database.subjectCollection(),
                episodeCollectionDao = database.episodeCollection(),
                deviceIdProvider = { "phone" },
                scope = backgroundScope,
                sessionStateProvider = session,
            ).also { it.start() }
            repeat(2) {
                syncer.setForeground(true)
                advanceTimeBy(5000)
                syncer.setForeground(false)
                runCurrent()
            }
            assertEquals(1, requests.count { it.fullSnapshot == true })
            assertEquals(listOf(10), requests.flatMap { it.changes }.map { it.subjectId })
            assertEquals(true, store.data.first().bootstrapCompleted)
        } finally {
            database.close()
            client.close()
        }
    }

    @Test
    fun `a collection outage retains pending edits with bounded retries`() = runTest {
        var syncRequests = 0
        val client = mockCloud { request ->
            when (request.url.encodedPath) {
                "/healthz" -> respondJson("""{"ok":true,"apiVersion":1,"serverTimeMillis":100}""")
                "/api/v1/collections/sync" -> {
                    syncRequests += 1
                    respondJson("""{"error":"collection_storage_unavailable"}""", HttpStatusCode.ServiceUnavailable)
                }
                else -> error("Unexpected URL ${request.url}")
            }
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val database = createTestWynimeDatabase(dispatcher)
        try {
            val store = MemoryDataStore(BangumiCollectionSyncState(accountKey = "id:42"))
            val syncer = BangumiCollectionSyncer(
                pendingStore = store,
                cloudClient = WynimeCloudClient(client.asScopedHttpClient()),
                tokenRepository = tokens,
                subjectCollectionDao = database.subjectCollection(),
                episodeCollectionDao = database.episodeCollection(),
                deviceIdProvider = { "phone" },
                scope = backgroundScope,
                sessionStateProvider = session,
                accountKeyProvider = { "id:42" },
            ).also { it.start() }
            syncer.setForeground(true)
            runCurrent()
            assertEquals(1, syncRequests)

            syncer.enqueueSubject(BangumiSubjectCollectionChange(10, 100, changedFields = listOf("rate"), rate = 8))
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(2, syncRequests)
            assertEquals(8, store.data.first().changes.single().rate)

            advanceTimeBy(2 * 60 * 60 * 1_000L)
            runCurrent()
            val afterRetries = syncRequests
            assertTrue(afterRetries in 3..100)
            assertEquals(8, store.data.first().changes.single().rate)

            syncer.setForeground(false)
            runCurrent()
            syncer.setForeground(true)
            runCurrent()
            assertEquals(afterRetries + 1, syncRequests)
            assertEquals(8, store.data.first().changes.single().rate)
        } finally {
            database.close()
            client.close()
        }
    }

    @Test
    fun `flush sends a saved checkpoint and keeps idle exit local`() = runTest {
        var syncRequests = 0
        val client = mockCloud {
            syncRequests += 1
            respondJson("""{"cursor":1,"accepted":[{"subjectId":10,"episodeId":2,"revision":1}]}""")
        }
        try {
            val (syncer, repository) = playbackDevice(WynimeCloudClient(client.asScopedHttpClient()))
            syncer.flushPending()
            assertEquals(0, syncRequests)

            val unregister = syncer.registerProgressCheckpoint {
                repository.saveOrUpdate(episodeId = 2, positionMillis = 5_000, subjectId = 10, durationMillis = 100_000)
            }
            syncer.saveCurrentProgress()
            syncer.flushPending()
            unregister()
            runCurrent()
            assertEquals(1, syncRequests)
            assertEquals(0, repository.pendingOpsFlow.first().size)
            assertEquals(5_000L, repository.getPositionMillisByEpisodeId(2))
        } finally {
            client.close()
        }
    }

    @Test
    fun `a playback response from a previous session does not update the local cursor`() = runTest {
        val client = mockCloud {
            tokens.setRefreshToken("replacement-session")
            respondJson("""{"cursor":12,"serverChanges":[{"subjectId":10,"episodeId":2,"positionMs":20000,
                "durationMs":100000,"completed":false,"lastPlayedAt":100,"revision":12}]}""")
        }
        try {
            val (syncer, repository) = playbackDevice(WynimeCloudClient(client.asScopedHttpClient()))
            syncer.syncOnce()
            assertEquals(0L, repository.lastSyncAtMillisFlow.first())
            assertEquals(null, repository.getPositionMillisByEpisodeId(2))
        } finally {
            client.close()
        }
    }

    private fun TestScope.playbackDevice(
        cloudClient: WynimeCloudClient,
    ): Pair<PlaybackHistorySyncer, EpisodePlayHistoryRepositoryImpl> {
        lateinit var syncer: PlaybackHistorySyncer
        val repository = EpisodePlayHistoryRepositoryImpl(
            dataStore = MemoryDataStore(EpisodeHistories.Empty),
            playbackHistoryDao = createMemoryPlaybackHistoryDao(),
            accountKeyFlow = tokens.syncIdentity.map(::playbackAccountKey),
            onDirtyChanged = { syncer.requestSync() },
        )
        syncer = PlaybackHistorySyncer(
            repository = repository,
            cloudClient = cloudClient,
            tokenRepository = tokens,
            settingsRepository = PreferencesRepositoryImpl(MemoryDataStore(emptyPreferences())),
            sessionStateProvider = session,
            scope = backgroundScope,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        syncer.start()
        return syncer to repository
    }

    private fun TestScope.mockCloud(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): HttpClient = HttpClient(MockEngine) {
        engine {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler(handler)
        }
        expectSuccess = true
        install(ContentNegotiation) { json() }
    }

    private fun MockRequestHandleScope.respondJson(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ): HttpResponseData = respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
}
