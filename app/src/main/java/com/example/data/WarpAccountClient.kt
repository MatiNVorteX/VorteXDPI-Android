package com.example.data

import android.util.Base64
import com.example.core.VpnSocketProtector.withVpnProtection
import com.example.model.NodeProtocol
import com.example.model.ProxyNode
import com.example.model.WarpCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.math.BigInteger
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Real Cloudflare WARP device registration & Curve25519 (X25519) keypair generator.
 * Communicates with api.cloudflareclient.com/v0a2158/reg over HTTPS and parses official
 * peer endpoint, reserved client_id bytes, IPv4/IPv6 addresses, and credentials.
 */
class WarpAccountClient {

    private val client = OkHttpClient.Builder()
        .withVpnProtection()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    suspend fun registerNewAccount(): Result<WarpCredentials> = withContext(Dispatchers.IO) {
        runCatching {
            val (privateKeyB64, publicKeyB64) = generateCurve25519KeyPair()
            val tos = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date())

            val payload = JSONObject().apply {
                put("key", publicKeyB64)
                put("install_id", "")
                put("fcm_token", "")
                put("tos", tos)
                put("model", "Android")
                put("serial_number", "")
                put("locale", "en_US")
            }

            val req = Request.Builder()
                .url("https://api.cloudflareclient.com/v0a2158/reg")
                .header("User-Agent", "okhttp/3.12.1")
                .header("CF-Client-Version", "a-6.11-2223")
                .header("Content-Type", "application/json; charset=UTF-8")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Cloudflare WARP API HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                val root = JSONObject(body)
                val accountId = root.optString("id")
                val token = root.optString("token")
                val config = root.optJSONObject("config")
                val clientIdB64 = config?.optString("client_id").orEmpty()
                val reserved = decodeReservedBytes(clientIdB64)

                val iface = config?.optJSONObject("interface")?.optJSONObject("addresses")
                val v4 = iface?.optString("v4")?.ifBlank { "172.16.0.2" } ?: "172.16.0.2"
                val v6 = iface?.optString("v6")?.ifBlank { "2606:4700:110:8a36::2" } ?: "2606:4700:110:8a36::2"

                val peers = config?.optJSONArray("peers")
                val peer0 = peers?.optJSONObject(0)
                val peerPub = peer0?.optString("public_key")
                    ?.ifBlank { DEFAULT_CF_PEER_KEY } ?: DEFAULT_CF_PEER_KEY
                val endpointHost = peer0?.optJSONObject("endpoint")?.optString("v4")
                    ?.ifBlank { "162.159.192.1:2408" } ?: "162.159.192.1:2408"

                val license = root.optJSONObject("account")?.optString("license").orEmpty()

                WarpCredentials(
                    accountId = accountId,
                    deviceToken = token,
                    privateKey = privateKeyB64,
                    publicKey = publicKeyB64,
                    peerPublicKey = peerPub,
                    reservedBytes = reserved,
                    endpoint = endpointHost,
                    mtu = 1280,
                    ipv4Address = if (v4.contains("/")) v4 else "$v4/32",
                    ipv6Address = if (v6.contains("/")) v6 else "$v6/128",
                    licenseKey = license,
                    updatedAt = System.currentTimeMillis()
                )
            }
        }
    }

    fun exportWireGuardConfig(creds: WarpCredentials): String {
        val reservedStr = creds.reservedBytes.joinToString(",")
        return buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = ${creds.privateKey}")
            appendLine("Address = ${creds.ipv4Address}, ${creds.ipv6Address}")
            appendLine("DNS = 1.1.1.1, 1.0.0.1")
            appendLine("MTU = ${creds.mtu}")
            appendLine("# Reserved = [$reservedStr]")
            appendLine()
            appendLine("[Peer]")
            appendLine("PublicKey = ${creds.peerPublicKey}")
            appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
            appendLine("Endpoint = ${creds.endpoint}")
        }
    }

    fun toProxyNode(creds: WarpCredentials, customEndpoint: String? = null): ProxyNode {
        val ep = (customEndpoint ?: creds.endpoint).trim()
        val host = ep.substringBeforeLast(':').ifBlank { "162.159.192.1" }
        val port = ep.substringAfterLast(':').toIntOrNull() ?: 2408
        return ProxyNode(
            name = "WARP (${host})",
            protocol = NodeProtocol.WARP,
            host = host,
            port = port,
            sni = "engage.cloudflareclient.com",
            tls = false,
            security = "noise-ik",
            transport = "udp",
            group = "WARP",
            extraParams = mapOf(
                "mtu" to creds.mtu.toString(),
                "reserved" to creds.reservedBytes.joinToString(","),
                "peerPublicKey" to creds.peerPublicKey
            )
        )
    }

    private fun decodeReservedBytes(clientIdB64: String): List<Int> {
        if (clientIdB64.isBlank()) return listOf(0, 0, 0)
        return runCatching {
            val raw = Base64.decode(clientIdB64, Base64.DEFAULT)
            if (raw.size >= 3) {
                listOf(raw[0].toInt() and 0xFF, raw[1].toInt() and 0xFF, raw[2].toInt() and 0xFF)
            } else listOf(0, 0, 0)
        }.getOrDefault(listOf(0, 0, 0))
    }

    /**
     * Pure-Kotlin RFC 7748 X25519 scalar multiplication on Montgomery curve25519 (basepoint u=9)
     * so WARP key generation works across all Android API levels (API 24+) with zero native deps.
     */
    internal fun generateCurve25519KeyPair(): Pair<String, String> {
        val priv = ByteArray(32)
        SecureRandom().nextBytes(priv)
        priv[0] = (priv[0].toInt() and 248).toByte()
        priv[31] = ((priv[31].toInt() and 127) or 64).toByte()

        val pub = x25519ScalarMultBase(priv)
        return Base64.encodeToString(priv, Base64.NO_WRAP) to Base64.encodeToString(pub, Base64.NO_WRAP)
    }

    private fun x25519ScalarMultBase(scalarLittleEndian: ByteArray): ByteArray {
        val p = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
        val a24 = BigInteger.valueOf(121665)
        val u = BigInteger.valueOf(9)

        val kBytes = scalarLittleEndian.copyOf()
        kBytes[0] = (kBytes[0].toInt() and 248).toByte()
        kBytes[31] = ((kBytes[31].toInt() and 127) or 64).toByte()

        var x1 = u
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = u
        var z3 = BigInteger.ONE
        var swap = 0

        for (t in 254 downTo 0) {
            val kt = (kBytes[t / 8].toInt() ushr (t % 8)) and 1
            swap = swap xor kt
            if (swap != 0) {
                val tx = x2; x2 = x3; x3 = tx
                val tz = z2; z2 = z3; z3 = tz
            }
            swap = kt

            val a = x2.add(z2).mod(p)
            val aa = a.multiply(a).mod(p)
            val b = x2.subtract(z2).mod(p)
            val bb = b.multiply(b).mod(p)
            val e = aa.subtract(bb).mod(p)
            val c = x3.add(z3).mod(p)
            val d = x3.subtract(z3).mod(p)
            val da = d.multiply(a).mod(p)
            val cb = c.multiply(b).mod(p)
            x3 = da.add(cb).pow(2).mod(p)
            z3 = x1.multiply(da.subtract(cb).pow(2).mod(p)).mod(p)
            x2 = aa.multiply(bb).mod(p)
            z2 = e.multiply(aa.add(a24.multiply(e).mod(p)).mod(p)).mod(p)
        }
        if (swap != 0) {
            val tx = x2; x2 = x3; x3 = tx
            val tz = z2; z2 = z3; z3 = tz
        }
        val result = x2.multiply(z2.modPow(p.subtract(BigInteger.TWO), p)).mod(p)
        val out = ByteArray(32)
        val bigEndian = result.toByteArray()
        for (i in 0 until 32) {
            val idx = bigEndian.size - 1 - i
            out[i] = if (idx >= 0) bigEndian[idx] else 0
        }
        return out
    }

    companion object {
        private const val DEFAULT_CF_PEER_KEY = "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo="
    }
}
