package fixture.sourceplugin

import com.wynime.source.plugin.api.ResolvedMedia
import com.wynime.source.plugin.api.ResolvedMediaFormat
import com.wynime.source.plugin.api.SourceConnectionState
import com.wynime.source.plugin.api.SourceConnectionStatus
import com.wynime.source.plugin.api.SourcePlugin
import com.wynime.source.plugin.api.SourcePluginContext
import com.wynime.source.plugin.api.SourcePluginEntryPoint
import com.wynime.source.plugin.api.SourcePluginMetadata
import com.wynime.source.plugin.api.SourcePluginPlatform
import com.wynime.source.plugin.api.SourceResolveRequest
import com.wynime.source.plugin.api.SourceSearchRequest
import com.wynime.source.plugin.api.SourceSubject
import com.wynime.source.plugin.api.SourceSubjectDetails

class LoaderFixtureEntryPoint : SourcePluginEntryPoint {
    override fun create(context: SourcePluginContext): SourcePlugin = LoaderFixturePlugin(context)
}

private class LoaderFixturePlugin(
    private val context: SourcePluginContext,
) : SourcePlugin {
    override val metadata = SourcePluginMetadata(
        id = "fixture",
        displayName = "Fixture plugin",
        version = "1.0.0",
        website = "https://fixture.invalid",
        pluginApiVersion = 3,
        minHostVersion = "0",
        supportedPlatforms = setOf(SourcePluginPlatform.DESKTOP),
    )

    override suspend fun checkConnection(): SourceConnectionStatus =
        SourceConnectionStatus(SourceConnectionState.CONNECTED)

    override suspend fun search(request: SourceSearchRequest): List<SourceSubject> = emptyList()

    override suspend fun getSubject(subjectId: String): SourceSubjectDetails =
        error("Subject lookup is not used by the loader fixture")

    override suspend fun resolve(request: SourceResolveRequest): ResolvedMedia = ResolvedMedia(
        stableIdentity = context.pluginId,
        url = "https://fixture.invalid/video.mp4",
        format = ResolvedMediaFormat.MP4,
    )

    override fun close() = Unit
}
