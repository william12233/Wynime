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

data class BangumiWebSessionStatus (

    @SerialName(value = "authorized") @Required val authorized: kotlin.Boolean,

    @SerialName(value = "status") @Required val status: BangumiWebSessionStatus.Status,

    @SerialName(value = "cookieNames") @Required val cookieNames: kotlin.collections.List<kotlin.String>,

    @SerialName(value = "userAgent") @Required val userAgent: kotlin.String?,

    @SerialName(value = "expiresAtMillis") @Required val expiresAtMillis: kotlin.Long?,

    @SerialName(value = "lastVerifiedAtMillis") @Required val lastVerifiedAtMillis: kotlin.Long?,

    @SerialName(value = "updatedAtMillis") @Required val updatedAtMillis: kotlin.Long?,

    @SerialName(value = "resumedJobs") val resumedJobs: kotlin.Int? = null

) {

    @Serializable
    enum class Status(val value: kotlin.String) {
        @SerialName(value = "active") active("active"),
        @SerialName(value = "invalid") invalid("invalid"),
        @SerialName(value = "missing") missing("missing");
    }

}

