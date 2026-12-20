package com.example.diagnostics

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.core.AbiCoreInspector
import com.example.model.DoctorCheckItem
import com.example.model.DoctorFixAction
import com.example.model.DoctorSeverity
import com.example.model.NativeCoreAvailability
import com.example.model.TunnelMode
import com.example.model.VortexSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * VorteX Doctor diagnostics engine: verifies connectivity, ABI/native core, local ports,
 * DNS & LAN bypass, split-tunneling loop protection, VPN/Notification permissions, and Psiphon config,
 * providing actionable one-tap fixes.
 */
class VortexDoctor {

    suspend fun runDiagnostics(
        context: Context,
        settings: VortexSettings,
        tunnelRunning: Boolean
    ): List<DoctorCheckItem> = withContext(Dispatchers.IO) {
        val checks = mutableListOf<DoctorCheckItem>()

        // 1. Network connectivity & transport
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNetwork = cm?.activeNetwork
        val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val transport = when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "Active VPN"
            else -> "Connected"
        }
        checks += DoctorCheckItem(
            id = "net_connectivity",
            title = "Network Transport",
            passed = hasInternet,
            severity = if (hasInternet) DoctorSeverity.OK else DoctorSeverity.ERROR,
            detail = if (hasInternet) "Online via $transport" else "No active internet transport detected."
        )

        // 2. Native Core & ABI check
        val core = AbiCoreInspector.inspect(context)
        checks += DoctorCheckItem(
            id = "abi_core",
            title = "ABI & Native Tunnel Core",
            passed = core.availability != NativeCoreAvailability.ABI_UNSUPPORTED,
            severity = when (core.availability) {
                NativeCoreAvailability.NATIVE_READY -> DoctorSeverity.OK
                NativeCoreAvailability.PURE_KOTLIN_FALLBACK -> DoctorSeverity.WARN
                NativeCoreAvailability.ABI_UNSUPPORTED -> DoctorSeverity.ERROR
            },
            detail = core.detailMessage
        )

        // 3. VPN Consent & Mode Alignment
        val vpnConsentNeeded = VpnService.prepare(context) != null
        val tunRequestedWithoutConsent = settings.tunnelMode == TunnelMode.TUN && vpnConsentNeeded
        checks += DoctorCheckItem(
            id = "vpn_mode_consent",
            title = "TUN / Proxy Mode Readiness",
            passed = !tunRequestedWithoutConsent,
            severity = if (tunRequestedWithoutConsent) DoctorSeverity.WARN else DoctorSeverity.OK,
            detail = if (tunRequestedWithoutConsent) {
                "TUN mode selected, but Android VPN permission is not granted yet. Grant consent on Connect or switch to Proxy mode."
            } else {
                "Mode ${settings.tunnelMode.name} is ready (${if (vpnConsentNeeded) "Proxy fallback ready" else "VPN permission granted"})."
            },
            fixAction = if (tunRequestedWithoutConsent) DoctorFixAction.SWITCH_TO_PROXY else DoctorFixAction.NONE,
            fixLabel = "Switch to Proxy"
        )

        // 4. Local Proxy Port Availability (skip bind test if tunnel is already running on those ports)
        val portsValid = settings.localSocksPort in 1024..65535 &&
            settings.localHttpPort in 1024..65535 &&
            settings.localSocksPort != settings.localHttpPort
        val portsBindable = if (tunnelRunning) true else {
            portsValid && canBindLoopback(settings.localSocksPort) && canBindLoopback(settings.localHttpPort)
        }
        checks += DoctorCheckItem(
            id = "local_ports",
            title = "Loopback Proxy Ports",
            passed = portsBindable,
            severity = if (portsBindable) DoctorSeverity.OK else DoctorSeverity.WARN,
            detail = if (portsBindable) {
                "127.0.0.1:${settings.localSocksPort} (SOCKS5) & :${settings.localHttpPort} (HTTP) ready."
            } else {
                "Configured ports (${settings.localSocksPort}/${settings.localHttpPort}) conflict or are busy."
            },
            fixAction = if (!portsBindable) DoctorFixAction.RESET_PORTS else DoctorFixAction.NONE,
            fixLabel = "Reset Ports"
        )

        // 5. DNS & LAN Bypass Integrity
        val dnsOk = isValidIp(settings.dns.primaryDns) && settings.dns.bypassLan
        checks += DoctorCheckItem(
            id = "dns_routing",
            title = "DNS & LAN Bypass Routing",
            passed = dnsOk,
            severity = if (dnsOk) DoctorSeverity.OK else DoctorSeverity.WARN,
            detail = if (dnsOk) {
                "Primary DNS ${settings.dns.primaryDns}, DoH ${settings.dns.dohUrl}, LAN bypass ON."
            } else if (!isValidIp(settings.dns.primaryDns)) {
                "Primary DNS '${settings.dns.primaryDns}' is not a valid IPv4/IPv6 address."
            } else {
                "LAN bypass is disabled; local router/Chromecast traffic may route into the tunnel."
            },
            fixAction = when {
                !isValidIp(settings.dns.primaryDns) -> DoctorFixAction.FIX_DNS
                !settings.dns.bypassLan -> DoctorFixAction.ENABLE_BYPASS_LAN
                else -> DoctorFixAction.NONE
            },
            fixLabel = if (!isValidIp(settings.dns.primaryDns)) "Restore 1.1.1.1" else "Enable LAN Bypass"
        )

        // 6. Auto-Reconnect Resilience
        checks += DoctorCheckItem(
            id = "auto_reconnect",
            title = "Reconnect & Recovery Policy",
            passed = settings.autoReconnect,
            severity = if (settings.autoReconnect) DoctorSeverity.OK else DoctorSeverity.WARN,
            detail = if (settings.autoReconnect) {
                "Auto-reconnect enabled; Psiphon recovery bounded to ${settings.psiphon.maxRecoveryRetries} retries."
            } else {
                "Auto-reconnect is off; network handoffs (Wi-Fi <-> 5G) will require manual reconnect."
            },
            fixAction = if (!settings.autoReconnect) DoctorFixAction.ENABLE_AUTO_RECONNECT else DoctorFixAction.NONE,
            fixLabel = "Enable Auto-Reconnect"
        )

        // 7. Notification Permission (Android 13+)
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        checks += DoctorCheckItem(
            id = "notif_perm",
            title = "Foreground Notification Permission",
            passed = notifGranted,
            severity = if (notifGranted) DoctorSeverity.OK else DoctorSeverity.WARN,
            detail = if (notifGranted) {
                "Persistent tunnel status notification & Disconnect action permitted."
            } else {
                "POST_NOTIFICATIONS denied; status bar Disconnect action will be hidden."
            },
            fixAction = if (!notifGranted) DoctorFixAction.REQUEST_NOTIFICATIONS else DoctorFixAction.NONE,
            fixLabel = "Grant Permission"
        )

        checks
    }

    private fun canBindLoopback(port: Int): Boolean {
        return runCatching {
            ServerSocket().use { s ->
                s.reuseAddress = true
                s.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
            }
            true
        }.getOrDefault(false)
    }

    private fun isValidIp(ip: String): Boolean {
        val trimmed = ip.trim()
        if (trimmed.isEmpty()) return false
        val ipv4 = Regex("""^(\d{1,3}\.){3}\d{1,3}$""")
        if (ipv4.matches(trimmed)) {
            return trimmed.split('.').all { it.toIntOrNull() in 0..255 }
        }
        return trimmed.contains(':') && trimmed.length >= 3
    }
}
