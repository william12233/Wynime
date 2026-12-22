package com.wynime.app.data.repository.subject

import kotlinx.coroutines.test.runTest
import com.wynime.app.data.persistent.createTestPreferencesDataStore
import kotlin.test.Test
import kotlin.test.assertEquals

class BangumiTrackingSyncSettingsTest {
    @Test
    fun accountBindingSurvivesSettingsStoreRecreation() = runTest {
        val dataStore = createTestPreferencesDataStore()
        val firstStore = BangumiTrackingSyncSettingsStore(dataStore)

        firstStore.bindTokenToAccount("token-family", "id:1060673")

        val recreatedStore = BangumiTrackingSyncSettingsStore(dataStore)
        assertEquals("id:1060673", recreatedStore.accountKeyForToken("token-family"))
    }

}
