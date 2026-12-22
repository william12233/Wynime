package com.wynime.app.domain.sourceplugin

import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSubjectRef
import com.wynime.app.domain.mature.SourceDownload
import com.wynime.app.domain.mature.SourceDownloadStore
import com.wynime.source.plugin.api.SourcePluginPlatform
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PreviewCatalogTest {
    @Test
    fun supportedVersionsAndMaturity() {
        val manifest = PreviewCatalog.manifest
        assertTrue(PreviewCatalog.entry.mature && manifest.mature && manifest.toMetadata().mature)
        assertEquals(4, manifest.pluginApiVersion)
        for (version in 2..5) {
            assertEquals(version in 3..4, SourcePluginCompatibilityResolver.resolve(
                manifest.copy(pluginApiVersion = version), SourcePluginPlatform.ANDROID, "3.0.4",
            ).compatible)
        }
        val android = manifest.artifacts.getValue(SourcePluginPlatform.ANDROID)
        assertTrue(android.sha256.matches(Regex("[a-f0-9]{64}")) && android.sha256.any { it != '0' })
    }

    @Test
    fun downloadIdentitySurvivesSerializationAndSeparatesChannels() {
        val item = SourceDownload(MatureSubjectCard(MatureSubjectRef("demo", "42"), "title"), "a", "1", "ep")
        val store = SourceDownloadStore(items = listOf(item))
        val restored = Json.decodeFromString<SourceDownloadStore>(Json.encodeToString(SourceDownloadStore.serializer(), store))
        assertEquals(item.id, restored.items.single().id)
        assertEquals(item.id, item.copy(name = "renamed").id)
        assertNotEquals(item.id, item.copy(channel = "b").id)
        assertNotEquals(item.id, item.copy(episode = "2").id)
        assertNotEquals(item.id, item.copy(card = item.card.copy(ref = MatureSubjectRef("other", "42"))).id)
    }
}
