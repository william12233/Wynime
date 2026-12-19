@file:Suppress(
    "ArrayInDataClass",
    "EnumEntryName",
    "RemoveRedundantQualifierName",
    "UnusedImport"
)

package com.wynime.cloud.models

import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.encoding.*

@Serializable

data class AccountDevice (

    @SerialName(value = "deviceId") @Required val deviceId: kotlin.String,

    @SerialName(value = "createdAtMillis") @Required val createdAtMillis: kotlin.Long,

    @SerialName(value = "lastUsedAtMillis") @Required val lastUsedAtMillis: kotlin.Long,

    @SerialName(value = "expiresAtMillis") @Required val expiresAtMillis: kotlin.Long,

    @SerialName(value = "current") @Required val current: kotlin.Boolean,

    @SerialName(value = "deviceName") val deviceName: kotlin.String? = null

) {

}

