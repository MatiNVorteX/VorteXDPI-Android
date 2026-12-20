package com.example.ui

import android.app.Application
import android.net.VpnService
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.EgressVerificationResult
import com.example.core.VortexRuntime
import com.example.data.InstalledAppsLoader
import com.example.data.NodeUriParser
import com.example.data.SubscriptionFetcher
import com.example.data.VortexRepository
import com.example.data.WarpAccountClient
import com.example.diagnostics.EndpointScanner
import com.example.diagnostics.ScanProgress
import com.example.diagnostics.StunProber
import com.example.diagnostics.VortexDoctor
import com.example.model.AppLanguage
import com.example.model.ConnectionState
import com.example.model.DnsConfig
import com.example.model.DoctorCheckItem
import com.example.model.DoctorFixAction
import com.example.model.InstalledAppInfo
import com.example.model.LogEntry
import com.example.model.LogLevel
import com.example.model.NativeCoreStatus
import com.example.model.NodeProtocol
import com.example.model.ProxyNode
import com.example.model.PsiphonProtocol
import com.example.model.ScanOptions
import com.example.model.ScanResultItem
import com.example.model.ScannerPreset
import com.example.model.SplitTunnelMode
import com.example.model.StunProbeReport
import com.example.model.SubscriptionItem
import com.example.model.TelemetrySnapshot
import com.example.model.ThemeVariant
import com.example.model.TunnelMode
import com.example.model.VortexSettings
import com.example.model.WarpCredentials
import com.example.vpn.VortexVpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class VortexTab(val id: String, val labelKey: String) {
    CONNECT("connect", "nav_connect"),
    NODES("nodes", "nav_nodes"),
    SCANNER("scanner", "nav_scanner"),
    CHAIN("chain", "nav_chain"),
    DOCTOR("doctor", "nav_doctor"),
    SETTINGS("settings", "nav_settings")
}

sealed class VortexUiEvent {
    data class ShowMessage(val message: String) : VortexUiEvent()
    data class RequestVpnPermission(val targetMode: TunnelMode) : VortexUiEvent()
    data object RequestNotificationPermission : VortexUiEvent()
    data class ShareOrCopyText(val title: String, val payload: String) : VortexUiEvent()
}

class VortexViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val repository = VortexRepository.getInstance(appContext)
    private val engine = VortexRuntime.engine(appContext)
    private val subscriptionFetcher = SubscriptionFetcher()
    private val scanner = EndpointScanner()
    private val stunProber = StunProber()
    private val doctor = VortexDoctor()
    private val warpClient = WarpAccountClient()

    val settings: StateFlow<VortexSettings> = repository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = VortexSettings()
    )

    val nodes: StateFlow<List<ProxyNode>> = repository.nodesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    val subscriptions: StateFlow<List<SubscriptionItem>> = repository.subscriptionsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    val scanResults: StateFlow<List<ScanResultItem>> = repository.scanResultsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    val warpCredentials: StateFlow<WarpCredentials> = repository.warpCredentialsFlow
    val telemetry: StateFlow<TelemetrySnapshot> = engine.telemetry
    val logs: StateFlow<List<LogEntry>> = engine.logs
    val nativeCoreStatus: StateFlow<NativeCoreStatus> = engine.nativeCoreStatus

    val presets: List<ScannerPreset> = scanner.defaultPresets

    private val _selectedTab = MutableStateFlow(VortexTab.CONNECT)
    val selectedTab: StateFlow<VortexTab> = _selectedTab.asStateFlow()

    private val _scanProgress = MutableStateFlow(ScanProgress())
    val scanProgress: StateFlow<ScanProgress> = _scanProgress.asStateFlow()

    private val _stunReport = MutableStateFlow<StunProbeReport?>(null)
    val stunReport: StateFlow<StunProbeReport?> = _stunReport.asStateFlow()

    private val _stunRunning = MutableStateFlow(false)
    val stunRunning: StateFlow<Boolean> = _stunRunning.asStateFlow()

    private val _doctorChecks = MutableStateFlow<List<DoctorCheckItem>>(emptyList())
    val doctorChecks: StateFlow<List<DoctorCheckItem>> = _doctorChecks.asStateFlow()

    private val _lastEgressResult = MutableStateFlow<EgressVerificationResult?>(null)
    val lastEgressResult: StateFlow<EgressVerificationResult?> = _lastEgressResult.asStateFlow()

    private val _egressChecking = MutableStateFlow(false)
    val egressChecking: StateFlow<Boolean> = _egressChecking.asStateFlow()

    private val _warpBusy = MutableStateFlow(false)
    val warpBusy: StateFlow<Boolean> = _warpBusy.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _pingingNodeIds = MutableStateFlow<Set<String>>(emptySet())
    val pingingNodeIds: StateFlow<Set<String>> = _pingingNodeIds.asStateFlow()

    private val _events = MutableSharedFlow<VortexUiEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<VortexUiEvent> = _events.asSharedFlow()

    private var scanJob: Job? = null

    init {
        refreshDoctor()
        loadInstalledApps()
    }

    fun selectTab(tab: VortexTab) {
        _selectedTab.value = tab
        if (tab == VortexTab.DOCTOR) {
            refreshDoctor()
        }
    }

    // --- Connection & Mode Controls ---

    fun setTunnelMode(mode: TunnelMode) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(tunnelMode = mode) }
            engine.appendLog(LogLevel.INFO, "Config", "Tunnel mode set to ${mode.name}")
            if (telemetry.value.state == ConnectionState.CONNECTED) {
                requestConnect(mode)
            }
        }
    }

    fun toggleConnection() {
        val state = telemetry.value.state
        if (state == ConnectionState.CONNECTED ||
            state == ConnectionState.CONNECTING ||
            state == ConnectionState.RECOVERING
        ) {
            disconnect()
        } else {
            requestConnect(settings.value.tunnelMode)
        }
    }

    fun requestConnect(mode: TunnelMode = settings.value.tunnelMode) {
        val needsVpnConsent = (mode == TunnelMode.TUN || mode == TunnelMode.AUTO) &&
            VpnService.prepare(appContext) != null
        if (needsVpnConsent) {
            _events.tryEmit(VortexUiEvent.RequestVpnPermission(mode))
        } else {
            VortexVpnService.startConnect(appContext, mode)
        }
    }

    fun onVpnPermissionResult(granted: Boolean, requestedMode: TunnelMode) {
        if (granted) {
            VortexVpnService.startConnect(appContext, requestedMode)
        } else if (requestedMode == TunnelMode.AUTO) {
            engine.appendLog(LogLevel.WARN, "VPN", "VPN consent declined in Auto mode; starting Local Proxy mode.")
            VortexVpnService.startConnect(appContext, TunnelMode.PROXY)
        } else {
            engine.appendLog(LogLevel.WARN, "VPN", "TUN mode requires Android VPN permission.")
            _events.tryEmit(VortexUiEvent.ShowMessage("VPN permission required for TUN mode"))
        }
    }

    fun disconnect() {
        VortexVpnService.requestDisconnect(appContext)
    }

    // --- Subscriptions & Nodes ---

    fun selectActiveNode(nodeId: String) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(activeNodeId = nodeId) }
            val picked = nodes.value.firstOrNull { it.id == nodeId }
            if (picked != null) {
                engine.appendLog(LogLevel.INFO, "Nodes", "Selected entry node: ${picked.name} (${picked.host}:${picked.port})")
            }
        }
    }

    fun addSubscriptionAndSync(name: String, url: String) {
        val cleanName = name.trim().ifBlank { "Subscription" }
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return

        viewModelScope.launch {
            val newSub = SubscriptionItem(name = cleanName, url = cleanUrl)
            val updatedSubs = subscriptions.value + newSub
            repository.saveSubscriptions(updatedSubs)
            syncSubscription(newSub.id)
        }
    }

    fun syncSubscription(subscriptionId: String) {
        viewModelScope.launch {
            val sub = subscriptions.value.firstOrNull { it.id == subscriptionId } ?: return@launch
            engine.appendLog(LogLevel.INFO, "Sub", "Syncing subscription '${sub.name}'…")
            val result = subscriptionFetcher.fetchSubscription(sub.url, sub.id, sub.name)
            result.onSuccess { fetchedNodes ->
                val retained = nodes.value.filterNot { it.subscriptionId == sub.id }
                val merged = retained + fetchedNodes
                repository.saveNodes(merged)
                val updatedSubs = subscriptions.value.map {
                    if (it.id == sub.id) it.copy(
                        lastUpdatedAt = System.currentTimeMillis(),
                        nodeCount = fetchedNodes.size,
                        lastError = null
                    ) else it
                }
                repository.saveSubscriptions(updatedSubs)
                engine.appendLog(LogLevel.INFO, "Sub", "Synced ${fetchedNodes.size} nodes from '${sub.name}'.")
                _events.tryEmit(VortexUiEvent.ShowMessage("Synced ${fetchedNodes.size} nodes"))
            }.onFailure { err ->
                val msg = err.message ?: "Sync failed"
                val updatedSubs = subscriptions.value.map {
                    if (it.id == sub.id) it.copy(lastError = msg) else it
                }
                repository.saveSubscriptions(updatedSubs)
                engine.appendLog(LogLevel.ERROR, "Sub", "Failed syncing '${sub.name}': $msg")
                _events.tryEmit(VortexUiEvent.ShowMessage(msg))
            }
        }
    }

    fun deleteSubscription(subscriptionId: String) {
        viewModelScope.launch {
            repository.saveSubscriptions(subscriptions.value.filterNot { it.id == subscriptionId })
            repository.saveNodes(nodes.value.filterNot { it.subscriptionId == subscriptionId })
        }
    }

    fun importStandaloneConfigs(rawPayload: String) {
        viewModelScope.launch {
            val parsed = NodeUriParser.parsePayload(rawPayload, defaultGroup = "Imported")
            if (parsed.isEmpty()) {
                _events.tryEmit(VortexUiEvent.ShowMessage("No valid proxy URIs detected"))
                return@launch
            }
            val merged = nodes.value + parsed
            repository.saveNodes(merged)
            if (settings.value.activeNodeId == null) {
                repository.updateSettings { it.copy(activeNodeId = parsed.first().id) }
            }
            engine.appendLog(LogLevel.INFO, "Nodes", "Imported ${parsed.size} node(s).")
            _events.tryEmit(VortexUiEvent.ShowMessage("Imported ${parsed.size} node(s)"))
        }
    }

    fun upsertNode(node: ProxyNode) {
        viewModelScope.launch {
            val current = nodes.value
            val exists = current.any { it.id == node.id }
            val updated = if (exists) current.map { if (it.id == node.id) node else it } else current + node
            repository.saveNodes(updated)
            if (settings.value.activeNodeId == null) {
                repository.updateSettings { it.copy(activeNodeId = node.id) }
            }
        }
    }

    fun deleteNode(nodeId: String) {
        viewModelScope.launch {
            val updated = nodes.value.filterNot { it.id == nodeId }
            repository.saveNodes(updated)
            if (settings.value.activeNodeId == nodeId) {
                repository.updateSettings { it.copy(activeNodeId = updated.firstOrNull()?.id) }
            }
        }
    }

    fun pingNode(node: ProxyNode) {
        viewModelScope.launch {
            _pingingNodeIds.value = _pingingNodeIds.value + node.id
            val isUdp = node.protocol in setOf(
                NodeProtocol.WARP,
                NodeProtocol.WIREGUARD,
                NodeProtocol.AMNEZIA_WG,
                NodeProtocol.MASQUE
            )
            val rtt = scanner.pingSingleHost(
                host = node.host,
                port = node.port,
                tls = node.tls,
                sni = node.sni,
                isUdpProtocol = isUdp
            )
            val updated = nodes.value.map {
                if (it.id == node.id) it.copy(rttMs = rtt ?: -1, lastCheckedAt = System.currentTimeMillis())
                else it
            }
            repository.saveNodes(updated)
            _pingingNodeIds.value = _pingingNodeIds.value - node.id
        }
    }

    fun pingAllNodes() {
        viewModelScope.launch {
            val list = nodes.value
            list.forEach { node -> pingNode(node) }
        }
    }

    // --- Scanner & Presets ---

    fun startScan(preset: ScannerPreset, options: ScanOptions) {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            val discovered = mutableListOf<ScanResultItem>()
            engine.appendLog(
                LogLevel.INFO,
                "Scanner",
                "Starting '${preset.name}' (conc=${options.concurrency}, timeout=${options.timeoutMs}ms, probes=${options.probesPerTarget})…"
            )
            try {
                val finalList = scanner.scanPreset(
                    preset = preset,
                    options = options,
                    onProgress = { _scanProgress.value = it },
                    onResult = { item ->
                        discovered.add(item)
                    }
                )
                repository.saveScanResults(finalList)
                val verifiedCount = finalList.count { it.verified }
                engine.appendLog(
                    LogLevel.INFO,
                    "Scanner",
                    "Scan finished: $verifiedCount/${finalList.size} verified endpoints."
                )
            } catch (_: CancellationException) {
                _scanProgress.value = ScanProgress(running = false)
                if (discovered.isNotEmpty()) {
                    repository.saveScanResults(scanner.rankResults(discovered))
                }
                engine.appendLog(LogLevel.WARN, "Scanner", "Scan cancelled by user.")
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        _scanProgress.value = ScanProgress(running = false)
    }

    fun applyScanResultToConfig(item: ScanResultItem) {
        viewModelScope.launch {
            val resolvedProtocol = when {
                item.protocolHint.equals("WARP", ignoreCase = true) -> NodeProtocol.WARP
                item.protocolHint.equals("AWG", ignoreCase = true) ||
                    item.group.equals("AmneziaWG", ignoreCase = true) -> NodeProtocol.AMNEZIA_WG
                item.protocolHint.equals("MASQUE", ignoreCase = true) ||
                    item.group.equals("MASQUE", ignoreCase = true) -> NodeProtocol.MASQUE
                item.group.equals("WARP", ignoreCase = true) || item.port == 2408 -> NodeProtocol.WARP
                else -> NodeProtocol.VLESS
            }
            val isWgFamily = resolvedProtocol == NodeProtocol.WARP || resolvedProtocol == NodeProtocol.AMNEZIA_WG
            val isMasque = resolvedProtocol == NodeProtocol.MASQUE
            val newNode = ProxyNode(
                name = "${item.group} ${item.ip} (${if (item.rttMs > 0) "${item.rttMs}ms" else "—"})",
                protocol = resolvedProtocol,
                host = item.ip,
                port = item.port,
                sni = item.sni,
                tls = !isWgFamily,
                echEnabled = item.echSupported,
                security = if (isWgFamily) "noise-ik" else "tls",
                transport = when {
                    isWgFamily -> "udp"
                    isMasque -> "quic"
                    else -> "tcp"
                },
                alpn = item.alpnProtocol.ifBlank { if (isMasque) "h3" else "h2,http/1.1" },
                group = "Scanner",
                rttMs = item.rttMs.takeIf { it > 0 },
                lastCheckedAt = item.checkedAt
            )
            repository.saveNodes(listOf(newNode) + nodes.value)
            repository.updateSettings { it.copy(activeNodeId = newNode.id) }
            if (isWgFamily && warpCredentials.value.isConfigured) {
                repository.saveWarpCredentials(
                    warpCredentials.value.copy(endpoint = "${item.ip}:${item.port}")
                )
            }
            val protoNote = "${resolvedProtocol.badge} · ${item.ip}:${item.port}"
            engine.appendLog(LogLevel.INFO, "Scanner", "Applied $protoNote (SNI=${item.sni}, ${item.rttMs} ms) to active config.")
            val reconnectHint = if (telemetry.value.state == ConnectionState.CONNECTED) " — reconnect to apply" else ""
            _events.tryEmit(VortexUiEvent.ShowMessage("Applied $protoNote$reconnectHint"))
        }
    }

    fun exportScanCsv() {
        val csv = repository.exportScanResultsCsv(scanResults.value)
        _events.tryEmit(VortexUiEvent.ShareOrCopyText("VorteX Scan CSV", csv))
    }

    fun exportScanJson() {
        val json = repository.exportScanResultsJson(scanResults.value)
        _events.tryEmit(VortexUiEvent.ShareOrCopyText("VorteX Scan JSON", json))
    }

    // --- Exit Chain & Psiphon ---

    fun setPsiphonEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(psiphon = it.psiphon.copy(enabled = enabled)) }
            engine.appendLog(LogLevel.INFO, "Psiphon", "Exit with Psiphon = $enabled")
        }
    }

    fun setPsiphonRegion(region: String) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(psiphon = it.psiphon.copy(region = region)) }
        }
    }

    fun setPsiphonProtocol(protocol: PsiphonProtocol) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(psiphon = it.psiphon.copy(protocolPreference = protocol)) }
        }
    }

    fun setPsiphonDirectFallback(allow: Boolean) {
        viewModelScope.launch {
            repository.updateSettings {
                it.copy(psiphon = it.psiphon.copy(allowDirectUpstreamFallback = allow))
            }
        }
    }

    fun setPsiphonMaxRetries(retries: Int) {
        viewModelScope.launch {
            repository.updateSettings {
                it.copy(psiphon = it.psiphon.copy(maxRecoveryRetries = retries.coerceIn(1, 8)))
            }
        }
    }

    fun triggerPsiphonRecovery() {
        viewModelScope.launch {
            if (telemetry.value.state != ConnectionState.CONNECTED) {
                setPsiphonEnabled(true)
                requestConnect(settings.value.tunnelMode)
            } else {
                engine.triggerPsiphonRecovery(
                    settings = settings.value,
                    onLastKnownGoodPsiphon = { region, proto ->
                        repository.recordLastKnownGoodPsiphon(region, proto)
                    }
                )
            }
        }
    }

    // --- Traffic, STUN & Doctor ---

    fun runEgressVerification() {
        viewModelScope.launch {
            _egressChecking.value = true
            _lastEgressResult.value = engine.verifyCurrentEgress()
            _egressChecking.value = false
        }
    }

    fun runStunProbe() {
        viewModelScope.launch {
            _stunRunning.value = true
            engine.appendLog(LogLevel.INFO, "STUN", "Running RFC 5389 UDP STUN probe…")
            val report = stunProber.runProbe()
            _stunReport.value = report
            engine.appendLog(
                if (report.reachable) LogLevel.INFO else LogLevel.WARN,
                "STUN",
                report.message
            )
            _stunRunning.value = false
        }
    }

    fun refreshDoctor() {
        viewModelScope.launch {
            val running = telemetry.value.state == ConnectionState.CONNECTED
            _doctorChecks.value = doctor.runDiagnostics(appContext, settings.value, running)
        }
    }

    fun applyDoctorFix(action: DoctorFixAction) {
        viewModelScope.launch {
            when (action) {
                DoctorFixAction.FIX_DNS -> {
                    repository.updateSettings {
                        it.copy(dns = it.dns.copy(primaryDns = "1.1.1.1", secondaryDns = "1.0.0.1"))
                    }
                    _events.tryEmit(VortexUiEvent.ShowMessage("Restored DNS to 1.1.1.1 / 1.0.0.1"))
                }
                DoctorFixAction.SWITCH_TO_PROXY -> {
                    repository.updateSettings { it.copy(tunnelMode = TunnelMode.PROXY) }
                    _events.tryEmit(VortexUiEvent.ShowMessage("Switched to Local Proxy mode"))
                }
                DoctorFixAction.RESET_PORTS -> {
                    repository.updateSettings { it.copy(localSocksPort = 10808, localHttpPort = 10809) }
                    _events.tryEmit(VortexUiEvent.ShowMessage("Reset local ports to 10808 / 10809"))
                }
                DoctorFixAction.ENABLE_BYPASS_LAN -> {
                    repository.updateSettings { it.copy(dns = it.dns.copy(bypassLan = true)) }
                    _events.tryEmit(VortexUiEvent.ShowMessage("Enabled LAN bypass routing"))
                }
                DoctorFixAction.ENABLE_AUTO_RECONNECT -> {
                    repository.updateSettings { it.copy(autoReconnect = true) }
                    _events.tryEmit(VortexUiEvent.ShowMessage("Enabled Auto-Reconnect"))
                }
                DoctorFixAction.DISABLE_BROKEN_EXIT -> {
                    repository.updateSettings { it.copy(psiphon = it.psiphon.copy(enabled = false)) }
                }
                DoctorFixAction.REQUEST_NOTIFICATIONS -> {
                    _events.tryEmit(VortexUiEvent.RequestNotificationPermission)
                }
                DoctorFixAction.NONE -> Unit
            }
            refreshDoctor()
        }
    }

    fun clearLogs() {
        engine.clearLogs()
    }

    // --- Settings, Split-Tunneling, DNS, WARP & Backup ---

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(language = language) }
        }
    }

    fun setThemeVariant(variant: ThemeVariant) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(themeVariant = variant) }
        }
    }

    fun setAutoReconnect(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(autoReconnect = enabled) }
        }
    }

    fun updateLocalPorts(socksPort: Int, httpPort: Int) {
        if (socksPort !in 1024..65535 || httpPort !in 1024..65535 || socksPort == httpPort) {
            _events.tryEmit(VortexUiEvent.ShowMessage("Ports must be distinct values between 1024 and 65535"))
            return
        }
        viewModelScope.launch {
            repository.updateSettings {
                it.copy(localSocksPort = socksPort, localHttpPort = httpPort)
            }
            _events.tryEmit(VortexUiEvent.ShowMessage("Local proxy ports saved"))
        }
    }

    fun setSplitTunnelMode(mode: SplitTunnelMode) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(splitTunnel = it.splitTunnel.copy(mode = mode)) }
        }
    }

    fun toggleSplitTunnelPackage(packageName: String) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            repository.updateSettings { current ->
                val set = current.splitTunnel.selectedPackages.toMutableSet()
                if (!set.add(clean)) set.remove(clean)
                current.copy(splitTunnel = current.splitTunnel.copy(selectedPackages = set.sorted()))
            }
        }
    }

    fun loadInstalledApps() {
        viewModelScope.launch {
            _installedApps.value = InstalledAppsLoader.loadLaunchableApps(appContext)
        }
    }

    fun updateDns(dns: DnsConfig) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(dns = dns) }
            _events.tryEmit(VortexUiEvent.ShowMessage("DNS configuration updated"))
        }
    }

    fun registerOrRefreshWarp() {
        viewModelScope.launch {
            _warpBusy.value = true
            engine.appendLog(LogLevel.INFO, "WARP", "Registering new Cloudflare WARP X25519 device credentials…")
            val result = warpClient.registerNewAccount()
            result.onSuccess { creds ->
                repository.saveWarpCredentials(creds)
                engine.appendLog(LogLevel.INFO, "WARP", "WARP account registered & stored in AndroidKeyStore vault.")
                _events.tryEmit(VortexUiEvent.ShowMessage("WARP account ready (${creds.endpoint})"))
            }.onFailure { err ->
                val msg = err.message ?: "WARP registration failed"
                engine.appendLog(LogLevel.ERROR, "WARP", "WARP registration error: $msg")
                _events.tryEmit(VortexUiEvent.ShowMessage(msg))
            }
            _warpBusy.value = false
        }
    }

    fun addWarpAsNode() {
        val creds = warpCredentials.value
        if (!creds.isConfigured) {
            _events.tryEmit(VortexUiEvent.ShowMessage("Register or import WARP credentials first"))
            return
        }
        val node = warpClient.toProxyNode(creds)
        upsertNode(node)
        selectActiveNode(node.id)
        _events.tryEmit(VortexUiEvent.ShowMessage("Added WARP node to active config"))
    }

    fun exportWarpWireGuardConfig() {
        val creds = warpCredentials.value
        if (!creds.isConfigured) {
            _events.tryEmit(VortexUiEvent.ShowMessage("No WARP account registered"))
            return
        }
        val wgConf = warpClient.exportWireGuardConfig(creds)
        _events.tryEmit(VortexUiEvent.ShareOrCopyText("VorteX WARP WireGuard", wgConf))
    }

    fun importWarpCredentialsJson(json: String) {
        runCatching {
            val adapter = repository.moshi.adapter(WarpCredentials::class.java)
            val parsed = adapter.fromJson(json.trim()) ?: throw IllegalArgumentException("Invalid WARP JSON")
            require(parsed.privateKey.isNotBlank() && parsed.publicKey.isNotBlank()) {
                "WARP JSON requires privateKey and publicKey"
            }
            repository.saveWarpCredentials(parsed.copy(updatedAt = System.currentTimeMillis()))
            _events.tryEmit(VortexUiEvent.ShowMessage("WARP credentials imported to encrypted vault"))
        }.onFailure { err ->
            _events.tryEmit(VortexUiEvent.ShowMessage(err.message ?: "Import failed"))
        }
    }

    fun exportPortableBackup() {
        viewModelScope.launch {
            val json = repository.exportPortableBackupJson()
            _events.tryEmit(VortexUiEvent.ShareOrCopyText("VorteX v4 Backup JSON", json))
        }
    }

    fun importPortableBackup(json: String) {
        viewModelScope.launch {
            repository.importPortableBackupJson(json)
                .onSuccess { bundle ->
                    engine.appendLog(LogLevel.INFO, "Backup", "Restored ${bundle.nodes.size} nodes & ${bundle.subscriptions.size} subscriptions.")
                    _events.tryEmit(VortexUiEvent.ShowMessage("Restored backup (${bundle.nodes.size} nodes)"))
                }
                .onFailure { err ->
                    _events.tryEmit(VortexUiEvent.ShowMessage(err.message ?: "Invalid backup JSON"))
                }
        }
    }
}
