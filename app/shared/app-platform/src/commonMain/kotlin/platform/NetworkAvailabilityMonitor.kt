package com.wynime.app.platform

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * 網路可用性監聽：離線寫入的佇列靠 false→true 轉換觸發補傳，
 * 不必等下一個前景/寫入觸發點。
 */
interface NetworkAvailabilityMonitor {
    val isAvailableFlow: Flow<Boolean>

    fun dispose()
}

object AlwaysAvailableNetworkMonitor : NetworkAvailabilityMonitor {
    override val isAvailableFlow: Flow<Boolean> = flowOf(true)

    override fun dispose() {
    }
}

expect fun createNetworkAvailabilityMonitor(context: ContextMP): NetworkAvailabilityMonitor
