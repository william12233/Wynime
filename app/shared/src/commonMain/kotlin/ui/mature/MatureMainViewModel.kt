package com.wynime.app.ui.mature

import com.wynime.app.domain.mature.MatureBrowseProvider
import com.wynime.app.domain.mature.MatureHomeSection
import com.wynime.app.domain.mature.MatureLibraryRepository
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSubjectRef
import com.wynime.app.domain.sourceplugin.SourcePluginRuntimeState
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.ui.foundation.launchInBackground
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.koin.mp.KoinPlatform

data class MatureMainUiState(
    val isLoading: Boolean = true,
    val hasSource: Boolean = false,
    val homeSections: List<MatureHomeSection> = emptyList(),
    val favorites: List<MatureSubjectCard> = emptyList(),
    val continueWatching: List<MatureSubjectCard> = emptyList(),
    val loadFailed: Boolean = false,
)

class MatureMainViewModel(
    private val browseProvider: MatureBrowseProvider = KoinPlatform.getKoin().get(),
    private val libraryRepository: MatureLibraryRepository = KoinPlatform.getKoin().get(),
) : AbstractViewModel() {
    private data class BrowseData(
        val isLoading: Boolean = true,
        val hasSource: Boolean = false,
        val homeSections: List<MatureHomeSection> = emptyList(),
        val loadFailed: Boolean = false,
    )

    private val browseData = MutableStateFlow(BrowseData())

    val uiState: StateFlow<MatureMainUiState> = combine(
        browseData,
        libraryRepository.favorites,
        libraryRepository.history,
    ) { browse, favorites, history ->
        MatureMainUiState(
            isLoading = browse.isLoading,
            hasSource = browse.hasSource,
            homeSections = browse.homeSections,
            favorites = favorites.map { fav -> history.firstOrNull { it.ref == fav.ref }?.toCard() ?: fav.toCard() },
            continueWatching = history.map { it.toCard() },
            loadFailed = browse.loadFailed,
        )
    }.stateInBackground(MatureMainUiState())

    private var loading: Job? = null
    private var previous: List<SourcePluginRuntimeState>? = null

    fun refreshIfChanged(installed: List<SourcePluginRuntimeState>) {
        if (installed == previous) return
        previous = installed
        refresh()
    }

    fun removeHistory(card: MatureSubjectCard?) {
        launchInBackground {
            if (card == null) libraryRepository.history.first().forEach { libraryRepository.removeHistory(it.ref) }
            else libraryRepository.removeHistory(card.ref)
        }
    }

    fun refresh() {
        loading?.cancel()
        browseData.update { it.copy(isLoading = true, loadFailed = false) }
        loading = launchInBackground {
            try {
                val hasSource = browseProvider.hasSource()
                val sections = if (hasSource) browseProvider.homeSections() else emptyList()
                browseData.value = BrowseData(isLoading = false, hasSource = hasSource, homeSections = sections)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                browseData.update { it.copy(isLoading = false, loadFailed = true) }
            }
        }
    }

    fun more(id: String) {
        val current = browseData.value.homeSections.firstOrNull { it.id == id } ?: return
        launchInBackground {
            val next = try {
                browseProvider.append(current)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                current.copy(failed = true)
            }
            browseData.update { data ->
                data.copy(homeSections = data.homeSections.map { if (it === current) next else it })
            }
        }
    }

    fun removeFavorite(ref: MatureSubjectRef) {
        launchInBackground {
            libraryRepository.removeFavorite(ref)
        }
    }
}
