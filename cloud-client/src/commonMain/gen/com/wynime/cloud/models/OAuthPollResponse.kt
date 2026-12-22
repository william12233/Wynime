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

data class OAuthPollResponse (

    @SerialName(value = "status") val status: OAuthPollResponse.Status? = null,

    @SerialName(value = "ticket") val ticket: kotlin.String? = null,

    @SerialName(value = "error") val error: kotlin.String? = null

) {

    @Serializable
    enum class Status(val value: kotlin.String) {
        @SerialName(value = "pending") pending("pending"),
        @SerialName(value = "complete") complete("complete"),
        @SerialName(value = "error") error("error"),
        @SerialName(value = "missing") missing("missing"),
        @SerialName(value = "exchanged") exchanged("exchanged");
    }

}

