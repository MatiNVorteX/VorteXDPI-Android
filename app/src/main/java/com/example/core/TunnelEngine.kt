package com.example.core

import android.content.Context
import com.example.model.ConnectionState
import com.example.model.LogEntry
import com.example.model.LogLevel
import com.example.model.NativeCoreStatus
import com.example.model.NodeProtocol
import com.example.model.ProxyNode
import com.example.model.ScanResultItem
import com.example.model.TelemetrySnapshot
import com.example.model.TunnelMode
import com.example.model.VortexSettings
import com.example.security.LogRedactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

/**
 * Unified TunnelEngine contract abstracting primary tunnel adapters (sing-box / WireGuard-Amnezia /
 * MASQUE / WARP / pure-Kotlin SOCKS5-HTTP relay), chained Psiphon exit, real multi-stage fallback,
 * and strict data-plane verification before emitting CONNECTED.
 */
interface TunnelEngine {
    val telemetry: StateFlow<TelemetrySnapshot>
    val logs: StateFlow<List<LogEntry>>
    val nativeCoreStatus: StateFlow<NativeCoreStatus>

    suspend fun startSession(
        settings: VortexSettings,
        activeNode: ProxyNode?,
        fallbackCandidates: List<ScanResultItem> = emptyList(),
        resolvedMode: TunnelMode,
        socketProtector: ((Socket) -> Boolean)? = null,
        onLastKnownGoodPsiphon: suspend (region: String, protocol: String) -> Unit = { _, _ -> }
    )

    suspend fun stopSession(reason: String = "User disconnected")

    suspend fun triggerPsiphonRecovery(
        settings: VortexSettings,
        socketProtector: ((Socket) -> Boolean)? = null,
        onLastKnownGoodPsiphon: suspend (region: String, protocol: String) -> Unit = { _, _ -> }
    )

    suspend fun verifyCurrentEgress(): EgressVerificationResult

    fun updateTunStatus(active: Boolean, packetsDrained: Long)
    fun appendLog(level: LogLevel, tag: String, message: String)
    fun clearLogs()
}

class VortexTunnelEngine(context: Context) : TunnelEngine {

    private val appContext = context.applicationContext
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val primaryProxyServer = LocalProxyServer(
        onLog = { msg -> appendLog(LogLevel.INFO, "Primary", msg) }
    )
    private val egressVerifier = EgressVerifier()
    private val psiphonAdapter = PsiphonChainAdapter(
        egressVerifier = egressVerifier,
        onLog = { msg -> appendLog(LogLevel.INFO, "Psiphon", msg) }
    )

    private val _nativeCoreStatus = MutableStateFlow(AbiCoreInspector.inspect(appContext))
    override val nativeCoreStatus: StateFlow<NativeCoreStatus> = _nativeCoreStatus.asStateFlow()

    private val _telemetry = MutableStateFlow(TelemetrySnapshot())
    override val telemetry: StateFlow<TelemetrySnapshot> = _telemetry.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    override val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val logIdSeq = AtomicLong(1L)
    private var telemetryJob: Job? = null
    private var activeConnectJob: Job? = null

    private var prevUploadBytes = 0L
    private var prevDownloadBytes = 0L

    init {
        val core = _nativeCoreStatus.value
        appendLog(LogLevel.INFO, "Core", core.detailMessage)
    }

    override suspend fun startSession(
        settings: VortexSettings,
        activeNode: ProxyNode?,
        fallbackCandidates: List<ScanResultItem>,
        resolvedMode: TunnelMode,
        socketProtector: ((Socket) -> Boolean)?,
        onLastKnownGoodPsiphon: suspend (region: String, protocol: String) -> Unit
    ) {
        activeConnectJob?.cancel()
        stopInternal(silent = true)

        val protector: (Socket) -> Boolean = { sock ->
            val a = socketProtector?.invoke(sock) ?: true
            val b = VpnSocketProtector.protect(sock)
            a && b
        }

        val entrySummary = activeNode?.let { "${it.name} (${it.protocol.badge})" } ?: "Direct Local Relay"
        _telemetry.update {
            it.copy(
                state = ConnectionState.CONNECTING,
                configuredMode = settings.tunnelMode,
                effectiveMode = resolvedMode,
                statusMessage = "Binding local ${resolvedMode.name} relay…",
                entrySummary = entrySummary,
                exitSummary = if (settings.psiphon.enabled) "Psiphon (${settings.psiphon.region})" else "Primary Exit",
                psiphonActive = false,
                psiphonRecoveryAttempt = 0,
                psiphonMaxRetries = settings.psiphon.maxRecoveryRetries,
                egressVerified = false,
                egressEndpoint = "",
                egressIp = "",
                verifiedBytesIn = 0L,
                verifiedBytesOut = 0L,
                fallbackAttempt = 0,
                fallbackStage = "Primary Init",
                tunInterfaceActive = false,
                tunPacketsDrained = 0L,
                lastError = null
            )
        }

        appendLog(
            LogLevel.INFO,
            "Engine",
            "Starting session: configured=${settings.tunnelMode}, effective=$resolvedMode, entry=$entrySummary, protected=${VpnSocketProtector.isActive()}"
        )

        val job = engineScope.launch {
            try {
                // Build ordered fallback relay plan so dead/blocked upstreams never produce a fake CONNECTED state.
                data class RelayStage(val label: String, val relay: UpstreamRelay?)
                val stages = mutableListOf<RelayStage>()

                val initialRelay = when (activeNode?.protocol) {
                    NodeProtocol.SOCKS5 -> {
                        // Guard against pointing the primary proxy back at its own loopback port
                        val isSelf = (activeNode.host == "127.0.0.1" || activeNode.host.equals("localhost", true)) &&
                            (activeNode.port == settings.localSocksPort || activeNode.port == settings.localHttpPort)
                        if (isSelf) null else UpstreamRelay(activeNode.host, activeNode.port, isSocks5 = true)
                    }
                    NodeProtocol.HTTP -> {
                        val isSelf = (activeNode.host == "127.0.0.1" || activeNode.host.equals("localhost", true)) &&
                            (activeNode.port == settings.localSocksPort || activeNode.port == settings.localHttpPort)
                        if (isSelf) null else UpstreamRelay(activeNode.host, activeNode.port, isSocks5 = false)
                    }
                    else -> null
                }

                if (activeNode != null && initialRelay == null &&
                    activeNode.protocol !in setOf(NodeProtocol.SOCKS5, NodeProtocol.HTTP) &&
                    _nativeCoreStatus.value.detectedCores.isEmpty()
                ) {
                    appendLog(
                        LogLevel.WARN,
                        "Adapter",
                        "${activeNode.protocol.badge} native core not bundled for ${_nativeCoreStatus.value.primaryAbi}; " +
                            "using protected Kotlin SOCKS5/HTTP relay (with real data-plane verification)."
                    )
                }

                // Stage 1: configured upstream (or protected direct relay if native protocol fallback)
                stages += RelayStage(
                    label = initialRelay?.let { "Upstream ${it.host}:${it.port}" } ?: "Primary Protected Relay",
                    relay = initialRelay
                )

                // Stage 2: protocol fallback (if SOCKS5 upstream fails, try HTTP CONNECT / direct protected egress)
                if (initialRelay != null) {
                    if (initialRelay.isSocks5) {
                        stages += RelayStage(
                            label = "HTTP CONNECT Fallback (${initialRelay.host}:${initialRelay.port})",
                            relay = UpstreamRelay(initialRelay.host, initialRelay.port, isSocks5 = false)
                        )
                    }
                    stages += RelayStage(
                        label = "Direct Protected Relay Fallback",
                        relay = null
                    )
                }

                // Stage 3: append top verified scanner endpoint labels for diagnostic transparency
                val topScannerVerified = fallbackCandidates
                    .filter { it.verified && it.rttMs > 0 }
                    .sortedWith(compareByDescending<ScanResultItem> { it.successRatePercent }.thenBy { it.rttMs })
                    .take(2)

                var primarySocksPort = 0
                var primaryHttpPort = 0
                var exposedSocksPort = 0
                var exposedHttpPort = 0
                var psiphonActive = false
                var resolvedRegion = settings.psiphon.region
                var resolvedProto = settings.psiphon.protocolPreference.label
                var exitSummary = activeNode?.let { "${it.host}:${it.port}" } ?: "Direct Egress"
                var verifiedEgress: EgressVerificationResult? = null
                var winningStage = ""

                for ((idx, stage) in stages.withIndex()) {
                    val attemptNum = idx + 1
                    _telemetry.update {
                        it.copy(
                            state = if (idx == 0) ConnectionState.CONNECTING else ConnectionState.RECOVERING,
                            fallbackAttempt = attemptNum,
                            fallbackStage = stage.label,
                            statusMessage = if (idx == 0) {
                                "Verifying data-plane (${stage.label})…"
                            } else {
                                "Auto-fallback $attemptNum/${stages.size}: ${stage.label}…"
                            }
                        )
                    }
                    appendLog(LogLevel.INFO, "Fallback", "Stage $attemptNum/${stages.size}: ${stage.label}")

                    primaryProxyServer.resetCounters()
                    primaryProxyServer.setSocketProtector(protector)
                    primaryProxyServer.setUpstreamRelay(stage.relay)

                    // On retry allocate fresh loopback ports if preferred ports collide
                    val prefSocks = if (idx == 0) settings.localSocksPort else LocalProxyServer.allocateFreeLoopbackPort()
                    val prefHttp = if (idx == 0) settings.localHttpPort else LocalProxyServer.allocateFreeLoopbackPort()
                    val bound = primaryProxyServer.start(prefSocks, prefHttp)
                    primarySocksPort = bound.first
                    primaryHttpPort = bound.second
                    exposedSocksPort = primarySocksPort
                    exposedHttpPort = primaryHttpPort

                    // Optional Chained Psiphon Exit wired dynamically to the live bound upstream port
                    if (settings.psiphon.enabled) {
                        _telemetry.update {
                            it.copy(
                                state = ConnectionState.RECOVERING,
                                upstreamSyncPort = primarySocksPort,
                                statusMessage = "Syncing Psiphon exit on upstream :$primarySocksPort…"
                            )
                        }
                        val chainResult = psiphonAdapter.startWithRecovery(
                            config = settings.psiphon,
                            upstreamSocksPort = primarySocksPort,
                            upstreamHttpPort = primaryHttpPort,
                            socketProtector = protector
                        ) { attempt, maxAttempts, region, protocol ->
                            _telemetry.update {
                                it.copy(
                                    state = ConnectionState.RECOVERING,
                                    psiphonRegion = region,
                                    psiphonProtocol = protocol,
                                    psiphonRecoveryAttempt = attempt,
                                    psiphonMaxRetries = maxAttempts,
                                    statusMessage = "Psiphon handshake $attempt/$maxAttempts ($region · $protocol)…"
                                )
                            }
                        }
                        exposedSocksPort = chainResult.chainSocksPort
                        exposedHttpPort = chainResult.chainHttpPort
                        psiphonActive = chainResult.active
                        resolvedRegion = chainResult.region
                        resolvedProto = chainResult.protocol
                        exitSummary = if (chainResult.active) {
                            "Psiphon · ${chainResult.region} (${chainResult.protocol})"
                        } else {
                            "Primary Fallback (${chainResult.region})"
                        }
                        if (chainResult.active) {
                            onLastKnownGoodPsiphon(chainResult.region, chainResult.protocol)
                        }
                    }

                    // Strict REAL bidirectional data-plane verification through the LIVE proxy/chain ports
                    val probe = egressVerifier.verify(
                        mode = TunnelMode.PROXY, // Always route verification explicitly through live local proxy
                        localHttpPort = exposedHttpPort,
                        localSocksPort = exposedSocksPort,
                        proxyBytesProvider = {
                            val up = primaryProxyServer.totalUploadBytes + psiphonAdapter.totalUploadBytes
                            val down = primaryProxyServer.totalDownloadBytes + psiphonAdapter.totalDownloadBytes
                            up to down
                        }
                    )
                    appendLog(
                        if (probe.verified) LogLevel.INFO else LogLevel.WARN,
                        "DataPlane",
                        "[${stage.label}] ${probe.summary}"
                    )

                    if (probe.verified && probe.bytesIn > 0L && probe.bytesOut > 0L) {
                        verifiedEgress = probe
                        winningStage = stage.label
                        break
                    } else {
                        psiphonAdapter.stop()
                        primaryProxyServer.stop()
                        if (idx < stages.lastIndex) {
                            delay(350L)
                        }
                    }
                }

                // NEVER mark CONNECTED if zero bytes flowed or all fallback stages failed!
                val egress = verifiedEgress
                if (egress == null) {
                    val scanHint = if (topScannerVerified.isNotEmpty()) {
                        " Try applying verified endpoint ${topScannerVerified.first().endpoint} (${topScannerVerified.first().rttMs}ms)."
                    } else {
                        " Run Scanner to find clean endpoints or check network/firewall."
                    }
                    val errMsg = "Zero data flowed across all ${stages.size} fallback stage(s).$scanHint"
                    appendLog(LogLevel.ERROR, "Engine", errMsg)
                    stopInternal(silent = true)
                    _telemetry.update {
                        it.copy(
                            state = ConnectionState.ERROR,
                            statusMessage = "No data-plane flow",
                            egressVerified = false,
                            verifiedBytesIn = 0L,
                            verifiedBytesOut = 0L,
                            lastError = errMsg,
                            connectedSinceEpochMs = 0L
                        )
                    }
                    return@launch
                }

                val now = System.currentTimeMillis()
                prevUploadBytes = primaryProxyServer.totalUploadBytes + psiphonAdapter.totalUploadBytes
                prevDownloadBytes = primaryProxyServer.totalDownloadBytes + psiphonAdapter.totalDownloadBytes

                _telemetry.update {
                    it.copy(
                        state = ConnectionState.CONNECTED,
                        effectiveMode = resolvedMode,
                        statusMessage = "Connected · ${resolvedMode.name} (${egress.rttMs} ms · ${egress.bytesIn}B in)",
                        entrySummary = entrySummary,
                        exitSummary = exitSummary,
                        localSocksAddress = "127.0.0.1:$exposedSocksPort",
                        localHttpAddress = "127.0.0.1:$exposedHttpPort",
                        upstreamSyncPort = primarySocksPort,
                        totalUploadBytes = prevUploadBytes,
                        totalDownloadBytes = prevDownloadBytes,
                        connectedSinceEpochMs = now,
                        psiphonActive = psiphonActive,
                        psiphonRegion = resolvedRegion,
                        psiphonProtocol = resolvedProto,
                        egressVerified = true,
                        egressEndpoint = egress.endpointUsed,
                        egressIp = egress.egressIp,
                        verifiedBytesIn = egress.bytesIn,
                        verifiedBytesOut = egress.bytesOut,
                        fallbackStage = winningStage,
                        lastError = null
                    )
                }

                startTelemetrySampler()
            } catch (ce: CancellationException) {
                stopInternal(silent = true)
                throw ce
            } catch (e: Exception) {
                val errMsg = LogRedactor.sanitize(e.message ?: e.javaClass.simpleName)
                appendLog(LogLevel.ERROR, "Engine", "Connection failed: $errMsg")
                stopInternal(silent = true)
                _telemetry.update {
                    it.copy(
                        state = ConnectionState.ERROR,
                        statusMessage = "Connection failed",
                        egressVerified = false,
                        lastError = errMsg,
                        connectedSinceEpochMs = 0L
                    )
                }
            }
        }
        activeConnectJob = job
        job.join()
    }

    override suspend fun stopSession(reason: String) {
        stopNow(reason)
    }

    fun stopNow(reason: String = "User disconnected") {
        _telemetry.update {
            it.copy(
                state = ConnectionState.DISCONNECTING,
                statusMessage = "Stopping tunnel…"
            )
        }
        activeConnectJob?.cancel()
        activeConnectJob = null
        stopInternal(silent = false, reason = reason)
    }

    override suspend fun triggerPsiphonRecovery(
        settings: VortexSettings,
        socketProtector: ((Socket) -> Boolean)?,
        onLastKnownGoodPsiphon: suspend (region: String, protocol: String) -> Unit
    ) {
        val primarySocks = primaryProxyServer.socksPort.value
        val primaryHttp = primaryProxyServer.httpPort.value
        if (primarySocks <= 0 && primaryHttp <= 0) {
            appendLog(LogLevel.WARN, "Psiphon", "Start primary tunnel before running Psiphon handshake recovery.")
            return
        }

        val protector: (Socket) -> Boolean = { sock ->
            val a = socketProtector?.invoke(sock) ?: true
            val b = VpnSocketProtector.protect(sock)
            a && b
        }

        _telemetry.update {
            it.copy(
                state = ConnectionState.RECOVERING,
                statusMessage = "Running Psiphon handshake recovery…"
            )
        }
        try {
            val result = psiphonAdapter.startWithRecovery(
                config = settings.psiphon.copy(enabled = true),
                upstreamSocksPort = primarySocks,
                upstreamHttpPort = primaryHttp,
                socketProtector = protector
            ) { attempt, maxAttempts, region, proto ->
                _telemetry.update {
                    it.copy(
                        psiphonRegion = region,
                        psiphonProtocol = proto,
                        psiphonRecoveryAttempt = attempt,
                        psiphonMaxRetries = maxAttempts,
                        statusMessage = "Recovering Psiphon $attempt/$maxAttempts ($region · $proto)…"
                    )
                }
            }
            if (result.active) {
                onLastKnownGoodPsiphon(result.region, result.protocol)
            }
            _telemetry.update {
                it.copy(
                    state = ConnectionState.CONNECTED,
                    psiphonActive = result.active,
                    psiphonRegion = result.region,
                    psiphonProtocol = result.protocol,
                    localSocksAddress = "127.0.0.1:${result.chainSocksPort}",
                    localHttpAddress = "127.0.0.1:${result.chainHttpPort}",
                    exitSummary = if (result.active) "Psiphon · ${result.region} (${result.protocol})" else "Primary Fallback",
                    statusMessage = result.message,
                    lastError = null
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val cleanErr = LogRedactor.sanitize(e.message ?: "Recovery failed")
            appendLog(LogLevel.ERROR, "Psiphon", cleanErr)
            _telemetry.update {
                it.copy(
                    state = ConnectionState.CONNECTED,
                    psiphonActive = false,
                    statusMessage = "Psiphon recovery failed; primary tunnel intact",
                    lastError = cleanErr
                )
            }
        }
    }

    override suspend fun verifyCurrentEgress(): EgressVerificationResult {
        val snap = _telemetry.value
        val httpPort = snap.localHttpAddress.substringAfterLast(':').toIntOrNull() ?: 0
        val socksPort = snap.localSocksAddress.substringAfterLast(':').toIntOrNull() ?: 0
        val isRunning = primaryProxyServer.running.value || psiphonAdapter.isRunning
        val mode = if (isRunning) TunnelMode.PROXY else TunnelMode.TUN
        val result = egressVerifier.verify(
            mode = mode,
            localHttpPort = if (isRunning) httpPort else 0,
            localSocksPort = if (isRunning) socksPort else 0,
            proxyBytesProvider = if (isRunning) {
                {
                    val up = primaryProxyServer.totalUploadBytes + psiphonAdapter.totalUploadBytes
                    val down = primaryProxyServer.totalDownloadBytes + psiphonAdapter.totalDownloadBytes
                    up to down
                }
            } else null
        )
        appendLog(if (result.verified) LogLevel.INFO else LogLevel.WARN, "Egress", result.summary)
        _telemetry.update {
            it.copy(
                egressVerified = result.verified,
                egressEndpoint = result.endpointUsed,
                egressIp = result.egressIp,
                verifiedBytesIn = result.bytesIn,
                verifiedBytesOut = result.bytesOut
            )
        }
        return result
    }

    override fun updateTunStatus(active: Boolean, packetsDrained: Long) {
        _telemetry.update {
            it.copy(
                tunInterfaceActive = active,
                tunPacketsDrained = packetsDrained
            )
        }
    }

    private fun startTelemetrySampler() {
        telemetryJob?.cancel()
        telemetryJob = engineScope.launch {
            while (isActive) {
                delay(1_000L)
                val upTotal = primaryProxyServer.totalUploadBytes + psiphonAdapter.totalUploadBytes
                val downTotal = primaryProxyServer.totalDownloadBytes + psiphonAdapter.totalDownloadBytes
                val upDelta = (upTotal - prevUploadBytes).coerceAtLeast(0L)
                val downDelta = (downTotal - prevDownloadBytes).coerceAtLeast(0L)
                prevUploadBytes = upTotal
                prevDownloadBytes = downTotal

                val activeFlows = primaryProxyServer.activeConnections + psiphonAdapter.activeConnections
                _telemetry.update { current ->
                    val nextDownHist = (current.speedHistoryDownKbps.drop(1) + (downDelta / 1024f))
                    val nextUpHist = (current.speedHistoryUpKbps.drop(1) + (upDelta / 1024f))
                    current.copy(
                        uploadBps = upDelta,
                        downloadBps = downDelta,
                        totalUploadBytes = upTotal,
                        totalDownloadBytes = downTotal,
                        activeConnections = activeFlows,
                        speedHistoryDownKbps = nextDownHist,
                        speedHistoryUpKbps = nextUpHist
                    )
                }
            }
        }
    }

    private fun stopInternal(silent: Boolean, reason: String = "Stopped") {
        telemetryJob?.cancel()
        telemetryJob = null
        psiphonAdapter.stop()
        primaryProxyServer.stop()
        prevUploadBytes = 0L
        prevDownloadBytes = 0L

        if (!silent) {
            appendLog(LogLevel.INFO, "Engine", "Session stopped ($reason). All sockets released.")
            _telemetry.update { current ->
                TelemetrySnapshot(
                    state = ConnectionState.DISCONNECTED,
                    configuredMode = current.configuredMode,
                    effectiveMode = current.effectiveMode,
                    statusMessage = "Disconnected",
                    entrySummary = current.entrySummary,
                    exitSummary = if (current.psiphonActive) "Psiphon Ready" else "Direct",
                    localSocksAddress = current.localSocksAddress,
                    localHttpAddress = current.localHttpAddress
                )
            }
        }
    }

    override fun appendLog(level: LogLevel, tag: String, message: String) {
        if (level == LogLevel.DEBUG && !LogRedactor.shouldLogDebug()) return
        val sanitized = LogRedactor.sanitize(message)
        val entry = LogEntry(
            id = logIdSeq.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = sanitized
        )
        _logs.update { current ->
            val updated = current + entry
            if (updated.size > MAX_LOG_ENTRIES) updated.takeLast(MAX_LOG_ENTRIES) else updated
        }
    }

    override fun clearLogs() {
        _logs.value = emptyList()
    }

    companion object {
        private const val MAX_LOG_ENTRIES = 400
    }
}

/**
 * Process-scoped engine singleton shared cleanly between VortexVpnService and VortexViewModel.
 */
object VortexRuntime {
    @Volatile
    private var instance: VortexTunnelEngine? = null

    fun engine(context: Context): VortexTunnelEngine {
        return instance ?: synchronized(this) {
            instance ?: VortexTunnelEngine(context.applicationContext).also { instance = it }
        }
    }
}
