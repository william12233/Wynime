package com.wynime.app.domain.foundation

import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.sse.SSE

val SseFeature = ScopedHttpClientFeatureKey<Boolean>("SSE")

data object SseFeatureHandler : ScopedHttpClientFeatureHandler<Boolean>(SseFeature) {
    override fun applyToConfig(config: HttpClientConfig<*>, value: Boolean) {
        if (!value) return
        config.install(SSE)
        // Long-lived stream: the general client's 60s request / 30s socket
        // timeout would kill an idle-but-healthy SSE connection.
        config.install(HttpTimeout) {
            requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
            socketTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
        }
    }
}
