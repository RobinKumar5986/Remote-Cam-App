package com.kgjr.remotecam.data.stream

import com.kgjr.remotecam.core.protocol.RemoteCamProtocol

class UdpFrameAssembler {

    class Frame(val id: Long, val jpeg: ByteArray)

    private class Partial(val chunkCount: Int, size: Int) {
        val data = ByteArray(size)
        val received = BooleanArray(chunkCount)
        var receivedCount = 0
    }

    private val partials = LinkedHashMap<Long, Partial>()
    private var lastCompletedId = -1L

    var droppedFrames = 0
        private set

    @Synchronized
    fun accept(packet: ByteArray, length: Int): Frame? {
        val header = RemoteCamProtocol.UDP_HEADER_BYTES
        if (length <= header || packet[0].toInt() != RemoteCamProtocol.PACKET_UDP_CHUNK) return null

        val frameId = readUInt32(packet, 1)
        val index = readUInt16(packet, 5)
        val count = readUInt16(packet, 7)
        val frameSize = readUInt32(packet, 9).toInt()
        val chunk = RemoteCamProtocol.UDP_CHUNK_BYTES
        if (frameId <= lastCompletedId || count == 0 || index >= count) return null
        if (frameSize <= 0 || frameSize > RemoteCamProtocol.MAX_PACKET_BYTES || (count - 1) * chunk >= frameSize) return null

        val partial = partials.getOrPut(frameId) { Partial(count, frameSize) }
        if (partial.chunkCount != count || partial.data.size != frameSize || partial.received[index]) return null

        val offset = index * chunk
        val payload = length - header
        if (offset + payload > frameSize) return null
        System.arraycopy(packet, header, partial.data, offset, payload)
        partial.received[index] = true
        partial.receivedCount++

        if (partial.receivedCount < partial.chunkCount) {
            trimStale()
            return null
        }

        val olderIncomplete = partials.keys.count { it < frameId }
        droppedFrames += olderIncomplete
        partials.keys.removeAll { it <= frameId }
        lastCompletedId = frameId
        return Frame(frameId, partial.data)
    }

    @Synchronized
    fun reset() {
        partials.clear()
        lastCompletedId = -1L
        droppedFrames = 0
    }

    @Synchronized
    fun takeDropped(): Int = droppedFrames.also { droppedFrames = 0 }

    private fun trimStale() {
        while (partials.size > MAX_PARTIAL_FRAMES) {
            partials.remove(partials.keys.first())
            droppedFrames++
        }
    }

    private fun readUInt16(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun readUInt32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
            ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)

    private companion object {
        const val MAX_PARTIAL_FRAMES = 4
    }
}
