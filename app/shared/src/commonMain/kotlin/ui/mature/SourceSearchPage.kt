package com.wynime.app.ui.mature

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wynime.app.domain.mature.MatureBrowseProvider
import com.wynime.app.domain.mature.MatureLibraryRepository
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.ui.adaptive.AdaptiveSearchBar
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.ui.foundation.IconButton
import com.wynime.app.ui.foundation.WynimeSpacing
import com.wynime.app.ui.foundation.launchInBackground
import com.wynime.app.ui.foundation.layout.WynimeWindowInsets
import com.wynime.app.ui.foundation.navigation.BackHandler
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.exploration_search
import com.wynime.app.ui.lang.mature_empty_no_source_description
import com.wynime.app.ui.lang.mature_empty_no_source_title
import com.wynime.app.ui.lang.mature_search_empty
import com.wynime.app.ui.lang.mature_search_load_failed
import com.wynime.app.ui.lang.media_source_results_click_retry
import com.wynime.app.ui.lang.mature_search_history
import com.wynime.app.ui.lang.subject_collection_delete_action
import com.wynime.app.ui.lang.mature_back
import com.wynime.app.ui.lang.mature_search_delete_history
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.jetbrains.compose.resources.stringResource
import org.koin.mp.KoinPlatform

data class MatureSearchUiState(
    val keyword: String = "",
    val isSearching: Boolean = false,
    val hasSearched: Boolean = false,
    val hasSource: Boolean = false,
    val loadFailed: Boolean = false,
    val results: List<MatureSubjectCard> = emptyList(),
)

/** 成熟模式搜尋。搜尋紀錄與一般模式分開存放於成熟模式本地資料。 */
class MatureSearchViewModel(
    private val browseProvider: MatureBrowseProvider = KoinPlatform.getKoin().get(),
    private val libraryRepository: MatureLibraryRepository = KoinPlatform.getKoin().get(),
    initialKeyword: String? = null,
) : AbstractViewModel() {
    private val _uiState = MutableStateFlow(MatureSearchUiState(keyword = initialKeyword.orEmpty()))
    val uiState: StateFlow<MatureSearchUiState> = _uiState.asStateFlow()

    val searchHistory: StateFlow<List<String>> =
        libraryRepository.searchHistory.stateInBackground(emptyList())

    init {
        launchInBackground {
            val hasSource = runCatching { browseProvider.hasSource() }.getOrDefault(false)
            _uiState.value = _uiState.value.copy(hasSource = hasSource)
        }
        if (!initialKeyword.isNullOrBlank()) {
            submit(initialKeyword)
        }
    }

    fun onKeywordChange(keyword: String) {
        _uiState.value = _uiState.value.copy(keyword = keyword)
    }

    private var search: Job? = null

    fun submit(keyword: String = _uiState.value.keyword) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return
        _uiState.value = _uiState.value.copy(keyword = trimmed, isSearching = true, loadFailed = false)
        search?.cancel()
        search = launchInBackground {
            libraryRepository.addSearchHistory(trimmed)
            var loadFailed = false
            val results = runCatching { browseProvider.search(trimmed) }
                .onFailure { loadFailed = true }
                .getOrDefault(emptyList())
            currentCoroutineContext().ensureActive()
            _uiState.value = _uiState.value.copy(
                isSearching = false,
                hasSearched = true,
                loadFailed = loadFailed,
                results = results,
            )
        }
    }

    fun removeSearchHistory(keyword: String) {
        launchInBackground {
            libraryRepository.removeSearchHistory(keyword)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceSearchPage(
    viewModel: MatureSearchViewModel,
    onNavigateBack: () -> Unit,
    onClickSubject: (MatureSubjectCard) -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = WynimeWindowInsets.forPageContent(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val searchHistory by viewModel.searchHistory.collectAsStateWithLifecycle()

    Scaffold(
        modifier = modifier,
        contentWindowInsets = windowInsets,
        topBar = {
            var expanded by remember { mutableStateOf(false) }
            BackHandler(expanded) { expanded = false }
            AdaptiveSearchBar(
                inputField = {
                    SearchBarDefaults.InputField(
                        query = state.keyword,
                        onQueryChange = viewModel::onKeywordChange,
                        expanded = expanded,
                        onExpandedChange = { expanded = it },
                        placeholder = { Text(stringResource(Lang.exploration_search)) },
                        leadingIcon = {
                            IconButton(onClick = { if (expanded) expanded = false else onNavigateBack() }) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(Lang.mature_back))
                            }
                        },
                        trailingIcon = {
                            IconButton(onClick = { expanded = false; viewModel.submit() }) {
                                Icon(Icons.Rounded.Search, stringResource(Lang.exploration_search))
                            }
                        },
                        onSearch = { expanded = false; viewModel.submit(it) },
                        modifier = Modifier.fillMaxWidth().testTag("mature_search_input"),
                    )
                },
                expanded = expanded,
                onExpandedChange = { expanded = it },
                modifier = Modifier.fillMaxWidth(),
            ) {
                LazyColumn {
                    items(searchHistory.filter { it.contains(state.keyword, ignoreCase = true) }, key = { it }) { keyword ->
                        ListItem(
                            headlineContent = { Text(keyword) },
                            leadingContent = { Icon(Icons.Rounded.History, null) },
                            trailingContent = {
                                IconButton(onClick = { viewModel.removeSearchHistory(keyword) }) {
                                    Icon(Icons.Rounded.Close, stringResource(Lang.mature_search_delete_history))
                                }
                            },
                            modifier = Modifier.clickable { expanded = false; viewModel.submit(keyword) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.isSearching -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }

                state.results.isNotEmpty() -> {
                    MatureSubjectGrid(
                        subjects = state.results,
                        onClickSubject = onClickSubject,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                state.hasSearched && !state.hasSource -> {
                    MatureEmptyState(
                        title = stringResource(Lang.mature_empty_no_source_title),
                        description = stringResource(Lang.mature_empty_no_source_description),
                        modifier = Modifier.testTag("mature_search_no_source"),
                    )
                }

                state.hasSearched && state.loadFailed -> {
                    MatureEmptyState(
                        title = stringResource(Lang.mature_search_load_failed),
                        actionText = stringResource(Lang.media_source_results_click_retry),
                        onAction = { viewModel.submit() },
                        modifier = Modifier.testTag("mature_search_load_failed"),
                    )
                }

                state.hasSearched -> {
                    MatureEmptyState(
                        title = stringResource(Lang.mature_search_empty),
                        modifier = Modifier.testTag("mature_search_empty"),
                    )
                }

                searchHistory.isNotEmpty() -> {
                    LazyColumn(Modifier.fillMaxSize()) {
                        item(key = "history-header") {
                            Text(
                                stringResource(Lang.mature_search_history),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(horizontal = WynimeSpacing.lg, vertical = WynimeSpacing.md),
                            )
                        }
                        items(searchHistory, key = { it }) { keyword ->
                            ListItem(
                                headlineContent = { Text(keyword) },
                                leadingContent = { Icon(Icons.Rounded.History, null) },
                                trailingContent = {
                                    IconButton(onClick = { viewModel.removeSearchHistory(keyword) }) {
                                        Icon(Icons.Rounded.Close, stringResource(Lang.subject_collection_delete_action))
                                    }
                                },
                                modifier = Modifier.clickable { viewModel.submit(keyword) },
                            )
                        }
                    }
                }
            }
        }
    }
}
