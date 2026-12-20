package com.example.data

import com.example.core.VpnSocketProtector.withVpnProtection
import com.example.model.ProxyNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Fetches remote subscription feeds over HTTP/HTTPS (strictly validating scheme & host)
 * and parses standalone or Base64-encoded proxy URIs.
 */
class SubscriptionFetcher {

    private val client = OkHttpClient.Builder()
        .withVpnProtection()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun fetchSubscription(
        url: String,
        subscriptionId: String,
        groupName: String
    ): Result<List<ProxyNode>> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = url.trim()
            val parsed = URI(trimmed)
            val scheme = parsed.scheme?.lowercase()
            require(scheme == "https" || scheme == "http") {
                "Subscription URL must use https:// or http://"
            }
            require(!parsed.host.isNullOrBlank()) { "Subscription URL is missing a valid host" }

            val request = Request.Builder()
                .url(trimmed)
                .header("User-Agent", "VorteX/4.0.0 Android")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("Subscription server returned HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                val nodes = NodeUriParser.parsePayload(body, subscriptionId = subscriptionId, defaultGroup = groupName)
                if (nodes.isEmpty()) {
                    throw IllegalStateException("No valid proxy URIs found in subscription payload")
                }
                nodes
            }
        }
    }
}
