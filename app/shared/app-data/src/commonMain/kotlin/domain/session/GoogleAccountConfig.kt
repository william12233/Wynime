package com.wynime.app.domain.session

import com.wynime.app.data.network.WynimeCloudClient

/**
 * Google sign-in configuration for the Wynime account.
 *
 * Sign-in always starts on the broker: the browser opens the broker start
 * route with the flow [state] and PKCE challenge, the broker exchanges the
 * Google authorization code and stores a one-time ticket, and the app
 * collects the session by polling. Production and staging differ only by
 * broker host (and therefore storage prefix).
 */
object GoogleAccountConfig {
    private var useBroker = false

    fun configureProduction() {
        check(!WynimeCloudClient.staging)
        useBroker = true
    }

    /** Staging broker for preview/debug builds; accounts and storage stay isolated. */
    fun configureStaging() {
        useBroker = true
        WynimeCloudClient.useStaging()
    }

    fun configurePreview() = configureStaging()

    val isConfigured: Boolean get() = useBroker

    val staging: Boolean get() = WynimeCloudClient.staging

    fun authorizeUrl(state: String, codeChallenge: String): String {
        val params = listOf(
            "state" to state,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to Pkce.METHOD,
        ).joinToString("&") { (key, value) -> key + "=" + encodeQueryComponent(value) }
        return "https://${WynimeCloudClient.brokerHost}/api/v1/oauth/google/start?$params"
    }

    private fun encodeQueryComponent(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val char = byte.toInt().toChar()
            if (char.isLetterOrDigit() || char in "-._~") {
                append(char)
            } else {
                append('%')
                append(byte.toInt().and(0xff).toString(16).uppercase().padStart(2, '0'))
            }
        }
    }
}
