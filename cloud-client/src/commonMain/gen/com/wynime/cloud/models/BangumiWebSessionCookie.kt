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

data class BangumiWebSessionCookie (

    @SerialName(value = "name") @Required val name: kotlin.String,

    @SerialName(value = "value") @Required val `value`: kotlin.String

) {

}

