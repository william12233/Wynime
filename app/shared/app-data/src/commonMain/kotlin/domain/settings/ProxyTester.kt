package com.wynime.app.domain.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import com.wynime.app.domain.foundation.HttpClientProvider
import com.wynime.app.domain.foundation.get
import com.wynime.app.data.network.WynimeCloudClient
import com.wynime.datasources.bangumi.BangumiClientImpl
import com.wynime.utils.coroutines.flows.FlowRestarter
import com.wynime.utils.coroutines.flows.FlowRunning
import com.wynime.utils.coroutines.flows.restartable

class ProxyTester(
    clientProvider: HttpClientProvider,
    flowScope: CoroutineScope,
    cloudClient: WynimeCloudClient? = null,
    cloudSessionProvider: (suspend () -> String?)? = null,
    serviceIds: Set<String> = ServiceConnectionTesters.DefaultServiceIds,
) {
    private val proxyTestRunning = FlowRunning()
    private val proxyTestRestarter = FlowRestarter()

    private val connectionTester = clientProvider.configurationFlow.map {
        val client = clientProvider.get()

        ServiceConnectionTesters.createDefault(
            bangumiClient = BangumiClientImpl(client),
            cloudClient = cloudClient,
            cloudSessionProvider = cloudSessionProvider,
            serviceIds = serviceIds,
        )
    }
        .shareIn(
            flowScope,
            SharingStarted.WhileSubscribed(),
            replay = 1,
        )

    val testResult = connectionTester.flatMapLatest { it.results }

    val testRunning = proxyTestRunning.isRunning

    suspend fun testRunnerLoop() {
        connectionTester
            .restartable(restarter = proxyTestRestarter)
            .collectLatest { tester ->
                proxyTestRunning.withRunning { tester.testAll() }
            }
    }

    fun restartTest() {
        proxyTestRestarter.restart()
    }
}
