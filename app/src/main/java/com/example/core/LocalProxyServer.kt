package com.example.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Upstream proxy target when chaining through another local hop (e.g. Psiphon exit or SOCKS5/HTTP node).
 */
data class UpstreamRelay(
    val host: String,
    val port: Int,
    val isSocks5: Boolean = true
)

/**
 * Real loopback-only (127.0.0.1) SOCKS5 (RFC 1928) + HTTP CONNECT proxy server.
 * Supports dynamic port fallback when preferred ports are busy, socket protection for VpnService,
 * live byte/connection telemetry, upstream chaining, and leak-free socket teardown on stop.
 */
class LocalProxyServer(
    private val onLog: (String) -> Unit = {}
) {
    private val _socksPort = MutableStateFlow(0)
    val socksPort: StateFlow<Int> = _socksPort.asStateFlow()

    private val _httpPort = MutableStateFlow(0)
    val httpPort: StateFlow<Int> = _httpPort.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val activeConnectionsCounter = AtomicInteger(0)
    private val totalUploadCounter = AtomicLong(0L)
    private val totalDownloadCounter = AtomicLong(0L)

    val activeConnections: Int get() = activeConnectionsCounter.get().coerceAtLeast(0)
    val totalUploadBytes: Long get() = totalUploadCounter.get()
    val totalDownloadBytes: Long get() = totalDownloadCounter.get()

    @Volatile
    private var upstreamRelay: UpstreamRelay? = null

    @Volatile
    private var socketProtector: ((Socket) -> Boolean)? = null

    private var scope: CoroutineScope? = null
    private var socksServerSocket: ServerSocket? = null
    private var httpServerSocket: ServerSocket? = null
    private val openSockets: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap())

    fun setUpstreamRelay(relay: UpstreamRelay?) {
        upstreamRelay = relay
    }

    fun setSocketProtector(protector: ((Socket) -> Boolean)?) {
        socketProtector = protector
    }

    fun resetCounters() {
        totalUploadCounter.set(0L)
        totalDownloadCounter.set(0L)
    }

    /**
     * Starts SOCKS5 and HTTP CONNECT listeners strictly on 127.0.0.1.
     * If preferred ports are unavailable, binds dynamically to OS ephemeral ports.
     */
    @Synchronized
    fun start(preferredSocksPort: Int, preferredHttpPort: Int): Pair<Int, Int> {
        stop()

        val loopback = InetAddress.getByName("127.0.0.1")
        val socksSocket = bindLoopbackSocket(loopback, preferredSocksPort)
        val httpSocket = bindLoopbackSocket(
            loopback,
            if (preferredHttpPort == socksSocket.localPort) 0 else preferredHttpPort
        )

        socksServerSocket = socksSocket
        httpServerSocket = httpSocket
        _socksPort.value = socksSocket.localPort
        _httpPort.value = httpSocket.localPort
        _running.value = true

        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = serverScope

        serverScope.launch { acceptLoop(socksSocket, isSocks = true) }
        serverScope.launch { acceptLoop(httpSocket, isSocks = false) }

        onLog("LocalProxyServer listening on 127.0.0.1:${socksSocket.localPort} (SOCKS5) & 127.0.0.1:${httpSocket.localPort} (HTTP)")
        return socksSocket.localPort to httpSocket.localPort
    }

    @Synchronized
    fun stop() {
        _running.value = false
        runCatching { socksServerSocket?.close() }
        runCatching { httpServerSocket?.close() }
        socksServerSocket = null
        httpServerSocket = null

        val socketsSnapshot = openSockets.toList()
        openSockets.clear()
        socketsSnapshot.forEach { runCatching { it.close() } }

        scope?.cancel()
        scope = null
        activeConnectionsCounter.set(0)
        _socksPort.value = 0
        _httpPort.value = 0
    }

    private fun bindLoopbackSocket(loopback: InetAddress, preferredPort: Int): ServerSocket {
        if (preferredPort in 1024..65535) {
            runCatching {
                return ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(loopback, preferredPort), 64)
                }
            }
        }
        return ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(loopback, 0), 64)
        }
    }

    private suspend fun acceptLoop(serverSocket: ServerSocket, isSocks: Boolean) {
        val currentScope = scope ?: return
        while (currentScope.isActive && !serverSocket.isClosed) {
            val client = try {
                serverSocket.accept()
            } catch (_: IOException) {
                break
            }
            openSockets.add(client)
            currentScope.launch {
                activeConnectionsCounter.incrementAndGet()
                try {
                    client.soTimeout = SOCKET_TIMEOUT_MS
                    if (isSocks) handleSocks5Client(client) else handleHttpClient(client)
                } catch (_: CancellationException) {
                    // Normal shutdown
                } catch (_: Exception) {
                    // Closed or malformed client stream
                } finally {
                    openSockets.remove(client)
                    runCatching { client.close() }
                    activeConnectionsCounter.decrementAndGet()
                }
            }
        }
    }

    private suspend fun handleSocks5Client(client: Socket) {
        val input = BufferedInputStream(client.getInputStream())
        val output = client.getOutputStream()

        val ver = input.read()
        if (ver != 0x05) return
        val nMethods = input.read()
        if (nMethods <= 0) return
        val methods = ByteArray(nMethods)
        readFully(input, methods)
        // Respond: SOCKS5, NO AUTHENTICATION REQUIRED (0x00)
        output.write(byteArrayOf(0x05, 0x00))
        output.flush()

        val reqHeader = ByteArray(4)
        readFully(input, reqHeader)
        if (reqHeader[0].toInt() != 0x05 || reqHeader[1].toInt() != 0x01) {
            // Only CONNECT (0x01) supported
            output.write(byteArrayOf(0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
            output.flush()
            return
        }

        val targetHost = when (reqHeader[3].toInt() and 0xFF) {
            0x01 -> { // IPv4
                val addr = ByteArray(4)
                readFully(input, addr)
                InetAddress.getByAddress(addr).hostAddress ?: return
            }
            0x03 -> { // Domain name
                val len = input.read()
                if (len <= 0) return
                val domain = ByteArray(len)
                readFully(input, domain)
                String(domain, Charsets.US_ASCII)
            }
            0x04 -> { // IPv6
                val addr = ByteArray(16)
                readFully(input, addr)
                InetAddress.getByAddress(addr).hostAddress ?: return
            }
            else -> return
        }

        val portBytes = ByteArray(2)
        readFully(input, portBytes)
        val targetPort = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)

        val upstream = try {
            connectTarget(targetHost, targetPort)
        } catch (_: Exception) {
            output.write(byteArrayOf(0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
            output.flush()
            return
        }

        openSockets.add(upstream)
        try {
            output.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0))
            output.flush()
            bridgeStreams(client, input, output, upstream)
        } finally {
            openSockets.remove(upstream)
            runCatching { upstream.close() }
        }
    }

    private suspend fun handleHttpClient(client: Socket) {
        val input = BufferedInputStream(client.getInputStream())
        val output = client.getOutputStream()

        val headerBytes = readHttpHeaderBlock(input) ?: return
        val headerText = String(headerBytes, Charsets.ISO_8859_1)
        val lines = headerText.split("\r\n")
        val requestLine = lines.firstOrNull()?.trim().orEmpty()
        val parts = requestLine.split(" ")
        if (parts.size < 3) return

        val method = parts[0].uppercase()
        val target = parts[1]

        if (method == "CONNECT") {
            val hostPort = parseHostPort(target, 443) ?: return
            val upstream = try {
                connectTarget(hostPort.first, hostPort.second)
            } catch (_: Exception) {
                output.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray())
                output.flush()
                return
            }
            openSockets.add(upstream)
            try {
                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                output.flush()
                bridgeStreams(client, input, output, upstream)
            } finally {
                openSockets.remove(upstream)
                runCatching { upstream.close() }
            }
        } else {
            // Plain HTTP proxy forwarding
            val hostHeader = lines.drop(1)
                .firstOrNull { it.startsWith("Host:", ignoreCase = true) }
                ?.substringAfter(":")
                ?.trim()
                .orEmpty()
            val urlHostPort = when {
                target.startsWith("http://", ignoreCase = true) -> {
                    val stripped = target.removePrefix("http://").removePrefix("HTTP://")
                    val authority = stripped.substringBefore("/")
                    parseHostPort(authority, 80)
                }
                hostHeader.isNotEmpty() -> parseHostPort(hostHeader, 80)
                else -> null
            } ?: return

            val upstream = try {
                connectTarget(urlHostPort.first, urlHostPort.second)
            } catch (_: Exception) {
                output.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray())
                output.flush()
                return
            }
            openSockets.add(upstream)
            try {
                val rewrittenPath = if (target.startsWith("http://", ignoreCase = true)) {
                    val afterScheme = target.substring(7)
                    val slashIdx = afterScheme.indexOf('/')
                    if (slashIdx >= 0) afterScheme.substring(slashIdx) else "/"
                } else {
                    target
                }
                val rebuilt = buildString {
                    append("$method $rewrittenPath ${parts[2]}\r\n")
                    lines.drop(1).forEach { line ->
                        if (line.isNotEmpty() && !line.startsWith("Proxy-Connection:", ignoreCase = true)) {
                            append(line).append("\r\n")
                        }
                    }
                    append("Connection: close\r\n\r\n")
                }
                val upstreamOut = upstream.getOutputStream()
                val reqPayload = rebuilt.toByteArray(Charsets.ISO_8859_1)
                upstreamOut.write(reqPayload)
                upstreamOut.flush()
                totalUploadCounter.addAndGet(reqPayload.size.toLong())
                bridgeStreams(client, input, output, upstream)
            } finally {
                openSockets.remove(upstream)
                runCatching { upstream.close() }
            }
        }
    }

    private fun connectTarget(host: String, port: Int): Socket {
        val relay = upstreamRelay
        val isSelfLoopback = relay != null &&
            (relay.host == "127.0.0.1" || relay.host.equals("localhost", ignoreCase = true)) &&
            (relay.port == _socksPort.value || relay.port == _httpPort.value)
        if (relay != null && relay.port in 1..65535 && !isSelfLoopback) {
            return connectViaUpstreamRelay(relay, host, port)
        }
        val socket = Socket()
        socket.tcpNoDelay = true
        val protected = (socketProtector?.invoke(socket) ?: true) && VpnSocketProtector.protect(socket)
        if (!protected && VpnSocketProtector.isActive()) {
            onLog("WARN: VpnService.protect() returned false for outbound $host:$port")
        }
        socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        socket.soTimeout = SOCKET_TIMEOUT_MS
        return socket
    }

    private fun connectViaUpstreamRelay(relay: UpstreamRelay, targetHost: String, targetPort: Int): Socket {
        val socket = Socket()
        socket.tcpNoDelay = true
        val isLoopbackRelay = relay.host == "127.0.0.1" || relay.host.equals("localhost", ignoreCase = true)
        if (!isLoopbackRelay) {
            val protected = (socketProtector?.invoke(socket) ?: true) && VpnSocketProtector.protect(socket)
            if (!protected && VpnSocketProtector.isActive()) {
                onLog("WARN: VpnService.protect() returned false for upstream relay ${relay.host}:${relay.port}")
            }
        }
        socket.connect(InetSocketAddress(relay.host, relay.port), CONNECT_TIMEOUT_MS)
        socket.soTimeout = CONNECT_TIMEOUT_MS

        if (relay.isSocks5) {
            val out = socket.getOutputStream()
            val inp = socket.getInputStream()
            out.write(byteArrayOf(0x05, 0x01, 0x00))
            out.flush()
            val greet = ByteArray(2)
            readFully(inp, greet)
            if (greet[0].toInt() != 0x05 || greet[1].toInt() != 0x00) {
                socket.close()
                throw IOException("Upstream SOCKS5 rejected auth")
            }
            val hostBytes = targetHost.toByteArray(Charsets.US_ASCII)
            val req = ByteArrayOutputStream().apply {
                write(0x05); write(0x01); write(0x00); write(0x03)
                write(hostBytes.size)
                write(hostBytes)
                write((targetPort ushr 8) and 0xFF)
                write(targetPort and 0xFF)
            }.toByteArray()
            out.write(req)
            out.flush()
            val resp = ByteArray(4)
            readFully(inp, resp)
            if (resp[1].toInt() != 0x00) {
                socket.close()
                throw IOException("Upstream SOCKS5 connect error code=${resp[1].toInt()}")
            }
            when (resp[3].toInt() and 0xFF) {
                0x01 -> readFully(inp, ByteArray(6))
                0x03 -> {
                    val len = inp.read()
                    readFully(inp, ByteArray(len + 2))
                }
                0x04 -> readFully(inp, ByteArray(18))
            }
        } else {
            val out = socket.getOutputStream()
            val inp = BufferedInputStream(socket.getInputStream())
            val connectReq = "CONNECT $targetHost:$targetPort HTTP/1.1\r\nHost: $targetHost:$targetPort\r\n\r\n"
            out.write(connectReq.toByteArray(Charsets.ISO_8859_1))
            out.flush()
            val header = readHttpHeaderBlock(inp) ?: throw IOException("Empty upstream HTTP CONNECT reply")
            val statusLine = String(header, Charsets.ISO_8859_1).substringBefore("\r\n")
            if (!statusLine.contains(" 200")) {
                socket.close()
                throw IOException("Upstream HTTP CONNECT failed: $statusLine")
            }
        }
        socket.soTimeout = SOCKET_TIMEOUT_MS
        return socket
    }

    private suspend fun bridgeStreams(
        client: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        upstream: Socket
    ) {
        val currentScope = scope ?: return
        val upstreamIn = upstream.getInputStream()
        val upstreamOut = upstream.getOutputStream()

        val uploadJob: Job = currentScope.launch {
            copyStream(clientIn, upstreamOut, totalUploadCounter)
            runCatching { upstream.shutdownOutput() }
        }
        val downloadJob: Job = currentScope.launch {
            copyStream(upstreamIn, clientOut, totalDownloadCounter)
            runCatching { client.shutdownOutput() }
        }
        uploadJob.join()
        downloadJob.join()
    }

    private fun copyStream(input: InputStream, output: OutputStream, counter: AtomicLong) {
        val buffer = ByteArray(16 * 1024)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                output.write(buffer, 0, read)
                output.flush()
                counter.addAndGet(read.toLong())
            }
        } catch (_: IOException) {
            // Stream closed on normal disconnect
        }
    }

    private fun readHttpHeaderBlock(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        var state = 0
        while (out.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return null
            out.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> return out.toByteArray()
                b == '\r'.code -> 1
                else -> 0
            }
        }
        return null
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) throw IOException("Unexpected EOF")
            offset += read
        }
    }

    private fun parseHostPort(authority: String, defaultPort: Int): Pair<String, Int>? {
        val trimmed = authority.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("[")) {
            val endIdx = trimmed.indexOf(']')
            if (endIdx < 0) return null
            val host = trimmed.substring(1, endIdx)
            val port = trimmed.substring(endIdx + 1).removePrefix(":").toIntOrNull() ?: defaultPort
            host to port
        } else {
            val colonIdx = trimmed.lastIndexOf(':')
            if (colonIdx > 0) {
                val host = trimmed.substring(0, colonIdx)
                val port = trimmed.substring(colonIdx + 1).toIntOrNull() ?: defaultPort
                host to port
            } else {
                trimmed to defaultPort
            }
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 6_000
        private const val SOCKET_TIMEOUT_MS = 45_000
        private const val MAX_HEADER_BYTES = 16 * 1024

        fun allocateFreeLoopbackPort(): Int {
            return ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        }
    }
}
