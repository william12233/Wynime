package com.wynime.app.platform

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import java.net.NetworkInterface

/**
 * 桌面沒有跨平台網路事件 API，以低頻檢查非 loopback 介面是否 up 代替；
 * 只在值變化時發射，補傳觸發語意與 Android 一致。
 */
private class DesktopNetworkAvailabilityMonitor : NetworkAvailabilityMonitor {
    override val isAvailableFlow: Flow<Boolean> = flow {
        while (true) {
            emit(currentAvailable())
            delay(10_000L)
        }
    }.distinctUntilChanged()

    private fun currentAvailable(): Boolean = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().any { iface ->
            iface.isUp && !iface.isLoopback && !iface.isVirtual
        }
    }.getOrDefault(true)

    override fun dispose() {
    }
}

actual fun createNetworkAvailabilityMonitor(context: Context): NetworkAvailabilityMonitor {
    return DesktopNetworkAvailabilityMonitor()
}
