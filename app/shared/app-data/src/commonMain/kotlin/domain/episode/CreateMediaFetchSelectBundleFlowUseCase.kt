package com.wynime.app.domain.episode

import com.wynime.app.domain.media.selector.MediaSelectorSubtitlePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import com.wynime.app.data.repository.media.EpisodePreferencesRepository
import com.wynime.app.data.repository.user.SettingsRepository
import com.wynime.app.domain.media.fetch.MediaFetchSession
import com.wynime.app.domain.media.fetch.MediaSourceManager
import com.wynime.app.domain.media.fetch.create
import com.wynime.app.domain.media.fetch.createFetchFetchSession
import com.wynime.app.domain.media.fetch.withRequestedNumbers
import com.wynime.app.domain.foundation.HttpClientProvider
import com.wynime.app.domain.media.playability.KtorStreamProber
import com.wynime.app.domain.media.playability.MediaResolverPlayabilityResolver
import com.wynime.app.domain.media.playability.PlayabilityVerifier
import com.wynime.app.domain.media.resolver.MediaResolver
import com.wynime.app.domain.media.resolver.toEpisodeMetadata
import com.wynime.app.domain.media.selector.DefaultMediaSelector
import com.wynime.app.domain.media.selector.MediaSelectorContextFlowProducer
import com.wynime.app.domain.media.selector.withFetchRequestSubjectNames
import com.wynime.app.domain.usecase.UseCase
import com.wynime.datasources.api.source.MediaFetchRequest
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.coroutines.CoroutineContext

fun interface CreateMediaFetchSelectBundleFlowUseCase : UseCase {

    operator fun invoke(
        subjectEpisodeInfoBundleFlow: Flow<SubjectEpisodeInfoBundle?>,
        selection: EpisodeMediaSelectionSession,
    ): Flow<MediaFetchSelectBundle?>
}

class CreateMediaFetchSelectBundleFlowUseCaseImpl(
    private val flowContext: CoroutineContext = Dispatchers.Default,
    private val subtitleFilters: MediaSelectorSubtitlePreferences = MediaSelectorSubtitlePreferences.CurrentPlatform,
) : CreateMediaFetchSelectBundleFlowUseCase, KoinComponent {
    private val mediaSourceManager: MediaSourceManager by inject()
    private val episodePreferencesRepository: EpisodePreferencesRepository by inject()
    private val settingsRepository: SettingsRepository by inject()
    private val mediaResolver: MediaResolver by inject()
    private val httpClientProvider: HttpClientProvider by inject()

    override fun invoke(
        subjectEpisodeInfoBundleFlow: Flow<SubjectEpisodeInfoBundle?>,
        selection: EpisodeMediaSelectionSession,
    ): Flow<MediaFetchSelectBundle?> = flow {
        var activeInfo: MutableStateFlow<SubjectEpisodeInfoBundle>? = null
        var activeFetch: MediaFetchSession? = null
        var baseRequest: MediaFetchRequest? = null
        subjectEpisodeInfoBundleFlow.collect { info ->
            if (info == null) return@collect

            val episodes = info.subjectCollectionInfo.episodes.map { it.episodeInfo }
            val request = MediaFetchRequest.create(
                info.subjectInfo,
                info.episodeInfo,
                episodes = if (episodes.any { it.episodeId == info.episodeId }) episodes else episodes + info.episodeInfo,
            )
            val previous = activeInfo
            if (previous != null) {
                previous.value = info
                if (request != baseRequest) {
                    baseRequest = request
                    activeFetch?.updateBaseRequest(request)
                }
                return@collect
            }

            val fetchSession = mediaSourceManager.createFetchFetchSession(flowOf(request))
            baseRequest = request
            activeFetch = fetchSession
            val currentInfo = MutableStateFlow(info)
            activeInfo = currentInfo
            val latestRequest = fetchSession.latestRequest
            val playabilityResolver = MediaResolverPlayabilityResolver(
                mediaResolver = mediaResolver,
                cleanupScope = selection.scope,
                episodeMetadata = {
                    currentInfo.value.episodeInfo.toEpisodeMetadata()
                },
            )
            val selector = DefaultMediaSelector(
                MediaSelectorContextFlowProducer(
                    currentInfo.map { it.subjectCompleted },
                    mediaSourceManager.allInstances.map { list -> list.map { it.mediaSourceId } },
                    currentInfo.map { it.seriesInfo },
                    combine(currentInfo, latestRequest) { bundle, query ->
                        bundle.subjectInfo.withFetchRequestSubjectNames(query)
                    },
                    combine(currentInfo, latestRequest) { bundle, query ->
                        bundle.episodeInfo.withRequestedNumbers(query)
                    },
                    mediaSourceManager.mediaSourceTiersFlow(),
                    subtitleKindFilters = flowOf(subtitleFilters),
                ).flow,
                fetchSession.cumulativeResults,
                savedUserPreference = episodePreferencesRepository.mediaPreferenceFlow(info.subjectId),
                savedDefaultPreference = settingsRepository.defaultMediaPreference.flow,
                mediaSelectorSettings = settingsRepository.mediaSelectorSettings.flow,
                flowCoroutineContext = flowContext,
                cachingScope = selection.scope,
                playback = selection,
                playabilityVerifier = PlayabilityVerifier(
                    scope = selection.scope,
                    resolveStream = playabilityResolver::resolve,
                    prober = KtorStreamProber(httpClientProvider),
                ),
            )
            emit(MediaFetchSelectBundle(fetchSession, selector))
        }
    }.flowOn(flowContext)
}
