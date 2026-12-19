package com.wynime.app.domain.mature

import com.wynime.app.domain.sourceplugin.SourcePluginContextFactory
import com.wynime.source.plugin.api.SourcePlugin

/** Mature sources built into the app, available without a plugin-store install. */
expect fun createBuiltInMaturePlugins(
    contextFactory: SourcePluginContextFactory,
): List<SourcePlugin>
