@file:Suppress(
    "ArrayInDataClass",
    "EnumEntryName",
    "RemoveRedundantQualifierName",
    "UnusedImport"
)

package com.wynime.cloud.models

import com.wynime.cloud.models.MaturePayload

import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.encoding.*

@Serializable

data class MatureChange (

    @SerialName(value = "mutationId") @Required val mutationId: kotlin.String,

    @SerialName(value = "kind") @Required val kind: MatureChange.Kind,

    @SerialName(value = "pluginId") @Required val pluginId: kotlin.String,

    @SerialName(value = "subjectId") @Required val subjectId: kotlin.String,

    @SerialName(value = "modifiedAt") @Required val modifiedAt: kotlin.Long,

    @SerialName(value = "deleted") @Required val deleted: kotlin.Boolean,

    @SerialName(value = "payload") val payload: MaturePayload? = null

) {

    @Serializable
    enum class Kind(val value: kotlin.String) {
        @SerialName(value = "favorite") favorite("favorite"),
        @SerialName(value = "history") history("history");
    }

}

