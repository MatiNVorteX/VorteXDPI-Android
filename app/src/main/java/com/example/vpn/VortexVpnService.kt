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
import com.example.data.VortexRepository
import com.example.model.ConnectionState
import com.example.model.LogLevel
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
import kotlinx.coroutines.launch

/**
 * Production Android VpnService + Foreground Service for VorteX.
 * - Supports TUN (VpnService ParcelFileDescriptor + per-app split-tunneling + HTTP proxy bridge)
 *   AND Local Proxy (127.0.0.1 SOCKS5/HTTP) modes cleanly.
 * - Displays a persistent Foreground Service notification with a live Disconnect action.
 * - Guarantees clean teardown of ParcelFileDescriptor, proxy sockets, Psiphon chain, and coroutines
 *   on ACTION_DISCONNECT, onRevoke(), and onDestroy().
 */
class VortexVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var telemetryObserverJob: Job? = null
    private var sessionJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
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
        val engine = VortexRuntime.engine(applicationContext)
        val repository = VortexRepository.getInstance(applicationContext)

        observeTelemetryForNotification()

        sessionJob = serviceScope.launch {
            val settings = repository.settingsFlow.first()
            val nodes = repository.nodesFlow.first()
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
                resolvedMode = effectiveMode,
                socketProtector = { socket -> protect(socket) },
                onLastKnownGoodPsiphon = { region, proto ->
                    repository.recordLastKnownGoodPsiphon(region, proto)
                }
            )

            val snap = engine.telemetry.value
            if (snap.state == ConnectionState.CONNECTED && effectiveMode == TunnelMode.TUN) {
                val httpPort = snap.localHttpAddress.substringAfterLast(':').toIntOrNull() ?: 0
                val established = establishTunInterface(settings, httpPort)
                if (!established) {
                    engine.appendLog(
                        LogLevel.WARN,
                        "VpnService",
                        "TUN interface could not be established (permission revoked or unavailable); local proxy remains active."
                    )
                } else {
                    engine.appendLog(
                        LogLevel.INFO,
                        "VpnService",
                        "TUN interface active (MTU 1420, splitMode=${settings.splitTunnel.mode}, dns=${settings.dns.primaryDns})"
                    )
                }
            }
        }
    }

    private fun establishTunInterface(settings: VortexSettings, httpProxyPort: Int): Boolean {
        closeTunInterface()
        return runCatching {
            val builder = Builder()
                .setSession("VorteX v4.0.0")
                .setMtu(1420)
                .addAddress("10.88.0.2", 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer(settings.dns.primaryDns.ifBlank { "1.1.1.1" })

            if (settings.dns.secondaryDns.isNotBlank()) {
                runCatching { builder.addDnsServer(settings.dns.secondaryDns) }
            }

            // Always exclude VorteX itself to prevent loopback routing loops
            runCatching { builder.addDisallowedApplication(packageName) }

            val selectedPackages = settings.splitTunnel.selectedPackages
                .filter { it.isNotBlank() && it != packageName }

            when (settings.splitTunnel.mode) {
                SplitTunnelMode.BYPASS_SELECTED -> {
                    selectedPackages.forEach { pkg ->
                        runCatching { builder.addDisallowedApplication(pkg) }
                    }
                }
                SplitTunnelMode.ONLY_SELECTED -> {
                    if (selectedPackages.isNotEmpty()) {
                        selectedPackages.forEach { pkg ->
                            runCatching { builder.addAllowedApplication(pkg) }
                        }
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && httpProxyPort in 1..65535) {
                val bypassList = if (settings.dns.bypassLan) {
                    listOf("localhost", "127.0.0.1", "10.*", "192.168.*", "172.16.*")
                } else {
                    listOf("localhost", "127.0.0.1")
                }
                builder.setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", httpProxyPort, bypassList))
                builder.setMetered(false)
            }

            vpnInterface = builder.establish()
            vpnInterface != null
        }.getOrElse { false }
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
        VortexRuntime.engine(applicationContext).stopSession(reason)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun closeTunInterface() {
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
            if (engine.telemetry.value.state != ConnectionState.DISCONNECTED) {
                engine.stopNow("Service destroyed")
            }
        }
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
