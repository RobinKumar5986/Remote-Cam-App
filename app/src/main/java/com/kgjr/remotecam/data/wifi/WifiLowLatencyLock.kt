package com.kgjr.remotecam.data.wifi

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log

// Phones put WiFi into power save between bursts, which delays every TCP round trip to the next beacon.
// Holding this lock while video is on keeps the phone's radio awake.
class WifiLowLatencyLock(context: Context) {

    private val lock: WifiManager.WifiLock? =
        context.applicationContext.getSystemService(WifiManager::class.java)?.let { wifi ->
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifi.createWifiLock(mode, "RemoteCam:stream").apply { setReferenceCounted(false) }
        }

    fun setHeld(held: Boolean) {
        val l = lock ?: return
        if (held == l.isHeld) return
        if (held) l.acquire() else l.release()
        Log.d("RemoteCam/Stream", "wifi low-latency lock ${if (held) "acquired" else "released"}")
    }
}
