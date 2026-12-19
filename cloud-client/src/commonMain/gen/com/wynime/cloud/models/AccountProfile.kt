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

data class AccountProfile (

    @SerialName(value = "accountId") @Required val accountId: kotlin.String,

    @SerialName(value = "createdAtMillis") @Required val createdAtMillis: kotlin.Long,

    @SerialName(value = "bangumiLinked") @Required val bangumiLinked: kotlin.Boolean,

    @SerialName(value = "email") val email: kotlin.String? = null,

    @SerialName(value = "bangumiUserKey") val bangumiUserKey: kotlin.String? = null,

    @SerialName(value = "displayName") val displayName: kotlin.String? = null,

    @SerialName(value = "avatarUrl") val avatarUrl: kotlin.String? = null

) {

}

