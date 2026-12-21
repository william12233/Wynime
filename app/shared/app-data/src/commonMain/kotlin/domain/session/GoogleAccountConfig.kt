package com.wynime.app.domain.session

import com.wynime.app.data.network.WynimeCloudClient
import com.wynime.app.domain.session.auth.OAuthCallbackRegistry
import io.ktor.http.Url

/**
 * Google OAuth client configuration for Wynime account sign-in.
 *
 * [clientId] is filled in once the Google Cloud project is set up; the same
 * client ID must be configured on the backend (GOOGLE_CLIENT_ID) together
 * with its secret. [redirectUri] must be registered as an authorized
 * redirect URI for that client.
 */
object GoogleAccountConfig {
    var clientId: String = ""
        private set
    val redirectUri get() = "https://${WynimeCloudClient.brokerHost}/app/oauth-complete"

    private var useBroker = false

    fun configureProduction() {
        check(!WynimeCloudClient.staging)
        useBroker = true
    }

    fun configurePreview(id: String) {
        useBroker = true
        WynimeCloudClient.useStaging()
        clientId = id
    }

    val isConfigured: Boolean get() = clientId.isNotBlank() || useBroker

    fun parseBrowserCallback(input: String, state: String): OAuthCallbackRegistry.Callback? {
        val link = input.trim()
        if (link.substringBefore('?') != redirectUri || '#' in link || state.isBlank()) return null
        val query = runCatching { Url(link).parameters }.getOrNull() ?: return null
        if (query.getAll("state") != listOf(state)) return null
        if ("error" in query.names()) return OAuthCallbackRegistry.Callback(state, null, "denied")
        val result = query.getAll("code").orEmpty() + query.getAll("ticket").orEmpty()
        val code = result.singleOrNull()?.takeIf { it.isNotBlank() } ?: return null
        return OAuthCallbackRegistry.Callback(state, code, null)
    }

    fun authorizeUrl(state: String): String {
        if (useBroker && clientId.isBlank()) {
            return "https://${WynimeCloudClient.brokerHost}/api/v1/oauth/google/start?state=" +
                encodeQueryComponent(state)
        }
        val params = listOf(
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to "openid email profile",
            "state" to state,
            "prompt" to "select_account",
        ).joinToString("&") { (key, value) -> key + "=" + encodeQueryComponent(value) }
        return "https://accounts.google.com/o/oauth2/v2/auth?" + params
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
