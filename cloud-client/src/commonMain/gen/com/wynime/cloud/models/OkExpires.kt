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

data class OkExpires (

    @SerialName(value = "ok") @Required val ok: kotlin.Boolean,

    @SerialName(value = "expiresInSeconds") @Required val expiresInSeconds: kotlin.Long

) {

}

