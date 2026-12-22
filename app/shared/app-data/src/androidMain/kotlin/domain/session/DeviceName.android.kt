package com.wynime.app.domain.session

import android.os.Build

internal actual fun currentDeviceDisplayName(): String {
    val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
    val model = Build.MODEL?.trim().orEmpty()
    return when {
        model.isEmpty() -> manufacturer.ifEmpty { "Android" }
        manufacturer.isEmpty() || model.startsWith(manufacturer, ignoreCase = true) -> model
        else -> "$manufacturer $model"
    }
}
