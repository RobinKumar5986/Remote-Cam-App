package com.kgjr.remotecam.data.p2p

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.kgjr.remotecam.core.model.LatencyMode
import com.kgjr.remotecam.core.protocol.RemoteCamProtocol
import com.kgjr.remotecam.core.protocol.StreamSettings
import com.kgjr.remotecam.data.stream.LinkStats
import com.kgjr.remotecam.data.stream.StreamStatus
import com.kgjr.remotecam.data.stream.UdpFrameAssembler
import com.kgjr.remotecam.data.stream.VideoPipeline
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * Remote link over the internet. The phone learns its public address via STUN (optionally over mobile data),
 * the caller exchanges addresses with the camera (BLE now, MQTT later), then both sides punch a UDP hole
 * and run hello/start/stop plus video chunks on that one socket.
 */
class RemoteStreamClient(context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cellular = CellularNetwork(context)
    private val pipeline = VideoPipeline(TAG).also { it.start(scope) { "p2p" } }
    private val assembler = UdpFrameAssembler()

    private val _status = MutableStateFlow<StreamStatus>(StreamStatus.Idle)
    val status: StateFlow<StreamStatus> = _status.asStateFlow()

    private val _phase = MutableStateFlow("")
    val phase: StateFlow<String> = _phase.asStateFlow()

    private val _localEndpoint = MutableStateFlow<PublicEndpoint?>(null)
    val localEndpoint: StateFlow<PublicEndpoint?> = _localEndpoint.asStateFlow()

    val frame: StateFlow<Bitmap?> = pipeline.frame
    val stats: StateFlow<LinkStats> = pipeline.stats

    fun setLatency(mode: LatencyMode) {
        pipeline.latency = mode
    }

    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var peer: InetSocketAddress? = null
    @Volatile private var token = ""
    @Volatile private var punched = false
    @Volatile private var welcomed = false
    @Volatile private var streaming = false
    @Volatile private var wantStreaming = false
    @Volatile private var settings = StreamSettings()
    @Volatile private var lastRxAt = 0L
    @Volatile private var lastCamera = "camera"
    private var session: Job? = null

    val isActive: Boolean
        get() = _status.value !is StreamStatus.Idle

    suspend fun prepare(useMobileData: Boolean): PublicEndpoint? = withContext(Dispatchers.IO) {
        close("new remote session")
        _status.value = StreamStatus.Connecting
        val s = DatagramSocket(0).apply { receiveBufferSize = UDP_RECEIVE_BUFFER }
        var network = "this phone's internet"
        if (useMobileData) {
            _phase.value = "Switching to mobile data…"
            val cellularNetwork = cellular.acquire()
            if (cellularNetwork != null && runCatching { cellularNetwork.bindSocket(s) }.isSuccess) {
                network = "mobile data"
            } else {
                cellular.release()
                Log.d(TAG, "mobile data unavailable, using the default network")
            }
        }
        socket = s

        _phase.value = "Finding this phone's public address…"
        val endpoint = StunClient.discover(s)
        if (endpoint == null) {
            fail("Couldn't reach the STUN servers. Check the internet connection.")
            return@withContext null
        }
        _localEndpoint.value = endpoint
        _phase.value = "Phone is $endpoint (${endpoint.nat} NAT) over $network"
        Log.d(TAG, "local public endpoint $endpoint, nat ${endpoint.nat}, mobile=$useMobileData")
        endpoint
    }

    fun connect(host: String, port: Int, sessionToken: String, startWith: StreamSettings? = null) {
        val s = socket ?: return fail("Prepare the remote link first.")
        token = sessionToken
        peer = InetSocketAddress(InetAddress.getByName(host), port)
        startWith?.let { settings = it }
        wantStreaming = startWith != null
        punched = false
        welcomed = false
        streaming = false
        assembler.reset()
        lastRxAt = System.currentTimeMillis()
        _phase.value = "Punching through to $host:$port…"
        Log.d(TAG, "punching to $host:$port")

        session?.cancel()
        session = scope.launch {
            val reader = launch { receiveLoop(s) }
            try {
                driveSession()
            } finally {
                reader.cancel()
            }
        }
    }

    fun start(newSettings: StreamSettings) {
        settings = newSettings
        wantStreaming = true
        if (welcomed) scope.launch { sendControl(RemoteCamProtocol.Tcp.start(newSettings)) }
    }

    fun stop() {
        wantStreaming = false
        pipeline.clear()
        if (welcomed) scope.launch { sendControl(RemoteCamProtocol.Tcp.stop()) }
    }

    fun close(reason: String) {
        if (socket != null) Log.d(TAG, "close: $reason")
        if (welcomed) {
            runBlocking(Dispatchers.IO) { withTimeoutOrNull(BYE_TIMEOUT_MS) { sendControl(RemoteCamProtocol.Tcp.bye()) } }
        }
        session?.cancel()
        session = null
        runCatching { socket?.close() }
        socket = null
        peer = null
        punched = false
        welcomed = false
        streaming = false
        wantStreaming = false
        cellular.release()
        pipeline.clear()
        _localEndpoint.value = null
        _phase.value = ""
        _status.value = StreamStatus.Idle
    }

    fun release() {
        close("released")
        scope.cancel()
    }

    private suspend fun driveSession() {
        val startedAt = System.currentTimeMillis()
        var lastHelloAt = 0L
        var lastPingAt = 0L
        var lastStartAt = 0L
        while (scope.isActive) {
            val now = System.currentTimeMillis()
            when {
                !punched -> {
                    sendPunch()
                    if (now - startedAt > PUNCH_TIMEOUT_MS) {
                        fail("No packets got through. One side's NAT is probably blocking direct connections.")
                        return
                    }
                }
                !welcomed -> if (now - lastHelloAt > RESEND_MS) {
                    lastHelloAt = now
                    sendControl(RemoteCamProtocol.Tcp.hello(token))
                }
                else -> {
                    if (now - lastPingAt > RemoteCamProtocol.PING_INTERVAL_MS) {
                        lastPingAt = now
                        sendControl(RemoteCamProtocol.Tcp.ping())
                    }
                    if (wantStreaming && !streaming && now - lastStartAt > RESEND_MS) {
                        lastStartAt = now
                        sendControl(RemoteCamProtocol.Tcp.start(settings))
                    }
                }
            }
            if (punched && now - lastRxAt > IDLE_TIMEOUT_MS) {
                fail("The remote link went quiet. The connection was lost.")
                return
            }
            delay(TICK_MS)
        }
    }

    private fun receiveLoop(s: DatagramSocket) {
        s.soTimeout = 500
        val buffer = ByteArray(2048)
        val packet = DatagramPacket(buffer, buffer.size)
        while (!s.isClosed) {
            try {
                packet.length = buffer.size
                s.receive(packet)
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: Exception) {
                return
            }
            handlePacket(buffer, packet.length, packet.address, packet.port)
        }
    }

    private fun handlePacket(data: ByteArray, length: Int, address: InetAddress, port: Int) {
        if (length < 1) return
        when (data[0].toInt() and 0xFF) {
            RemoteCamProtocol.PACKET_PUNCH -> {
                if (String(data, 1, length - 1, Charsets.US_ASCII) != token) return
                lastRxAt = System.currentTimeMillis()
                val from = InetSocketAddress(address, port)
                if (from != peer) {
                    Log.d(TAG, "camera reached us from $address:$port")
                    peer = from
                }
                if (!punched) {
                    punched = true
                    _phase.value = "Hole punched. Authenticating…"
                    Log.d(TAG, "hole punched")
                }
            }
            RemoteCamProtocol.PACKET_CONTROL -> {
                if (!fromPeer(address, port)) return
                lastRxAt = System.currentTimeMillis()
                punched = true
                val message = runCatching { JSONObject(String(data, 1, length - 1, Charsets.UTF_8)) }.getOrNull() ?: return
                if (message.optString("t") !in QUIET_MESSAGES) Log.d(TAG, "control <- $message")
                handleControl(message)
            }
            RemoteCamProtocol.PACKET_UDP_CHUNK -> {
                if (!fromPeer(address, port)) return
                lastRxAt = System.currentTimeMillis()
                assembler.accept(data, length)?.let {
                    pipeline.submit(it.jpeg, 0, it.jpeg.size, it.captureMs, assembler.takeDropped(), it.recoveredChunks)
                }
            }
        }
    }

    private fun handleControl(message: JSONObject) {
        when (message.optString("t")) {
            "welcome" -> {
                if (!welcomed) Log.d(TAG, "remote session authenticated")
                welcomed = true
                lastCamera = message.optString("camera", "camera")
                if (!streaming) _status.value = StreamStatus.Ready(lastCamera)
                _phase.value = "Connected directly over the internet"
            }
            "started" -> {
                streaming = true
                assembler.reset()
                assembler.setFecGroup(message.optInt("fec", 0))
                _status.value = StreamStatus.Streaming(
                    message.optString("res", settings.resolution), message.optInt("fps", settings.fps), "p2p"
                )
            }
            "stopped" -> {
                streaming = false
                pipeline.clear()
                _status.value = StreamStatus.Ready(lastCamera)
            }
            "closed" -> {
                session?.cancel()
                fail(RemoteCamProtocol.closedReason(message))
            }
            "report" -> pipeline.onSenderReport(
                message.optDouble("fps", 0.0).toFloat(), message.optInt("send", 0), message.optInt("interval", 0)
            )
            "error" -> {
                val code = message.optString("code")
                Log.w(TAG, "camera error: $code")
                when (code) {
                    "auth" -> fail("Camera rejected the session token. Reconnect over Bluetooth.")
                    "busy" -> fail("The camera is already streaming to another phone.")
                }
            }
        }
    }

    private fun fromPeer(address: InetAddress, port: Int): Boolean {
        val p = peer ?: return false
        return p.address == address && p.port == port
    }

    private fun sendPunch() {
        val bytes = byteArrayOf(RemoteCamProtocol.PACKET_PUNCH.toByte()) + token.toByteArray(Charsets.US_ASCII)
        sendRaw(bytes)
    }

    private fun sendControl(message: JSONObject) {
        val json = message.toString().toByteArray(Charsets.UTF_8)
        sendRaw(byteArrayOf(RemoteCamProtocol.PACKET_CONTROL.toByte()) + json)
    }

    private fun sendRaw(bytes: ByteArray) {
        val s = socket ?: return
        val target = peer ?: return
        runCatching { s.send(DatagramPacket(bytes, bytes.size, target)) }
            .onFailure { Log.w(TAG, "send failed: ${it.message}") }
    }

    fun fail(message: String) {
        Log.w(TAG, "remote failed: $message")
        _phase.value = message
        _status.value = StreamStatus.Error(message)
        streaming = false
        pipeline.clear()
    }

    private companion object {
        val QUIET_MESSAGES = setOf("pong", "report")
        const val TAG = "RemoteCam/P2P"
        const val UDP_RECEIVE_BUFFER = 1024 * 1024
        const val TICK_MS = 200L
        const val RESEND_MS = 1_000L
        const val PUNCH_TIMEOUT_MS = 30_000L
        const val IDLE_TIMEOUT_MS = 12_000L
        const val BYE_TIMEOUT_MS = 200L
    }
}
