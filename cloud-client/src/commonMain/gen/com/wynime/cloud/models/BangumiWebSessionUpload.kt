@file:Suppress(
    "ArrayInDataClass",
    "EnumEntryName",
    "RemoveRedundantQualifierName",
    "UnusedImport"
)

package com.wynime.cloud.models

import com.wynime.cloud.models.BangumiWebSessionCookie

import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.encoding.*

@Serializable

data class BangumiWebSessionUpload (

    @SerialName(value = "cookies") @Required val cookies: kotlin.collections.List<BangumiWebSessionCookie>,

    @SerialName(value = "userAgent") val userAgent: kotlin.String? = null,

    @SerialName(value = "expiresAt") val expiresAt: kotlin.Long? = null

) {

}

