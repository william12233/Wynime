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

data class MatureClearResponse (

    @SerialName(value = "ok") @Required val ok: kotlin.Boolean,

    @SerialName(value = "cleared") @Required val cleared: kotlin.Int

) {

}

