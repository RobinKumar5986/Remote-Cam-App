package com.kgjr.remotecam.data.stream

import com.kgjr.remotecam.core.protocol.RemoteCamProtocol

/**
 * Rebuilds JPEGs from UDP chunks (v2 header carries the capture time). With FEC enabled, one XOR parity
 * chunk per group lets a single lost chunk in that group be recovered locally. Incomplete frames are
 * dropped as soon as a newer frame completes; they are never waited for.
 */
class UdpFrameAssembler {

    class Frame(val id: Long, val jpeg: ByteArray, val captureMs: Long, val recoveredChunks: Int)

    private class Partial(val chunkCount: Int, val size: Int) {
        val data = ByteArray(size)
        val received = BooleanArray(chunkCount)
        var receivedCount = 0
        val parity = HashMap<Int, ByteArray>()
        var recovered = 0
    }

    private val partials = LinkedHashMap<Long, Partial>()
    private var lastCompletedId = -1L
    private var fecGroup = 0
    private var droppedFrames = 0

    @Synchronized
    fun setFecGroup(group: Int) {
        fecGroup = group
    }

    @Synchronized
    fun accept(packet: ByteArray, length: Int): Frame? {
        val header = RemoteCamProtocol.UDP_HEADER_BYTES
        if (length <= header) return null
        val type = packet[0].toInt() and 0xFF
        if (type != RemoteCamProtocol.PACKET_UDP_CHUNK && type != RemoteCamProtocol.PACKET_UDP_PARITY) return null

        val frameId = u32(packet, 1)
        val index = u16(packet, 5)
        val count = u16(packet, 7)
        val size = u32(packet, 9).toInt()
        val captureMs = u32(packet, 13)
        val chunk = RemoteCamProtocol.UDP_CHUNK_BYTES
        if (frameId <= lastCompletedId || count == 0) return null
        if (size <= 0 || size > RemoteCamProtocol.MAX_PACKET_BYTES || (count - 1) * chunk >= size) return null

        val partial = partials.getOrPut(frameId) { Partial(count, size) }
        if (partial.chunkCount != count || partial.size != size) return null

        if (type == RemoteCamProtocol.PACKET_UDP_PARITY) {
            if (fecGroup <= 0 || index * fecGroup >= count) return null
            partial.parity[index] = packet.copyOfRange(header, minOf(length, header + chunk))
            tryRecover(partial, index)
        } else {
            if (index >= count || partial.received[index]) return null
            val payload = length - header
            val offset = index * chunk
            if (offset + payload > size) return null
            System.arraycopy(packet, header, partial.data, offset, payload)
            partial.received[index] = true
            partial.receivedCount++
            if (fecGroup > 0) tryRecover(partial, index / fecGroup)
        }

        if (partial.receivedCount < partial.chunkCount) {
            trimStale()
            return null
        }

        droppedFrames += partials.keys.count { it < frameId }
        partials.keys.removeAll { it <= frameId }
        lastCompletedId = frameId
        return Frame(frameId, partial.data, captureMs, partial.recovered)
    }

    @Synchronized
    fun reset() {
        partials.clear()
        lastCompletedId = -1L
        droppedFrames = 0
    }

    @Synchronized
    fun takeDropped(): Int = droppedFrames.also { droppedFrames = 0 }

    private fun tryRecover(partial: Partial, group: Int) {
        val parity = partial.parity[group] ?: return
        val chunk = RemoteCamProtocol.UDP_CHUNK_BYTES
        val first = group * fecGroup
        val last = minOf(first + fecGroup, partial.chunkCount) - 1
        var lost = -1
        for (i in first..last) {
            if (!partial.received[i]) {
                if (lost != -1) return
                lost = i
            }
        }
        if (lost == -1) return

        val rebuilt = parity.copyOf(chunk)
        for (i in first..last) {
            if (i == lost) continue
            val offset = i * chunk
            val len = minOf(chunk, partial.size - offset)
            for (b in 0 until len) rebuilt[b] = (rebuilt[b].toInt() xor partial.data[offset + b].toInt()).toByte()
        }
        val offset = lost * chunk
        System.arraycopy(rebuilt, 0, partial.data, offset, minOf(chunk, partial.size - offset))
        partial.received[lost] = true
        partial.receivedCount++
        partial.recovered++
    }

    private fun trimStale() {
        while (partials.size > MAX_PARTIAL_FRAMES) {
            partials.remove(partials.keys.first())
            droppedFrames++
        }
    }

    private fun u16(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun u32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
            ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)

    private companion object {
        const val MAX_PARTIAL_FRAMES = 6
    }
}
