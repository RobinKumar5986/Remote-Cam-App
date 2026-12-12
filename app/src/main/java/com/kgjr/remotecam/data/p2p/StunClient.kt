package com.kgjr.remotecam.data.p2p

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom

data class PublicEndpoint(val host: String, val port: Int, val nat: String) {
    override fun toString() = "$host:$port"
}

// Minimal RFC 5389 Binding client. Two servers seeing the same port means a "cone" NAT (punchable).
object StunClient {

    private val servers = listOf("stun.l.google.com" to 19302, "stun.cloudflare.com" to 3478)
    private val cookie = byteArrayOf(0x21, 0x12, 0xA4.toByte(), 0x42)
    private val random = SecureRandom()

    fun discover(socket: DatagramSocket, timeoutMs: Int = 1_500): PublicEndpoint? {
        val previousTimeout = socket.soTimeout
        socket.soTimeout = timeoutMs
        val results = try {
            servers.mapNotNull { (host, port) -> runCatching { query(socket, host, port) }.getOrNull() }
        } finally {
            socket.soTimeout = previousTimeout
        }
        val first = results.firstOrNull() ?: return null
        val nat = when {
            results.size < 2 -> "unknown"
            results.all { it == first } -> "cone"
            else -> "symmetric"
        }
        return PublicEndpoint(first.first, first.second, nat)
    }

    private fun query(socket: DatagramSocket, host: String, port: Int): Pair<String, Int>? {
        val address = InetAddress.getAllByName(host).firstOrNull { it.address.size == 4 } ?: return null
        val transaction = ByteArray(12).also(random::nextBytes)
        val request = ByteArray(20)
        request[1] = 0x01
        cookie.copyInto(request, 4)
        transaction.copyInto(request, 8)

        repeat(2) {
            socket.send(DatagramPacket(request, request.size, address, port))
            val deadline = System.currentTimeMillis() + socket.soTimeout
            val buffer = ByteArray(512)
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (e: SocketTimeoutException) {
                    break
                }
                parse(buffer, packet.length, transaction)?.let { return it }
            }
        }
        return null
    }

    private fun parse(data: ByteArray, length: Int, transaction: ByteArray): Pair<String, Int>? {
        if (length < 20 || u16(data, 0) != 0x0101) return null
        if (!data.copyOfRange(4, 8).contentEquals(cookie) || !data.copyOfRange(8, 20).contentEquals(transaction)) return null

        val end = minOf(length, 20 + u16(data, 2))
        var offset = 20
        var fallback: Pair<String, Int>? = null
        while (offset + 4 <= end) {
            val type = u16(data, offset)
            val attrLength = u16(data, offset + 2)
            val v = offset + 4
            if (v + attrLength > end) break
            if ((type == 0x0020 || type == 0x0001) && attrLength >= 8 && data[v + 1].toInt() == 0x01) {
                val xored = type == 0x0020
                val port = u16(data, v + 2).let { if (xored) it xor 0x2112 else it }
                val ip = (0 until 4).joinToString(".") { i ->
                    val b = data[v + 4 + i].toInt() and 0xFF
                    (if (xored) b xor (cookie[i].toInt() and 0xFF) else b).toString()
                }
                if (xored) return ip to port
                fallback = ip to port
            }
            offset = v + ((attrLength + 3) and 3.inv())
        }
        return fallback
    }

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
}
