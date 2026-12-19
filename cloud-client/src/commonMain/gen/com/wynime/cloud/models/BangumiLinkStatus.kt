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

data class BangumiLinkStatus (

    @SerialName(value = "bangumiLinked") @Required val bangumiLinked: kotlin.Boolean,

    @SerialName(value = "ok") val ok: kotlin.Boolean? = null,

    @SerialName(value = "bangumiUserKey") val bangumiUserKey: kotlin.String? = null,

    @SerialName(value = "linkedAtMillis") val linkedAtMillis: kotlin.Long? = null,

    @SerialName(value = "legacyDataAdopted") val legacyDataAdopted: kotlin.Boolean? = null

) {

}

