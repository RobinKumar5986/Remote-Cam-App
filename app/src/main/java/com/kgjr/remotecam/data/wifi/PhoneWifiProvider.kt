package com.kgjr.remotecam.data.wifi

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

data class PhoneWifi(val ssid: String, val is5Ghz: Boolean)

class PhoneWifiProvider(private val context: Context) {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wifiManager = context.applicationContext.getSystemService(WifiManager::class.java)

    suspend fun current(): PhoneWifi? {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return null

        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            withTimeoutOrNull(1_500) { wifiInfoFromCallback() }
        } else {
            @Suppress("DEPRECATION")
            wifiManager?.connectionInfo
        }
        return info?.toPhoneWifi()
    }

    private suspend fun wifiInfoFromCallback(): WifiInfo? = callbackFlow<WifiInfo?> {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback(
            ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO
        ) {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(caps.transportInfo as? WifiInfo)
            }
        }
        connectivity?.registerNetworkCallback(request, callback)
        awaitClose { runCatching { connectivity?.unregisterNetworkCallback(callback) } }
    }.firstOrNull()

    private fun WifiInfo.toPhoneWifi(): PhoneWifi? {
        val name = ssid?.removeSurrounding("\"")
        if (name.isNullOrBlank() || name == "<unknown ssid>") {
            return null
        }
        return PhoneWifi(ssid = name, is5Ghz = frequency > 4900)
    }
}
