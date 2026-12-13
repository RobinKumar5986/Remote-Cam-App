package com.kgjr.remotecam.data.stream

import android.graphics.Bitmap
import android.util.Log
import com.kgjr.remotecam.core.model.LatencyMode
import com.kgjr.remotecam.core.protocol.RemoteCamProtocol
import com.kgjr.remotecam.core.protocol.StreamSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

sealed interface StreamStatus {
    data object Idle : StreamStatus
    data object Connecting : StreamStatus
    data class Ready(val camera: String) : StreamStatus
    data class Streaming(val resolution: String, val fps: Int, val transport: String) : StreamStatus
    data class Reconnecting(val attempt: Int, val reason: String) : StreamStatus
    data class Error(val message: String) : StreamStatus
}

class StreamClient {

    private data class Target(val host: String, val port: Int, val token: String)

    private class FatalStreamException(message: String) : Exception(message)

    private class Session(val udp: DatagramSocket) {
        @Volatile var useUdp = true
        @Volatile var udpActive = false
        @Volatile var udpStartedAt = 0L
        @Volatile var lastUdpFrameAt = 0L
        val assembler = UdpFrameAssembler()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Mutex()

    private val _status = MutableStateFlow<StreamStatus>(StreamStatus.Idle)
    val status: StateFlow<StreamStatus> = _status.asStateFlow()

    private val pipeline = VideoPipeline(TAG).also { d ->
        d.start(scope) { (_status.value as? StreamStatus.Streaming)?.transport ?: "?" }
    }
    val frame: StateFlow<Bitmap?> = pipeline.frame
    val stats: StateFlow<LinkStats> = pipeline.stats

    fun setLatency(mode: LatencyMode) {
        pipeline.latency = mode
    }

    @Volatile private var socket: Socket? = null
    @Volatile private var output: DataOutputStream? = null
    @Volatile private var session: Session? = null
    @Volatile private var wantStreaming = false
    @Volatile private var settings = StreamSettings()
    @Volatile private var lastCamera = "camera"
    private var sessionJob: Job? = null

    val isConnected: Boolean
        get() = _status.value is StreamStatus.Ready || _status.value is StreamStatus.Streaming

    fun connect(host: String, port: Int, token: String, startWith: StreamSettings? = null) {
        close("new connection")
        startWith?.let { settings = it }
        wantStreaming = startWith != null
        _status.value = StreamStatus.Connecting
        val target = Target(host, port, token)
        sessionJob = scope.launch { runWithReconnect(target) }
    }

    fun start(newSettings: StreamSettings = StreamSettings()) {
        settings = newSettings
        wantStreaming = true
        scope.launch { sendStart() }
    }

    fun stop() {
        wantStreaming = false
        pipeline.clear()
        scope.launch { send(RemoteCamProtocol.Tcp.stop()) }
    }

    fun close(reason: String = "closed") {
        if (sessionJob != null) Log.d(TAG, "close: $reason")
        wantStreaming = false
        sessionJob?.cancel()
        sessionJob = null
        runCatching { socket?.close() }
        runCatching { session?.udp?.close() }
        socket = null
        output = null
        session = null
        pipeline.clear()
        _status.value = StreamStatus.Idle
    }

    fun disconnect(reason: String) {
        wantStreaming = false
        if (output == null) {
            close(reason)
            return
        }
        scope.launch {
            withTimeoutOrNull(BYE_TIMEOUT_MS) { send(RemoteCamProtocol.Tcp.bye()) }
            close(reason)
        }
    }

    fun release() {
        wantStreaming = false
        if (output != null) {
            runBlocking(Dispatchers.IO) { withTimeoutOrNull(BYE_TIMEOUT_MS) { send(RemoteCamProtocol.Tcp.bye()) } }
        }
        close("released")
        scope.cancel()
    }

    private suspend fun runWithReconnect(target: Target) {
        var attempt = 0
        while (scope.isActive) {
            val connectedAt = System.currentTimeMillis()
            val failure = try {
                runSession(target)
                "Camera closed the connection."
            } catch (e: FatalStreamException) {
                _status.value = StreamStatus.Error(e.message ?: "Session rejected.")
                return
            } catch (e: Exception) {
                friendlyError(e)
            }
            if (!currentCoroutineContext().isActive) return

            if (!wantStreaming) {
                _status.value = StreamStatus.Error(failure)
                return
            }

            attempt = if (System.currentTimeMillis() - connectedAt > STABLE_SESSION_MS) 1 else attempt + 1
            if (attempt > MAX_RECONNECT_ATTEMPTS) {
                _status.value = StreamStatus.Error(failure)
                return
            }
            _status.value = StreamStatus.Reconnecting(attempt, failure)
            val backoff = (RECONNECT_BASE_DELAY_MS * attempt).coerceAtMost(RECONNECT_MAX_DELAY_MS)
            Log.w(TAG, "reconnect $attempt in ${backoff}ms after: $failure")
            delay(backoff)
        }
    }

    private suspend fun runSession(target: Target) {
        val s = Socket()
        val udp = DatagramSocket(0).apply {
            receiveBufferSize = UDP_RECEIVE_BUFFER
            soTimeout = UDP_POLL_TIMEOUT_MS
        }
        val current = Session(udp)
        socket = s
        session = current
        try {
            s.connect(InetSocketAddress(target.host, target.port), RemoteCamProtocol.CONNECT_TIMEOUT_MS)
            s.tcpNoDelay = true
            s.receiveBufferSize = TCP_RECEIVE_BUFFER
            s.soTimeout = RemoteCamProtocol.READ_TIMEOUT_MS
            output = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
            val input = DataInputStream(BufferedInputStream(s.getInputStream(), TCP_RECEIVE_BUFFER))
            Log.d(TAG, "connected to ${target.host}:${target.port}, udp port ${udp.localPort}")

            send(RemoteCamProtocol.Tcp.hello(target.token))
            val udpReader = scope.launch { readUdp(current) }
            val ticker = scope.launch { tick(current) }
            try {
                readTcp(input)
            } finally {
                udpReader.cancel()
                ticker.cancel()
            }
        } finally {
            runCatching { s.close() }
            runCatching { udp.close() }
            if (socket === s) {
                socket = null
                output = null
            }
            if (session === current) session = null
        }
    }

    private suspend fun tick(current: Session) {
        var lastPingAt = System.currentTimeMillis()
        while (currentCoroutineContext().isActive) {
            delay(TICK_MS)
            val now = System.currentTimeMillis()
            if (now - lastPingAt >= RemoteCamProtocol.PING_INTERVAL_MS) {
                lastPingAt = now
                send(RemoteCamProtocol.Tcp.ping())
            }
            val lastActivity = maxOf(current.udpStartedAt, current.lastUdpFrameAt)
            if (current.udpActive && now - lastActivity > RemoteCamProtocol.UDP_FALLBACK_TIMEOUT_MS) {
                Log.w(TAG, "no UDP video for ${now - lastActivity} ms, falling back to TCP frames")
                current.useUdp = false
                current.udpActive = false
                sendStart()
            }
        }
    }

    private fun readUdp(current: Session) {
        val buffer = ByteArray(2048)
        val packet = DatagramPacket(buffer, buffer.size)
        while (!current.udp.isClosed) {
            try {
                packet.length = buffer.size
                current.udp.receive(packet)
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: Exception) {
                return
            }
            val frame = current.assembler.accept(buffer, packet.length) ?: continue
            current.lastUdpFrameAt = System.currentTimeMillis()
            pipeline.submit(
                frame.jpeg, 0, frame.jpeg.size, frame.captureMs, current.assembler.takeDropped(), frame.recoveredChunks
            )
        }
    }

    private suspend fun readTcp(input: DataInputStream) {
        var lastSeq = -1L
        while (currentCoroutineContext().isActive) {
            val type = input.readUnsignedByte()
            val length = input.readInt()
            if (length < 0 || length > RemoteCamProtocol.MAX_PACKET_BYTES) {
                throw IllegalStateException("Invalid packet length $length")
            }
            val payload = ByteArray(length)
            input.readFully(payload)

            when (type) {
                RemoteCamProtocol.PACKET_CONTROL -> {
                    val message = JSONObject(payload.toString(Charsets.UTF_8))
                    if (message.optString("t") !in QUIET_MESSAGES) Log.d(TAG, "control <- $message")
                    handleControl(message)
                }
                RemoteCamProtocol.PACKET_FRAME -> {
                    val offset = RemoteCamProtocol.FRAME_META_BYTES
                    if (length <= offset) continue
                    val seq = readUInt32(payload, 0)
                    val gap = if (lastSeq >= 0 && seq > lastSeq + 1) (seq - lastSeq - 1).toInt() else 0
                    lastSeq = seq
                    pipeline.submit(payload, offset, length - offset, readUInt32(payload, 4), gap)
                }
            }
        }
    }

    private suspend fun handleControl(message: JSONObject) {
        when (message.optString("t")) {
            "welcome" -> {
                lastCamera = message.optString("camera", "camera")
                _status.value = StreamStatus.Ready(lastCamera)
                if (wantStreaming) sendStart()
            }
            "started" -> {
                val transport = message.optString("transport", "tcp")
                session?.let {
                    it.assembler.reset()
                    it.assembler.setFecGroup(message.optInt("fec", 0))
                    it.udpActive = transport == "udp"
                    it.udpStartedAt = System.currentTimeMillis()
                    it.lastUdpFrameAt = 0L
                }
                _status.value = StreamStatus.Streaming(
                    message.optString("res", settings.resolution), message.optInt("fps", settings.fps), transport
                )
            }
            "stopped" -> {
                session?.udpActive = false
                _status.value = StreamStatus.Ready(lastCamera)
                pipeline.clear()
            }
            "closed" -> throw FatalStreamException(RemoteCamProtocol.closedReason(message))
            "report" -> pipeline.onSenderReport(
                message.optDouble("fps", 0.0).toFloat(), message.optInt("send", 0), message.optInt("interval", 0)
            )
            "error" -> {
                val code = message.optString("code")
                Log.w(TAG, "camera error: $code")
                if (code == "auth" || code == "busy") throw FatalStreamException(errorText(code))
            }
        }
    }

    private suspend fun sendStart() {
        val udpPort = session?.takeIf { it.useUdp }?.udp?.localPort
        send(RemoteCamProtocol.Tcp.start(settings, udpPort))
    }

    private suspend fun send(message: JSONObject): Boolean = writeLock.withLock {
        val out = output ?: return@withLock false
        runCatching {
            val bytes = message.toString().toByteArray(Charsets.UTF_8)
            out.writeByte(RemoteCamProtocol.PACKET_CONTROL)
            out.writeInt(bytes.size)
            out.write(bytes)
            out.flush()
        }.isSuccess
    }

    private fun readUInt32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)

    private fun errorText(code: String): String = when (code) {
        "auth" -> "Camera rejected the session. Reconnect over Bluetooth to refresh it."
        "busy" -> "Someone else is watching this camera right now. You can watch when they stop."
        "camera" -> "The camera module is not responding."
        else -> "The camera sent an unexpected error ($code)."
    }

    private fun friendlyError(e: Exception): String {
        Log.w(TAG, "session ended: ${e.javaClass.simpleName} ${e.message}")
        return when (e) {
            is SocketTimeoutException -> "Camera stopped responding."
            is ConnectException -> "Can't reach the camera. Is this phone on the same WiFi?"
            is EOFException -> "Camera closed the connection."
            else -> e.message ?: "Connection lost."
        }
    }

    private companion object {
        val QUIET_MESSAGES = setOf("pong", "report")
        const val TAG = "RemoteCam/Stream"
        const val TCP_RECEIVE_BUFFER = 256 * 1024
        const val UDP_RECEIVE_BUFFER = 1024 * 1024
        const val UDP_POLL_TIMEOUT_MS = 500
        const val TICK_MS = 500L
        const val MAX_RECONNECT_ATTEMPTS = 8
        const val RECONNECT_BASE_DELAY_MS = 1_000L
        const val RECONNECT_MAX_DELAY_MS = 5_000L
        const val STABLE_SESSION_MS = 10_000L
        const val BYE_TIMEOUT_MS = 300L
    }
}
