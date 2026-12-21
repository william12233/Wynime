package com.wynime.app.domain.player.extension

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import com.wynime.app.domain.episode.EpisodeSession
import com.wynime.app.domain.media.selector.MediaSelectorAutoSelectUseCase
import org.koin.core.Koin

class AutoSelectExtension(
    private val context: PlayerExtensionContext,
    koin: Koin
) : PlayerExtension("AutoSelect") {
    private val mediaSelectorAutoSelectUseCase: MediaSelectorAutoSelectUseCase by koin.inject()

    override fun onStart(
        episodeSession: EpisodeSession,
        backgroundTaskScope: ExtensionBackgroundTaskScope
    ) {
        backgroundTaskScope.launch("AutoSelect") {
            combine(
                episodeSession.fetchSelectFlow,
                context.mediaAutoSelectEnabled,
                episodeSession.selection.choice,
            ) { fetchSelect, enabled, choice ->
                fetchSelect to (enabled && !choice.manual && choice.target?.cache == null)
            }.distinctUntilChanged().collectLatest { (fetchSelect, enabled) ->
                if (fetchSelect == null || !enabled) {
                    context.setMediaAutoSelectInProgress(false)
                    return@collectLatest
                }

                context.setMediaAutoSelectInProgress(true)
                try {
                    mediaSelectorAutoSelectUseCase(fetchSelect.mediaFetchSession, fetchSelect.mediaSelector)
                } finally {
                    context.setMediaAutoSelectInProgress(false)
                }
            }
        }
    }

    companion object : EpisodePlayerExtensionFactory<AutoSelectExtension> {
        override fun create(context: PlayerExtensionContext, koin: Koin): AutoSelectExtension {
            return AutoSelectExtension(context, koin)
        }
    }
}
