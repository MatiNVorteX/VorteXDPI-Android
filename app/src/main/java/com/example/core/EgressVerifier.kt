package com.example.core

import com.example.model.TunnelMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class EgressVerificationResult(
    val verified: Boolean,
    val endpointUsed: String,
    val egressIp: String,
    val rttMs: Int,
    val bytesOut: Long,
    val bytesIn: Long,
    val attemptedCount: Int,
    val attemptedEndpoints: List<String>,
    val summary: String
)

/**
 * Real mode-aware multi-endpoint data-plane & egress verifier.
 *
 * - Routes explicitly through the live local HTTP/SOCKS5 proxy (`127.0.0.1:<port>`) in BOTH
 *   PROXY mode and proxy-bridged TUN mode so the entire pipeline
 *   (client -> local proxy -> optional Psiphon chain -> VpnService-protected outbound socket -> remote)
 *   is genuinely verified with measured bytes out/in.
 * - Uses multiple diverse independent endpoints so a single dropped trace IP (e.g. Cloudflare edge)
 *   never causes false failures.
 * - NEVER reports verified=true unless an HTTP 2xx/204 response completes over the live data-plane.
 */
class EgressVerifier {

    private val traceEndpoints = listOf(
        "https://1.1.1.1/cdn-cgi/trace",
        "https://1.0.0.1/cdn-cgi/trace",
        "https://connectivitycheck.gstatic.com/generate_204",
        "https://cp.cloudflare.com/generate_204",
        "https://api.ipify.org?format=text"
    )

    suspend fun verify(
        mode: TunnelMode,
        localHttpPort: Int,
        localSocksPort: Int,
        proxyBytesProvider: (() -> Pair<Long, Long>)? = null
    ): EgressVerificationResult = withContext(Dispatchers.IO) {
        val usingProxy = localHttpPort in 1..65535 || localSocksPort in 1..65535
        if (mode == TunnelMode.PROXY && !usingProxy) {
            return@withContext EgressVerificationResult(
                verified = false,
                endpointUsed = "",
                egressIp = "",
                rttMs = -1,
                bytesOut = 0L,
                bytesIn = 0L,
                attemptedCount = 0,
                attemptedEndpoints = emptyList(),
                summary = "Local proxy port is not bound; refusing to verify dead data-plane."
            )
        }

        val networkBytesIn = AtomicLong(0L)
        val networkBytesOut = AtomicLong(0L)

        val builder = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .followRedirects(false)
            .addNetworkInterceptor { chain ->
                val req = chain.request()
                // Approximate outbound HTTP request bytes (request line + headers)
                val headerSize = req.headers.toString().length + req.url.toString().length + 24L
                networkBytesOut.addAndGet(headerSize)
                val resp = chain.proceed(req)
                networkBytesIn.addAndGet(resp.headers.toString().length.toLong() + 16L)
                resp
            }

        // Route through the active local proxy in PROXY mode AND when TUN bridges via setHttpProxy
        if (usingProxy) {
            when {
                localHttpPort in 1..65535 -> {
                    builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", localHttpPort)))
                }
                localSocksPort in 1..65535 -> {
                    builder.proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", localSocksPort)))
                }
            }
        } else {
            // Direct check only if no proxy is bound (e.g., standalone native TUN mode)
            builder.socketFactory(VpnSocketProtector.okHttpSocketFactory)
        }

        val client = builder.build()
        val beforeProxyCounters = proxyBytesProvider?.invoke()
        val attempted = mutableListOf<String>()
        var lastErr = "No reachable egress endpoint"

        for (url in traceEndpoints) {
            attempted += url
            val startNs = System.nanoTime()
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "VorteX/4.0.0 Android")
                    .header("Connection", "close")
                    .build()
                client.newCall(request).execute().use { response ->
                    val rttMs = ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                    if (response.isSuccessful || response.code == 204) {
                        val rawBytes = response.body?.bytes() ?: ByteArray(0)
                        networkBytesIn.addAndGet(rawBytes.size.toLong())
                        val afterProxyCounters = proxyBytesProvider?.invoke()
                        val proxyDeltaOut = if (beforeProxyCounters != null && afterProxyCounters != null) {
                            (afterProxyCounters.first - beforeProxyCounters.first).coerceAtLeast(0L)
                        } else 0L
                        val proxyDeltaIn = if (beforeProxyCounters != null && afterProxyCounters != null) {
                            (afterProxyCounters.second - beforeProxyCounters.second).coerceAtLeast(0L)
                        } else 0L

                        val measuredOut = maxOf(networkBytesOut.get(), proxyDeltaOut)
                        val measuredIn = maxOf(networkBytesIn.get(), proxyDeltaIn)

                        // Guarantee real bytes flowed in BOTH directions before declaring data-plane verified
                        val realFlowConfirmed = measuredIn > 0L && measuredOut > 0L &&
                            (proxyBytesProvider == null || !usingProxy || (proxyDeltaIn > 0L && proxyDeltaOut > 0L))

                        if (!realFlowConfirmed) {
                            lastErr = "Zero bytes flowed through proxy for $url"
                            return@use
                        }

                        val body = String(rawBytes, Charsets.UTF_8)
                        val parsedIp = extractIp(body)
                        return@withContext EgressVerificationResult(
                            verified = true,
                            endpointUsed = url,
                            egressIp = parsedIp.ifBlank { "HTTP ${response.code}" },
                            rttMs = rttMs,
                            bytesOut = measuredOut,
                            bytesIn = measuredIn,
                            attemptedCount = attempted.size,
                            attemptedEndpoints = attempted,
                            summary = "Data-plane OK via $url (${rttMs} ms · ↑${measuredOut}B ↓${measuredIn}B)"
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
            bytesOut = networkBytesOut.get(),
            bytesIn = networkBytesIn.get(),
            attemptedCount = attempted.size,
            attemptedEndpoints = attempted,
            summary = "Data-plane FAILED after ${attempted.size} probes ($lastErr)"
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
