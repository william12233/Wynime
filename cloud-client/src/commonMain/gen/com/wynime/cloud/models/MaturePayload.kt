@file:Suppress(
    "ArrayInDataClass",
    "EnumEntryName",
    "RemoveRedundantQualifierName",
    "UnusedImport"
)

package com.wynime.cloud.models

import com.wynime.cloud.models.MatureCoverTransform

import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.encoding.*

@Serializable

data class MaturePayload (

    @SerialName(value = "title") @Required val title: kotlin.String,

    @SerialName(value = "coverUrl") val coverUrl: kotlin.String? = null,

    @SerialName(value = "coverTransform") val coverTransform: MatureCoverTransform? = null,

    @SerialName(value = "addedAt") val addedAt: kotlin.Long? = null,

    @SerialName(value = "episodeId") val episodeId: kotlin.String? = null,

    @SerialName(value = "episodeTitle") val episodeTitle: kotlin.String? = null,

    @SerialName(value = "positionMs") val positionMs: kotlin.Long? = null,

    @SerialName(value = "durationMs") val durationMs: kotlin.Long? = null

) {

}

