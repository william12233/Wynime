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

data class MatureCoverTransform (

    @SerialName(value = "kind") @Required val kind: kotlin.String,

    @SerialName(value = "keyBase64") val keyBase64: kotlin.String? = null,

    @SerialName(value = "ivBase64") val ivBase64: kotlin.String? = null

) {

}

