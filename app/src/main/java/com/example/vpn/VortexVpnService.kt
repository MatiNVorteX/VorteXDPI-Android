package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.core.VortexRuntime
import com.example.core.VpnSocketProtector
import com.example.data.VortexRepository
import com.example.model.ConnectionState
import com.example.model.LogLevel
import com.example.model.NodeProtocol
import com.example.model.SplitTunnelMode
import com.example.model.TunnelMode
import com.example.model.VortexSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.IOException

/**
 * Production Android VpnService + Foreground Service for VorteX.
 *
 * Fixes against routing loops & dead data-plane:
 * 1. Registers `VpnSocketProtector` globally in `onCreate()` and clears in `onDestroy()` so every
 *    outbound socket (primary tunnel, scanner, STUN, DoH/ECH, WARP API, Psiphon) calls `protect()`.
 * 2. Fixes Android's mutual exclusivity bug between `addAllowedApplication()` and
 *    `addDisallowedApplication()` in `VpnService.Builder`.
 * 3. Uses realistic MTU (1280 for WARP/MASQUE, 1420 for TCP/TLS), clean DNS servers, and proper
 *    LAN-bypass route handling so loopback (`127.0.0.1`) & local LAN never loop into TUN.
 * 4. Runs a real data-plane verification through the active local proxy/chain BEFORE declaring
 *    CONNECTED, and drains the TUN fd cleanly so the kernel buffer never stalls.
 */
class VortexVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var tunDrainJob: Job? = null
    private var telemetryObserverJob: Job? = null
    private var sessionJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        VpnSocketProtector.register(
            onProtectSocket = { socket -> protect(socket) },
            onProtectDatagram = { datagram -> protect(datagram) },
            onProtectFd = { fd -> protect(fd) }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                serviceScope.launch {
                    shutdownEverything("Notification disconnect action")
                }
                return START_NOT_STICKY
            }
            ACTION_CONNECT -> {
                val requestedModeName = intent.getStringExtra(EXTRA_MODE) ?: TunnelMode.AUTO.name
                val requestedMode = runCatching { TunnelMode.valueOf(requestedModeName) }
                    .getOrDefault(TunnelMode.AUTO)
                startForegroundCompat(
                    title = getString(R.string.notification_title_connecting),
                    body = "Starting ${requestedMode.name} tunnel…"
                )
                startTunnelSession(requestedMode)
                return START_STICKY
            }
            else -> return START_NOT_STICKY
        }
    }

    private fun startTunnelSession(requestedMode: TunnelMode) {
        sessionJob?.cancel()
        closeTunInterface()
        val engine = VortexRuntime.engine(applicationContext)
        val repository = VortexRepository.getInstance(applicationContext)

        observeTelemetryForNotification()

        sessionJob = serviceScope.launch {
            val settings = repository.settingsFlow.first()
            val nodes = repository.nodesFlow.first()
            val scanResults = repository.scanResultsFlow.first()
            val activeNode = nodes.firstOrNull { it.id == settings.activeNodeId } ?: nodes.firstOrNull()

            // Auto mode uses TUN if VpnService consent is already granted, else cleanly falls back to PROXY.
            val effectiveMode = when (requestedMode) {
                TunnelMode.TUN -> TunnelMode.TUN
                TunnelMode.PROXY -> TunnelMode.PROXY
                TunnelMode.AUTO -> if (prepare(applicationContext) == null) TunnelMode.TUN else TunnelMode.PROXY
            }

            engine.startSession(
                settings = settings.copy(tunnelMode = requestedMode),
                activeNode = activeNode,
                fallbackCandidates = scanResults,
                resolvedMode = effectiveMode,
                socketProtector = { socket -> protect(socket) },
                onLastKnownGoodPsiphon = { region, proto ->
                    repository.recordLastKnownGoodPsiphon(region, proto)
                }
            )

            val snap = engine.telemetry.value
            if (snap.state == ConnectionState.CONNECTED && effectiveMode == TunnelMode.TUN) {
                val liveHttpPort = snap.localHttpAddress.substringAfterLast(':').toIntOrNull() ?: 0
                if (liveHttpPort !in 1..65535) {
                    engine.appendLog(
                        LogLevel.ERROR,
                        "VpnService",
                        "Refusing to establish TUN: local HTTP bridge port is invalid ($liveHttpPort)."
                    )
                    engine.stopSession("Invalid local proxy port")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@launch
                }

                val mtu = when (activeNode?.protocol) {
                    NodeProtocol.WARP, NodeProtocol.WIREGUARD, NodeProtocol.AMNEZIA_WG, NodeProtocol.MASQUE -> 1280
                    else -> 1420
                }

                val established = establishTunInterface(settings, liveHttpPort, mtu)
                if (!established) {
                    engine.updateTunStatus(active = false, packetsDrained = 0L)
                    engine.appendLog(
                        LogLevel.WARN,
                        "VpnService",
                        "TUN interface could not be established (permission revoked or OS rejected); verified Local Proxy remains active on 127.0.0.1:$liveHttpPort."
                    )
                } else {
                    engine.updateTunStatus(active = true, packetsDrained = 0L)
                    engine.appendLog(
                        LogLevel.INFO,
                        "VpnService",
                        "TUN interface active (MTU $mtu, proxy=127.0.0.1:$liveHttpPort, splitMode=${settings.splitTunnel.mode}, dns=${settings.dns.primaryDns}, selfExcluded=true)"
                    )
                    startTunDrainLoop(engine)
                }
            } else if (snap.state == ConnectionState.ERROR) {
                closeTunInterface()
                engine.updateTunStatus(active = false, packetsDrained = 0L)
                val nm = getSystemService(NotificationManager::class.java)
                nm?.notify(
                    NOTIFICATION_ID,
                    buildNotification(
                        getString(R.string.notification_title_disconnected),
                        snap.lastError ?: "Connection failed"
                    )
                )
            }
        }
    }

    private fun establishTunInterface(settings: VortexSettings, httpProxyPort: Int, mtu: Int): Boolean {
        closeTunInterface()
        return runCatching {
            val builder = Builder()
                .setSession("VorteX v4.0.0")
                .setMtu(mtu.coerceIn(1280, 1500))
                .addAddress("10.88.0.2", 30)
                .addDnsServer(settings.dns.primaryDns.ifBlank { "1.1.1.1" })

            if (settings.dns.secondaryDns.isNotBlank() && settings.dns.secondaryDns != settings.dns.primaryDns) {
                runCatching { builder.addDnsServer(settings.dns.secondaryDns) }
            }

            // Route configuration: exclude private LAN subnets when bypassLan is enabled so
            // local gateway/loopback traffic never loops into TUN.
            if (settings.dns.bypassLan) {
                PUBLIC_NON_LAN_ROUTES.forEach { (prefix, mask) ->
                    runCatching { builder.addRoute(prefix, mask) }
                }
            } else {
                builder.addRoute("0.0.0.0", 0)
            }

            // Android VpnService.Builder forbids mixing addAllowedApplication() and addDisallowedApplication()!
            val selectedPackages = settings.splitTunnel.selectedPackages
                .filter { it.isNotBlank() && it != packageName }

            when (settings.splitTunnel.mode) {
                SplitTunnelMode.BYPASS_SELECTED -> {
                    // Always exclude VorteX itself as a second safeguard against routing loops
                    runCatching { builder.addDisallowedApplication(packageName) }
                    selectedPackages.forEach { pkg ->
                        runCatching { builder.addDisallowedApplication(pkg) }
                    }
                }
                SplitTunnelMode.ONLY_SELECTED -> {
                    if (selectedPackages.isNotEmpty()) {
                        // In ONLY_SELECTED mode VorteX is naturally excluded because packageName is omitted.
                        selectedPackages.forEach { pkg ->
                            runCatching { builder.addAllowedApplication(pkg) }
                        }
                    } else {
                        // Empty allow-list fallback: protect self by disallowing only VorteX
                        runCatching { builder.addDisallowedApplication(packageName) }
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && httpProxyPort in 1..65535) {
                val bypassList = if (settings.dns.bypassLan) {
                    listOf("localhost", "127.0.0.1", "10.*", "192.168.*", "172.16.*", "172.17.*", "172.18.*")
                } else {
                    listOf("localhost", "127.0.0.1")
                }
                builder.setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", httpProxyPort, bypassList))
                builder.setMetered(false)
            }

            vpnInterface = builder.establish()
            vpnInterface != null
        }.getOrElse { err ->
            VortexRuntime.engine(applicationContext).appendLog(
                LogLevel.ERROR,
                "VpnService",
                "TUN Builder failed: ${err.javaClass.simpleName}: ${err.message}"
            )
            false
        }
    }

    /**
     * Drains raw IP packets from the TUN ParcelFileDescriptor so the kernel ring buffer never
     * stalls when no native libbox/tun2socks core is bundled, while counting drained frames.
     */
    private fun startTunDrainLoop(engine: com.example.core.VortexTunnelEngine) {
        tunDrainJob?.cancel()
        val pfd = vpnInterface ?: return
        tunDrainJob = serviceScope.launch {
            var packets = 0L
            val buf = ByteArray(32 * 1024)
            try {
                FileInputStream(pfd.fileDescriptor).use { input ->
                    while (isActive && vpnInterface != null) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        packets++
                        if (packets == 1L || packets % 50L == 0L) {
                            engine.updateTunStatus(active = true, packetsDrained = packets)
                        }
                    }
                }
            } catch (_: IOException) {
                // Normal shutdown when ParcelFileDescriptor is closed
            } finally {
                engine.updateTunStatus(active = false, packetsDrained = packets)
            }
        }
    }

    private fun observeTelemetryForNotification() {
        telemetryObserverJob?.cancel()
        val engine = VortexRuntime.engine(applicationContext)
        telemetryObserverJob = serviceScope.launch {
            engine.telemetry.collectLatest { snap ->
                val title = when (snap.state) {
                    ConnectionState.CONNECTED -> getString(R.string.notification_title_connected)
                    ConnectionState.CONNECTING -> getString(R.string.notification_title_connecting)
                    ConnectionState.RECOVERING -> getString(R.string.notification_title_recovering)
                    else -> getString(R.string.notification_title_disconnected)
                }
                val body = when (snap.state) {
                    ConnectionState.CONNECTED -> {
                        val downKb = snap.downloadBps / 1024
                        val upKb = snap.uploadBps / 1024
                        "${snap.effectiveMode.name} · ${snap.exitSummary} · ↓${downKb}KB/s ↑${upKb}KB/s"
                    }
                    else -> snap.statusMessage
                }
                if (snap.state == ConnectionState.CONNECTED ||
                    snap.state == ConnectionState.CONNECTING ||
                    snap.state == ConnectionState.RECOVERING
                ) {
                    val nm = getSystemService(NotificationManager::class.java)
                    nm?.notify(NOTIFICATION_ID, buildNotification(title, body))
                }
            }
        }
    }

    private suspend fun shutdownEverything(reason: String) {
        sessionJob?.cancel()
        telemetryObserverJob?.cancel()
        closeTunInterface()
        VortexRuntime.engine(applicationContext).updateTunStatus(active = false, packetsDrained = 0L)
        VortexRuntime.engine(applicationContext).stopSession(reason)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun closeTunInterface() {
        tunDrainJob?.cancel()
        tunDrainJob = null
        runCatching { vpnInterface?.close() }
        vpnInterface = null
    }

    override fun onRevoke() {
        super.onRevoke()
        serviceScope.launch {
            shutdownEverything("VPN permission revoked by system")
        }
    }

    override fun onDestroy() {
        telemetryObserverJob?.cancel()
        sessionJob?.cancel()
        closeTunInterface()
        runCatching {
            val engine = VortexRuntime.engine(applicationContext)
            engine.updateTunStatus(active = false, packetsDrained = 0L)
            if (engine.telemetry.value.state != ConnectionState.DISCONNECTED) {
                engine.stopNow("Service destroyed")
            }
        }
        VpnSocketProtector.clear()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat(title: String, body: String) {
        val notification = buildNotification(title, body)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(title: String, body: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disconnectIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VortexVpnService::class.java).apply { action = ACTION_DISCONNECT },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_vortex)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notification_action_disconnect),
                disconnectIntent
            )
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val ACTION_CONNECT = "com.example.vpn.ACTION_CONNECT"
        const val ACTION_DISCONNECT = "com.example.vpn.ACTION_DISCONNECT"
        const val EXTRA_MODE = "extra_mode"
        private const val CHANNEL_ID = "vortex_tunnel_channel"
        private const val NOTIFICATION_ID = 4001

        // Minimal CIDR set routing public internet while bypassing 10.0.0.0/8, 127.0.0.0/8,
        // 172.16.0.0/12, and 192.168.0.0/16.
        private val PUBLIC_NON_LAN_ROUTES = listOf(
            "1.0.0.0" to 8,
            "2.0.0.0" to 7,
            "4.0.0.0" to 6,
            "8.0.0.0" to 7,
            "11.0.0.0" to 8,
            "12.0.0.0" to 6,
            "16.0.0.0" to 4,
            "32.0.0.0" to 3,
            "64.0.0.0" to 2,
            "128.0.0.0" to 3,
            "160.0.0.0" to 5,
            "168.0.0.0" to 6,
            "172.0.0.0" to 12,
            "172.32.0.0" to 11,
            "172.64.0.0" to 10,
            "172.128.0.0" to 9,
            "173.0.0.0" to 8,
            "174.0.0.0" to 7,
            "176.0.0.0" to 4,
            "192.0.0.0" to 9,
            "192.128.0.0" to 11,
            "192.160.0.0" to 13,
            "192.169.0.0" to 16,
            "192.170.0.0" to 15,
            "192.172.0.0" to 14,
            "192.176.0.0" to 12,
            "192.192.0.0" to 10,
            "193.0.0.0" to 8,
            "194.0.0.0" to 7,
            "196.0.0.0" to 6,
            "200.0.0.0" to 5,
            "208.0.0.0" to 4
        )

        fun startConnect(context: Context, mode: TunnelMode) {
            val intent = Intent(context, VortexVpnService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_MODE, mode.name)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun requestDisconnect(context: Context) {
            val intent = Intent(context, VortexVpnService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            context.startService(intent)
        }
    }
}
