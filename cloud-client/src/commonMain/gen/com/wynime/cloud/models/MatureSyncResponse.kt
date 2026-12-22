@file:Suppress(
    "ArrayInDataClass",
    "EnumEntryName",
    "RemoveRedundantQualifierName",
    "UnusedImport"
)

package com.wynime.cloud.models

import com.wynime.cloud.models.MatureSyncAccepted
import com.wynime.cloud.models.MatureSyncRecord

import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.encoding.*

@Serializable

data class MatureSyncResponse (

    @SerialName(value = "cursor") @Required val cursor: kotlin.Long,

    @SerialName(value = "records") @Required val records: kotlin.collections.List<MatureSyncRecord>,

    @SerialName(value = "accepted") @Required val accepted: kotlin.collections.List<MatureSyncAccepted>

) {

}

