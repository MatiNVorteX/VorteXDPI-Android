package com.example.core

import android.content.Context
import com.example.model.ConnectionState
import com.example.model.LogEntry
import com.example.model.LogLevel
import com.example.model.NativeCoreStatus
import com.example.model.NodeProtocol
import com.example.model.ProxyNode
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
 * MASQUE / WARP / pure-Kotlin SOCKS5-HTTP relay), chained Psiphon exit, and egress verification.
 */
interface TunnelEngine {
    val telemetry: StateFlow<TelemetrySnapshot>
    val logs: StateFlow<List<LogEntry>>
    val nativeCoreStatus: StateFlow<NativeCoreStatus>

    suspend fun startSession(
        settings: VortexSettings,
        activeNode: ProxyNode?,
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
        resolvedMode: TunnelMode,
        socketProtector: ((Socket) -> Boolean)?,
        onLastKnownGoodPsiphon: suspend (region: String, protocol: String) -> Unit
    ) {
        activeConnectJob?.cancel()
        stopInternal(silent = true)

        val entrySummary = activeNode?.let { "${it.name} (${it.protocol.badge})" } ?: "Direct Local Relay"
        _telemetry.update {
            it.copy(
                state = ConnectionState.CONNECTING,
                configuredMode = settings.tunnelMode,
                effectiveMode = resolvedMode,
                statusMessage = "Initializing ${resolvedMode.name} tunnel…",
                entrySummary = entrySummary,
                exitSummary = if (settings.psiphon.enabled) "Psiphon (${settings.psiphon.region})" else "Primary Exit",
                psiphonActive = false,
                psiphonRecoveryAttempt = 0,
                psiphonMaxRetries = settings.psiphon.maxRecoveryRetries,
                lastError = null
            )
        }

        appendLog(
            LogLevel.INFO,
            "Engine",
            "Starting session: configured=${settings.tunnelMode}, effective=$resolvedMode, entry=$entrySummary"
        )

        val job = engineScope.launch {
            try {
                // Step 1: Configure primary adapter relay (if node is SOCKS5/HTTP, chain directly;
                // for VLESS/VMess/Trojan/WG/AWG/WARP/MASQUE log native bridge requirements transparently)
                val upstreamNodeRelay = when (activeNode?.protocol) {
                    NodeProtocol.SOCKS5 -> UpstreamRelay(activeNode.host, activeNode.port, isSocks5 = true)
                    NodeProtocol.HTTP -> UpstreamRelay(activeNode.host, activeNode.port, isSocks5 = false)
                    else -> null
                }

                if (activeNode != null && upstreamNodeRelay == null && _nativeCoreStatus.value.detectedCores.isEmpty()) {
                    appendLog(
                        LogLevel.WARN,
                        "Adapter",
                        "${activeNode.protocol.badge} native core not bundled for ${_nativeCoreStatus.value.primaryAbi}; " +
                            "local SOCKS5/HTTP & VpnService relay active as transparent fallback."
                    )
                }

                primaryProxyServer.resetCounters()
                primaryProxyServer.setSocketProtector(socketProtector)
                primaryProxyServer.setUpstreamRelay(upstreamNodeRelay)
                val (primarySocksPort, primaryHttpPort) = primaryProxyServer.start(
                    preferredSocksPort = settings.localSocksPort,
                    preferredHttpPort = settings.localHttpPort
                )

                var exposedSocksPort = primarySocksPort
                var exposedHttpPort = primaryHttpPort
                var psiphonActive = false
                var exitSummary = activeNode?.let { "${it.host}:${it.port}" } ?: "Direct Egress"
                var resolvedRegion = settings.psiphon.region
                var resolvedProto = settings.psiphon.protocolPreference.label

                // Step 2: Optional Chained Psiphon Exit with dynamic upstream port sync & recovery loop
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
                        socketProtector = socketProtector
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

                // Step 3: Mode-aware multi-endpoint egress verification
                val egress = egressVerifier.verify(
                    mode = resolvedMode,
                    localHttpPort = exposedHttpPort,
                    localSocksPort = exposedSocksPort
                )
                appendLog(
                    if (egress.verified) LogLevel.INFO else LogLevel.WARN,
                    "Egress",
                    egress.summary
                )

                val now = System.currentTimeMillis()
                prevUploadBytes = 0L
                prevDownloadBytes = 0L

                _telemetry.update {
                    it.copy(
                        state = ConnectionState.CONNECTED,
                        effectiveMode = resolvedMode,
                        statusMessage = if (egress.verified) {
                            "Connected · ${resolvedMode.name} (${egress.rttMs} ms)"
                        } else {
                            "Connected · ${resolvedMode.name} (egress probe degraded)"
                        },
                        entrySummary = entrySummary,
                        exitSummary = exitSummary,
                        localSocksAddress = "127.0.0.1:$exposedSocksPort",
                        localHttpAddress = "127.0.0.1:$exposedHttpPort",
                        upstreamSyncPort = primarySocksPort,
                        connectedSinceEpochMs = now,
                        psiphonActive = psiphonActive,
                        psiphonRegion = resolvedRegion,
                        psiphonProtocol = resolvedProto,
                        egressVerified = egress.verified,
                        egressEndpoint = egress.endpointUsed,
                        egressIp = egress.egressIp,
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
                socketProtector = socketProtector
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
        val mode = if (snap.state == ConnectionState.CONNECTED) snap.effectiveMode else TunnelMode.TUN
        val result = egressVerifier.verify(mode, httpPort, socksPort)
        appendLog(if (result.verified) LogLevel.INFO else LogLevel.WARN, "Egress", result.summary)
        _telemetry.update {
            it.copy(
                egressVerified = result.verified,
                egressEndpoint = result.endpointUsed,
                egressIp = result.egressIp
            )
        }
        return result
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
