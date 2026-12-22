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

data class RemovalJob (

    @SerialName(value = "jobId") @Required val jobId: kotlin.String,

    @SerialName(value = "subjectId") @Required val subjectId: kotlin.Int,

    @SerialName(value = "mutationId") @Required val mutationId: kotlin.String?,

    @SerialName(value = "status") @Required val status: RemovalJob.Status,

    @SerialName(value = "attempts") @Required val attempts: kotlin.Int,

    @SerialName(value = "nextAttemptAtMillis") @Required val nextAttemptAtMillis: kotlin.Long,

    @SerialName(value = "createdAtMillis") @Required val createdAtMillis: kotlin.Long,

    @SerialName(value = "updatedAtMillis") @Required val updatedAtMillis: kotlin.Long,

    @SerialName(value = "lastError") @Required val lastError: kotlin.String?,

    @SerialName(value = "confirmedAtMillis") @Required val confirmedAtMillis: kotlin.Long?,

    @SerialName(value = "webUrl") @Required val webUrl: kotlin.String

) {

    @Serializable
    enum class Status(val value: kotlin.String) {
        @SerialName(value = "queued") queued("queued"),
        @SerialName(value = "running") running("running"),
        @SerialName(value = "awaiting_auth") awaiting_auth("awaiting_auth"),
        @SerialName(value = "failed") failed("failed"),
        @SerialName(value = "confirmed") confirmed("confirmed"),
        @SerialName(value = "cancelled") cancelled("cancelled");
    }

}

