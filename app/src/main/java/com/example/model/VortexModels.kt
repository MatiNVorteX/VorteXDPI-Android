package com.example.model

import com.squareup.moshi.JsonClass
import java.util.UUID

enum class AppLanguage(val code: String, val nativeLabel: String, val isRtl: Boolean) {
    EN("en", "English", false),
    FA("fa", "فارسی", true)
}

enum class ThemeVariant(val id: String) {
    VORTEX_DARK("vortex_dark"),
    AMOLED_PITCH("amoled_pitch"),
    SLATE_CONTRAST("slate_contrast"),
    DAYLIGHT_BENTO("daylight_bento")
}

enum class TunnelMode(val id: String) {
    AUTO("auto"),
    PROXY("proxy"),
    TUN("tun")
}

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    RECOVERING,
    CONNECTED,
    DISCONNECTING,
    ERROR
}

enum class NodeProtocol(val scheme: String, val badge: String) {
    VLESS("vless", "VLESS"),
    VMESS("vmess", "VMess"),
    TROJAN("trojan", "Trojan"),
    SHADOWSOCKS("ss", "SS"),
    WIREGUARD("wg", "WG"),
    AMNEZIA_WG("awg", "AWG"),
    MASQUE("masque", "MASQUE"),
    WARP("warp", "WARP"),
    SOCKS5("socks5", "SOCKS5"),
    HTTP("http", "HTTP")
}

@JsonClass(generateAdapter = true)
data class ProxyNode(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val protocol: NodeProtocol,
    val host: String,
    val port: Int,
    val sni: String = "",
    val tls: Boolean = true,
    val echEnabled: Boolean = false,
    val security: String = "tls",
    val transport: String = "tcp",
    val path: String = "",
    val alpn: String = "h2,http/1.1",
    val rawUri: String = "",
    val subscriptionId: String? = null,
    val group: String = "Default",
    val rttMs: Int? = null,
    val lastCheckedAt: Long = 0L,
    val credentialRef: String = "",
    val extraParams: Map<String, String> = emptyMap()
)

@JsonClass(generateAdapter = true)
data class SubscriptionItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val url: String,
    val lastUpdatedAt: Long = 0L,
    val nodeCount: Int = 0,
    val enabled: Boolean = true,
    val lastError: String? = null
)

enum class ScanProbeType {
    TLS_ECH,
    HTTPS_SNI,
    UDP_WARP_WG,
    UDP_QUIC_MASQUE
}

@JsonClass(generateAdapter = true)
data class ScannerPreset(
    val id: String,
    val name: String,
    val description: String,
    val group: String,
    val targets: List<String>,
    val port: Int = 443,
    val sni: String = "cloudflare.com",
    val probeType: ScanProbeType = ScanProbeType.TLS_ECH,
    val defaultProtocol: NodeProtocol = NodeProtocol.VLESS,
    val maxConcurrency: Int = 8,
    val timeoutMs: Int = 2500,
    val probesPerTarget: Int = 2
)

data class ScanOptions(
    val concurrency: Int = 6,
    val timeoutMs: Int = 2500,
    val probesPerTarget: Int = 2,
    val customTargets: String = "",
    val customSni: String = "",
    val customPort: Int? = null
)

@JsonClass(generateAdapter = true)
data class ScanResultItem(
    val id: String = UUID.randomUUID().toString(),
    val endpoint: String,
    val ip: String,
    val port: Int,
    val sni: String,
    val group: String,
    val protocolHint: String = "VLESS",
    val rttMs: Int,
    val handshakeMs: Int,
    val probesPassed: Int = 0,
    val probesTotal: Int = 1,
    val successRatePercent: Int = 0,
    val tlsVersion: String = "",
    val alpnProtocol: String = "",
    val tlsVerified: Boolean,
    val echSupported: Boolean,
    val echDetail: String = "",
    val probeStage: String = "",
    val errorMessage: String? = null,
    val verified: Boolean,
    val checkedAt: Long = System.currentTimeMillis()
)

enum class PsiphonProtocol(val id: String, val label: String) {
    AUTO("auto", "Auto"),
    OSSH("OSSH", "OSSH"),
    QUIC_OSSH("QUIC-OSSH", "QUIC-OSSH"),
    UNFRONTED_MEEK("UNFRONTED-MEEK-HTTPS-OSSH", "Unfronted Meek"),
    FRONTED_MEEK("FRONTED-MEEK-OSSH", "Fronted Meek")
}

@JsonClass(generateAdapter = true)
data class PsiphonConfig(
    val enabled: Boolean = false,
    val region: String = "AUTO",
    val protocolPreference: PsiphonProtocol = PsiphonProtocol.AUTO,
    val allowDirectUpstreamFallback: Boolean = true,
    val maxRecoveryRetries: Int = 4,
    val lastKnownGoodRegion: String? = null,
    val lastKnownGoodProtocol: String? = null,
    val lastKnownGoodAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class WarpCredentials(
    val accountId: String = "",
    val deviceToken: String = "",
    val privateKey: String = "",
    val publicKey: String = "",
    val peerPublicKey: String = "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=",
    val reservedBytes: List<Int> = listOf(0, 0, 0),
    val endpoint: String = "162.159.192.1:2408",
    val mtu: Int = 1280,
    val ipv4Address: String = "172.16.0.2/32",
    val ipv6Address: String = "2606:4700:110:8a36:df92:102a:9602:fa18/128",
    val licenseKey: String = "",
    val updatedAt: Long = 0L
) {
    val isConfigured: Boolean
        get() = privateKey.isNotBlank() && publicKey.isNotBlank() && endpoint.isNotBlank()
}

enum class SplitTunnelMode {
    BYPASS_SELECTED,
    ONLY_SELECTED
}

@JsonClass(generateAdapter = true)
data class SplitTunnelConfig(
    val mode: SplitTunnelMode = SplitTunnelMode.BYPASS_SELECTED,
    val selectedPackages: List<String> = emptyList()
)

@JsonClass(generateAdapter = true)
data class DnsConfig(
    val primaryDns: String = "1.1.1.1",
    val secondaryDns: String = "1.0.0.1",
    val dohUrl: String = "https://cloudflare-dns.com/dns-query",
    val fakeDnsEnabled: Boolean = false,
    val bypassLan: Boolean = true
)

@JsonClass(generateAdapter = true)
data class VortexSettings(
    val language: AppLanguage = AppLanguage.EN,
    val themeVariant: ThemeVariant = ThemeVariant.VORTEX_DARK,
    val tunnelMode: TunnelMode = TunnelMode.AUTO,
    val localSocksPort: Int = 10808,
    val localHttpPort: Int = 10809,
    val autoReconnect: Boolean = true,
    val activeNodeId: String? = null,
    val psiphon: PsiphonConfig = PsiphonConfig(),
    val splitTunnel: SplitTunnelConfig = SplitTunnelConfig(),
    val dns: DnsConfig = DnsConfig(),
    val allowInsecureTls: Boolean = false
)

enum class NativeCoreAvailability {
    NATIVE_READY,
    PURE_KOTLIN_FALLBACK,
    ABI_UNSUPPORTED
}

data class NativeCoreStatus(
    val availability: NativeCoreAvailability,
    val supportedAbis: List<String>,
    val primaryAbi: String,
    val detectedCores: List<String>,
    val missingCores: List<String>,
    val detailMessage: String
)

data class TelemetrySnapshot(
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val configuredMode: TunnelMode = TunnelMode.AUTO,
    val effectiveMode: TunnelMode = TunnelMode.PROXY,
    val statusMessage: String = "Idle",
    val entrySummary: String = "None",
    val exitSummary: String = "Direct",
    val localSocksAddress: String = "127.0.0.1:10808",
    val localHttpAddress: String = "127.0.0.1:10809",
    val upstreamSyncPort: Int = 0,
    val uploadBps: Long = 0L,
    val downloadBps: Long = 0L,
    val totalUploadBytes: Long = 0L,
    val totalDownloadBytes: Long = 0L,
    val activeConnections: Int = 0,
    val connectedSinceEpochMs: Long = 0L,
    val psiphonActive: Boolean = false,
    val psiphonRegion: String = "AUTO",
    val psiphonProtocol: String = "Auto",
    val psiphonRecoveryAttempt: Int = 0,
    val psiphonMaxRetries: Int = 4,
    val egressVerified: Boolean = false,
    val egressEndpoint: String = "",
    val egressIp: String = "",
    val verifiedBytesIn: Long = 0L,
    val verifiedBytesOut: Long = 0L,
    val fallbackAttempt: Int = 0,
    val fallbackStage: String = "",
    val tunInterfaceActive: Boolean = false,
    val tunPacketsDrained: Long = 0L,
    val lastError: String? = null,
    val speedHistoryDownKbps: List<Float> = List(24) { 0f },
    val speedHistoryUpKbps: List<Float> = List(24) { 0f }
)

@JsonClass(generateAdapter = true)
data class StunProbeReport(
    val reachable: Boolean,
    val server: String,
    val mappedAddr: String,
    val rttMs: Int,
    val natHint: String,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis()
)

enum class DoctorSeverity {
    OK,
    WARN,
    ERROR
}

enum class DoctorFixAction {
    NONE,
    FIX_DNS,
    SWITCH_TO_PROXY,
    RESET_PORTS,
    ENABLE_BYPASS_LAN,
    REQUEST_NOTIFICATIONS,
    DISABLE_BROKEN_EXIT,
    ENABLE_AUTO_RECONNECT
}

data class DoctorCheckItem(
    val id: String,
    val title: String,
    val passed: Boolean,
    val severity: DoctorSeverity,
    val detail: String,
    val fixAction: DoctorFixAction = DoctorFixAction.NONE,
    val fixLabel: String = ""
)

enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR
}

data class LogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isSystem: Boolean
)

@JsonClass(generateAdapter = true)
data class PortableBackupBundle(
    val schemaVersion: Int = 4,
    val appVersion: String = "4.0.0",
    val exportedAt: Long = System.currentTimeMillis(),
    val settings: VortexSettings,
    val nodes: List<ProxyNode>,
    val subscriptions: List<SubscriptionItem>,
    val scanResults: List<ScanResultItem>,
    val warpEndpoint: String? = null,
    val warpMtu: Int? = null
)

object VortexRegions {
    val PSIPHON_REGIONS: List<Pair<String, String>> = listOf(
        "AUTO" to "Auto Best",
        "NL" to "Netherlands",
        "DE" to "Germany",
        "GB" to "United Kingdom",
        "SG" to "Singapore",
        "US" to "United States",
        "FI" to "Finland",
        "SE" to "Sweden",
        "FR" to "France",
        "CA" to "Canada",
        "JP" to "Japan"
    )
}
