package com.wynime.app.domain.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GoogleAccountConfigTest {
    private val redirect = GoogleAccountConfig.redirectUri

    @Test
    fun acceptsOnlyTheCurrentAuthorization() {
        fun parse(query: String) = GoogleAccountConfig.parseBrowserCallback("$redirect?$query", "active")
        assertEquals("4/token", parse("state=active&code=4%2Ftoken")?.ticket)
        assertEquals("denied", parse("state=active&error=access_denied")?.error)
        assertNull(parse("state=expired&code=old"))
        assertNull(parse("state=active&state=expired&code=old"))
        assertNull(parse("state=active&code=a&ticket=b"))
        assertNull(parse("state=active&code="))
        assertNull(GoogleAccountConfig.parseBrowserCallback("https://example.org/?state=active&code=x", "active"))
    }
}
