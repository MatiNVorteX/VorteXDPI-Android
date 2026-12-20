package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.NodeProtocol
import com.example.model.PortableBackupBundle
import com.example.model.ProxyNode
import com.example.model.ScanResultItem
import com.example.model.SubscriptionItem
import com.example.model.VortexSettings
import com.example.model.WarpCredentials
import com.example.security.EncryptedVaultPreferences
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.vortexDataStore: DataStore<Preferences> by preferencesDataStore(name = "vortex_prefs_v4")

/**
 * Persistent repository combining:
 * - Jetpack DataStore<Preferences> for settings, nodes, subscriptions, scan results,
 *   and last-known-good Psiphon/protocol combos.
 * - AndroidKeyStore AES-256-GCM EncryptedVaultPreferences for sensitive WARP credentials.
 */
class VortexRepository private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val dataStore = appContext.vortexDataStore
    private val secureVault = EncryptedVaultPreferences(appContext)

    val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val settingsAdapter = moshi.adapter(VortexSettings::class.java)
    private val warpAdapter = moshi.adapter(WarpCredentials::class.java)
    private val backupAdapter = moshi.adapter(PortableBackupBundle::class.java).indent("  ")
    private val nodesAdapter = moshi.adapter<List<ProxyNode>>(
        Types.newParameterizedType(List::class.java, ProxyNode::class.java)
    )
    private val subsAdapter = moshi.adapter<List<SubscriptionItem>>(
        Types.newParameterizedType(List::class.java, SubscriptionItem::class.java)
    )
    private val scanAdapter = moshi.adapter<List<ScanResultItem>>(
        Types.newParameterizedType(List::class.java, ScanResultItem::class.java)
    )

    private val _warpCredentials = MutableStateFlow(loadWarpCredentials())
    val warpCredentialsFlow: StateFlow<WarpCredentials> = _warpCredentials.asStateFlow()

    val settingsFlow: Flow<VortexSettings> = dataStore.data.map { prefs ->
        val raw = prefs[KEY_SETTINGS]
        if (raw.isNullOrBlank()) VortexSettings()
        else runCatching { settingsAdapter.fromJson(raw) }.getOrNull() ?: VortexSettings()
    }

    val nodesFlow: Flow<List<ProxyNode>> = dataStore.data.map { prefs ->
        val raw = prefs[KEY_NODES]
        if (raw.isNullOrBlank()) defaultSeedNodes()
        else runCatching { nodesAdapter.fromJson(raw) }.getOrNull() ?: defaultSeedNodes()
    }

    val subscriptionsFlow: Flow<List<SubscriptionItem>> = dataStore.data.map { prefs ->
        val raw = prefs[KEY_SUBSCRIPTIONS]
        if (raw.isNullOrBlank()) emptyList()
        else runCatching { subsAdapter.fromJson(raw) }.getOrNull() ?: emptyList()
    }

    val scanResultsFlow: Flow<List<ScanResultItem>> = dataStore.data.map { prefs ->
        val raw = prefs[KEY_SCAN_RESULTS]
        if (raw.isNullOrBlank()) emptyList()
        else runCatching { scanAdapter.fromJson(raw) }.getOrNull() ?: emptyList()
    }

    suspend fun updateSettings(transform: (VortexSettings) -> VortexSettings) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_SETTINGS]?.let {
                runCatching { settingsAdapter.fromJson(it) }.getOrNull()
            } ?: VortexSettings()
            prefs[KEY_SETTINGS] = settingsAdapter.toJson(transform(current))
        }
    }

    suspend fun recordLastKnownGoodPsiphon(region: String, protocol: String) {
        updateSettings { settings ->
            settings.copy(
                psiphon = settings.psiphon.copy(
                    lastKnownGoodRegion = region,
                    lastKnownGoodProtocol = protocol,
                    lastKnownGoodAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun saveNodes(nodes: List<ProxyNode>) {
        dataStore.edit { prefs ->
            prefs[KEY_NODES] = nodesAdapter.toJson(nodes)
        }
    }

    suspend fun saveSubscriptions(subscriptions: List<SubscriptionItem>) {
        dataStore.edit { prefs ->
            prefs[KEY_SUBSCRIPTIONS] = subsAdapter.toJson(subscriptions)
        }
    }

    suspend fun saveScanResults(results: List<ScanResultItem>) {
        dataStore.edit { prefs ->
            prefs[KEY_SCAN_RESULTS] = scanAdapter.toJson(results.take(150))
        }
    }

    fun saveWarpCredentials(credentials: WarpCredentials) {
        val json = warpAdapter.toJson(credentials)
        secureVault.putString(VAULT_KEY_WARP, json)
        _warpCredentials.value = credentials
    }

    fun clearWarpCredentials() {
        secureVault.remove(VAULT_KEY_WARP)
        _warpCredentials.value = WarpCredentials()
    }

    private fun loadWarpCredentials(): WarpCredentials {
        val json = secureVault.getString(VAULT_KEY_WARP) ?: return WarpCredentials()
        return runCatching { warpAdapter.fromJson(json) }.getOrNull() ?: WarpCredentials()
    }

    /**
     * Exports a portable JSON backup bundle (excluding raw WARP private keys by default for safety).
     */
    suspend fun exportPortableBackupJson(): String {
        val settings = settingsFlow.first()
        val nodes = nodesFlow.first()
        val subs = subscriptionsFlow.first()
        val scans = scanResultsFlow.first()
        val warp = _warpCredentials.value
        val bundle = PortableBackupBundle(
            settings = settings,
            nodes = nodes,
            subscriptions = subs,
            scanResults = scans,
            warpEndpoint = warp.endpoint.takeIf { it.isNotBlank() },
            warpMtu = warp.mtu
        )
        return backupAdapter.toJson(bundle)
    }

    suspend fun importPortableBackupJson(json: String): Result<PortableBackupBundle> {
        return runCatching {
            val bundle = backupAdapter.fromJson(json.trim())
                ?: throw IllegalArgumentException("Invalid VorteX backup JSON")
            dataStore.edit { prefs ->
                prefs[KEY_SETTINGS] = settingsAdapter.toJson(bundle.settings)
                prefs[KEY_NODES] = nodesAdapter.toJson(bundle.nodes)
                prefs[KEY_SUBSCRIPTIONS] = subsAdapter.toJson(bundle.subscriptions)
                prefs[KEY_SCAN_RESULTS] = scanAdapter.toJson(bundle.scanResults)
            }
            if (!bundle.warpEndpoint.isNullOrBlank()) {
                val existing = _warpCredentials.value
                saveWarpCredentials(
                    existing.copy(
                        endpoint = bundle.warpEndpoint,
                        mtu = bundle.warpMtu ?: existing.mtu
                    )
                )
            }
            bundle
        }
    }

    fun exportScanResultsCsv(results: List<ScanResultItem>): String {
        fun csvCell(value: Any?): String {
            val s = value?.toString().orEmpty()
            return if (s.contains(',') || s.contains('"') || s.contains('\n')) {
                "\"${s.replace("\"", "\"\"")}\""
            } else s
        }
        val header = listOf(
            "endpoint", "ip", "port", "sni", "group", "protocol_hint",
            "rtt_ms", "handshake_ms", "probes_passed", "probes_total", "success_rate_pct",
            "tls_version", "alpn", "tls_verified", "ech_supported", "ech_detail",
            "probe_stage", "error_message", "verified"
        ).joinToString(",")
        val rows = results.map { r ->
            listOf(
                r.endpoint, r.ip, r.port, r.sni, r.group, r.protocolHint,
                r.rttMs, r.handshakeMs, r.probesPassed, r.probesTotal, r.successRatePercent,
                r.tlsVersion, r.alpnProtocol, r.tlsVerified, r.echSupported, r.echDetail,
                r.probeStage, r.errorMessage.orEmpty(), r.verified
            ).joinToString(",") { csvCell(it) }
        }
        return (listOf(header) + rows).joinToString("\n")
    }

    fun exportScanResultsJson(results: List<ScanResultItem>): String {
        return scanAdapter.indent("  ").toJson(results)
    }

    private fun defaultSeedNodes(): List<ProxyNode> = listOf(
        ProxyNode(
            id = "seed-warp-cf",
            name = "Cloudflare WARP Edge",
            protocol = NodeProtocol.WARP,
            host = "162.159.192.1",
            port = 2408,
            sni = "engage.cloudflareclient.com",
            tls = false,
            security = "noise-ik",
            transport = "udp",
            group = "WARP"
        ),
        ProxyNode(
            id = "seed-masque-cf",
            name = "Cloudflare MASQUE HTTP/3",
            protocol = NodeProtocol.MASQUE,
            host = "162.159.198.1",
            port = 443,
            sni = "consumer-masque.cloudflareclient.com",
            tls = true,
            echEnabled = true,
            security = "tls",
            transport = "quic",
            alpn = "h3",
            group = "WARP"
        ),
        ProxyNode(
            id = "seed-local-direct",
            name = "Direct Local Relay",
            protocol = NodeProtocol.SOCKS5,
            host = "127.0.0.1",
            port = 10808,
            sni = "",
            tls = false,
            security = "none",
            transport = "tcp",
            group = "Local"
        )
    )

    companion object {
        private val KEY_SETTINGS = stringPreferencesKey("vortex_settings_json")
        private val KEY_NODES = stringPreferencesKey("vortex_nodes_json")
        private val KEY_SUBSCRIPTIONS = stringPreferencesKey("vortex_subs_json")
        private val KEY_SCAN_RESULTS = stringPreferencesKey("vortex_scans_json")
        private const val VAULT_KEY_WARP = "warp_credentials_json"

        @Volatile
        private var instance: VortexRepository? = null

        fun getInstance(context: Context): VortexRepository {
            return instance ?: synchronized(this) {
                instance ?: VortexRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
