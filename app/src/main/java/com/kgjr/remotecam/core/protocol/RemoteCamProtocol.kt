package com.kgjr.remotecam.core.protocol

import org.json.JSONObject
import java.util.UUID

object RemoteCamProtocol {
    const val VERSION = 1
    const val DEVICE_NAME_PREFIX = "RemoteCam-"

    val SERVICE_UUID: UUID = UUID.fromString("7a1e0001-5c3a-4d2b-9f6e-2b8c4a9d1e01")
    val COMMAND_UUID: UUID = UUID.fromString("7a1e0002-5c3a-4d2b-9f6e-2b8c4a9d1e01")
    val STATE_UUID: UUID = UUID.fromString("7a1e0003-5c3a-4d2b-9f6e-2b8c4a9d1e01")
    val P2P_UUID: UUID = UUID.fromString("7a1e0004-5c3a-4d2b-9f6e-2b8c4a9d1e01")
    val PROFILE_UUID: UUID = UUID.fromString("7a1e0005-5c3a-4d2b-9f6e-2b8c4a9d1e01")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    const val BLE_MTU = 247

    const val PACKET_CONTROL = 0x01
    const val PACKET_FRAME = 0x02
    const val PACKET_UDP_CHUNK = 0x03
    const val PACKET_UDP_PARITY = 0x04
    const val PACKET_PUNCH = 0x10
    const val UDP_HEADER_BYTES = 17
    const val UDP_CHUNK_BYTES = 1400
    const val UDP_FALLBACK_TIMEOUT_MS = 3_000L
    const val FRAME_META_BYTES = 8
    const val MAX_PACKET_BYTES = 4 * 1024 * 1024

    const val PING_INTERVAL_MS = 3_000L

    fun closedReason(message: JSONObject): String = when (message.optString("reason")) {
        "heartbeat" -> "The camera closed the link: it didn't hear from this phone for ${message.optInt("after", 60)} s."
        else -> "The camera closed the link."
    }
    const val CONNECT_TIMEOUT_MS = 5_000
    const val READ_TIMEOUT_MS = 12_000

    object Ble {
        fun wifi(ssid: String, password: String): String =
            JSONObject().put("op", "wifi").put("ssid", ssid).put("pass", password).toString()

        fun forget(): String = JSONObject().put("op", "forget").toString()

        fun refresh(): String = JSONObject().put("op", "refresh").toString()

        fun p2p(ip: String, port: Int, replaces: String? = null): String =
            JSONObject().put("op", "p2p").put("ip", ip).put("port", port)
                .apply { if (!replaces.isNullOrBlank()) put("replaces", replaces) }.toString()

        fun p2pStop(): String = JSONObject().put("op", "p2p_stop").toString()

        fun cameraReset(): String = JSONObject().put("op", "camera_reset").toString()

        fun reboot(): String = JSONObject().put("op", "reboot").toString()

        fun unpair(): String = JSONObject().put("op", "unpair").toString()
    }

    object Tcp {
        fun hello(token: String): JSONObject =
            JSONObject().put("t", "hello").put("v", VERSION).put("token", token)

        fun start(settings: StreamSettings, udpPort: Int? = null): JSONObject =
            JSONObject().put("t", "start").put("res", settings.resolution)
                .put("fps", settings.fps).put("q", settings.quality).put("fec", settings.fec)
                .apply { if (udpPort != null) put("udp", udpPort) }

        fun stop(): JSONObject = JSONObject().put("t", "stop")

        fun ping(): JSONObject = JSONObject().put("t", "ping")

        fun bye(): JSONObject = JSONObject().put("t", "bye")
    }
}

data class StreamSettings(
    val resolution: String = "vga",
    val fps: Int = 15,
    val quality: Int = 15,
    val fec: Int = 0,
)
