package com.wynime.app.domain.sourceplugin

import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

class InstalledSourcePluginRepository(
    private val store: DataStore<InstalledSourcePlugins>,
    private val matureStore: DataStore<InstalledSourcePlugins> = store,
) {
    val flow: Flow<InstalledSourcePlugins> = if (store === matureStore) store.data else
        combine(store.data, matureStore.data) { general, mature ->
            general.copy(plugins = general.plugins + mature.plugins)
        }

    private suspend fun storageFor(id: String): DataStore<InstalledSourcePlugins> =
        if (matureStore !== store && matureStore.data.first().plugins.any { it.id == id }) matureStore else store

    suspend fun snapshot(): InstalledSourcePlugins = flow.first()

    suspend fun upsert(plugin: InstalledSourcePlugin) {
        val target = if (plugin.manifest.mature) matureStore else store
        target.updateData { current ->
            current.copy(
                plugins = current.plugins.filterNot { it.id == plugin.id } + plugin,
            )
        }
    }

    suspend fun setEnabled(pluginId: String, enabled: Boolean): InstalledSourcePlugin? {
        var result: InstalledSourcePlugin? = null
        storageFor(pluginId).updateData { current ->
            current.copy(
                plugins = current.plugins.map { plugin ->
                    if (plugin.id == pluginId) plugin.copy(enabled = enabled).also { result = it } else plugin
                },
            )
        }
        return result
    }

    suspend fun remove(pluginId: String): InstalledSourcePlugin? {
        var removed: InstalledSourcePlugin? = null
        storageFor(pluginId).updateData { current ->
            current.copy(
                plugins = current.plugins.filterNot { plugin ->
                    if (plugin.id == pluginId) {
                        removed = plugin
                        true
                    } else {
                        false
                    }
                },
            )
        }
        return removed
    }
}
