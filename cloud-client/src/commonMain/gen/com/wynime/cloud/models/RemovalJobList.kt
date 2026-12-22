@file:Suppress(
    "ArrayInDataClass",
    "EnumEntryName",
    "RemoveRedundantQualifierName",
    "UnusedImport"
)

package com.wynime.cloud.models

import com.wynime.cloud.models.RemovalJob

import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.encoding.*

@Serializable

data class RemovalJobList (

    @SerialName(value = "jobs") @Required val jobs: kotlin.collections.List<RemovalJob>

) {

}

