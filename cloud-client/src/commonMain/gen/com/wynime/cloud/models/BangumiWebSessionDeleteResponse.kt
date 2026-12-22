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

data class BangumiWebSessionDeleteResponse (

    @SerialName(value = "ok") @Required val ok: kotlin.Boolean,

    @SerialName(value = "deleted") @Required val deleted: kotlin.Boolean,

    @SerialName(value = "pausedJobs") @Required val pausedJobs: kotlin.Int

) {

}

