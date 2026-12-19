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

data class AccountTokens (

    @SerialName(value = "accessToken") @Required val accessToken: kotlin.String,

    @SerialName(value = "accessExpiresAtMillis") @Required val accessExpiresAtMillis: kotlin.Long,

    @SerialName(value = "refreshToken") @Required val refreshToken: kotlin.String,

    @SerialName(value = "refreshExpiresAtMillis") @Required val refreshExpiresAtMillis: kotlin.Long,

    @SerialName(value = "accountId") @Required val accountId: kotlin.String

) {

}

