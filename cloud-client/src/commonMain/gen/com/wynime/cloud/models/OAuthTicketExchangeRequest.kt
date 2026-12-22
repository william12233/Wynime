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

data class OAuthTicketExchangeRequest (

    @SerialName(value = "ticket") @Required val ticket: kotlin.String,

    @SerialName(value = "codeVerifier") val codeVerifier: kotlin.String? = null

) {

}

