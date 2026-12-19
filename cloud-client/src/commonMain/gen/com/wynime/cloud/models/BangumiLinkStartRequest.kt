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

data class BangumiLinkStartRequest (

    @SerialName(value = "state") @Required val state: kotlin.String,

    @SerialName(value = "redirectUri") val redirectUri: kotlin.String? = null

) {

}

