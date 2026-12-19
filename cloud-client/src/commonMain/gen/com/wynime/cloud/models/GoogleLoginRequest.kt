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

data class GoogleLoginRequest (

    @SerialName(value = "deviceId") @Required val deviceId: kotlin.String,

    @SerialName(value = "idToken") val idToken: kotlin.String? = null,

    @SerialName(value = "authorizationCode") val authorizationCode: kotlin.String? = null,

    @SerialName(value = "redirectUri") val redirectUri: kotlin.String? = null,

    @SerialName(value = "deviceName") val deviceName: kotlin.String? = null

) {

}

