package com.wynime.app.data.models.preference

import kotlinx.serialization.Serializable
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Stable per-install device identity used by Cloudflare sync.
 * Stored under the legacy "analyticsSettings" preference key so existing
 * installs keep their deviceId; unknown legacy fields are ignored on decode.
 */
@Serializable
data class DeviceIdentitySettings(
    val deviceId: String = Uuid.random().toString(),
) {
    companion object {
        @OptIn(ExperimentalUuidApi::class)
        fun default() = DeviceIdentitySettings()
    }
}
