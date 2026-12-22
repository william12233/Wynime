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

data class BangumiLinkStartRequest (

    @SerialName(value = "state") @Required val state: kotlin.String,

    @SerialName(value = "redirectUri") val redirectUri: kotlin.String? = null,

    @SerialName(value = "codeChallenge") val codeChallenge: kotlin.String? = null,

    @SerialName(value = "codeChallengeMethod") val codeChallengeMethod: BangumiLinkStartRequest.CodeChallengeMethod? = null

) {

    @Serializable
    enum class CodeChallengeMethod(val value: kotlin.String) {
        @SerialName(value = "S256") S256("S256");
    }

}

