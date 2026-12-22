package com.wynime.app.ui.mature

import com.wynime.app.domain.mature.MatureFavoriteCategory
import com.wynime.app.domain.mature.MatureBrowseProvider
import com.wynime.app.domain.mature.MatureHomeSection
import com.wynime.app.domain.mature.MatureLibraryRepository
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSubjectRef
import com.wynime.app.domain.mature.MatureSyncState
import com.wynime.app.domain.mature.MatureSyncer
import com.wynime.app.domain.sourceplugin.SourcePluginRegistry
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
    val favoriteCategories: Map<MatureSubjectRef, MatureFavoriteCategory> = emptyMap(),
    val continueWatching: List<MatureSubjectCard> = emptyList(),
    val loadFailed: Boolean = false,
    val syncState: MatureSyncState = MatureSyncState(),
    /** 已安裝的成熟插件 ID；null 表示尚未載入完成，不判定未安裝。 */
    val installedPluginIds: Set<String>? = null,
)

class MatureMainViewModel(
    private val browseProvider: MatureBrowseProvider = KoinPlatform.getKoin().get(),
    private val libraryRepository: MatureLibraryRepository = KoinPlatform.getKoin().get(),
    private val syncer: MatureSyncer = KoinPlatform.getKoin().get(),
    pluginRegistry: SourcePluginRegistry = KoinPlatform.getKoin().get(),
) : AbstractViewModel() {
    private data class BrowseData(
        val isLoading: Boolean = true,
        val hasSource: Boolean = false,
        val homeSections: List<MatureHomeSection> = emptyList(),
        val loadFailed: Boolean = false,
        val everLoaded: Boolean = false,
    )

    private val browseData = MutableStateFlow(BrowseData())

    // 列表靠本機 Flow 刷新：同步把遠端變更寫回本機 store 後自動更新，
    // stable key 用 ref（見 MatureSubjectGrid / MatureSectionRow）。
    val uiState: StateFlow<MatureMainUiState> = combine(
        browseData,
        libraryRepository.favorites,
        libraryRepository.history,
        syncer.state,
        pluginRegistry.states,
    ) { browse, favorites, history, syncState, pluginStates ->
        MatureMainUiState(
            isLoading = browse.isLoading,
            hasSource = browse.hasSource,
            homeSections = browse.homeSections,
            favoriteCategories = favorites.associate { it.ref to it.category },
            favorites = favorites.map { fav -> history.firstOrNull { it.ref == fav.ref }?.toCard() ?: fav.toCard() },
            continueWatching = history.map { it.toCard() },
            loadFailed = browse.loadFailed,
            syncState = syncState,
            installedPluginIds = if (browse.everLoaded) {
                pluginStates
                    .filter { it.installed.manifest.mature }
                    .mapTo(HashSet()) { it.installed.id }
            } else {
                null
            },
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
        // 下拉刷新同時拉取雲端收藏/歷史。
        syncer.requestSync()
        loading?.cancel()
        browseData.update { it.copy(isLoading = true, loadFailed = false) }
        loading = launchInBackground {
            try {
                val hasSource = browseProvider.hasSource()
                val sections = if (hasSource) browseProvider.homeSections() else emptyList()
                browseData.value = BrowseData(isLoading = false, hasSource = hasSource, homeSections = sections, everLoaded = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                browseData.update { it.copy(isLoading = false, loadFailed = true, everLoaded = true) }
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

    /** 進成熟首頁/收藏/歷史時拉取雲端變更。 */
    fun onPageVisible() {
        syncer.requestSync()
    }

    fun retrySync() {
        launchInBackground { syncer.syncNow() }
    }

    fun confirmFirstSyncNotice(enableSync: Boolean) {
        launchInBackground { syncer.confirmFirstSyncNotice(enableSync) }
    }

    fun resolveAccountConflict(mergeIntoCurrent: Boolean) {
        launchInBackground { syncer.resolveAccountConflict(mergeIntoCurrent) }
    }

    fun removeFavorite(ref: MatureSubjectRef) {
        launchInBackground {
            libraryRepository.removeFavorite(ref)
        }
    }
}
