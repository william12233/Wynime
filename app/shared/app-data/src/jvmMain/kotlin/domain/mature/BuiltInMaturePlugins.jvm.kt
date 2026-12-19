package com.wynime.app.domain.mature

import com.wynime.app.domain.sourceplugin.SourcePluginContextFactory
import com.wynime.source.plugin.api.SourcePlugin
import tw.wynime.sources.huangguo.HuangguoEntryPoint

actual fun createBuiltInMaturePlugins(
    contextFactory: SourcePluginContextFactory,
): List<SourcePlugin> = listOf(
    HuangguoEntryPoint().create(contextFactory.create("huangguo")),
)
