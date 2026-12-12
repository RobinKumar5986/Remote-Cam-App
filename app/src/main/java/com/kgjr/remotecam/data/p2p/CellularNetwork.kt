package com.kgjr.remotecam.data.p2p

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

// Asks Android for the mobile-data network even while WiFi is connected, so a socket bound to it
// behaves exactly like a phone that is away from home.
class CellularNetwork(context: Context) {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    suspend fun acquire(timeoutMs: Long = 6_000): Network? {
        release()
        val manager = connectivity ?: return null
        val result = CompletableDeferred<Network>()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                result.complete(network)
            }
        }
        callback = cb
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching { manager.requestNetwork(request, cb) }.onFailure { return null }
        return withTimeoutOrNull(timeoutMs) { result.await() }
    }

    fun release() {
        callback?.let { cb -> runCatching { connectivity?.unregisterNetworkCallback(cb) } }
        callback = null
    }
}
