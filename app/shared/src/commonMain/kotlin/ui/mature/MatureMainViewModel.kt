package com.wynime.app.ui.mature

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import com.wynime.app.domain.mature.MatureBrowseProvider
import com.wynime.app.domain.mature.MatureCategory
import com.wynime.app.domain.mature.MatureHomeSection
import com.wynime.app.domain.mature.MatureLibraryRepository
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSubjectRef
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.ui.foundation.launchInBackground
import org.koin.mp.KoinPlatform

data class MatureMainUiState(
    val isLoading: Boolean = true,
    val hasSource: Boolean = false,
    val homeSections: List<MatureHomeSection> = emptyList(),
    val categories: List<MatureCategory> = emptyList(),
    val selectedCategoryId: String? = null,
    val categorySubjects: List<MatureSubjectCard> = emptyList(),
    val favorites: List<MatureSubjectCard> = emptyList(),
    val continueWatching: List<MatureSubjectCard> = emptyList(),
)

class MatureMainViewModel(
    private val browseProvider: MatureBrowseProvider = KoinPlatform.getKoin().get(),
    private val libraryRepository: MatureLibraryRepository = KoinPlatform.getKoin().get(),
) : AbstractViewModel() {
    private data class BrowseData(
        val isLoading: Boolean = true,
        val hasSource: Boolean = false,
        val homeSections: List<MatureHomeSection> = emptyList(),
        val categories: List<MatureCategory> = emptyList(),
        val selectedCategoryId: String? = null,
        val categorySubjects: List<MatureSubjectCard> = emptyList(),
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
            categories = browse.categories,
            selectedCategoryId = browse.selectedCategoryId,
            categorySubjects = browse.categorySubjects,
            favorites = favorites.map { it.toCard() },
            continueWatching = history.map { it.toCard() },
        )
    }.stateInBackground(MatureMainUiState())

    init {
        refresh()
        launchInBackground {
            runCatching { libraryRepository.syncFromRemote() }
        }
    }

    fun refresh() {
        launchInBackground {
            browseData.value = browseData.value.copy(isLoading = true)
            val hasSource = runCatching { browseProvider.hasSource() }.getOrDefault(false)
            val sections = if (hasSource) {
                runCatching { browseProvider.homeSections() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val categories = if (hasSource) {
                runCatching { browseProvider.categories() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            browseData.value = browseData.value.copy(
                isLoading = false,
                hasSource = hasSource,
                homeSections = sections,
                categories = categories,
            )
        }
    }

    fun selectCategory(categoryId: String) {
        launchInBackground {
            browseData.value = browseData.value.copy(
                selectedCategoryId = categoryId,
                categorySubjects = emptyList(),
            )
            val subjects = runCatching { browseProvider.categorySubjects(categoryId) }
                .getOrDefault(emptyList())
            if (browseData.value.selectedCategoryId == categoryId) {
                browseData.value = browseData.value.copy(categorySubjects = subjects)
            }
        }
    }

    fun removeFavorite(ref: MatureSubjectRef) {
        launchInBackground {
            libraryRepository.removeFavorite(ref)
        }
    }
}
