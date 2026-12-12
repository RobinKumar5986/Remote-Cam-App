package com.kgjr.remotecam.core.model

import org.json.JSONObject

// A camera this phone has paired with over Bluetooth. Holds everything needed to reach it from anywhere.
data class SavedCamera(
    val id: String,
    val bleAddress: String?,
    val host: String,
    val port: Int,
    val user: String,
    val pass: String,
    val key: String,
    val savedAt: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("ble", bleAddress ?: "").put("host", host).put("port", port)
        .put("user", user).put("pass", pass).put("key", key).put("savedAt", savedAt)

    companion object {
        fun fromJson(o: JSONObject): SavedCamera? = runCatching {
            SavedCamera(
                id = o.getString("id"),
                bleAddress = o.optString("ble").ifBlank { null },
                host = o.getString("host"),
                port = o.optInt("port", 8883),
                user = o.getString("user"),
                pass = o.getString("pass"),
                key = o.getString("key"),
                savedAt = o.optLong("savedAt"),
            )
        }.getOrNull()
    }
}

sealed interface CameraProfile {
    data class Ready(val camera: SavedCamera) : CameraProfile
    data object WindowClosed : CameraProfile
    data object NoCloud : CameraProfile
    data object Invalid : CameraProfile

    companion object {
        fun parse(json: String?, bleAddress: String): CameraProfile {
            val o = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return Invalid
            when (o.optString("err")) {
                "closed" -> return WindowClosed
                "no_cloud" -> return NoCloud
            }
            val camera = runCatching {
                SavedCamera(
                    id = o.getString("id"),
                    bleAddress = bleAddress,
                    host = o.getString("host"),
                    port = o.optInt("port", 8883),
                    user = o.getString("user"),
                    pass = o.getString("pass"),
                    key = o.getString("key"),
                    savedAt = System.currentTimeMillis(),
                )
            }.getOrNull() ?: return Invalid
            return if (camera.key.length == 32 && camera.host.isNotBlank()) Ready(camera) else Invalid
        }
    }
}
