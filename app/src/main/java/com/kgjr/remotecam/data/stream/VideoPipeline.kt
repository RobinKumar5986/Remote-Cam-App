package com.kgjr.remotecam.data.stream

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.kgjr.remotecam.core.model.LatencyMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class LinkStats(
    val receivedFps: Float = 0f,
    val shownFps: Int = 0,
    val lossPercent: Float = 0f,
    val recoveredChunks: Int = 0,
    val lateDropped: Int = 0,
    val jitterMs: Long = 0,
    val bufferMs: Long = 0,
    val kbps: Long = 0,
    val decodeMs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val senderFps: Float = 0f,
    val senderSendMs: Int = 0,
    val senderIntervalMs: Int = 0,
    val queueMs: Long = 0,
)

/**
 * Network threads submit encoded frames stamped with the camera's capture time. An adaptive jitter buffer
 * then shows each frame at captureTime + baseTransit + bufferDelay, so frames come out evenly paced even
 * when the network delivers them in bursts. bufferDelay follows the measured jitter within the
 * LatencyMode bounds: up immediately, down slowly. Only encoded JPEGs are buffered (a few KB each);
 * decoding happens at display time into a small reusable bitmap pool.
 */
class VideoPipeline(private val tag: String) {

    private class Encoded(val bytes: ByteArray, val offset: Int, val length: Int, val captureMs: Long)

    private val lock = Any()
    private val queue = ArrayDeque<Encoded>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val transits = ArrayDeque<LongArray>()
    private val delays = ArrayDeque<LongArray>()
    private var baseTransit = Long.MIN_VALUE
    private var targetDelay = 0L
    private var lastTargetUpdate = 0L

    private val pool = arrayOfNulls<Bitmap>(POOL_SIZE)
    private var poolIndex = 0
    private var job: Job? = null

    @Volatile var latency: LatencyMode = LatencyMode.Balanced

    @Volatile private var senderFps = 0f
    @Volatile private var senderSendMs = 0
    @Volatile private var senderIntervalMs = 0

    fun onSenderReport(fps: Float, sendMs: Int, intervalMs: Int) {
        senderFps = fps
        senderSendMs = sendMs
        senderIntervalMs = intervalMs
    }

    private val _frame = MutableStateFlow<Bitmap?>(null)
    val frame: StateFlow<Bitmap?> = _frame.asStateFlow()

    private val _stats = MutableStateFlow(LinkStats())
    val stats: StateFlow<LinkStats> = _stats.asStateFlow()

    val fps: Int get() = _stats.value.shownFps

    private var received = 0
    private var shown = 0
    private var lost = 0
    private var recovered = 0
    private var lateDropped = 0
    private var bytes = 0L
    private var decodeMs = 0L
    private var windowStart = System.currentTimeMillis()
    private var queueSum = 0L
    private var queueCount = 0
    private val longTransits = ArrayDeque<LongArray>()

    fun start(scope: CoroutineScope, transport: () -> String) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.Default) {
            launch { reportLoop(transport) }
            playoutLoop()
        }
    }

    fun submit(data: ByteArray, offset: Int, length: Int, captureMs: Long, lostBefore: Int = 0, recoveredChunks: Int = 0) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            received++
            bytes += length
            lost += lostBefore
            recovered += recoveredChunks
            trackTiming(now, now - captureMs)

            val frame = Encoded(data, offset, length, captureMs)
            var at = queue.size
            while (at > 0 && queue[at - 1].captureMs > captureMs) at--
            queue.add(at, frame)
            while (queue.size > MAX_QUEUE) {
                queue.removeFirst()
                lateDropped++
            }
        }
        signal.trySend(Unit)
    }

    fun clear() {
        synchronized(lock) {
            queue.clear()
            transits.clear()
            delays.clear()
            longTransits.clear()
            queueSum = 0; queueCount = 0
            baseTransit = Long.MIN_VALUE
            targetDelay = latency.minBufferMs
            senderFps = 0f
            senderSendMs = 0
            senderIntervalMs = 0
            received = 0; shown = 0; lost = 0; recovered = 0; lateDropped = 0; bytes = 0; decodeMs = 0
            windowStart = System.currentTimeMillis()
        }
        _frame.value = null
        _stats.value = LinkStats()
    }

    private fun trackTiming(now: Long, transit: Long) {
        if (baseTransit != Long.MIN_VALUE && (transit < baseTransit - CLOCK_JUMP_MS || transit > baseTransit + CLOCK_JUMP_MS)) {
            transits.clear()
            delays.clear()
            longTransits.clear()
            queue.clear()
            baseTransit = Long.MIN_VALUE
        }
        transits.addLast(longArrayOf(now, transit))
        while (transits.first()[0] < now - BASE_WINDOW_MS) transits.removeFirst()
        baseTransit = transits.minOf { it[1] }

        delays.addLast(longArrayOf(now, transit - baseTransit))
        while (delays.first()[0] < now - JITTER_WINDOW_MS) delays.removeFirst()

        // The short base window follows a slowly filling router queue, which hides it from jitter. Compare against
        // the best transit of the last minute instead: a growing gap means we are sending more than the path carries.
        longTransits.addLast(longArrayOf(now, transit))
        while (longTransits.first()[0] < now - QUEUE_WINDOW_MS) longTransits.removeFirst()
        queueSum += transit - longTransits.minOf { it[1] }
        queueCount++
    }

    private fun jitterP95(): Long {
        if (delays.isEmpty()) return 0
        val sorted = delays.map { it[1] }.sorted()
        return sorted[((sorted.size - 1) * 0.95).toInt()]
    }

    private fun updateTarget(now: Long) {
        val mode = latency
        val desired = (jitterP95() * mode.jitterCoverage).toLong().coerceIn(mode.minBufferMs, mode.maxBufferMs)
        val elapsed = (now - lastTargetUpdate).coerceAtLeast(0)
        lastTargetUpdate = now
        targetDelay = when {
            desired > targetDelay -> desired
            else -> maxOf(desired, targetDelay - elapsed * DECAY_MS_PER_SECOND / 1000)
        }.coerceIn(mode.minBufferMs, mode.maxBufferMs)
    }

    private suspend fun playoutLoop() {
        while (currentCoroutineContext().isActive) {
            var next: Encoded? = null
            var waitMs = -1L
            synchronized(lock) {
                val now = System.currentTimeMillis()
                updateTarget(now)
                while (queue.isNotEmpty()) {
                    val due = queue.first().captureMs + baseTransit + targetDelay
                    if (due > now) {
                        waitMs = due - now
                        break
                    }
                    if (next != null) lateDropped++
                    next = queue.removeFirst()
                }
            }
            val frame = next
            when {
                frame != null -> show(frame)
                waitMs < 0 -> signal.receive()
                else -> withTimeoutOrNull(waitMs.coerceAtMost(MAX_WAIT_MS)) { signal.receive() }
            }
        }
    }

    private fun show(e: Encoded) {
        val started = System.nanoTime()
        val options = BitmapFactory.Options().apply {
            inMutable = true
            inBitmap = pool[poolIndex]
        }
        val bitmap = runCatching { BitmapFactory.decodeByteArray(e.bytes, e.offset, e.length, options) }
            .recoverCatching {
                options.inBitmap = null
                BitmapFactory.decodeByteArray(e.bytes, e.offset, e.length, options)
            }
            .getOrNull()
        val took = (System.nanoTime() - started) / 1_000_000
        if (bitmap == null) {
            Log.w(tag, "frame failed to decode (${e.length} bytes)")
            return
        }
        pool[poolIndex] = bitmap
        poolIndex = (poolIndex + 1) % POOL_SIZE
        _frame.value = bitmap
        synchronized(lock) {
            shown++
            decodeMs += took
        }
    }

    private suspend fun reportLoop(transport: () -> String) {
        while (currentCoroutineContext().isActive) {
            delay(REPORT_MS)
            val now = System.currentTimeMillis()
            val stats = synchronized(lock) {
                val elapsed = (now - windowStart).coerceAtLeast(1)
                val total = received + lost
                val current = _frame.value
                LinkStats(
                    receivedFps = received * 1000f / elapsed,
                    shownFps = (shown * 1000 / elapsed).toInt(),
                    lossPercent = if (total > 0) lost * 100f / total else 0f,
                    recoveredChunks = recovered,
                    lateDropped = lateDropped,
                    jitterMs = jitterP95(),
                    bufferMs = targetDelay,
                    kbps = bytes * 8 / elapsed,
                    decodeMs = if (shown > 0) decodeMs / shown else 0,
                    width = current?.width ?: 0,
                    height = current?.height ?: 0,
                    senderFps = senderFps,
                    senderSendMs = senderSendMs,
                    senderIntervalMs = senderIntervalMs,
                    queueMs = if (queueCount > 0) queueSum / queueCount else 0,
                ).also {
                    received = 0; shown = 0; lost = 0; recovered = 0; lateDropped = 0; bytes = 0; decodeMs = 0
                    queueSum = 0; queueCount = 0
                    windowStart = now
                }
            }
            _stats.value = stats
            if (stats.receivedFps > 0 || stats.lossPercent > 0) {
                Log.d(
                    tag,
                    "stats[${transport()}]: ${stats.width}x${stats.height} shown ${stats.shownFps} fps | " +
                        "received ${"%.1f".format(stats.receivedFps)} fps | loss ${"%.1f".format(stats.lossPercent)}% | " +
                        "fec fixed ${stats.recoveredChunks} | late ${stats.lateDropped} | jitter ${stats.jitterMs} ms | " +
                        "buffer ${stats.bufferMs} ms | queue ${stats.queueMs} ms | ${stats.kbps} kbps | decode ${stats.decodeMs} ms | " +
                        "camera sent ${"%.1f".format(stats.senderFps)} fps, send ${stats.senderSendMs} ms"
                )
            }
        }
    }

    private companion object {
        const val POOL_SIZE = 4
        const val MAX_QUEUE = 90
        const val BASE_WINDOW_MS = 10_000L
        const val JITTER_WINDOW_MS = 5_000L
        const val QUEUE_WINDOW_MS = 60_000L
        const val CLOCK_JUMP_MS = 30_000L
        const val DECAY_MS_PER_SECOND = 40L
        const val MAX_WAIT_MS = 15L
        const val REPORT_MS = 1_000L
    }
}
