package com.wynime.app.ui.settings.tabs.media.source

import androidx.datastore.core.DataStore
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.wynime.app.domain.sourceplugin.IndexTrustResult
import com.wynime.app.domain.sourceplugin.PreviewCatalog
import com.wynime.app.domain.sourceplugin.SUPPORTED_SOURCE_PLUGIN_APIS
import com.wynime.app.domain.sourceplugin.SourcePluginIndexEntry
import com.wynime.app.domain.sourceplugin.SourcePluginRegistry
import com.wynime.app.domain.sourceplugin.SourcePluginRepositoryCache
import com.wynime.app.domain.sourceplugin.SourcePluginRepositoryClient
import com.wynime.app.domain.sourceplugin.compareSourcePluginVersions
import com.wynime.app.domain.sourceplugin.currentSourcePluginPlatform
import com.wynime.app.domain.sourceplugin.signerFingerprintChanged
import com.wynime.app.domain.sourceplugin.withoutMatureEntries
import com.wynime.app.mode.AppMode
import com.wynime.source.plugin.api.SourceHttpClient
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.settings_plugin_store_index_signature_mismatch
import com.wynime.app.ui.lang.settings_plugin_store_index_signed
import com.wynime.app.ui.lang.settings_plugin_store_index_snapshot_fallback
import com.wynime.app.ui.lang.settings_plugin_store_index_unsigned
import com.wynime.app.ui.lang.settings_plugin_store_no_package_for_platform
import com.wynime.app.ui.lang.settings_plugin_store_third_party_fetch_failed
import com.wynime.app.ui.lang.settings_plugin_store_third_party_http_client_required
import com.wynime.app.ui.lang.settings_plugin_store_third_party_https_required
import org.jetbrains.compose.resources.getString

/** 商店條目與其來源索引；官方與第三方條目以來源區分信任。 */
data class StoreAvailableEntry(
    val entry: SourcePluginIndexEntry,
    val sourceIndexUrl: String,
    val signerFingerprint: String?,
    val isOfficial: Boolean,
)

/** 安裝前信任確認所需的資訊，UI 以確認框呈現後才真正安裝。 */
data class PendingPluginInstall(
    val available: StoreAvailableEntry,
    val artifactSha256Prefix: String,
    val signerChanged: Boolean,
    val previousSignerFingerprint: String?,
)

class SourcePluginStoreState(
    private val repositoryClient: SourcePluginRepositoryClient,
    private val registry: SourcePluginRegistry,
    private val repositoryCache: DataStore<SourcePluginRepositoryCache>,
    private val scope: CoroutineScope,
    private val httpClient: SourceHttpClient? = null,
) {
    val installed = registry.states

    private val _available = MutableStateFlow<List<StoreAvailableEntry>>(emptyList())
    val available: StateFlow<List<StoreAvailableEntry>> = _available.asStateFlow()

    private val _busyPluginIds = MutableStateFlow<Set<String>>(emptySet())
    val busyPluginIds: StateFlow<Set<String>> = _busyPluginIds.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** 官方索引信任狀態文字（已簽章指紋 / 未簽章降級 / 快照 fallback）。 */
    private val _trustNotice = MutableStateFlow<String?>(null)
    val trustNotice: StateFlow<String?> = _trustNotice.asStateFlow()

    private val _customIndexUrls = MutableStateFlow<List<String>>(emptyList())
    val customIndexUrls: StateFlow<List<String>> = _customIndexUrls.asStateFlow()

    private val _pendingInstall = MutableStateFlow<PendingPluginInstall?>(null)
    val pendingInstall: StateFlow<PendingPluginInstall?> = _pendingInstall.asStateFlow()

    private val _pendingImportWarning = MutableStateFlow(false)
    val pendingImportWarning: StateFlow<Boolean> = _pendingImportWarning.asStateFlow()

    private var pendingImportRead: (() -> ByteArray)? = null
    private var refreshJob: Job? = null

    fun refresh(): Job {
        refreshJob?.takeIf { it.isActive }?.let { return it }
        return scope.launch {
            _isRefreshing.value = true
            _error.value = null
            try {
                val matureMode = registry.currentMode == AppMode.Mature
                val cached = repositoryCache.data.first()
                _customIndexUrls.value = cached.customIndexUrls
                if (!matureMode && _available.value.isEmpty()) {
                    cached.index?.takeIf { it.pluginApiVersion in SUPPORTED_SOURCE_PLUGIN_APIS }
                        ?.withoutMatureEntries()?.plugins?.let { plugins ->
                            _available.value = latestEntries(
                                plugins.map { officialEntry(it, cached.signerFingerprint) },
                            )
                        }
                }
                val entries = mutableListOf<StoreAvailableEntry>()
                try {
                    // 一般與成熟模式抓同一份官方索引，依模式取條目：
                    // 成熟商店因此能取得黃果等 mature 插件的更新。
                    // 一般模式快取不含 mature 條目，成熟模式不沿用其 etag/快取。
                    val result = repositoryClient.fetchIndex(
                        if (matureMode) SourcePluginRepositoryCache() else cached,
                    )
                    val fingerprint = (result.trust as? IndexTrustResult.Verified)
                        ?.signerFingerprint
                    _trustNotice.value = when (val trust = result.trust) {
                        is IndexTrustResult.Verified ->
                            getString(Lang.settings_plugin_store_index_signed, trust.keyId, trust.signerFingerprint)
                        is IndexTrustResult.UnsignedDegraded ->
                            getString(Lang.settings_plugin_store_index_unsigned, trust.reason)
                        is IndexTrustResult.Rejected -> getString(Lang.settings_plugin_store_index_signature_mismatch, trust.reason)
                    }
                    entries += result.index.plugins
                        .filter { it.mature == matureMode }
                        .map { officialEntry(it, fingerprint) }
                    if (!matureMode) {
                        // 一般模式快取不寫入 mature 條目明文。
                        repositoryCache.updateData { current ->
                            current.copy(
                                etag = result.etag,
                                index = result.index.withoutMatureEntries(),
                                signerKeyId = (result.trust as? IndexTrustResult.Verified)?.keyId,
                                signerFingerprint = fingerprint,
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (matureMode) {
                        // 成熟索引抓取失敗：釘版快照 fallback，並明示。
                        entries += officialEntry(PreviewCatalog.entry, signerFingerprint = null)
                        _trustNotice.value = getString(
                            Lang.settings_plugin_store_index_snapshot_fallback,
                            PreviewCatalog.entry.version,
                            e.message ?: e::class.simpleName ?: "Unknown error",
                        )
                    } else {
                        throw e
                    }
                }
                // 第三方索引：各自抓取，失敗不影響官方條目。
                for (customUrl in cached.customIndexUrls) {
                    val client = customClient(customUrl) ?: continue
                    runCatching { client.fetchIndex() }
                        .onSuccess { index ->
                            entries += index.plugins
                                .filter { it.mature == matureMode }
                                .map {
                                    StoreAvailableEntry(
                                        entry = it,
                                        sourceIndexUrl = client.indexUrl,
                                        signerFingerprint = null,
                                        isOfficial = false,
                                    )
                                }
                        }
                        .onFailure { e ->
                            if (e is CancellationException) throw e
                            _error.value = getString(
                                Lang.settings_plugin_store_third_party_fetch_failed,
                                customUrl,
                                e.message ?: e::class.simpleName ?: "Unknown error",
                            )
                        }
                }
                _available.value = latestEntries(entries)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _error.value = e.message ?: e::class.simpleName ?: "Unknown error"
            } finally {
                _isRefreshing.value = false
            }
        }.also { refreshJob = it }
    }

    private fun officialEntry(
        entry: SourcePluginIndexEntry,
        signerFingerprint: String?,
    ) = StoreAvailableEntry(
        entry = entry,
        sourceIndexUrl = repositoryClient.indexUrl,
        signerFingerprint = signerFingerprint,
        isOfficial = true,
    )

    private fun customClient(indexUrl: String): SourcePluginRepositoryClient? {
        val http = httpClient ?: return null
        val base = indexUrl.removeSuffix("/index.json").trimEnd('/')
        // 第三方索引無內建公鑰，信任來自加入時的二次確認與安裝確認框。
        return SourcePluginRepositoryClient(http, baseUrl = base, trustedKeys = emptyList())
    }

    /** 加入第三方索引（https）；UI 須先二次確認來源，成功後重新整理。 */
    fun addCustomIndex(indexUrl: String): Job = scope.launch {
        val normalized = indexUrl.trim()
        val parsed = runCatching { Url(normalized) }.getOrNull()
        if (parsed == null || parsed.protocol.name != "https" || parsed.host.isBlank() ||
            !normalized.endsWith("/index.json")
        ) {
            _error.value = getString(Lang.settings_plugin_store_third_party_https_required)
            return@launch
        }
        repositoryCache.updateData { current ->
            if (normalized in current.customIndexUrls) {
                current
            } else {
                current.copy(customIndexUrls = current.customIndexUrls + normalized)
            }
        }
        _customIndexUrls.value = repositoryCache.data.first().customIndexUrls
        refresh()
    }

    fun removeCustomIndex(indexUrl: String): Job = scope.launch {
        repositoryCache.updateData { current ->
            current.copy(customIndexUrls = current.customIndexUrls - indexUrl)
        }
        _customIndexUrls.value = repositoryCache.data.first().customIndexUrls
        refresh()
    }

    /** 匯入前先跳警告確認；確認後才讀檔並走釘版 hash 驗證的匯入路徑。 */
    fun importPreview(read: () -> ByteArray) {
        pendingImportRead = read
        _pendingImportWarning.value = true
    }

    fun confirmImportPreview(): Job {
        val read = pendingImportRead
        pendingImportRead = null
        _pendingImportWarning.value = false
        if (read == null) return scope.launch { }
        return runPluginOperation(PreviewCatalog.entry.id) {
            withContext(Dispatchers.IO) { registry.installPreview(read()) }
        }
    }

    fun cancelImportPreview() {
        pendingImportRead = null
        _pendingImportWarning.value = false
    }

    /** 安裝前先抓 manifest 取得 hash 前綴與簽章變更狀態，交 UI 確認。 */
    fun requestInstall(available: StoreAvailableEntry): Job =
        runPluginOperation(available.entry.id) {
            val client = clientFor(available)
            val manifest = client.fetchManifest(available.entry)
            val artifact = manifest.artifacts[currentSourcePluginPlatform]
            val current = installed.value
                .firstOrNull { it.installed.id == available.entry.id }?.installed
            _pendingInstall.value = PendingPluginInstall(
                available = available,
                artifactSha256Prefix = artifact?.sha256?.take(12)
                    ?: getString(Lang.settings_plugin_store_no_package_for_platform),
                signerChanged = current != null && signerFingerprintChanged(
                    current.signerFingerprint,
                    available.signerFingerprint,
                ),
                previousSignerFingerprint = current?.signerFingerprint,
            )
        }

    fun confirmInstall(): Job {
        val pending = _pendingInstall.value ?: return scope.launch { }
        _pendingInstall.value = null
        return runPluginOperation(pending.available.entry.id) {
            registry.install(
                entry = pending.available.entry,
                signerFingerprint = pending.available.signerFingerprint,
                client = clientFor(pending.available),
            )
        }
    }

    fun cancelInstall() {
        _pendingInstall.value = null
    }

    private suspend fun clientFor(available: StoreAvailableEntry): SourcePluginRepositoryClient =
        if (available.isOfficial) {
            repositoryClient
        } else {
            customClient(available.sourceIndexUrl)
                ?: error(getString(Lang.settings_plugin_store_third_party_http_client_required))
        }

    fun setEnabled(pluginId: String, enabled: Boolean): Job = runPluginOperation(pluginId) {
        registry.setEnabled(pluginId, enabled)
    }

    fun uninstall(pluginId: String): Job = runPluginOperation(pluginId) {
        registry.uninstall(pluginId)
    }

    fun clearPluginCookies(pluginId: String) {
        registry.clearPluginCookies(pluginId)
    }

    fun clearError() {
        _error.value = null
    }

    private fun latestEntries(entries: List<StoreAvailableEntry>): List<StoreAvailableEntry> =
        entries.groupBy { it.sourceIndexUrl to it.entry.id }.values.map { group ->
            group.maxWith { left, right ->
                compareSourcePluginVersions(left.entry.version, right.entry.version)
            }
        }

    private fun runPluginOperation(pluginId: String, operation: suspend () -> Unit): Job = scope.launch {
        if (pluginId in _busyPluginIds.getAndUpdate { it + pluginId }) return@launch
        _error.value = null
        try {
            operation()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _error.value = e.message ?: e::class.simpleName ?: "Unknown error"
        } finally {
            _busyPluginIds.update { it - pluginId }
        }
    }
}
