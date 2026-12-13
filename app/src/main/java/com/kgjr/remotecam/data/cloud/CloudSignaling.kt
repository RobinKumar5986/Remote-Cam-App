package com.kgjr.remotecam.data.cloud

import android.util.Log
import com.kgjr.remotecam.core.model.DeviceState
import com.kgjr.remotecam.core.model.P2pInfo
import com.kgjr.remotecam.core.model.SavedCamera
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttException
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

sealed interface CloudLink {
    data object Off : CloudLink
    data object Connecting : CloudLink
    data object Online : CloudLink
    data class Failed(val reason: String) : CloudLink
}

// MQTT signaling with the login a camera handed over during Bluetooth pairing.
// Commands are signed with the camera's pairing key, so sharing one app login between phones is safe.
// Video never touches the broker.
class CloudSignaling {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _link = MutableStateFlow<CloudLink>(CloudLink.Off)
    val link: StateFlow<CloudLink> = _link.asStateFlow()

    private val _cameraOnline = MutableStateFlow<Boolean?>(null)
    val cameraOnline: StateFlow<Boolean?> = _cameraOnline.asStateFlow()

    private val _deviceState = MutableStateFlow<DeviceState?>(null)
    val deviceState: StateFlow<DeviceState?> = _deviceState.asStateFlow()

    private val _p2pInfo = MutableStateFlow<P2pInfo?>(null)
    val p2pInfo: StateFlow<P2pInfo?> = _p2pInfo.asStateFlow()

    @Volatile private var client: MqttAsyncClient? = null
    @Volatile private var camera: SavedCamera? = null
    @Volatile private var lastSeq = 0L
    private var session: Job? = null

    val watching: SavedCamera?
        get() = camera

    fun watch(target: SavedCamera) {
        if (target == camera && session?.isActive == true) return
        stop()
        camera = target
        _link.value = CloudLink.Connecting
        session = scope.launch { connectLoop(target) }
    }

    fun stop() {
        session?.cancel()
        session = null
        camera = null
        val c = client
        client = null
        if (c != null) scope.launch { shutdown(c) }
        _cameraOnline.value = null
        _deviceState.value = null
        _p2pInfo.value = null
        _link.value = CloudLink.Off
    }

    // Returns the sequence number the command was signed with, or null if it couldn't be sent.
    suspend fun send(command: String): Long? = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext null
        val target = camera ?: return@withContext null
        val nonce = _deviceState.value?.nonce?.takeIf { it.isNotBlank() } ?: return@withContext null
        if (!c.isConnected) return@withContext null

        val seq = maxOf(System.currentTimeMillis(), lastSeq + 1).also { lastSeq = it }
        val envelope = JSONObject()
            .put("cmd", command)
            .put("seq", seq.toString())
            .put("sig", hmacHex(target.key, "$nonce|$seq|$command"))
            .toString()
        runCatching {
            c.publish(topic(target.id, "cmd"), envelope.toByteArray(), 1, false).waitForCompletion(SEND_TIMEOUT_MS)
            seq
        }.getOrElse {
            Log.w(TAG, "send failed: ${it.message}")
            null
        }
    }

    // Same derivation as the camera: the P2P session password never crosses the broker.
    fun linkToken(seq: Long): String? {
        val target = camera ?: return null
        val nonce = _deviceState.value?.nonce ?: return null
        return hmacHex(target.key, "link|$nonce|$seq").take(LINK_TOKEN_CHARS)
    }

    fun release() {
        stop()
        scope.cancel()
    }

    private suspend fun connectLoop(target: SavedCamera) {
        while (scope.isActive && camera == target) {
            val c = MqttAsyncClient(
                "ssl://${target.host}:${target.port}",
                "${target.user}-${UUID.randomUUID().toString().take(8)}",
                MemoryPersistence(),
            )
            c.setCallback(callback(target))
            val options = MqttConnectOptions().apply {
                userName = target.user
                password = target.pass.toCharArray()
                isAutomaticReconnect = true
                isCleanSession = true
                connectionTimeout = CONNECT_TIMEOUT_S
                keepAliveInterval = KEEP_ALIVE_S
            }
            client = c
            try {
                c.connect(options).waitForCompletion(CONNECT_WAIT_MS)
                if (camera != target) shutdown(c)
                return
            } catch (e: MqttException) {
                if (client === c) client = null
                shutdown(c)
                val reason = describe(e)
                Log.w(TAG, "connect failed: $reason")
                _link.value = CloudLink.Failed(reason)
                if (isAuthError(e)) return
                delay(RETRY_MS)
                if (camera == target) _link.value = CloudLink.Connecting
            }
        }
    }

    private fun callback(target: SavedCamera) = object : MqttCallbackExtended {
        override fun connectComplete(reconnect: Boolean, serverURI: String) {
            if (camera != target) return
            runCatching {
                client?.subscribe(
                    arrayOf(topic(target.id, "online"), topic(target.id, "state"), topic(target.id, "p2p")),
                    intArrayOf(1, 1, 1),
                )
            }.onFailure { Log.w(TAG, "subscribe failed: ${it.message}") }
            _link.value = CloudLink.Online
            Log.d(TAG, "online, watching ${target.id} (reconnect=$reconnect)")
        }

        override fun connectionLost(cause: Throwable?) {
            if (camera != target) return
            Log.w(TAG, "connection lost: ${cause?.message}")
            _link.value = CloudLink.Connecting
        }

        override fun messageArrived(topic: String, message: MqttMessage) {
            if (camera != target) return
            val payload = String(message.payload)
            when (topic.substringAfterLast('/')) {
                "online" -> _cameraOnline.value = payload.trim() == "1"
                "state" -> DeviceState.parse(payload)?.let { _deviceState.value = it }
                "p2p" -> P2pInfo.parse(payload)?.let { _p2pInfo.value = it }
            }
            // A fresh (non-retained) state or address can only come from a camera that is connected right now,
            // so it overrides a stale "offline" Last Will the broker may still be holding.
            if (!message.isRetained && topic.substringAfterLast('/') != "online") _cameraOnline.value = true
        }

        override fun deliveryComplete(token: IMqttDeliveryToken?) = Unit
    }

    private fun shutdown(c: MqttAsyncClient) {
        runCatching { if (c.isConnected) c.disconnectForcibly(QUIESCE_MS, QUIESCE_MS) }
        runCatching { c.close() }
    }

    private fun isAuthError(e: MqttException) =
        e.reasonCode == MqttException.REASON_CODE_FAILED_AUTHENTICATION.toInt() ||
            e.reasonCode == MqttException.REASON_CODE_NOT_AUTHORIZED.toInt()

    private fun describe(e: MqttException): String = when {
        isAuthError(e) -> "The broker rejected this camera's app login. Pair again over Bluetooth."
        e.reasonCode == MqttException.REASON_CODE_CLIENT_TIMEOUT.toInt() ||
            e.reasonCode == MqttException.REASON_CODE_SERVER_CONNECT_ERROR.toInt() ->
            "Couldn't reach the broker. Check the internet connection."
        else -> e.cause?.message ?: e.message ?: "Broker connection failed"
    }

    private fun topic(id: String, leaf: String) = "$TOPIC_ROOT/$id/$leaf"

    private fun hmacHex(key: String, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val TAG = "RemoteCam/Cloud"
        const val TOPIC_ROOT = "remotecam"
        const val LINK_TOKEN_CHARS = 16
        const val CONNECT_TIMEOUT_S = 10
        const val KEEP_ALIVE_S = 30
        const val CONNECT_WAIT_MS = 15_000L
        const val SEND_TIMEOUT_MS = 5_000L
        const val RETRY_MS = 5_000L
        const val QUIESCE_MS = 300L
    }
}
