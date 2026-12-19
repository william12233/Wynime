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

data class BangumiAccessToken (

    @SerialName(value = "bangumiAccessToken") @Required val bangumiAccessToken: kotlin.String,

    @SerialName(value = "expiresAtMillis") @Required val expiresAtMillis: kotlin.Long

) {

}

