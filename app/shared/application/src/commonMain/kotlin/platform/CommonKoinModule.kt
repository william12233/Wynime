package com.wynime.app.platform

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import com.wynime.app.data.network.CollectionRemovalService
import com.wynime.app.data.network.WynimeCommentReportService
import com.wynime.app.data.network.WynimeEpisodeCommentService
import com.wynime.app.data.network.WynimePersonCommentService
import com.wynime.app.data.network.WynimeSubjectRelationIndexService
import com.wynime.app.data.network.WynimeSubjectSearchService
import com.wynime.app.data.network.BangumiApiProvider
import com.wynime.app.data.network.BangumiCalendarRepository
import com.wynime.app.data.network.BangumiExploreDataSource
import com.wynime.app.data.network.BangumiScheduleService
import com.wynime.app.data.network.WynimeCloudClient
import com.wynime.app.data.network.BangumiSummaryService
import com.wynime.app.data.network.BangumiBangumiCommentServiceImpl
import com.wynime.app.data.network.BangumiCommentService
import com.wynime.app.data.network.BangumiRelatedPeopleService
import com.wynime.app.data.network.BangumiSubjectService
import com.wynime.app.data.network.EpisodeService
import com.wynime.app.data.network.EpisodeServiceImpl
import com.wynime.app.data.network.SubjectService
import com.wynime.app.data.models.preference.MediaCacheSettings
import com.wynime.app.data.persistent.dataStores
import com.wynime.app.data.persistent.database.WynimeDatabase
import com.wynime.app.data.persistent.database.MIGRATION_19_20
import com.wynime.app.data.persistent.database.createDatabaseBuilder
import com.wynime.app.data.repository.player.PlaybackHistorySyncer
import com.wynime.app.data.repository.episode.EpisodeCollectionSyncEnqueuer
import com.wynime.app.data.repository.subject.BangumiCollectionSyncCoordinator
import com.wynime.app.data.repository.subject.BangumiCollectionSyncEnqueuer
import com.wynime.app.data.repository.subject.BangumiCollectionSyncer
import com.wynime.app.data.repository.subject.BangumiTrackingMetadataRepository
import com.wynime.app.data.repository.subject.BangumiTrackingSyncRepository
import com.wynime.app.data.repository.repositoryModules
import com.wynime.app.data.repository.subject.SetSubjectCollectionTypeOrDeleteUseCase
import com.wynime.app.data.repository.subject.SetSubjectCollectionTypeOrDeleteUseCaseImpl
import com.wynime.app.data.repository.user.AccessTokenSession
import com.wynime.app.data.repository.user.SettingsRepository
import com.wynime.app.data.repository.user.TokenRepository
import com.wynime.app.domain.foundation.ConvertSendCountExceedExceptionFeature
import com.wynime.app.domain.foundation.ConvertSendCountExceedExceptionFeatureHandler
import com.wynime.app.domain.foundation.CookieJarFeatureHandler
import com.wynime.app.domain.foundation.WebSourceIdentityFeatureHandler
import com.wynime.app.domain.foundation.DefaultHttpClientProvider
import com.wynime.app.domain.foundation.DefaultHttpClientProvider.HoldingInstanceMatrix
import com.wynime.app.domain.foundation.DefaultVersionExpiryService
import com.wynime.app.domain.foundation.DistributionChannelFeatureHandler
import com.wynime.app.domain.foundation.GlobalHttpEventBus
import com.wynime.app.domain.foundation.GlobalHttpEvents
import com.wynime.app.domain.foundation.HttpClientProvider
import com.wynime.app.domain.foundation.ScopedHttpClientUserAgent
import com.wynime.app.domain.foundation.ServerListFeature
import com.wynime.app.domain.foundation.ServerListFeatureConfig
import com.wynime.app.domain.foundation.ServerListFeatureHandler
import com.wynime.app.domain.foundation.SseFeatureHandler
import com.wynime.app.domain.foundation.UserAgentFeature
import com.wynime.app.domain.foundation.UserAgentFeatureHandler
import com.wynime.app.domain.foundation.VersionExpiryFeatureHandler
import com.wynime.app.domain.foundation.VersionExpiryService
import com.wynime.app.domain.foundation.get
import com.wynime.app.domain.foundation.withValue
import com.wynime.app.domain.mature.DataStoreMatureLibraryRepository
import com.wynime.app.domain.mature.MatureAccountIdentity
import com.wynime.app.domain.mature.MatureSyncer
import com.wynime.app.domain.mature.SourcePluginMatureBrowseProvider
import com.wynime.app.domain.mature.MatureBrowseProvider
import com.wynime.app.domain.mature.SourceDownloads
import com.wynime.app.domain.mature.MatureLibraryRepository
import com.wynime.app.domain.media.download.DownloadOperations
import com.wynime.app.mode.AppModeController
import com.wynime.app.domain.media.download.MediaDownloadManager
import com.wynime.app.domain.media.hls.HlsManifestFilter
import com.wynime.app.domain.media.hls.HlsManifestFilterStatus
import com.wynime.app.domain.mediasource.web.PageEvaluator
import com.wynime.app.domain.mediasource.web.captcha.BrowserImageCaptchaSolver
import com.wynime.app.domain.mediasource.web.captcha.CaptchaBrowserFactory
import com.wynime.app.domain.mediasource.web.captcha.ImageCaptchaRecognizer
import com.wynime.app.domain.mediasource.web.captcha.MacCmsImageCaptchaSolver
import com.wynime.app.domain.mediasource.web.captcha.WebSessionManager
import com.wynime.app.domain.mediasource.web.captcha.WebSourceCookieJar
import com.wynime.app.domain.mediasource.web.captcha.WebSourceCookieJars
import com.wynime.app.domain.mediasource.web.captcha.WebSourceIdentityRegistry
import com.wynime.app.domain.media.cache.engine.HttpMediaCacheEngine
import com.wynime.app.domain.media.cache.engine.KtorPersistentHttpDownloader
import com.wynime.app.domain.media.cache.storage.HttpMediaCacheStorage
import com.wynime.app.domain.media.cache.storage.MediaSaveDirProvider
import com.wynime.app.domain.media.fetch.MediaSourceManager
import com.wynime.app.domain.media.fetch.MediaSourceManagerImpl
import com.wynime.app.domain.media.fetch.SubjectMediaFetchSessionRegistry
import com.wynime.app.domain.media.fetch.createFetchFetchSession
import com.wynime.app.domain.sourceplugin.InstalledSourcePluginRepository
import com.wynime.app.domain.sourceplugin.SourcePluginContextFactory
import com.wynime.app.domain.sourceplugin.SourcePluginHttpClient
import com.wynime.app.domain.sourceplugin.SourcePluginInstaller
import com.wynime.app.domain.sourceplugin.SourcePluginLoader
import com.wynime.app.domain.sourceplugin.SourcePluginRegistry
import com.wynime.app.domain.sourceplugin.SourcePluginRepositoryClient
import com.wynime.app.domain.sourceplugin.SourcePluginStorage
import com.wynime.app.domain.sourceplugin.createSourcePluginLoader
import com.wynime.app.domain.sourceplugin.currentSourcePluginPlatform
import com.wynime.app.domain.session.WynimeCloudSyncLifecycle
import com.wynime.app.domain.session.AccountSessionManager
import com.wynime.app.domain.session.LocalAccountDataCleaner
import com.wynime.app.data.repository.player.EpisodePlayHistoryRepository
import com.wynime.app.domain.session.SessionManager
import com.wynime.app.domain.session.SessionStateProvider
import com.wynime.app.domain.session.auth.WynimeCloudSessionRefresher
import com.wynime.app.domain.settings.ProxyProvider
import com.wynime.app.domain.settings.SettingsBasedProxyProvider
import com.wynime.app.domain.update.UpdateManager
import com.wynime.app.domain.usecase.useCaseModules
import com.wynime.app.ui.subject.details.state.DefaultSubjectDetailsStateFactory
import com.wynime.app.ui.subject.details.state.SubjectDetailsStateFactory
import com.wynime.datasources.bangumi.BangumiClient
import com.wynime.datasources.bangumi.BangumiClientImpl
import com.wynime.utils.coroutines.IO_
import com.wynime.utils.coroutines.childScope
import com.wynime.utils.coroutines.childScopeContext
import com.wynime.utils.httpdownloader.HttpDownloader
import com.wynime.utils.httpdownloader.m3u.M3u8PlaylistTransformer
import com.wynime.utils.io.resolve
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn
import com.wynime.source.plugin.api.SourceHttpClient
import org.koin.core.KoinApplication
import org.koin.core.scope.Scope
import org.koin.dsl.module

private val Scope.client get() = get<BangumiClient>()
private val Scope.database get() = get<WynimeDatabase>()

fun KoinApplication.getCommonKoinModule(
    getContext: () -> Context,
    coroutineScope: CoroutineScope,
    enableMediaCache: Boolean = true,
) = listOf(
    useCaseModules(),
    repositoryModules(getContext),
    otherModules(getContext, coroutineScope, enableMediaCache),
)

private fun KoinApplication.otherModules(
    getContext: () -> Context,
    coroutineScope: CoroutineScope,
    enableMediaCache: Boolean,
) = module {

    single<ProxyProvider> { SettingsBasedProxyProvider(get(), coroutineScope) }
    single<SessionManager> {
        SessionManager(
            tokenRepository = get(),
            coroutineScope = coroutineScope,
            refreshSession = WynimeCloudSessionRefresher(get()),
        )
    }
    single<SessionStateProvider> {
        get<SessionManager>().stateProvider
    }
    single<AccountSessionManager> {
        AccountSessionManager(
            tokenRepository = get(),
            cloudClient = get(),
            onClearLocalAccountData = { accountId ->
                get<LocalAccountDataCleaner>().clearForAccount(accountId)
            },
        )
    }
    single {
        LocalAccountDataCleaner(
            tokenRepository = get(),
            collections = get(),
            playback = get<EpisodePlayHistoryRepository>(),
            trackingMetadataDao = database.bangumiTrackingMetadataDao(),
            searchHistoryDao = database.searchHistory(),
        )
    }
    single<HttpClientProvider> {
        val tokenRepository = get<TokenRepository>()
        DefaultHttpClientProvider(
            get(), coroutineScope,
            featureHandlers = listOf(
                UserAgentFeatureHandler,
                ServerListFeatureHandler(
                    flowOf(emptyList()),
                ),
                DistributionChannelFeatureHandler { currentWynimeBuildConfig.distroChannel },
                ConvertSendCountExceedExceptionFeatureHandler,
                VersionExpiryFeatureHandler,
                SseFeatureHandler,
                CookieJarFeatureHandler,
                WebSourceIdentityFeatureHandler,
            ),
        )
    }

    single<WebSourceCookieJars> { WebSourceCookieJars() }
    single<WebSourceCookieJar> { get<WebSourceCookieJars>().hostJar }
    single<WebSourceIdentityRegistry> { WebSourceIdentityRegistry() }
    single<WebSessionManager> {
        val browserFactory = get<CaptchaBrowserFactory>()
        val evaluator = PageEvaluator()
        val recognizer = get<ImageCaptchaRecognizer>()
        val settingsRepository = get<SettingsRepository>()
        WebSessionManager(
            browserFactory = browserFactory,
            evaluator = evaluator,
            cookieJar = get(),
            cookieJars = get(),
            identityRegistry = get(),
            client = get<HttpClientProvider>().get(
                userAgent = ScopedHttpClientUserAgent.BROWSER,
                cookieJar = get(),
                identityRegistry = get(),
            ),
            backgroundScope = coroutineScope,
            solvers = listOf(
                MacCmsImageCaptchaSolver(recognizer),
                BrowserImageCaptchaSolver(recognizer),
            ),
            solverEnabled = {
                settingsRepository.mediaSelectorSettings.flow.first().enableImageCaptchaAutoSolve
            },
            maxSessions = browserFactory.recommendedMaxSessions,
        )
    }
    single<VersionExpiryService> { DefaultVersionExpiryService() }

    run {
        val service = koin.inject<VersionExpiryService>()
        GlobalHttpEventBus = object : GlobalHttpEvents {
            override fun onVersionExpired(latestVersion: String?) {
                service.value.onVersionExpired(latestVersion)
            }
        }
    }
    single<WynimeCloudClient> {
        WynimeCloudClient(
            get<HttpClientProvider>().get(
                userAgent = ScopedHttpClientUserAgent.WYNIME,
            ),
        )
    }
    single { CollectionRemovalService(get(), get(), get()) }
    single<SetSubjectCollectionTypeOrDeleteUseCase> { SetSubjectCollectionTypeOrDeleteUseCaseImpl(get()) }
    single<BangumiApiProvider> {
        BangumiApiProvider(
            client = get<HttpClientProvider>().get(
                userAgent = ScopedHttpClientUserAgent.WYNIME,
            ),
            tokenRepository = get(),
        )
    }
    single<BangumiExploreDataSource> { get<BangumiApiProvider>() }
    single<BangumiClient> {
        BangumiClientImpl(
            get<HttpClientProvider>().get(
                userAgent = ScopedHttpClientUserAgent.WYNIME,
            ),
        )
    }

    single<WynimeSubjectSearchService> {
        WynimeSubjectSearchService(
            bangumiApi = get(),
        )
    }

    single<SubjectService> {
        BangumiSubjectService(
            bangumiApi = get(),
            collectionRemovalService = get(),
        )
    }
    single<EpisodeService> { EpisodeServiceImpl(get()) }

    single<BangumiRelatedPeopleService> { BangumiRelatedPeopleService(get()) }
    single<BangumiCommentService> { BangumiBangumiCommentServiceImpl(get()) }
    single<WynimeEpisodeCommentService> {
        WynimeEpisodeCommentService(
            bangumiApi = get(),
        )
    }
    single<WynimeCommentReportService> { WynimeCommentReportService() }
    single<WynimePersonCommentService> {
        WynimePersonCommentService(bangumiApi = get())
    }
    single(createdAtStart = true) {
        PlaybackHistorySyncer(
            accounts = get(),
            repository = get(),
            cloudClient = get(),
            tokenRepository = get(),
            settingsRepository = get(),
            sessionStateProvider = get(),
            scope = coroutineScope,
        ).also { it.start() }
    }
    single(createdAtStart = true) {
        BangumiCollectionSyncer(
            metadata = get(),
            accounts = get(),
            pendingStore = getContext().dataStores.bangumiCollectionSyncStore,
            cloudClient = get(),
            tokenRepository = get(),
            subjectCollectionDao = database.subjectCollection(),
            episodeCollectionDao = database.episodeCollection(),
            deviceIdProvider = {
                get<SettingsRepository>().deviceIdentitySettings.flow.first().deviceId
            },
            scope = coroutineScope,
            sessionStateProvider = get(),
            legacyEpisodePendingStore = getContext().dataStores.episodeCollectionPendingStore,
            accountKeyProvider = { get<BangumiTrackingMetadataRepository>().accountKey() },
        ).also { it.start() }
    }
    single {
        WynimeCloudSyncLifecycle(
            playback = get(),
            collections = get(),
            scope = coroutineScope,
            signedInFlow = get<TokenRepository>().syncIdentity.map { !it.isNullOrBlank() },
            networkAvailableFlow = get<NetworkAvailabilityMonitor>().isAvailableFlow,
            // Bangumi 網頁改動定期回拉（內部節流 5 分鐘）共用同一排程；
            // 成熟模式同步共用前景 30 秒 pull 與網路恢復觸發，
            // 但不計入一般模式聚合同步狀態。
            initialParticipants = listOf(
                get<BangumiTrackingSyncRepository>(),
                get<MatureSyncer>(),
            ),
        )
    }
    single<BangumiCollectionSyncEnqueuer> { get<BangumiCollectionSyncer>() }
    single<BangumiCollectionSyncCoordinator> { get<BangumiCollectionSyncer>() }
    single<EpisodeCollectionSyncEnqueuer> { get<BangumiCollectionSyncer>() }
    single<WynimeSubjectRelationIndexService> {
        WynimeSubjectRelationIndexService(get())
    }

    single<BangumiScheduleService> {
        BangumiScheduleService(
            dataSource = get(),
            calendarRepository = get<BangumiCalendarRepository>(),
        )
    }

    single<BangumiSummaryService> { BangumiSummaryService(get()) }

    single<UpdateManager> {
        UpdateManager(

            rootDir = getContext().files.cacheDir.resolve("updates"),
        )
    }

    single<SourcePluginStorage> {
        SourcePluginStorage.defaultRoot(getContext().files.dataDir)
    }
    single<InstalledSourcePluginRepository> {
        InstalledSourcePluginRepository(
            getContext().dataStores.installedSourcePluginsStore,
            getContext().dataStores.installedMaturePluginsStore,
        )
    }
    single<SourceHttpClient> {
        SourcePluginHttpClient(
            get<HttpClientProvider>().get(ScopedHttpClientUserAgent.BROWSER),
        )
    }
    single<SourcePluginRepositoryClient> {
        SourcePluginRepositoryClient(get<SourceHttpClient>())
    }
    single<SourcePluginLoader> {
        createSourcePluginLoader(getContext())
    }
    single<SourcePluginContextFactory> {
        SourcePluginContextFactory(
            httpClientProvider = get(),
            platform = currentSourcePluginPlatform,
            hostVersion = currentWynimeBuildConfig.versionName,
            webSessionManager = get(),
            cookieJars = get(),
            identityRegistry = get(),
        )
    }
    single<SourcePluginInstaller> {
        SourcePluginInstaller(
            repositoryClient = get(),
            installedRepository = get(),
            storage = get(),
            platform = currentSourcePluginPlatform,
            hostVersion = currentWynimeBuildConfig.versionName,
        )
    }
    single<AppModeController> {
        AppModeController()
    }

    // 成熟模式內容來源：首頁/分類/搜尋/詳情/解析走 mature 插件。
    single<MatureBrowseProvider> {
        SourcePluginMatureBrowseProvider(registry = get())
    }

    single<SourceDownloads> {
        SourceDownloads(
            getContext().dataStores.sourceDownloads, get(), get<HttpClientProvider>().get(),
            getContext().files.dataDir.resolve("mature").resolve("downloads").path, coroutineScope,
        )
    }

    single<MatureLibraryRepository> {
        DataStoreMatureLibraryRepository(
            store = getContext().dataStores.matureLibraryStore,
            onLocalChange = { get<MatureSyncer>().requestSync() },
        )
    }

    single {
        MatureSyncer(
            store = getContext().dataStores.matureLibraryStore,
            cloud = get<WynimeCloudClient>(),
            accountFlow = get<AccountSessionManager>().account.map { save ->
                save?.let {
                    MatureAccountIdentity(
                        accountId = it.accountId,
                        email = it.email,
                        displayName = it.displayName,
                    )
                }
            },
            // 成熟同步只用 Wynime 帳號 access token，不用 legacy session token。
            accessTokenProvider = { get<AccountSessionManager>().validAccessToken() },
            deviceIdProvider = {
                get<SettingsRepository>().deviceIdentitySettings.flow.first().deviceId
            },
            scope = coroutineScope,
            legacySessionFlow = get<TokenRepository>().syncIdentity.map { identity ->
                identity != null && !identity.startsWith("account:")
            },
        ).also { it.start() }
    }

    single<SourcePluginRegistry> {
        SourcePluginRegistry(
            installedRepository = get(),
            installer = get(),
            loader = get(),
            contextFactory = get(),
            appMode = get<AppModeController>().mode,
        )
    }

    single<WynimeDatabase> {
        getContext().createDatabaseBuilder()
            .fallbackToDestructiveMigrationOnDowngrade(true)
            .fallbackToDestructiveMigrationFrom(
                dropAllTables = true,
                startVersions = buildList {
                    addAll(1..15)
                }.toIntArray(),
            )
            .addMigrations(MIGRATION_19_20)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO_)
            .build()
    }

    single {
        DownloadOperations(
            downloadManager = get(),
            deleteCache = get(),
            executionScope = coroutineScope.childScope(),
        )
    }

    if (enableMediaCache) {
        single<HttpDownloader> {
            val settingsRepository = get<SettingsRepository>()
            val maxConcurrentDownloads = settingsRepository.mediaCacheSettings.flow
                .map { it.effectiveMaxConcurrentDownloads }
                .stateIn(
                    scope = coroutineScope,
                    started = SharingStarted.Eagerly,
                    initialValue = MediaCacheSettings.Default.effectiveMaxConcurrentDownloads,
                )
            KtorPersistentHttpDownloader(
                dao = database.httpCacheDownloadStateDao(),
                get<HttpClientProvider>().get(),
                fileSystem = SystemFileSystem,
                baseSaveDir = get<MediaSaveDirProvider>().saveDir
                    .let { Path(it).resolve(HttpMediaCacheEngine.MEDIA_CACHE_DIR) },
                scope = coroutineScope,
                maxConcurrentDownloads = maxConcurrentDownloads,
                m3u8PlaylistTransformer = M3u8PlaylistTransformer { content, baseUrl ->
                    if (!settingsRepository.videoScaffoldConfig.flow.first().enableExperimentalHlsSegmentFiltering) {
                        content
                    } else {
                        HlsManifestFilter.filter(content, baseUrl).let { result ->
                            if (result.status == HlsManifestFilterStatus.Filtered) result.content else content
                        }
                    }
                },
            )
        }

        single<MediaDownloadManager> {
            val id = MediaDownloadManager.LOCAL_FS_MEDIA_SOURCE_ID
            val metadataStore = getContext().dataStores.mediaCacheMetadataStore

            MediaDownloadManager(
                storages = listOf(
                    @Suppress("DEPRECATION")
                    HttpMediaCacheStorage(
                        mediaSourceId = id,
                        store = metadataStore,
                        dao = database.httpCacheDownloadStateDao(),
                        httpEngine = get<HttpMediaCacheEngine>(),
                        coroutineScope.childScopeContext(),
                    ),
                ),
                backgroundScope = coroutineScope.childScope(),
            )
        }
    } else {
        single<MediaDownloadManager> {
            MediaDownloadManager(
                storages = emptyList(),
                backgroundScope = coroutineScope.childScope(),
            )
        }
    }

    single<MediaSourceManager> {
        MediaSourceManagerImpl(
            pluginSources = get<SourcePluginRegistry>().mediaSources,
        )
    }
    single {
        SubjectMediaFetchSessionRegistry(
            scope = coroutineScope,
            createSession = { request ->
                get<MediaSourceManager>().createFetchFetchSession(flowOf(request))
            },
        )
    }

    single<MeteredNetworkDetector> { createMeteredNetworkDetector(getContext()) }
    single<NetworkAvailabilityMonitor> { createNetworkAvailabilityMonitor(getContext()) }
    single<SubjectDetailsStateFactory> { DefaultSubjectDetailsStateFactory() }
}

fun KoinApplication.startCommonKoinModule(
    context: Context,
    coroutineScope: CoroutineScope,
): KoinApplication {

    runBlocking {
        koin.get<SessionManager>().clearSessionIfAccessTokenExpired()

        when (val proxyProvider = koin.get<HttpClientProvider>()) {

            is DefaultHttpClientProvider -> proxyProvider.startProxyListening(holdingInstanceMatrixSequence())
        }
    }

    coroutineScope.launch {
        val downloadManager = koin.getOrNull<MediaDownloadManager>()
        try {
            koin.getOrNull<HttpDownloader>()?.init()
        } finally {
            downloadManager?.restorePersistedCaches()
        }
    }

    coroutineScope.launch {
        try {
            koin.get<SourcePluginRegistry>().loadInstalled()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            startupLogger.warn(error) { "Could not load installed source plugins" }
        }
    }

    koin.get<SessionManager>().startBackgroundJob()
    return this
}

private fun holdingInstanceMatrixSequence() = sequence {
    for (userAgent in ScopedHttpClientUserAgent.entries) {
        yield(
            HoldingInstanceMatrix(
                setOf(
                    UserAgentFeature.withValue(userAgent),
                    ServerListFeature.withValue(ServerListFeatureConfig(serviceServerRules = null)),
                    ConvertSendCountExceedExceptionFeature.withValue(true),
                ),
            ),
        )
    }

    yield(
        HoldingInstanceMatrix(
            setOf(
                UserAgentFeature.withValue(ScopedHttpClientUserAgent.WYNIME),
                ServerListFeature.withValue(ServerListFeatureConfig(serviceServerRules = null)),
                ConvertSendCountExceedExceptionFeature.withValue(true),
            ),
        ),
    )
}

fun createAppRootCoroutineScope(): CoroutineScope {
    val logger = logger("wynime-root")
    return CoroutineScope(
        CoroutineExceptionHandler { coroutineContext, throwable ->
            logger.warn(throwable) {
                "Uncaught exception in coroutine $coroutineContext"
            }
        } + SupervisorJob() + Dispatchers.Default,
    )
}

private val startupLogger = logger("CommonKoinModule")
