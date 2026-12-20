package com.wynime.app.ui.user

import com.wynime.app.data.repository.user.TokenSave
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WynimeProfileTest {
    @Test
    fun linkingAndUnlinkingDoesNotChangeWynimeIdentity() {
        val account = TokenSave.AccountSave(
            accountId = "user", email = "user@example.invalid", displayName = "Tester",
            accessToken = "access", refreshToken = "refresh", deviceId = "phone",
            accessExpiresAtMillis = 1000, refreshExpiresAtMillis = 2000,
        )
        for (linked in listOf(false, true, false)) {
            val state = account.copy(bangumiLinked = linked).toWynimeProfile()
            assertEquals(true, state.isSessionValid)
            assertEquals(linked, state.bangumiConnected)
            assertEquals("Tester", state.wynimeName)
        }
        assertEquals(account.email, account.copy(displayName = " ").toWynimeProfile().wynimeName)
        val loggedOut = null.toWynimeProfile()
        assertEquals(false, loggedOut.isSessionValid)
        assertNull(loggedOut.wynimeName)
    }
}
