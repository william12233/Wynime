package com.wynime.utils.logging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class LogSanitizerTest {
    @Test
    fun `url query strings are masked`() {
        assertEquals(
            "GET https://example.com/play?*** failed",
            sanitizeLogMessage("GET https://example.com/play?token=abc&exp=1 failed"),
        )
        assertEquals(
            "wynime://bangumi-oauth-callback?***",
            sanitizeLogMessage("wynime://bangumi-oauth-callback?state=s&ticket=t"),
        )
    }

    @Test
    fun `authorization and cookie values are masked`() {
        assertEquals(
            "Authorization: ***",
            sanitizeLogMessage("Authorization: Bearer abc.def"),
        )
        assertEquals(
            "Cookie: ***",
            sanitizeLogMessage("Cookie: session=abc; theme=dark"),
        )
        assertEquals(
            "header Bearer *** end",
            sanitizeLogMessage("header Bearer abc.def-ghi end"),
        )
    }

    @Test
    fun `token values are masked`() {
        val sanitized = sanitizeLogMessage(
            """{"access_token": "abc", "refresh_token=def"} token=ghi ticket: jkl""",
        )
        assertFalse(sanitized.contains("abc"))
        assertFalse(sanitized.contains("def"))
        assertFalse(sanitized.contains("ghi"))
        assertFalse(sanitized.contains("jkl"))
    }

    @Test
    fun `ordinary messages are unchanged and masking is idempotent`() {
        assertEquals("playback started", sanitizeLogMessage("playback started"))
        val once = sanitizeLogMessage("https://example.com/a?token=abc")
        assertEquals(once, sanitizeLogMessage(once))
        assertEquals("", sanitizeLogMessage(null))
    }
}
