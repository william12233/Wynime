package com.wynime.app.platform

import android.annotation.SuppressLint
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

@SuppressLint("MissingPermission")
private class AndroidNetworkAvailabilityMonitor(
    context: Context,
) : NetworkAvailabilityMonitor {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val flow = MutableStateFlow(currentAvailable())
    override val isAvailableFlow: Flow<Boolean> get() = flow

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            flow.value = true
        }

        override fun onLost(network: Network) {
            flow.value = currentAvailable()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            flow.value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    init {
        runCatching {
            connectivityManager.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(),
                callback,
            )
        }
    }

    private fun currentAvailable(): Boolean {
        val active = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(active) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun dispose() {
        runCatching { connectivityManager.unregisterNetworkCallback(callback) }
    }
}

actual fun createNetworkAvailabilityMonitor(context: Context): NetworkAvailabilityMonitor {
    return AndroidNetworkAvailabilityMonitor(context)
}
