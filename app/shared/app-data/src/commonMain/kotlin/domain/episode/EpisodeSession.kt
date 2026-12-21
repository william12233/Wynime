package com.wynime.app.domain.episode

import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformLatest
import com.wynime.app.domain.foundation.LoadError
import com.wynime.app.domain.media.resolver.toEpisodeMetadata
import com.wynime.datasources.api.MediaCacheMetadata
import com.wynime.utils.coroutines.childScope
import org.koin.core.Koin
import kotlin.coroutines.CoroutineContext

class EpisodeSession(
    subjectId: Int,
    val episodeId: Int,
    koin: Koin,
    parentCoroutineContext: CoroutineContext,
    sharingStarted: SharingStarted = SharingStarted.WhileSubscribed(),
    private val mediaFetchEnabled: StateFlow<Boolean> = MutableStateFlow(true),
) {
    internal val managesPlayback = MutableStateFlow(false)
    internal val loadedMedia = MutableStateFlow<LoadedMedia?>(null)
    val localPlaybackMetadata: Flow<MediaCacheMetadata?> = loadedMedia.map { it?.cacheMetadata }

    internal class LoadedMedia(val cacheMetadata: MediaCacheMetadata?)

    private val createMediaFetchSelectBundleFlowUseCase: CreateMediaFetchSelectBundleFlowUseCase by koin.inject()

    internal val sessionScope =
        parentCoroutineContext.childScope(CoroutineName("SubjectEpisodeFetchSelectSession"))

    internal val sessionScopeTasksStarted = MutableStateFlow(false)

    private val infoLoader = SubjectEpisodeInfoBundleLoader(
        subjectId,
        flowOf(episodeId),
        koin,
    )

    val infoBundleFlow: SharedFlow<SubjectEpisodeInfoBundle?> = infoLoader.infoBundleFlow
        .shareIn(sessionScope, started = sharingStarted, replay = 1)

    // A refresh may report a loading or error state while previously published lines remain playable.
    internal val playbackMetadata = infoBundleFlow.filterNotNull()
        .map { it.episodeInfo.toEpisodeMetadata() }
        .stateIn(sessionScope, SharingStarted.Eagerly, null)

    val infoLoadErrorStateFlow: StateFlow<LoadError?> get() = infoLoader.infoLoadErrorState

    val selection = EpisodeMediaSelectionSession(sessionScope)

    // Search is lazy. Once started its identity belongs to this episode, independent of UI subscribers.
    val fetchSelectFlow = flow {
        mediaFetchEnabled.first { it }
        emitAll(createMediaFetchSelectBundleFlowUseCase(infoBundleFlow, selection))
    }.stateIn(sessionScope, SharingStarted.Lazily, null)

    val mediaSourceLoadingFlow = fetchSelectFlow
        .transformLatest { bundle ->
            if (bundle == null) {
                emit(false)
                return@transformLatest
            }
            emitAll(
                bundle.mediaFetchSession.hasCompleted.map {
                    !it.allCompleted()
                },
            )
        }

    fun restartLoad() {
        infoLoader.restart()
    }
}
