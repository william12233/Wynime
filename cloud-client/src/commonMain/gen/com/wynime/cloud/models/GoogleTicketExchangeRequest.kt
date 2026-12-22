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

data class GoogleTicketExchangeRequest (

    @SerialName(value = "state") @Required val state: kotlin.String,

    @SerialName(value = "deviceId") @Required val deviceId: kotlin.String,

    @SerialName(value = "deviceName") val deviceName: kotlin.String? = null,

    @SerialName(value = "codeVerifier") val codeVerifier: kotlin.String? = null

) {

}

