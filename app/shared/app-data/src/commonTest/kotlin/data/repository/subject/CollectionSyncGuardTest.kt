package com.wynime.app.data.repository.subject

import com.wynime.app.data.models.subject.SelfRatingInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CollectionSyncGuardTest {
    @Test
    fun `rate only change against tombstone is resurrection and dropped`() {
        assertTrue(isRateOnlyAgainstTombstone(listOf("rate"), modifiedAt = 100, tombstoneAt = 100))
        assertTrue(isRateOnlyAgainstTombstone(listOf("rate", "tags"), modifiedAt = 90, tombstoneAt = 100))
        assertFalse(isRateOnlyAgainstTombstone(listOf("rate"), modifiedAt = 101, tombstoneAt = 100))
        assertFalse(
            isRateOnlyAgainstTombstone(
                listOf("collectionType", "rate"),
                modifiedAt = 90,
                tombstoneAt = 100,
            ),
        )
        assertFalse(isRateOnlyAgainstTombstone(listOf("rate"), modifiedAt = 90, tombstoneAt = null))
    }

    @Test
    fun `partial rating update keeps tags score and private`() {
        val current = SelfRatingInfo(
            score = 8,
            comment = "good",
            tags = listOf("sf", "classic"),
            isPrivate = true,
        )
        val merged = mergeRatingPartialUpdate(
            current = current,
            score = 9,
            comment = null,
            tags = null,
            isPrivate = null,
        )
        assertEquals(9, merged.score)
        assertEquals("good", merged.comment)
        assertEquals(listOf("sf", "classic"), merged.tags)
        assertEquals(true, merged.isPrivate)
    }

    @Test
    fun `explicit rating fields still overwrite`() {
        val current = SelfRatingInfo(8, "good", listOf("sf"), true)
        val merged = mergeRatingPartialUpdate(current, 0, "", emptyList(), false)
        assertEquals(SelfRatingInfo(0, "", emptyList(), false), merged)
    }
}
