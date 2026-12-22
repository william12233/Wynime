package com.wynime.app.domain.sourceplugin

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.files.Path
import com.wynime.app.domain.mature.isPluginVisibleInMode
import com.wynime.app.mode.AppMode
import com.wynime.datasources.api.source.MediaSource
import com.wynime.source.plugin.api.SourcePlugin
import com.wynime.source.plugin.api.SourcePluginContext
import com.wynime.source.plugin.api.SourcePluginMetadata
import com.wynime.source.plugin.api.SourceResolveRequest
import com.wynime.source.plugin.api.ResolvedMedia
import com.wynime.utils.io.inSystem
import com.wynime.utils.io.isRegularFile
import com.wynime.utils.io.readBytes
import com.wynime.source.plugin.api.SourcePluginPlatform
import com.wynime.utils.logging.error
import com.wynime.utils.logging.info
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn

data class SourcePluginRuntimeState(
    val installed: InstalledSourcePlugin,
    val metadata: SourcePluginMetadata? = null,
    val errorMessage: String? = null,
)

class SourcePluginRegistry(
    private val installedRepository: InstalledSourcePluginRepository,
    private val installer: SourcePluginInstaller,
    private val loader: SourcePluginLoader,
    private val contextFactory: SourcePluginContextFactory,
    private val appMode: StateFlow<AppMode> = MutableStateFlow(AppMode.General),
    private val platform: SourcePluginPlatform = currentSourcePluginPlatform,
) : AutoCloseable {
    val currentMode get() = appMode.value
    private data class RuntimePlugin(
        val installed: InstalledSourcePlugin,
        val loaded: LoadedSourcePlugin,
        val source: MediaSource = SourcePluginMediaSource(loaded.plugin),
    )

    private val logger = logger<SourcePluginRegistry>()
    private val reloadMutex = Mutex()
    private val runtimeLock = SynchronizedObject()
    private var closed = false
    private val loaded = MutableStateFlow<Map<String, RuntimePlugin>>(emptyMap())
    private val _states = MutableStateFlow<List<SourcePluginRuntimeState>>(emptyList())
    private val _mediaSourcesReady = MutableStateFlow(false)

    val states: StateFlow<List<SourcePluginRuntimeState>> = _states.asStateFlow()

    /**
     * 已註冊的來源插件，只包含當前模式可見的插件：
     * mature 插件不註冊進一般模式的搜尋與選源流程，一般插件也不進成熟模式。
     * 首次載入完成前不發射。
     */
    val mediaSources: Flow<List<MediaSource>> =
        combine(loaded, appMode, _mediaSourcesReady) { plugins, mode, ready ->
            if (!ready) {
                null
            } else {
                plugins.values
                    .filter { isPluginVisibleInMode(it.installed.manifest.mature, mode) }
                    .map { it.source }
            }
        }.filter { it != null }.map { it!! }

    suspend fun loadInstalled() = reloadMutex.withLock {
        try {
            removeRetiredPlugins()
            val installedPlugins = installedRepository.snapshot().plugins
            synchronized(runtimeLock) {
                check(!closed) { "Source plugin registry is closed" }
                val previous = loaded.value
                val next = linkedMapOf<String, RuntimePlugin>()
                val states = installedPlugins.map { installed ->
                    when {
                        installed.manifest.pluginApiVersion !in SUPPORTED_SOURCE_PLUGIN_APIS -> SourcePluginRuntimeState(
                            installed,
                            errorMessage = "來源外掛 API ${installed.manifest.pluginApiVersion} 與此版本不相容，請安裝 API $SOURCE_PLUGIN_API_VERSION 套件",
                        )
                        !installed.enabled -> SourcePluginRuntimeState(installed)
                        else -> {
                            try {
                                val runtime = previous[installed.id]?.takeIf { it.installed == installed }
                                    ?: RuntimePlugin(installed, loadUnregistered(installed))
                                next[installed.id] = runtime
                                SourcePluginRuntimeState(installed, runtime.loaded.plugin.metadata)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Throwable) {
                                logger.error(error) { "Failed to load source plugin ${installed.id}" }
                                SourcePluginRuntimeState(installed, errorMessage = error.message ?: error.toString())
                            }
                        }
                    }
                }
                loaded.value = next
                _states.value = states
                _mediaSourcesReady.value = true
                previous.values.filter { next[it.installed.id] !== it }.forEach { close(it) }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _mediaSourcesReady.value = true
            throw error
        }
    }

    suspend fun install(
        entry: SourcePluginIndexEntry,
        signerFingerprint: String? = null,
        client: SourcePluginRepositoryClient? = null,
    ): InstalledSourcePlugin {
        require(isPluginVisibleInMode(entry.mature, currentMode))
        val validate: suspend (InstalledSourcePlugin) -> Unit = { candidate ->
            val loadedCandidate = loadUnregistered(candidate)
            try {
                validateRuntimeContract(loadedCandidate.plugin, candidate)
            } finally {
                loadedCandidate.close()
            }
        }
        val installed = if (client != null) {
            installer.install(entry, validate, signerFingerprint, client)
        } else {
            installer.install(entry, validate, signerFingerprint)
        }
        loadInstalled()
        return installed
    }

    /** 清除單一插件的 cookie jar，不影響其他插件與 host 工作階段。 */
    fun clearPluginCookies(pluginId: String) {
        contextFactory.clearCookies(pluginId)
    }

    suspend fun installPreview(bytes: ByteArray) {
        require(currentMode == AppMode.Mature)
        installer.installBundled(PreviewCatalog.manifest, { bytes }) { candidate ->
            val loaded = loadUnregistered(candidate)
            try {
                validateRuntimeContract(loaded.plugin, candidate)
            } finally {
                loaded.close()
            }
        }
        loadInstalled()
    }

    private suspend fun requireVisible(id: String) {
        val plugin = installedRepository.snapshot().plugins.single { it.id == id }
        require(isPluginVisibleInMode(plugin.manifest.mature, currentMode))
    }

    suspend fun setEnabled(pluginId: String, enabled: Boolean) {
        requireVisible(pluginId)
        installedRepository.setEnabled(pluginId, enabled)
        loadInstalled()
    }

    suspend fun uninstall(pluginId: String) {
        requireVisible(pluginId)
        installer.uninstall(pluginId)
        loadInstalled()
    }

    suspend fun resolve(request: SourceResolveRequest): ResolvedMedia {
        val plugin = plugin(requestPluginId(request))
            ?: throw IllegalStateException("Source plugin is not loaded: ${requestPluginId(request)}")
        return plugin.resolve(request)
    }

    fun plugin(pluginId: String): SourcePlugin? =
        loaded.value[pluginId]?.loaded?.plugin

    /** 已載入且符合 mature 標記的插件 ID，依安裝順序。 */
    fun loadedPluginIds(mature: Boolean): List<String> {
        val installedIds = loaded.value.values
            .filter { it.installed.manifest.mature == mature }
            .map { it.installed.id }
        return installedIds
    }

    override fun close() {
        synchronized(runtimeLock) {
            closed = true
            loaded.getAndUpdate { emptyMap() }.values.forEach { close(it) }
            _mediaSourcesReady.value = true
            _states.value = emptyList()
        }
    }

    private fun loadUnregistered(installed: InstalledSourcePlugin): LoadedSourcePlugin {
        check(installed.manifest.pluginApiVersion in SUPPORTED_SOURCE_PLUGIN_APIS) {
            "Incompatible source plugin API ${installed.manifest.pluginApiVersion}"
        }
        verifyArtifactHash(installed)
        val context: SourcePluginContext = contextFactory.create(installed.id)
        val loadedPlugin = loader.load(
            artifact = Path(installed.artifactPath).inSystem,
            entryClass = installed.manifest.entryClass,
            context = context,
        )
        return try {
            loadedPlugin.also { loaded ->
                check(loaded.plugin.metadata.mature == installed.manifest.mature)
                check(loaded.plugin.metadata.id == installed.id) {
                    "Plugin metadata id ${loaded.plugin.metadata.id} does not match ${installed.id}"
                }
                check(loaded.plugin.metadata.version == installed.version) {
                    "Plugin metadata version does not match ${installed.id}"
                }
                check(loaded.plugin.metadata.pluginApiVersion == installed.manifest.pluginApiVersion) {
                    "Plugin metadata API ${loaded.plugin.metadata.pluginApiVersion} does not match " +
                        "manifest API ${installed.manifest.pluginApiVersion}"
                }
                check(loaded.plugin.metadata.pluginApiVersion in SUPPORTED_SOURCE_PLUGIN_APIS) {
                    "Plugin ${installed.id} requires unsupported plugin API " +
                        loaded.plugin.metadata.pluginApiVersion
                }
            }
        } catch (throwable: Throwable) {
            loadedPlugin.close()
            throw throwable
        }
    }

    /**
     * 載入前重算 artifact SHA-256：與安裝記錄的解包檔 hash 比對；
     * 舊記錄無此欄位時，jar 格式以 manifest artifact hash 為準（解包即複製），
     * zip 舊記錄無法驗證則拒載並要求重新安裝。hash 不符一律拒載，
     * 錯誤經由 loadInstalled 的 runtime state 呈現。
     */
    private fun verifyArtifactHash(installed: InstalledSourcePlugin) {
        val artifact = installed.manifest.artifacts[platform]
        val expected = installed.artifactSha256
            ?: artifact?.takeIf { it.format == SourcePluginArtifactFormat.JAR }?.sha256
            ?: error(
                "Plugin ${installed.id} has no verifiable artifact hash; please reinstall it",
            )
        val path = Path(installed.artifactPath).inSystem
        check(path.isRegularFile()) { "Plugin ${installed.id} artifact is missing" }
        val bytes = path.readBytes()
        check(bytes.size <= SourcePluginLimits.MAX_ARTIFACT_BYTES) {
            "Plugin ${installed.id} artifact exceeds size limit"
        }
        check(sha256Hex(bytes).equals(expected, ignoreCase = true)) {
            "Plugin ${installed.id} artifact SHA-256 mismatch; refusing to load tampered package"
        }
    }

    private suspend fun removeRetiredPlugins() {
        for (pluginId in RETIRED_PLUGIN_IDS) {
            if (installedRepository.snapshot().plugins.none { it.id == pluginId }) continue
            try {
                installer.uninstall(pluginId)
                logger.info { "Removed retired source plugin $pluginId" }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logger.warn(error) { "Failed to remove retired source plugin $pluginId" }
            }
        }
    }

    private suspend fun validateRuntimeContract(
        plugin: SourcePlugin,
        installed: InstalledSourcePlugin,
    ) {
        try {
            val health = plugin.checkConnection()
            logger.info {
                "Source plugin ${installed.id} runtime health: ${health.state.name}" +
                    health.message?.let { ": $it" }.orEmpty()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: LinkageError) {
            throw error
        } catch (error: ClassCastException) {
            throw error
        } catch (error: Error) {
            throw error
        } catch (error: Throwable) {
            logger.warn(error) {
                "Source plugin ${installed.id} runtime health check failed; keeping contract result " +
                    "because the site may be offline"
            }
        }
    }

    private fun requestPluginId(request: SourceResolveRequest): String {
        return request.pluginId.takeIf { it.isNotBlank() }
            ?: error("SourceResolveRequest does not carry a plugin id")
    }

    private fun close(runtime: RuntimePlugin) {
        runCatching { runtime.loaded.close() }.onFailure { error ->
            logger.warn(error) { "Failed to close source plugin ${runtime.installed.id}" }
        }
    }

    private companion object {
        val RETIRED_PLUGIN_IDS = setOf("dida", "dm1", "eacg")
    }

}
