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

data class MatureSyncRecord (

    @SerialName(value = "kind") @Required val kind: MatureSyncRecord.Kind,

    @SerialName(value = "pluginId") @Required val pluginId: kotlin.String,

    @SerialName(value = "subjectId") @Required val subjectId: kotlin.String,

    @SerialName(value = "modifiedAt") @Required val modifiedAt: kotlin.Long,

    @SerialName(value = "deleted") @Required val deleted: kotlin.Boolean,

    @SerialName(value = "revision") @Required val revision: kotlin.Long,

    @SerialName(value = "payload") @Required val payload: MaturePayload?

) {

    @Serializable
    enum class Kind(val value: kotlin.String) {
        @SerialName(value = "favorite") favorite("favorite"),
        @SerialName(value = "history") history("history");
    }

}

