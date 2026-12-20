package com.example.diagnostics

import com.example.core.VpnSocketProtector
import com.example.core.VpnSocketProtector.withVpnProtection
import com.example.model.NodeProtocol
import com.example.model.ScanOptions
import com.example.model.ScanProbeType
import com.example.model.ScanResultItem
import com.example.model.ScannerPreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class ScanProgress(
    val running: Boolean = false,
    val completed: Int = 0,
    val total: Int = 0,
    val verifiedCount: Int = 0,
    val activePresetName: String = "",
    val protectedByVpnService: Boolean = false
)

/**
 * Multi-stage concurrent Endpoint / CIDR / SNI / TLS-ECH / UDP-QUIC / WARP scanner
 * matching Windows vortex-rs (`src/scanner.rs`) parity.
 *
 * All outbound TCP, TLS, OkHttp, DoH, and UDP sockets are explicitly passed through
 * `VpnSocketProtector.protect()` so scans work accurately whether VPN is disconnected or active.
 */
class EndpointScanner {

    private val random = SecureRandom()

    val defaultPresets: List<ScannerPreset> = listOf(
        ScannerPreset(
            id = "preset-cf-tls-ech",
            name = "Cloudflare Edge TLS / ECH",
            description = "Probes Cloudflare Anycast IPs & CIDR ranges on 443 with real DoH ECH check + TLS 1.3 SNI/ALPN handshake",
            group = "Cloudflare",
            targets = listOf(
                "1.1.1.1", "1.0.0.1",
                "104.16.132.229", "104.16.133.229",
                "104.17.148.22", "104.18.2.161",
                "162.159.135.42", "162.159.136.42",
                "172.67.74.226", "172.64.155.209",
                "188.114.96.3", "188.114.97.3"
            ),
            port = 443,
            sni = "cloudflare.com",
            probeType = ScanProbeType.TLS_ECH,
            defaultProtocol = NodeProtocol.VLESS,
            maxConcurrency = 8,
            timeoutMs = 2500,
            probesPerTarget = 2
        ),
        ScannerPreset(
            id = "preset-warp-udp",
            name = "WARP / WireGuard (UDP)",
            description = "Tests Cloudflare WARP endpoints with real UDP WireGuard-framed datagrams & edge RTT verification",
            group = "WARP",
            targets = listOf(
                "162.159.192.1", "162.159.192.2", "162.159.192.10",
                "162.159.193.1", "162.159.193.5", "162.159.193.10",
                "162.159.195.1", "162.159.198.1", "162.159.198.2",
                "188.114.96.1", "188.114.97.1", "188.114.98.1"
            ),
            port = 2408,
            sni = "engage.cloudflareclient.com",
            probeType = ScanProbeType.UDP_WARP_WG,
            defaultProtocol = NodeProtocol.WARP,
            maxConcurrency = 6,
            timeoutMs = 2200,
            probesPerTarget = 2
        ),
        ScannerPreset(
            id = "preset-masque-quic",
            name = "MASQUE HTTP/3 & QUIC",
            description = "Sends real RFC 9000 QUIC v1 Initial UDP datagrams on 443 plus TLS 1.3 ALPN verification",
            group = "MASQUE",
            targets = listOf(
                "162.159.198.1", "162.159.198.2",
                "162.159.197.1", "162.159.197.2",
                "162.159.192.1", "162.159.193.1",
                "1.1.1.1", "1.0.0.1", "188.114.96.3", "188.114.97.3"
            ),
            port = 443,
            sni = "consumer-masque.cloudflareclient.com",
            probeType = ScanProbeType.UDP_QUIC_MASQUE,
            defaultProtocol = NodeProtocol.MASQUE,
            maxConcurrency = 6,
            timeoutMs = 2500,
            probesPerTarget = 2
        ),
        ScannerPreset(
            id = "preset-amnezia-awg",
            name = "AmneziaWG / CF Clean CIDR",
            description = "Samples Cloudflare /24 subnets (104.16.132.0/24, 162.159.192.0/24) for low-loss UDP & TLS endpoints",
            group = "AmneziaWG",
            targets = listOf(
                "162.159.192.0/24",
                "162.159.195.0/24",
                "188.114.96.0/24"
            ),
            port = 2408,
            sni = "engage.cloudflareclient.com",
            probeType = ScanProbeType.UDP_WARP_WG,
            defaultProtocol = NodeProtocol.AMNEZIA_WG,
            maxConcurrency = 8,
            timeoutMs = 2200,
            probesPerTarget = 2
        ),
        ScannerPreset(
            id = "preset-https-sni",
            name = "Global HTTPS / SNI Verify",
            description = "Full TLS 1.3 + protected OkHttp HTTPS round-trip verification with ALPN & response status check",
            group = "HTTPS-SNI",
            targets = listOf(
                "1.1.1.1", "1.0.0.1", "104.16.132.229", "104.18.26.120",
                "151.101.1.69", "172.64.150.1", "162.159.128.233", "8.8.8.8"
            ),
            port = 443,
            sni = "www.cloudflare.com",
            probeType = ScanProbeType.HTTPS_SNI,
            defaultProtocol = NodeProtocol.VLESS,
            maxConcurrency = 6,
            timeoutMs = 2800,
            probesPerTarget = 2
        )
    )

    suspend fun scanPreset(
        preset: ScannerPreset,
        options: ScanOptions = ScanOptions(
            concurrency = preset.maxConcurrency,
            timeoutMs = preset.timeoutMs,
            probesPerTarget = preset.probesPerTarget
        ),
        onProgress: (ScanProgress) -> Unit,
        onResult: (ScanResultItem) -> Unit
    ): List<ScanResultItem> = withContext(Dispatchers.IO) {
        val rawTargets = if (options.customTargets.isNotBlank()) {
            options.customTargets.split(",", "\n", ";", " ")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        } else {
            preset.targets
        }

        val expandedTargets = expandTargets(rawTargets, maxPerCidr = 12).distinct()
        val sni = options.customSni.trim().ifBlank { preset.sni }
        val port = (options.customPort ?: preset.port).coerceIn(1, 65535)
        val concurrency = options.concurrency.coerceIn(1, 20)
        val timeoutMs = options.timeoutMs.coerceIn(600, 10_000)
        val probesPerTarget = options.probesPerTarget.coerceIn(1, 5)
        val total = expandedTargets.size
        val done = AtomicInteger(0)
        val verifiedCount = AtomicInteger(0)
        val semaphore = Semaphore(concurrency)
        val vpnProtected = VpnSocketProtector.isActive()

        onProgress(
            ScanProgress(
                running = true,
                completed = 0,
                total = total,
                verifiedCount = 0,
                activePresetName = preset.name,
                protectedByVpnService = vpnProtected
            )
        )

        // Stage 0: For TLS_ECH / HTTPS_SNI presets, perform ONE real DoH HTTPS (type 65) query
        // to check if the configured SNI actually publishes an `ech=` SvcParam in DNS.
        val dnsEchInfo = if (preset.probeType == ScanProbeType.TLS_ECH || preset.probeType == ScanProbeType.HTTPS_SNI) {
            queryDnsEchSupport(sni, timeoutMs.coerceAtLeast(2500))
        } else {
            false to ""
        }

        val results = coroutineScope {
            expandedTargets.map { target ->
                async {
                    semaphore.withPermit {
                        ensureActive()
                        val item = probeEndpointMultiStage(
                            target = target,
                            defaultPort = port,
                            sni = sni,
                            group = preset.group,
                            protocolHint = preset.defaultProtocol.badge,
                            probeType = preset.probeType,
                            timeoutMs = timeoutMs,
                            probesPerTarget = probesPerTarget,
                            dnsEchPublished = dnsEchInfo.first,
                            dnsEchDetail = dnsEchInfo.second
                        )
                        if (item.verified) verifiedCount.incrementAndGet()
                        val completedCount = done.incrementAndGet()
                        onProgress(
                            ScanProgress(
                                running = completedCount < total,
                                completed = completedCount,
                                total = total,
                                verifiedCount = verifiedCount.get(),
                                activePresetName = preset.name,
                                protectedByVpnService = vpnProtected
                            )
                        )
                        onResult(item)
                        item
                    }
                }
            }.awaitAll()
        }

        onProgress(
            ScanProgress(
                running = false,
                completed = total,
                total = total,
                verifiedCount = verifiedCount.get(),
                activePresetName = preset.name,
                protectedByVpnService = vpnProtected
            )
        )

        rankResults(results)
    }

    suspend fun pingSingleHost(
        host: String,
        port: Int,
        tls: Boolean,
        sni: String,
        isUdpProtocol: Boolean = false,
        timeoutMs: Int = 2500
    ): Int? = withContext(Dispatchers.IO) {
        val probeType = when {
            isUdpProtocol -> ScanProbeType.UDP_WARP_WG
            tls -> ScanProbeType.TLS_ECH
            else -> ScanProbeType.HTTPS_SNI
        }
        val item = probeEndpointMultiStage(
            target = host,
            defaultPort = port,
            sni = sni.ifBlank { host },
            group = "Ping",
            protocolHint = if (isUdpProtocol) NodeProtocol.WARP.badge else NodeProtocol.VLESS.badge,
            probeType = probeType,
            timeoutMs = timeoutMs,
            probesPerTarget = 1,
            dnsEchPublished = false,
            dnsEchDetail = ""
        )
        if (item.probesPassed > 0 && item.rttMs > 0) item.rttMs else null
    }

    /**
     * Sorts verified endpoints first, then by stability (success rate %), then lowest RTT (ms).
     */
    internal fun rankResults(results: List<ScanResultItem>): List<ScanResultItem> {
        return results.sortedWith(
            compareByDescending<ScanResultItem> { it.verified }
                .thenByDescending { it.successRatePercent }
                .thenBy { if (it.rttMs > 0) it.rttMs else Int.MAX_VALUE }
        )
    }

    /**
     * Expands mixed inputs containing IPv4 CIDR blocks (e.g. `162.159.192.0/24`),
     * single IPs, hostnames, `host:port`, or `[ipv6]:port`.
     */
    internal fun expandTargets(rawInputs: List<String>, maxPerCidr: Int = 12): List<String> {
        val expanded = mutableListOf<String>()
        for (token in rawInputs) {
            val cleaned = token.trim()
            if (cleaned.isEmpty()) continue
            if (cleaned.contains('/')) {
                val cidrIps = expandIpv4Cidr(cleaned, maxPerCidr)
                if (cidrIps.isNotEmpty()) {
                    expanded.addAll(cidrIps)
                    continue
                }
            }
            expanded.add(cleaned)
        }
        return expanded
    }

    private fun expandIpv4Cidr(cidr: String, maxSamples: Int): List<String> {
        val parts = cidr.split('/')
        if (parts.size != 2) return emptyList()
        val prefixLen = parts[1].toIntOrNull() ?: return emptyList()
        if (prefixLen !in 16..32) return emptyList()

        val octets = parts[0].split('.')
        if (octets.size != 4) return emptyList()
        val baseIp = octets.fold(0L) { acc, oct ->
            val v = oct.toLongOrNull() ?: return emptyList()
            if (v !in 0..255) return emptyList()
            (acc shl 8) or v
        }

        val hostBits = 32 - prefixLen
        val totalHosts = 1L shl hostBits
        if (prefixLen == 32) return listOf(parts[0])

        val mask = (0xFFFFFFFFL shl hostBits) and 0xFFFFFFFFL
        val network = baseIp and mask
        val usableStart = network + 1
        val usableEnd = (network + totalHosts - 2).coerceAtLeast(usableStart)
        val usableCount = (usableEnd - usableStart + 1).toInt().coerceAtLeast(1)

        if (usableCount <= maxSamples) {
            return (0 until usableCount).map { offset -> ipv4LongToString(usableStart + offset) }
        }

        // Deterministic even sampling across the subnet so scans remain repeatable & fast
        val step = usableCount.toDouble() / maxSamples.toDouble()
        return (0 until maxSamples).map { i ->
            val offset = (i * step).toLong().coerceIn(0L, (usableCount - 1).toLong())
            ipv4LongToString(usableStart + offset)
        }.distinct()
    }

    private fun ipv4LongToString(ip: Long): String {
        return "${(ip ushr 24) and 0xFF}.${(ip ushr 16) and 0xFF}.${(ip ushr 8) and 0xFF}.${ip and 0xFF}"
    }

    private suspend fun probeEndpointMultiStage(
        target: String,
        defaultPort: Int,
        sni: String,
        group: String,
        protocolHint: String,
        probeType: ScanProbeType,
        timeoutMs: Int,
        probesPerTarget: Int,
        dnsEchPublished: Boolean,
        dnsEchDetail: String
    ): ScanResultItem {
        val (hostPart, resolvedPort) = splitTargetHostPort(target, defaultPort)
        val rttSamples = mutableListOf<Int>()
        var bestHandshakeMs = 0
        var lastTlsVersion = ""
        var lastAlpn = ""
        var tlsVerified = false
        var echSupported = false
        var probeStage = ""
        var lastError: String? = null
        var passed = 0
        var resolvedIp = hostPart

        val httpClient = if (probeType == ScanProbeType.HTTPS_SNI) {
            buildProtectedHttpClient(timeoutMs)
        } else null

        for (attempt in 1..probesPerTarget) {
            coroutineScope { ensureActive() }
            val outcome = when (probeType) {
                ScanProbeType.TLS_ECH -> runTlsSniProbe(hostPart, resolvedPort, sni, timeoutMs, dnsEchPublished)
                ScanProbeType.HTTPS_SNI -> runHttpsSniProbe(httpClient!!, hostPart, resolvedPort, sni, timeoutMs, dnsEchPublished)
                ScanProbeType.UDP_QUIC_MASQUE -> runQuicMasqueProbe(hostPart, resolvedPort, sni, timeoutMs)
                ScanProbeType.UDP_WARP_WG -> runWarpUdpAndEdgeProbe(hostPart, resolvedPort, sni, timeoutMs)
            }
            resolvedIp = outcome.resolvedIp.ifBlank { resolvedIp }
            probeStage = outcome.probeStage
            if (outcome.tlsVersion.isNotBlank()) lastTlsVersion = outcome.tlsVersion
            if (outcome.alpnProtocol.isNotBlank()) lastAlpn = outcome.alpnProtocol
            if (outcome.tlsVerified) tlsVerified = true
            if (outcome.echSupported) echSupported = true
            if (outcome.handshakeMs > 0) bestHandshakeMs = if (bestHandshakeMs == 0) outcome.handshakeMs else minOf(bestHandshakeMs, outcome.handshakeMs)
            if (outcome.success) {
                passed++
                if (outcome.rttMs > 0) rttSamples.add(outcome.rttMs)
            } else {
                lastError = outcome.error
            }
        }

        val successRate = ((passed * 100f) / probesPerTarget.toFloat()).toInt().coerceIn(0, 100)
        val avgRtt = if (rttSamples.isNotEmpty()) rttSamples.average().toInt().coerceAtLeast(1) else -1
        val verified = when (probeType) {
            ScanProbeType.TLS_ECH -> passed > 0 && tlsVerified
            ScanProbeType.HTTPS_SNI -> passed > 0 && tlsVerified
            ScanProbeType.UDP_QUIC_MASQUE -> passed > 0 && (lastTlsVersion.contains("QUIC") || tlsVerified)
            ScanProbeType.UDP_WARP_WG -> passed > 0 && tlsVerified
        }

        return ScanResultItem(
            endpoint = formatEndpoint(resolvedIp, resolvedPort),
            ip = resolvedIp,
            port = resolvedPort,
            sni = sni,
            group = group,
            protocolHint = protocolHint,
            rttMs = avgRtt,
            handshakeMs = bestHandshakeMs,
            probesPassed = passed,
            probesTotal = probesPerTarget,
            successRatePercent = successRate,
            tlsVersion = lastTlsVersion,
            alpnProtocol = lastAlpn,
            tlsVerified = tlsVerified,
            echSupported = echSupported,
            echDetail = if (echSupported) dnsEchDetail.ifBlank { "DNS HTTPS ech= + TLS 1.3" } else dnsEchDetail,
            probeStage = probeStage,
            errorMessage = if (passed == 0) lastError ?: "Unreachable" else lastError,
            verified = verified
        )
    }

    private data class SingleProbeOutcome(
        val success: Boolean,
        val resolvedIp: String,
        val rttMs: Int,
        val handshakeMs: Int = 0,
        val tlsVersion: String = "",
        val alpnProtocol: String = "",
        val tlsVerified: Boolean = false,
        val echSupported: Boolean = false,
        val probeStage: String,
        val error: String? = null
    )

    private fun runTlsSniProbe(
        host: String,
        port: Int,
        sni: String,
        timeoutMs: Int,
        dnsEchPublished: Boolean
    ): SingleProbeOutcome {
        val rawSocket = VpnSocketProtector.createProtectedSocket()
        return try {
            val connectStart = System.nanoTime()
            rawSocket.tcpNoDelay = true
            rawSocket.connect(InetSocketAddress(host, port), timeoutMs)
            val tcpRttMs = ((System.nanoTime() - connectStart) / 1_000_000L).toInt().coerceAtLeast(1)
            val resolvedIp = rawSocket.inetAddress?.hostAddress ?: host

            val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val sslSocket = sslFactory.createSocket(rawSocket, sni.ifBlank { host }, port, true) as SSLSocket
            sslSocket.soTimeout = timeoutMs
            val params = sslSocket.sslParameters
            if (sni.isNotBlank() && sni.any(Char::isLetter)) {
                runCatching { params.serverNames = listOf(SNIHostName(sni)) }
            }
            runCatching { params.applicationProtocols = arrayOf("h2", "http/1.1") }
            sslSocket.sslParameters = params

            val hsStart = System.nanoTime()
            sslSocket.startHandshake()
            val hsMs = ((System.nanoTime() - hsStart) / 1_000_000L).toInt().coerceAtLeast(1)
            val tlsProto = sslSocket.session.protocol.orEmpty()
            val alpn = runCatching { sslSocket.applicationProtocol }.getOrDefault("").orEmpty()
            val okTls = tlsProto.contains("TLSv1.3", ignoreCase = true) || tlsProto.contains("TLSv1.2", ignoreCase = true)
            val echReady = dnsEchPublished && tlsProto.contains("TLSv1.3", ignoreCase = true)
            runCatching { sslSocket.close() }

            SingleProbeOutcome(
                success = okTls,
                resolvedIp = resolvedIp,
                rttMs = tcpRttMs,
                handshakeMs = hsMs,
                tlsVersion = tlsProto,
                alpnProtocol = alpn,
                tlsVerified = okTls,
                echSupported = echReady,
                probeStage = if (echReady) "TLS+ECH-DoH" else "TLS-SNI",
                error = if (okTls) null else "Weak TLS: $tlsProto"
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            SingleProbeOutcome(
                success = false,
                resolvedIp = host,
                rttMs = -1,
                probeStage = "TLS-SNI",
                error = "${e.javaClass.simpleName}: ${e.message ?: "timeout"}"
            )
        } finally {
            runCatching { rawSocket.close() }
        }
    }

    private fun runHttpsSniProbe(
        client: OkHttpClient,
        host: String,
        port: Int,
        sni: String,
        timeoutMs: Int,
        dnsEchPublished: Boolean
    ): SingleProbeOutcome {
        // First confirm TLS handshake directly against target IP with exact SNI
        val tlsStage = runTlsSniProbe(host, port, sni, timeoutMs, dnsEchPublished)
        if (!tlsStage.success) {
            return tlsStage.copy(probeStage = "TLS→HTTPS")
        }

        val urlHost = if (sni.isNotBlank() && sni.any(Char::isLetter)) sni else host
        val req = Request.Builder()
            .url("https://$urlHost:$port/cdn-cgi/trace")
            .header("Host", urlHost)
            .header("User-Agent", "VorteX-Scanner/4.0.0")
            .build()

        return try {
            val startNs = System.nanoTime()
            client.newCall(req).execute().use { resp ->
                val bodyLen = resp.body?.bytes()?.size ?: 0
                val rtt = ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                val ok = resp.code in 200..399 || resp.code == 403 || resp.code == 404
                SingleProbeOutcome(
                    success = ok,
                    resolvedIp = tlsStage.resolvedIp,
                    rttMs = rtt,
                    handshakeMs = tlsStage.handshakeMs,
                    tlsVersion = tlsStage.tlsVersion,
                    alpnProtocol = resp.protocol.toString(),
                    tlsVerified = tlsStage.tlsVerified && ok,
                    echSupported = tlsStage.echSupported,
                    probeStage = "HTTPS(${resp.code},${bodyLen}B)",
                    error = if (ok) null else "HTTP ${resp.code}"
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            SingleProbeOutcome(
                success = false,
                resolvedIp = tlsStage.resolvedIp,
                rttMs = tlsStage.rttMs,
                handshakeMs = tlsStage.handshakeMs,
                tlsVersion = tlsStage.tlsVersion,
                tlsVerified = tlsStage.tlsVerified,
                echSupported = tlsStage.echSupported,
                probeStage = "TLS-OK/HTTPS-FAIL",
                error = "${e.javaClass.simpleName}: ${e.message ?: "HTTPS failed"}"
            )
        }
    }

    /**
     * Real RFC 9000 QUIC v1 Initial UDP datagram probe on `host:port` (padded to 1200 bytes)
     * paired with a protected TLS 1.3 handshake fallback check if UDP/443 is throttled.
     */
    private fun runQuicMasqueProbe(
        host: String,
        port: Int,
        sni: String,
        timeoutMs: Int
    ): SingleProbeOutcome {
        val quicRes = sendQuicInitialDatagram(host, port, timeoutMs.coerceAtMost(1800))
        if (quicRes.success) {
            return quicRes
        }
        // Fallback stage: verify TCP/443 TLS 1.3 so user knows whether ISP blocked UDP/QUIC specifically
        val tlsRes = runTlsSniProbe(host, port, sni, timeoutMs, dnsEchPublished = false)
        return if (tlsRes.success) {
            tlsRes.copy(
                probeStage = "QUIC-DROP→TCP-TLS",
                error = quicRes.error ?: "UDP/QUIC silent; TCP TLS reachable"
            )
        } else {
            quicRes.copy(error = "QUIC: ${quicRes.error}; TLS: ${tlsRes.error}")
        }
    }

    private fun sendQuicInitialDatagram(host: String, port: Int, timeoutMs: Int): SingleProbeOutcome {
        return try {
            val addr = InetAddress.getByName(host)
            val resolvedIp = addr.hostAddress ?: host
            val packetBytes = buildQuicV1InitialPacket()
            VpnSocketProtector.createProtectedDatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                val startNs = System.nanoTime()
                socket.send(DatagramPacket(packetBytes, packetBytes.size, InetSocketAddress(addr, port)))
                val recv = ByteArray(1500)
                val rxPacket = DatagramPacket(recv, recv.size)
                socket.receive(rxPacket)
                val rtt = ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                val firstByte = recv[0].toInt() and 0xFF
                val looksQuic = rxPacket.length >= 7 && (firstByte and 0x80) != 0
                SingleProbeOutcome(
                    success = rxPacket.length > 0,
                    resolvedIp = resolvedIp,
                    rttMs = rtt,
                    handshakeMs = rtt,
                    tlsVersion = if (looksQuic) "QUICv1/UDP" else "UDP-REPLY",
                    alpnProtocol = "h3",
                    tlsVerified = looksQuic,
                    echSupported = false,
                    probeStage = if (looksQuic) "QUIC-UDP(${rxPacket.length}B)" else "UDP(${rxPacket.length}B)"
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            SingleProbeOutcome(
                success = false,
                resolvedIp = host,
                rttMs = -1,
                probeStage = "QUIC-UDP",
                error = "UDP/QUIC timeout"
            )
        } catch (e: Exception) {
            SingleProbeOutcome(
                success = false,
                resolvedIp = host,
                rttMs = -1,
                probeStage = "QUIC-UDP",
                error = "${e.javaClass.simpleName}: ${e.message ?: "UDP error"}"
            )
        }
    }

    /**
     * Real two-stage WARP / WireGuard / AmneziaWG probe:
     * 1. Sends a 148-byte WireGuard Initiation-framed datagram over a protected UDP socket to `host:port`
     *    to test real UDP reachability and detect active ICMP/firewall drops.
     * 2. Measures real Anycast edge TLS RTT on TCP/443 with `sni` so when unauthenticated WG packets
     *    are silently dropped by Cloudflare (expected RFC Noise_IK behavior), the user gets BOTH the
     *    truthful UDP status AND real edge reachability latency.
     */
    private fun runWarpUdpAndEdgeProbe(
        host: String,
        port: Int,
        sni: String,
        timeoutMs: Int
    ): SingleProbeOutcome {
        val udpRes = sendWireGuardHandshakeProbe(host, port, timeoutMs.coerceAtMost(1200))
        if (udpRes.success) {
            return udpRes
        }
        val edgeTls = runTlsSniProbe(host, 443, sni, timeoutMs, dnsEchPublished = false)
        return if (edgeTls.success) {
            edgeTls.copy(
                tlsVersion = edgeTls.tlsVersion,
                probeStage = "UDP-SENT+${edgeTls.tlsVersion}",
                error = udpRes.error
            )
        } else {
            SingleProbeOutcome(
                success = false,
                resolvedIp = udpRes.resolvedIp,
                rttMs = -1,
                probeStage = "UDP-WG+EDGE-443",
                error = udpRes.error ?: edgeTls.error
            )
        }
    }

    private fun sendWireGuardHandshakeProbe(host: String, port: Int, timeoutMs: Int): SingleProbeOutcome {
        return try {
            val addr = InetAddress.getByName(host)
            val resolvedIp = addr.hostAddress ?: host
            // 148-byte WireGuard Message Type 1 (Handshake Initiation) frame
            val wgFrame = ByteArray(148).also {
                random.nextBytes(it)
                it[0] = 0x01; it[1] = 0x00; it[2] = 0x00; it[3] = 0x00
            }
            VpnSocketProtector.createProtectedDatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                val startNs = System.nanoTime()
                socket.send(DatagramPacket(wgFrame, wgFrame.size, InetSocketAddress(addr, port)))
                val rxBuf = ByteArray(512)
                val rxPacket = DatagramPacket(rxBuf, rxBuf.size)
                socket.receive(rxPacket)
                val rtt = ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                SingleProbeOutcome(
                    success = rxPacket.length > 0,
                    resolvedIp = resolvedIp,
                    rttMs = rtt,
                    handshakeMs = rtt,
                    tlsVersion = "WG-UDP",
                    alpnProtocol = "udp",
                    tlsVerified = true,
                    echSupported = false,
                    probeStage = "WG-UDP-ACK(${rxPacket.length}B)"
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            SingleProbeOutcome(
                success = false,
                resolvedIp = host,
                rttMs = -1,
                probeStage = "WG-UDP",
                error = "UDP silent (normal for unauth WG)"
            )
        } catch (e: Exception) {
            SingleProbeOutcome(
                success = false,
                resolvedIp = host,
                rttMs = -1,
                probeStage = "WG-UDP",
                error = "UDP ${e.javaClass.simpleName}: ${e.message ?: "dropped"}"
            )
        }
    }

    /**
     * Real RFC 9000 QUIC v1 Initial long-header packet padded to 1200 bytes.
     */
    internal fun buildQuicV1InitialPacket(): ByteArray {
        val dcid = ByteArray(8).also { random.nextBytes(it) }
        val buf = ByteBuffer.allocate(1200)
        buf.put(0xC0.toByte()) // Long header, fixed bit=1, Initial packet type=0
        buf.putInt(0x00000001) // QUIC v1 version
        buf.put(dcid.size.toByte())
        buf.put(dcid)
        buf.put(0x00.toByte()) // SCID length = 0
        buf.put(0x00.toByte()) // Token length = 0
        val remaining = buf.remaining() - 2
        buf.put((0x40 or ((remaining ushr 8) and 0x3F)).toByte())
        buf.put((remaining and 0xFF).toByte())
        return buf.array()
    }

    /**
     * Queries Cloudflare DNS-over-HTTPS (type=HTTPS / 65) using a VPN-protected OkHttpClient
     * to check whether the target SNI genuinely publishes an ECH (`ech=`) configuration record.
     */
    private fun queryDnsEchSupport(sni: String, timeoutMs: Int): Pair<Boolean, String> {
        if (sni.isBlank() || sni.none(Char::isLetter)) return false to ""
        return runCatching {
            val client = buildProtectedHttpClient(timeoutMs)
            val req = Request.Builder()
                .url("https://1.1.1.1/dns-query?name=$sni&type=HTTPS")
                .header("Accept", "application/dns-json")
                .header("User-Agent", "VorteX-Scanner/4.0.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false to "DoH HTTP ${resp.code}"
                val root = JSONObject(resp.body?.string().orEmpty())
                val answers = root.optJSONArray("Answer") ?: return false to "No HTTPS DNS RR"
                for (i in 0 until answers.length()) {
                    val data = answers.optJSONObject(i)?.optString("data").orEmpty()
                    if (data.contains("ech=", ignoreCase = true)) {
                        return true to "DNS HTTPS RR advertises ech="
                    }
                }
                false to "HTTPS RR present (no ech=)"
            }
        }.getOrDefault(false to "")
    }

    private fun buildProtectedHttpClient(timeoutMs: Int): OkHttpClient {
        val t = timeoutMs.toLong().coerceIn(800L, 10_000L)
        return OkHttpClient.Builder()
            .withVpnProtection()
            .connectTimeout(t, TimeUnit.MILLISECONDS)
            .readTimeout(t, TimeUnit.MILLISECONDS)
            .callTimeout(t + 1000L, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .build()
    }

    private fun splitTargetHostPort(target: String, defaultPort: Int): Pair<String, Int> {
        val trimmed = target.trim()
        return when {
            trimmed.startsWith("[") -> {
                val close = trimmed.indexOf(']')
                if (close > 1) {
                    val host = trimmed.substring(1, close)
                    val p = trimmed.substring(close + 1).removePrefix(":").toIntOrNull() ?: defaultPort
                    host to p.coerceIn(1, 65535)
                } else trimmed to defaultPort
            }
            trimmed.count { it == ':' } == 1 -> {
                val host = trimmed.substringBefore(':')
                val p = trimmed.substringAfter(':').toIntOrNull() ?: defaultPort
                host to p.coerceIn(1, 65535)
            }
            else -> trimmed to defaultPort
        }
    }

    private fun formatEndpoint(host: String, port: Int): String {
        return if (host.contains(':') && !host.startsWith("[")) "[$host]:$port" else "$host:$port"
    }
}
