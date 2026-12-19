@file:Suppress(
    "ArrayInDataClass",
    "EnumEntryName",
    "RemoveRedundantQualifierName",
    "UnusedImport"
)

package com.wynime.cloud.models

import com.wynime.cloud.models.AccountDevice

import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.encoding.*

@Serializable

data class AccountDevices (

    @SerialName(value = "devices") @Required val devices: kotlin.collections.List<AccountDevice>

) {

}

