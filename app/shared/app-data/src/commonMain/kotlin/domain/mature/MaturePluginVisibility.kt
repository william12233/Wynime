package com.wynime.app.domain.mature

import com.wynime.app.domain.sourceplugin.SourcePluginIndexEntry
import com.wynime.app.domain.sourceplugin.SourcePluginRuntimeState
import com.wynime.app.mode.AppMode

/**
 * 插件依模式可見性：mature 插件只在成熟模式出現，一般插件只在一般模式出現。
 * 插件商店列表與來源註冊都以此過濾，未切換模式前 mature 插件完全不可見。
 */
fun isPluginVisibleInMode(mature: Boolean, mode: AppMode): Boolean =
    mature == mode.isMature

fun filterPluginsForMode(
    entries: List<SourcePluginIndexEntry>,
    mode: AppMode,
): List<SourcePluginIndexEntry> = entries.filter { isPluginVisibleInMode(it.mature, mode) }

/** 快取依模式可見性，與插件同一規則：只列當前模式的項目。 */
fun isCacheVisibleInMode(mature: Boolean, mode: AppMode): Boolean =
    mature == mode.isMature

fun filterInstalledPluginsForMode(
    states: List<SourcePluginRuntimeState>,
    mode: AppMode,
): List<SourcePluginRuntimeState> =
    states.filter { isPluginVisibleInMode(it.installed.manifest.mature, mode) }
