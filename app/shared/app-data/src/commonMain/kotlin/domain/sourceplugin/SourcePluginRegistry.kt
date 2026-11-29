package com.wynime.app.domain.sourceplugin

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.files.Path
import com.wynime.datasources.api.source.MediaSource
import com.wynime.source.plugin.api.SourcePlugin
import com.wynime.source.plugin.api.SourcePluginContext
import com.wynime.source.plugin.api.SourcePluginMetadata
import com.wynime.source.plugin.api.SourceResolveRequest
import com.wynime.source.plugin.api.ResolvedMedia
import com.wynime.utils.io.inSystem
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
) : AutoCloseable {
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
    private val _mediaSources = MutableStateFlow<List<MediaSource>?>(null)

    val states: StateFlow<List<SourcePluginRuntimeState>> = _states.asStateFlow()
    val mediaSources: Flow<List<MediaSource>> = _mediaSources.filterNotNull()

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
                        installed.manifest.pluginApiVersion != SOURCE_PLUGIN_API_VERSION -> SourcePluginRuntimeState(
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
                _mediaSources.value = next.values.map { it.source }
                previous.values.filter { next[it.installed.id] !== it }.forEach { close(it) }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _mediaSources.compareAndSet(null, emptyList())
            throw error
        }
    }

    suspend fun install(entry: SourcePluginIndexEntry): InstalledSourcePlugin {
        val validate: suspend (InstalledSourcePlugin) -> Unit = { candidate ->
            val loadedCandidate = loadUnregistered(candidate)
            try {
                validateRuntimeContract(loadedCandidate.plugin, candidate)
            } finally {
                loadedCandidate.close()
            }
        }
        val installed = installer.install(entry, validate)
        loadInstalled()
        return installed
    }

    suspend fun setEnabled(pluginId: String, enabled: Boolean) {
        installedRepository.setEnabled(pluginId, enabled)
        loadInstalled()
    }

    suspend fun uninstall(pluginId: String) {
        installer.uninstall(pluginId)
        loadInstalled()
    }

    suspend fun resolve(request: SourceResolveRequest): ResolvedMedia {
        val plugin = plugin(requestPluginId(request))
            ?: throw IllegalStateException("Source plugin is not loaded: ${requestPluginId(request)}")
        return plugin.resolve(request)
    }

    fun plugin(pluginId: String): SourcePlugin? = loaded.value[pluginId]?.loaded?.plugin

    override fun close() {
        synchronized(runtimeLock) {
            closed = true
            loaded.getAndUpdate { emptyMap() }.values.forEach { close(it) }
            _mediaSources.value = emptyList()
            _states.value = emptyList()
        }
    }

    private fun loadUnregistered(installed: InstalledSourcePlugin): LoadedSourcePlugin {
        check(installed.manifest.pluginApiVersion == SOURCE_PLUGIN_API_VERSION) {
            "Incompatible source plugin API ${installed.manifest.pluginApiVersion}"
        }
        val context: SourcePluginContext = contextFactory.create(installed.id)
        val loadedPlugin = loader.load(
            artifact = Path(installed.artifactPath).inSystem,
            entryClass = installed.manifest.entryClass,
            context = context,
        )
        return try {
            loadedPlugin.also { loaded ->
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
                check(loaded.plugin.metadata.pluginApiVersion == SOURCE_PLUGIN_API_VERSION) {
                    "Plugin ${installed.id} requires unsupported plugin API " +
                        loaded.plugin.metadata.pluginApiVersion
                }
            }
        } catch (throwable: Throwable) {
            loadedPlugin.close()
            throw throwable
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
