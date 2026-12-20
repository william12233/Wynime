package com.wynime.app.ui.mature

import com.wynime.app.domain.mature.MatureChannel
import com.wynime.app.domain.mature.MatureEpisode
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSubjectRef
import com.wynime.app.domain.mature.SourceDownload
import com.wynime.app.domain.mature.SourceTransfer
import com.wynime.datasources.api.EpisodeSort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class SourceSubjectDownloadsTest {
    private val card = MatureSubjectCard(MatureSubjectRef("demo", "subject"), "Example")
    private val channel = MatureChannel(
        "main", "Main", listOf(MatureEpisode("01a", "First"), MatureEpisode("01b", "Second")),
    )

    @Test
    fun filtersByPluginSubjectAndChannelAndKeepsOriginalTransferIdentity() {
        val original = SourceDownload(card, channel.id, "01b", "Second")
        val sameEpisodeOnAnotherChannel = original.copy(channel = "alternate")
        val sameEpisodeFromAnotherPlugin = original.copy(card = card.copy(ref = MatureSubjectRef("other", "subject")))
        val transfers = listOf(original, sameEpisodeOnAnotherChannel, sameEpisodeFromAnotherPlugin)
            .map { SourceTransfer(it, null, false) }

        val visible = sourceSubjectTransfers(transfers, card, channel)
        assertEquals(listOf(original), visible.map { it.item })
        assertNotEquals(original.id, sameEpisodeOnAnotherChannel.id)
        val row = visible.single().toSourceDownloadItem(0, 1, EpisodeSort(2))
        assertEquals(original.id.value, row.id)
        assertEquals(1, row.episodeId)
        assertEquals("Second", row.displayName)
    }

    @Test
    fun reservesDistinctPositionsForOpaqueIdsAndPreviouslyDownloadedEpisodes() {
        val older = SourceTransfer(SourceDownload(card, channel.id, "bonus", "Bonus"), null, false)
        val current = SourceTransfer(SourceDownload(card, channel.id, "01a", "First"), null, false)
        assertEquals(mapOf("01a" to 0, "01b" to 1, "bonus" to 2), sourceSubjectPositions(channel, listOf(older, current)))
    }
}
