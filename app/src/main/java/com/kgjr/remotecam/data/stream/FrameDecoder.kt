package com.kgjr.remotecam.data.stream

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Latest-frame-wins decoder. Network threads hand over JPEGs; if a new one arrives before the previous
 * was decoded, the old one is skipped, so a slow decode or render never builds a backlog of stale frames.
 * Bitmaps come from a small rotating pool to avoid a 1 MB allocation per frame.
 */
class FrameDecoder(private val tag: String) {

    private class Encoded(val bytes: ByteArray, val offset: Int, val length: Int, val lost: Int)

    private val pending = AtomicReference<Encoded?>(null)
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val pool = arrayOfNulls<Bitmap>(POOL_SIZE)
    private var poolIndex = 0
    private var job: Job? = null

    private val _frame = MutableStateFlow<Bitmap?>(null)
    val frame: StateFlow<Bitmap?> = _frame.asStateFlow()

    private val _fps = MutableStateFlow(0)
    val fps: StateFlow<Int> = _fps.asStateFlow()

    private val received = AtomicInteger()
    private val skipped = AtomicInteger()
    private val lost = AtomicInteger()
    private var decoded = 0
    private var bytes = 0L
    private var decodeMs = 0L
    private var windowStart = System.currentTimeMillis()

    fun start(scope: CoroutineScope, transport: () -> String) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.Default) {
            for (unit in signal) {
                val next = pending.getAndSet(null) ?: continue
                decode(next)
                report(transport())
            }
        }
    }

    fun submit(bytes: ByteArray, offset: Int, length: Int, lostBefore: Int = 0) {
        received.incrementAndGet()
        if (pending.getAndSet(Encoded(bytes, offset, length, lostBefore)) != null) skipped.incrementAndGet()
        signal.trySend(Unit)
    }

    fun clear() {
        pending.set(null)
        _frame.value = null
        _fps.value = 0
        resetWindow()
    }

    private fun decode(e: Encoded) {
        lost.addAndGet(e.lost)
        val started = System.nanoTime()
        val reuse = pool[poolIndex]
        val options = BitmapFactory.Options().apply {
            inMutable = true
            inBitmap = reuse
        }
        val bitmap = runCatching { BitmapFactory.decodeByteArray(e.bytes, e.offset, e.length, options) }
            .recoverCatching {
                options.inBitmap = null
                BitmapFactory.decodeByteArray(e.bytes, e.offset, e.length, options)
            }
            .getOrNull()
        decodeMs += (System.nanoTime() - started) / 1_000_000

        if (bitmap == null) {
            Log.w(tag, "frame failed to decode (${e.length} bytes)")
            return
        }
        pool[poolIndex] = bitmap
        poolIndex = (poolIndex + 1) % POOL_SIZE
        _frame.value = bitmap
        decoded++
        bytes += e.length
    }

    private fun report(transport: String) {
        val now = System.currentTimeMillis()
        val elapsed = now - windowStart
        if (elapsed < 1_000) return
        _fps.value = (decoded * 1_000 / elapsed).toInt()
        Log.d(
            tag,
            "stats[$transport]: shown ${_fps.value} fps | received ${received.get() * 1_000 / elapsed} fps | " +
                "skipped ${skipped.get()} | lost ${lost.get()} | " +
                "${if (decoded > 0) bytes / decoded / 1024 else 0} KB/frame | ${bytes / elapsed} KB/s | " +
                "decode ${if (decoded > 0) decodeMs / decoded else 0} ms"
        )
        resetWindow(now)
    }

    private fun resetWindow(now: Long = System.currentTimeMillis()) {
        received.set(0)
        skipped.set(0)
        lost.set(0)
        decoded = 0
        bytes = 0
        decodeMs = 0
        windowStart = now
    }

    private companion object {
        const val POOL_SIZE = 4
    }
}
