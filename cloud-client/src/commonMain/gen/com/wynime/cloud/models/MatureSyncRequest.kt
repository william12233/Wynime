@file:Suppress(
    "ArrayInDataClass",
    "EnumEntryName",
    "RemoveRedundantQualifierName",
    "UnusedImport"
)

package com.wynime.cloud.models

import com.wynime.cloud.models.MatureChange

import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.encoding.*

@Serializable

data class MatureSyncRequest (

    @SerialName(value = "deviceId") @Required val deviceId: kotlin.String,

    @SerialName(value = "cursor") @Required val cursor: kotlin.Long,

    @SerialName(value = "changes") @Required val changes: kotlin.collections.List<MatureChange>

) {

}

