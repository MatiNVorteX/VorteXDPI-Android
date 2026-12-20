package com.example.core

import com.example.model.TunnelMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

data class EgressVerificationResult(
    val verified: Boolean,
    val endpointUsed: String,
    val egressIp: String,
    val rttMs: Int,
    val attemptedCount: Int,
    val summary: String
)

/**
 * Multi-endpoint data-plane & egress verifier that is mode-aware:
 * - In PROXY mode, routes explicitly through the live local HTTP/SOCKS5 proxy port.
 * - In TUN mode, routes through the active Android VpnService interface.
 * Uses multiple independent endpoints so a single dropped Cloudflare trace IP does not trigger false failures.
 */
class EgressVerifier {

    private val traceEndpoints = listOf(
        "https://1.1.1.1/cdn-cgi/trace",
        "https://1.0.0.1/cdn-cgi/trace",
        "https://connectivitycheck.gstatic.com/generate_204",
        "https://api.ipify.org?format=text"
    )

    suspend fun verify(
        mode: TunnelMode,
        localHttpPort: Int,
        localSocksPort: Int
    ): EgressVerificationResult = withContext(Dispatchers.IO) {
        val builder = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .followRedirects(false)

        if (mode == TunnelMode.PROXY) {
            when {
                localHttpPort in 1..65535 -> {
                    builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", localHttpPort)))
                }
                localSocksPort in 1..65535 -> {
                    builder.proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", localSocksPort)))
                }
            }
        }

        val client = builder.build()
        var attempts = 0
        var lastErr = "No reachable egress endpoint"

        for (url in traceEndpoints) {
            attempts++
            val startNs = System.nanoTime()
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "VorteX/4.0.0 Android")
                    .build()
                client.newCall(request).execute().use { response ->
                    val rttMs = ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                    if (response.isSuccessful || response.code == 204) {
                        val body = response.body?.string().orEmpty()
                        val parsedIp = extractIp(body)
                        return@withContext EgressVerificationResult(
                            verified = true,
                            endpointUsed = url,
                            egressIp = parsedIp.ifBlank { "Verified (HTTP ${response.code})" },
                            rttMs = rttMs,
                            attemptedCount = attempts,
                            summary = "Egress OK via $url (${rttMs} ms)"
                        )
                    } else {
                        lastErr = "HTTP ${response.code} from $url"
                    }
                }
            } catch (e: Exception) {
                lastErr = "${e.javaClass.simpleName}: ${e.message ?: "timeout"}"
            }
        }

        EgressVerificationResult(
            verified = false,
            endpointUsed = "",
            egressIp = "",
            rttMs = -1,
            attemptedCount = attempts,
            summary = "All $attempts egress probes failed ($lastErr)"
        )
    }

    private fun extractIp(body: String): String {
        val traceLine = body.lineSequence()
            .firstOrNull { it.startsWith("ip=", ignoreCase = true) }
            ?.substringAfter("=")
            ?.trim()
        if (!traceLine.isNullOrBlank()) return traceLine

        val trimmed = body.trim()
        if (trimmed.length in 7..45 && !trimmed.contains(' ') && !trimmed.contains('<')) {
            return trimmed
        }
        return ""
    }
}
