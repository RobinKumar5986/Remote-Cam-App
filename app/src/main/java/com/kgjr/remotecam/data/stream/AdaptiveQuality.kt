package com.kgjr.remotecam.data.stream

import android.util.Log
import com.kgjr.remotecam.core.model.QualityLadder
import com.kgjr.remotecam.core.model.QualityLevel
import com.kgjr.remotecam.core.protocol.StreamSettings

/**
 * Receiver-driven rate control, fed once per second with LinkStats.
 *
 * The camera's own report (frames it actually sent, average send time) separates the two causes of low fps:
 * - network-limited: frames sent but not arriving (loss, low delivery ratio, high jitter), or the camera spends
 *   most of each frame interval blocked on sending. Stepping down helps.
 * - camera-limited: the sensor delivers fewer frames than asked (dim light) but everything sent arrives.
 *   Stepping down would only restart the camera for nothing, so Auto leaves it alone.
 *
 * Steps down after 2 bad seconds, up after 8 good ones. Resolution changes restart the camera driver,
 * so they are limited to one per 10 s; quality/fps-only steps are free.
 */
class AdaptiveQuality {

    var auto = true
        private set
    var level: QualityLevel = QualityLadder.steps[QualityLadder.AUTO_START_STEP]
        private set
    var fecGroup = 0
        private set

    private var step = QualityLadder.AUTO_START_STEP
    private var startStep = QualityLadder.AUTO_START_STEP
    private var ceiling = QualityLadder.steps.lastIndex
    private var badSeconds = 0
    private var goodSeconds = 0
    private var cleanSeconds = 0
    private var holdUpUntil = 0L
    private var settleUntil = 0L
    private var lastResolutionChangeAt = 0L

    val settings: StreamSettings
        get() = level.settings.copy(fec = fecGroup)

    fun useAuto() {
        auto = true
        step = startStep
        level = QualityLadder.steps[step]
        resetCounters(System.currentTimeMillis())
    }

    fun useFixed(fixed: QualityLevel) {
        auto = false
        level = fixed
        resetCounters(System.currentTimeMillis())
    }

    // Over the internet the home upload, not WiFi, is the limit: start low, climb carefully, and stop at 480p.
    fun useRemoteProfile(remote: Boolean) {
        startStep = if (remote) QualityLadder.REMOTE_START_STEP else QualityLadder.AUTO_START_STEP
        ceiling = if (remote) QualityLadder.REMOTE_MAX_STEP else QualityLadder.steps.lastIndex
        if (!auto) return
        step = startStep
        level = QualityLadder.steps[step]
    }

    fun onStreamStarted(now: Long = System.currentTimeMillis()) = resetCounters(now)

    /** Returns new settings when the stream should be reconfigured, or null to keep going. */
    fun onStats(stats: LinkStats, now: Long = System.currentTimeMillis()): StreamSettings? {
        if (now < settleUntil) return null

        var changed = updateFec(stats)

        if (auto) {
            when (classify(stats)) {
                Health.Bad -> { badSeconds++; goodSeconds = 0 }
                Health.Good -> { goodSeconds++; badSeconds = 0 }
                Health.Neutral -> { badSeconds = 0; goodSeconds = 0 }
            }

            val target = when {
                badSeconds >= DOWN_AFTER_S && step > 0 -> step - 1
                goodSeconds >= UP_AFTER_S && now >= holdUpUntil && step < ceiling -> step + 1
                else -> step
            }

            if (target != step && allowed(target, now)) {
                val down = target < step
                Log.d(
                    TAG,
                    "${if (down) "down" else "up"}: ${QualityLadder.steps[step].label} → ${QualityLadder.steps[target].label} " +
                        "(loss ${"%.1f".format(stats.lossPercent)}%, got ${"%.1f".format(stats.receivedFps)}/" +
                        "${"%.1f".format(stats.senderFps)} fps, jitter ${stats.jitterMs} ms, queue ${stats.queueMs} ms, " +
                        "send ${stats.senderSendMs}/${stats.senderIntervalMs} ms)"
                )
                if (QualityLadder.steps[target].settings.resolution != QualityLadder.steps[step].settings.resolution) {
                    lastResolutionChangeAt = now
                }
                if (down) holdUpUntil = now + UP_HOLD_AFTER_DOWN_MS
                step = target
                level = QualityLadder.steps[step]
                changed = true
            }
        }

        if (!changed) return null
        resetCounters(now)
        return settings
    }

    private enum class Health { Good, Bad, Neutral }

    private fun classify(stats: LinkStats): Health {
        val sent = stats.senderFps
        if (sent <= 0f && stats.receivedFps <= 0f) return Health.Neutral

        val delivery = if (sent > 0f) stats.receivedFps / sent else 1f
        val interval = stats.senderIntervalMs.coerceAtLeast(1)
        val senderBusy = stats.senderSendMs > interval * SENDER_BUSY_RATIO

        val bad = stats.lossPercent > LOSS_BAD_PERCENT ||
            (sent >= 1f && delivery < DELIVERY_BAD_RATIO) ||
            stats.jitterMs > JITTER_BAD_MS ||
            stats.queueMs > QUEUE_BAD_MS ||
            senderBusy
        if (bad) return Health.Bad

        val good = stats.lossPercent < LOSS_OK_PERCENT &&
            delivery > DELIVERY_GOOD_RATIO &&
            stats.jitterMs < JITTER_OK_MS &&
            stats.queueMs < QUEUE_OK_MS &&
            stats.senderSendMs < interval * SENDER_RELAXED_RATIO
        return if (good) Health.Good else Health.Neutral
    }

    private fun allowed(target: Int, now: Long): Boolean {
        val resolutionChange =
            QualityLadder.steps[target].settings.resolution != QualityLadder.steps[step].settings.resolution
        return !resolutionChange || now - lastResolutionChangeAt >= RESOLUTION_CHANGE_GAP_MS
    }

    private fun updateFec(stats: LinkStats): Boolean {
        if (stats.lossPercent > LOSS_FEC_ON_PERCENT && fecGroup == 0) {
            fecGroup = FEC_GROUP
            cleanSeconds = 0
            Log.d(TAG, "loss ${"%.1f".format(stats.lossPercent)}%: FEC on (1 parity per $FEC_GROUP chunks)")
            return true
        }
        if (stats.lossPercent > 0f) {
            cleanSeconds = 0
            return false
        }
        cleanSeconds++
        if (fecGroup != 0 && cleanSeconds >= FEC_OFF_AFTER_S) {
            fecGroup = 0
            Log.d(TAG, "${FEC_OFF_AFTER_S}s without loss: FEC off")
            return true
        }
        return false
    }

    private fun resetCounters(now: Long) {
        badSeconds = 0
        goodSeconds = 0
        settleUntil = now + SETTLE_MS
    }

    private companion object {
        const val TAG = "RemoteCam/ABR"
        const val LOSS_BAD_PERCENT = 6f
        const val LOSS_OK_PERCENT = 1.5f
        const val LOSS_FEC_ON_PERCENT = 0.5f
        const val DELIVERY_BAD_RATIO = 0.75f
        const val DELIVERY_GOOD_RATIO = 0.93f
        const val SENDER_BUSY_RATIO = 0.9f
        const val SENDER_RELAXED_RATIO = 0.5f
        const val JITTER_BAD_MS = 250L
        const val JITTER_OK_MS = 120L
        const val QUEUE_BAD_MS = 400L
        const val QUEUE_OK_MS = 150L
        const val DOWN_AFTER_S = 2
        const val UP_AFTER_S = 8
        const val UP_HOLD_AFTER_DOWN_MS = 15_000L
        const val RESOLUTION_CHANGE_GAP_MS = 10_000L
        const val SETTLE_MS = 4_000L
        const val FEC_GROUP = 5
        const val FEC_OFF_AFTER_S = 30
    }
}
