package com.wynime.app.domain.session

import kotlin.test.Test
import kotlin.test.assertTrue

class GoogleAccountConfigTest {
    @Test
    fun authorizeUrlStartsOnBrokerWithStateAndPkceChallenge() {
        val url = GoogleAccountConfig.authorizeUrl(
            state = "state-1234567890",
            codeChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
        )
        assertTrue(url.startsWith("https://"), url)
        assertTrue("/api/v1/oauth/google/start?" in url, url)
        assertTrue("state=state-1234567890" in url, url)
        assertTrue("code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM" in url, url)
        assertTrue("code_challenge_method=S256" in url, url)
    }
}
