package com.wynime.app.domain.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PkceTest {
    @Test
    fun challengeMatchesRfc7636Vector() {
        // RFC 7636 appendix B test vector.
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            Pkce.challengeFor("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun generatedPairUsesUrlSafeAlphabetAndMatchingChallenge() {
        val pair = Pkce.generate { size -> ByteArray(size) { it.toByte() } }
        assertEquals(43, pair.codeVerifier.length)
        assertTrue(pair.codeVerifier.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertEquals(Pkce.challengeFor(pair.codeVerifier), pair.codeChallenge)
        // The broker accepts challenges of 43..128 base64url characters.
        assertTrue(pair.codeChallenge.length in 43..128)
        assertTrue(pair.codeChallenge.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }
}
