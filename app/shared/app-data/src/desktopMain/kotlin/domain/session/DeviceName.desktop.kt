package com.wynime.app.domain.session

import java.net.InetAddress

internal actual fun currentDeviceDisplayName(): String {
    val fromEnvironment = System.getenv("COMPUTERNAME")?.trim().orEmpty()
    if (fromEnvironment.isNotEmpty()) return fromEnvironment
    val hostName = runCatching { InetAddress.getLocalHost().hostName?.trim().orEmpty() }
        .getOrDefault("")
    return hostName.ifEmpty { "Windows" }
}
