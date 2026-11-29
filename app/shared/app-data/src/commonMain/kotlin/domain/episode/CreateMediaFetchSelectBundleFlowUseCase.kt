package com.wynime.app.domain.episode

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import com.wynime.app.data.repository.media.EpisodePreferencesRepository
import com.wynime.app.data.repository.user.SettingsRepository
import com.wynime.app.domain.media.fetch.MediaFetchSession
import com.wynime.app.domain.media.fetch.MediaSourceManager
import com.wynime.app.domain.media.fetch.create
import com.wynime.app.domain.media.fetch.createFetchFetchSession
import com.wynime.app.domain.media.fetch.withRequestedNumbers
import com.wynime.app.domain.media.selector.DefaultMediaSelector
import com.wynime.app.domain.media.selector.MediaSelectorContextFlowProducer
import com.wynime.app.domain.media.selector.withFetchRequestSubjectNames
import com.wynime.app.domain.usecase.UseCase
import com.wynime.datasources.api.source.MediaFetchRequest
import com.wynime.utils.logging.info
import com.wynime.utils.logging.logger
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.coroutines.CoroutineContext

fun interface CreateMediaFetchSelectBundleFlowUseCase : UseCase {

    operator fun invoke(
        subjectEpisodeInfoBundleFlow: Flow<SubjectEpisodeInfoBundle?>,
    ): Flow<MediaFetchSelectBundle?>

    operator fun invoke(
        subjectEpisodeInfoBundleFlow: Flow<SubjectEpisodeInfoBundle?>,
        fetchSessions: SubjectMediaFetchSessions,
    ): Flow<MediaFetchSelectBundle?> = invoke(subjectEpisodeInfoBundleFlow)
}

class CreateMediaFetchSelectBundleFlowUseCaseImpl(
    private val flowContext: CoroutineContext = Dispatchers.Default,
) : CreateMediaFetchSelectBundleFlowUseCase, KoinComponent {
    private val mediaSourceManager: MediaSourceManager by inject()
    private val episodePreferencesRepository: EpisodePreferencesRepository by inject()
    private val settingsRepository: SettingsRepository by inject()

    override fun invoke(
        subjectEpisodeInfoBundleFlow: Flow<SubjectEpisodeInfoBundle?>
    ): Flow<MediaFetchSelectBundle?> = createBundleFlow(subjectEpisodeInfoBundleFlow) { request ->
        mediaSourceManager.createFetchFetchSession(flowOf(request))
    }

    override fun invoke(
        subjectEpisodeInfoBundleFlow: Flow<SubjectEpisodeInfoBundle?>,
        fetchSessions: SubjectMediaFetchSessions,
    ): Flow<MediaFetchSelectBundle?> = createBundleFlow(subjectEpisodeInfoBundleFlow) { request ->
        fetchSessions.get(request)
    }

    private class ActiveFetch(
        val request: MediaFetchRequest,
        val info: MutableStateFlow<SubjectEpisodeInfoBundle>,
        val bundle: MediaFetchSelectBundle,
    ) {
        fun preservesQuery() = bundle.mediaSelector.selected.value != null || bundle.mediaFetchSession.hasFetchRequestOverride
    }

    private fun createBundleFlow(
        subjectEpisodeInfoBundleFlow: Flow<SubjectEpisodeInfoBundle?>,
        createFetchSession: suspend (MediaFetchRequest) -> MediaFetchSession,
    ): Flow<MediaFetchSelectBundle?> = flow {
        var active: ActiveFetch? = null
        emit(null)
        emitAll(subjectEpisodeInfoBundleFlow.transformLatest { info ->
            if (info == null) return@transformLatest

            val episodes = info.subjectCollectionInfo.episodes.map { it.episodeInfo }
            val request = MediaFetchRequest.create(
                info.subjectInfo,
                info.episodeInfo,
                episodes = if (episodes.any { it.episodeId == info.episodeId }) episodes else episodes + info.episodeInfo,
            )
            val previous = active?.takeIf { it.request.subjectId == request.subjectId && it.request.episodeId == request.episodeId }
            if (previous != null && (previous.request == request || previous.preservesQuery())) {
                previous.info.value = info
                return@transformLatest
            }

            logger.info { "Creating media fetch session for $request" }
            val fetchSession = createFetchSession(request)
            if (previous?.preservesQuery() == true) {
                previous.info.value = info
                return@transformLatest
            }

            val currentInfo = MutableStateFlow(info)
            val latestRequest = fetchSession.latestRequest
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
                ).flow,
                fetchSession.cumulativeResults,
                savedUserPreference = episodePreferencesRepository.mediaPreferenceFlow(info.subjectId),
                savedDefaultPreference = settingsRepository.defaultMediaPreference.flow,
                mediaSelectorSettings = settingsRepository.mediaSelectorSettings.flow,
                flowCoroutineContext = flowContext,
            )

            val bundle = MediaFetchSelectBundle(fetchSession, selector)
            active = ActiveFetch(request, currentInfo, bundle)
            emit(bundle)
        })
    }.flowOn(flowContext)

    private companion object {
        private val logger = logger<CreateMediaFetchSelectBundleFlowUseCaseImpl>()
    }
}
