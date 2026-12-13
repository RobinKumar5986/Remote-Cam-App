package com.kgjr.remotecam.core.model

import org.json.JSONObject

enum class WifiStatus { Idle, Connecting, Connected, Failed }

data class DeviceState(
    val wifi: WifiStatus,
    val ssid: String,
    val ip: String,
    val port: Int,
    val token: String,
    val rssi: Int,
    val stream: String,
    val camera: String,
    val firmware: String,
    val cloud: String,
    val nonce: String,
    val pairingOpen: Boolean,
) {
    val isOnline: Boolean
        get() = wifi == WifiStatus.Connected

    val isReachable: Boolean
        get() = wifi == WifiStatus.Connected && ip.isNotBlank() && token.isNotBlank()

    val hasCamera: Boolean
        get() = camera != "none"

    companion object {
        fun parse(json: String): DeviceState? = runCatching {
            val o = JSONObject(json)
            DeviceState(
                wifi = when (o.optString("wifi")) {
                    "connecting" -> WifiStatus.Connecting
                    "connected" -> WifiStatus.Connected
                    "failed" -> WifiStatus.Failed
                    else -> WifiStatus.Idle
                },
                ssid = o.optString("ssid"),
                ip = o.optString("ip"),
                port = o.optInt("port", 5050),
                token = o.optString("token"),
                rssi = o.optInt("rssi"),
                stream = o.optString("stream", "idle"),
                camera = o.optString("camera", "none"),
                firmware = o.optString("fw"),
                cloud = o.optString("cloud", "off"),
                nonce = o.optString("nonce"),
                pairingOpen = o.optBoolean("pair"),
            )
        }.getOrNull()
    }
}

data class P2pInfo(val publicEndpoint: String, val nat: String, val state: String, val sessionId: String = "") {
    val host: String get() = publicEndpoint.substringBeforeLast(':', "")
    val port: Int get() = publicEndpoint.substringAfterLast(':', "").toIntOrNull() ?: 0
    val isKnown: Boolean get() = host.isNotBlank() && port > 0

    companion object {
        fun parse(json: String): P2pInfo? = runCatching {
            val o = JSONObject(json)
            P2pInfo(o.optString("pub"), o.optString("nat", "unknown"), o.optString("p2p", "idle"), o.optString("sid"))
        }.getOrNull()
    }
}

data class ScannedDevice(
    val address: String,
    val name: String,
    val rssi: Int,
)
