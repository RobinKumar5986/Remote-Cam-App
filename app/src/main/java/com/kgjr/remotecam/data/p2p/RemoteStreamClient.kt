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
import java.security.MessageDigest

/**
 * Remote link over the internet. The phone learns its public address via STUN, the caller swaps addresses with
 * the camera (Bluetooth or the broker), then both sides punch a UDP hole and run hello/start/stop plus video
 * chunks on that one socket.
 *
 * Every way out (user close, camera "closed", errors, silence) goes through [teardown], which says goodbye to the
 * camera and closes the socket, so the camera never keeps streaming to a phone that has given up.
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

    // Short fingerprint of this phone's most recent link. The camera publishes the same fingerprint for its
    // current session, so the app can tell "my own leftover session" from "someone else is watching".
    private val _sessionId = MutableStateFlow<String?>(null)
    val sessionId: StateFlow<String?> = _sessionId.asStateFlow()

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
        _sessionId.value = sessionIdOf(sessionToken)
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
            launch { receiveLoop(s) }
            driveSession()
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
        teardown(reason)
        _localEndpoint.value = null
        _phase.value = ""
        _status.value = StreamStatus.Idle
    }

    fun fail(message: String) {
        Log.w(TAG, "remote failed: $message")
        teardown(message)
        _phase.value = message
        _status.value = StreamStatus.Error(message)
    }

    fun release() {
        close("released")
        scope.cancel()
    }

    private fun teardown(reason: String) {
        val s = socket
        val target = peer
        if (s != null) Log.d(TAG, "teardown: $reason")
        if (welcomed && s != null && target != null) sayBye(s, target)
        session?.cancel()
        session = null
        runCatching { s?.close() }
        socket = null
        peer = null
        punched = false
        welcomed = false
        streaming = false
        wantStreaming = false
        cellular.release()
        assembler.reset()
        pipeline.clear()
    }

    // UDP can lose a single packet, so say goodbye a few times. Never blocks the caller for long.
    private fun sayBye(s: DatagramSocket, target: InetSocketAddress) {
        val bye = controlBytes(RemoteCamProtocol.Tcp.bye())
        runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(BYE_TIMEOUT_MS) {
                repeat(BYE_COPIES) {
                    runCatching { s.send(DatagramPacket(bye, bye.size, target)) }
                    delay(BYE_GAP_MS)
                }
            }
        }
    }

    private suspend fun driveSession() {
        val startedAt = System.currentTimeMillis()
        var lastHelloAt = 0L
        var lastPingAt = 0L
        var lastStartAt = 0L
        var lastNudgeAt = 0L
        while (scope.isActive && socket != null) {
            val now = System.currentTimeMillis()
            val quietFor = now - lastRxAt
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
                    // A short silence is usually a congested router, not a dead link: re-open the hole and
                    // re-introduce ourselves instead of giving up.
                    if (quietFor > STALL_MS && now - lastNudgeAt > RESEND_MS) {
                        lastNudgeAt = now
                        _phase.value = "Link stalled for ${quietFor / 1000} s, nudging it…"
                        sendPunch()
                        sendControl(RemoteCamProtocol.Tcp.hello(token))
                    }
                }
            }
            if (punched && quietFor > IDLE_TIMEOUT_MS) {
                fail("Nothing arrived from the camera for ${IDLE_TIMEOUT_MS / 1000} s, so the link was closed. Press Start video to reconnect.")
                return
            }
            delay(TICK_MS)
        }
    }

    private fun receiveLoop(s: DatagramSocket) {
        s.soTimeout = 500
        val buffer = ByteArray(2048)
        val packet = DatagramPacket(buffer, buffer.size)
        while (!s.isClosed && socket === s) {
            try {
                packet.length = buffer.size
                s.receive(packet)
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: Exception) {
                return
            }
            if (socket !== s) return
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
            RemoteCamProtocol.PACKET_UDP_CHUNK, RemoteCamProtocol.PACKET_UDP_PARITY -> {
                if (!fromPeer(address, port)) return
                lastRxAt = System.currentTimeMillis()
                if (!wantStreaming) return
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
                _phase.value = "Connected directly over the internet"
            }
            "stopped" -> {
                streaming = false
                pipeline.clear()
                _status.value = StreamStatus.Ready(lastCamera)
            }
            "closed" -> {
                welcomed = false
                fail(RemoteCamProtocol.closedReason(message))
            }
            "report" -> pipeline.onSenderReport(
                message.optDouble("fps", 0.0).toFloat(), message.optInt("send", 0), message.optInt("interval", 0)
            )
            "error" -> {
                val code = message.optString("code")
                Log.w(TAG, "camera error: $code")
                when (code) {
                    "auth" -> fail("Camera rejected the session. Start video again to reconnect.")
                    "busy" -> fail("Someone else is watching this camera right now. You can watch when they stop.")
                }
            }
        }
    }

    private fun fromPeer(address: InetAddress, port: Int): Boolean {
        val p = peer ?: return false
        return p.address == address && p.port == port
    }

    private fun sendPunch() {
        sendRaw(byteArrayOf(RemoteCamProtocol.PACKET_PUNCH.toByte()) + token.toByteArray(Charsets.US_ASCII))
    }

    private fun sendControl(message: JSONObject) = sendRaw(controlBytes(message))

    private fun controlBytes(message: JSONObject): ByteArray =
        byteArrayOf(RemoteCamProtocol.PACKET_CONTROL.toByte()) + message.toString().toByteArray(Charsets.UTF_8)

    private fun sendRaw(bytes: ByteArray) {
        val s = socket ?: return
        val target = peer ?: return
        runCatching { s.send(DatagramPacket(bytes, bytes.size, target)) }
            .onFailure { Log.w(TAG, "send failed: ${it.message}") }
    }

    companion object {
        private val QUIET_MESSAGES = setOf("pong", "report")
        private const val TAG = "RemoteCam/P2P"
        private const val UDP_RECEIVE_BUFFER = 1024 * 1024
        private const val TICK_MS = 200L
        private const val RESEND_MS = 1_000L
        private const val PUNCH_TIMEOUT_MS = 30_000L
        private const val STALL_MS = 3_000L
        private const val IDLE_TIMEOUT_MS = 20_000L
        private const val BYE_TIMEOUT_MS = 250L
        private const val BYE_COPIES = 3
        private const val BYE_GAP_MS = 30L

        fun sessionIdOf(token: String): String =
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }.take(8)
    }
}
