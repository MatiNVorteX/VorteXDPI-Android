package com.example.diagnostics

import com.example.core.VpnSocketProtector
import com.example.model.StunProbeReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.SecureRandom

/**
 * Real RFC 5389 STUN Binding Request/Response UDP probe.
 * Queries multiple STUN servers on the same protected local UDP socket to report:
 * reachable, server, mapped_addr, rtt_ms, nat_hint (Cone vs Symmetric NAT), and message.
 */
class StunProber {

    private val stunServers = listOf(
        "stun.cloudflare.com" to 3478,
        "stun.l.google.com" to 19302,
        "stun1.l.google.com" to 19302
    )

    private val random = SecureRandom()

    suspend fun runProbe(): StunProbeReport = withContext(Dispatchers.IO) {
        var primarySuccess: SingleProbe? = null
        var secondarySuccess: SingleProbe? = null
        var lastError = "UDP STUN timeout"

        VpnSocketProtector.createProtectedDatagramSocket().use { socket ->
            socket.soTimeout = 2_500

            for ((host, port) in stunServers) {
                val res = probeSingle(socket, host, port)
                if (res != null) {
                    if (primarySuccess == null) {
                        primarySuccess = res
                    } else if (secondarySuccess == null) {
                        secondarySuccess = res
                        break
                    }
                } else {
                    lastError = "No STUN reply from $host:$port"
                }
            }
        }

        val first = primarySuccess
        if (first == null) {
            return@withContext StunProbeReport(
                reachable = false,
                server = "${stunServers.first().first}:${stunServers.first().second}",
                mappedAddr = "-",
                rttMs = -1,
                natHint = "UDP Blocked / Firewalled",
                message = "STUN probe unreachable ($lastError). UDP/QUIC/WARP may require TCP/TLS or Meek fallback."
            )
        }

        val natHint = when {
            secondarySuccess == null -> "Reachable (Single STUN Reply)"
            first.mappedAddr == secondarySuccess.mappedAddr -> "Endpoint-Independent (Full/Restricted Cone NAT)"
            first.mappedIp == secondarySuccess.mappedIp -> "Endpoint-Dependent (Symmetric NAT)"
            else -> "Multi-Homed / Carrier-Grade NAT"
        }

        StunProbeReport(
            reachable = true,
            server = first.server,
            mappedAddr = first.mappedAddr,
            rttMs = first.rttMs,
            natHint = natHint,
            message = "STUN UDP reachable via ${first.server} in ${first.rttMs} ms · $natHint"
        )
    }

    private data class SingleProbe(
        val server: String,
        val mappedIp: String,
        val mappedPort: Int,
        val rttMs: Int
    ) {
        val mappedAddr: String get() = "$mappedIp:$mappedPort"
    }

    private fun probeSingle(socket: DatagramSocket, host: String, port: Int): SingleProbe? {
        return runCatching {
            val address = InetAddress.getByName(host)
            val txId = ByteArray(12).also { random.nextBytes(it) }
            val requestBytes = buildBindingRequest(txId)

            val sendPacket = DatagramPacket(requestBytes, requestBytes.size, InetSocketAddress(address, port))
            val startNs = System.nanoTime()
            socket.send(sendPacket)

            val recvBuf = ByteArray(1024)
            val recvPacket = DatagramPacket(recvBuf, recvBuf.size)
            socket.receive(recvPacket)
            val rttMs = ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)

            val parsed = parseBindingResponse(recvBuf, recvPacket.length, txId) ?: return null
            SingleProbe(
                server = "$host:$port",
                mappedIp = parsed.first,
                mappedPort = parsed.second,
                rttMs = rttMs
            )
        }.getOrNull()
    }

    internal fun buildBindingRequest(txId: ByteArray): ByteArray {
        require(txId.size == 12)
        val buf = ByteBuffer.allocate(20)
        buf.putShort(STUN_BINDING_REQUEST)
        buf.putShort(0) // message length
        buf.putInt(STUN_MAGIC_COOKIE)
        buf.put(txId)
        return buf.array()
    }

    internal fun parseBindingResponse(data: ByteArray, length: Int, expectedTxId: ByteArray): Pair<String, Int>? {
        if (length < 20) return null
        val buf = ByteBuffer.wrap(data, 0, length)
        val msgType = buf.short
        if (msgType != STUN_BINDING_SUCCESS) return null
        val msgLen = buf.short.toInt() and 0xFFFF
        val cookie = buf.int
        if (cookie != STUN_MAGIC_COOKIE) return null

        val rxTxId = ByteArray(12)
        buf.get(rxTxId)
        if (!rxTxId.contentEquals(expectedTxId)) return null

        val endOffset = (20 + msgLen).coerceAtMost(length)
        var offset = 20

        while (offset + 4 <= endOffset) {
            val attrType = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
            val attrLen = ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)
            val valueStart = offset + 4
            if (valueStart + attrLen > endOffset) break

            if (attrType == ATTR_XOR_MAPPED_ADDRESS && attrLen >= 8) {
                val family = data[valueStart + 1].toInt() and 0xFF
                val rawPort = ((data[valueStart + 2].toInt() and 0xFF) shl 8) or (data[valueStart + 3].toInt() and 0xFF)
                val port = rawPort xor (STUN_MAGIC_COOKIE ushr 16)
                if (family == 0x01) { // IPv4
                    val cookieBytes = ByteBuffer.allocate(4).putInt(STUN_MAGIC_COOKIE).array()
                    val ipBytes = ByteArray(4) { i ->
                        (data[valueStart + 4 + i].toInt() xor cookieBytes[i].toInt()).toByte()
                    }
                    val ip = InetAddress.getByAddress(ipBytes).hostAddress ?: return null
                    return ip to port
                } else if (family == 0x02 && attrLen >= 20) { // IPv6
                    val mask = ByteBuffer.allocate(16).putInt(STUN_MAGIC_COOKIE).put(expectedTxId).array()
                    val ipBytes = ByteArray(16) { i ->
                        (data[valueStart + 4 + i].toInt() xor mask[i].toInt()).toByte()
                    }
                    val ip = InetAddress.getByAddress(ipBytes).hostAddress ?: return null
                    return ip to port
                }
            } else if (attrType == ATTR_MAPPED_ADDRESS && attrLen >= 8) {
                val family = data[valueStart + 1].toInt() and 0xFF
                val port = ((data[valueStart + 2].toInt() and 0xFF) shl 8) or (data[valueStart + 3].toInt() and 0xFF)
                if (family == 0x01) {
                    val ipBytes = data.copyOfRange(valueStart + 4, valueStart + 8)
                    val ip = InetAddress.getByAddress(ipBytes).hostAddress ?: return null
                    return ip to port
                }
            }

            // Attributes are 4-byte padded
            val paddedLen = (attrLen + 3) and 3.inv()
            offset = valueStart + paddedLen
        }
        return null
    }

    companion object {
        private const val STUN_BINDING_REQUEST: Short = 0x0001
        private const val STUN_BINDING_SUCCESS: Short = 0x0101
        private const val STUN_MAGIC_COOKIE: Int = 0x2112A442
        private const val ATTR_MAPPED_ADDRESS = 0x0001
        private const val ATTR_XOR_MAPPED_ADDRESS = 0x0020
    }
}
