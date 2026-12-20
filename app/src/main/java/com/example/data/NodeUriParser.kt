package com.example.data

import android.util.Base64
import com.example.model.NodeProtocol
import com.example.model.ProxyNode
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Full URI parser & serializer for standalone configs and subscription payloads.
 * Supports: vless://, vmess://, trojan://, ss://, wg://, wireguard://, awg://, warp://,
 * masque://, socks5://, http://, plus Base64-encoded multi-line subscription feeds.
 */
object NodeUriParser {

    fun parsePayload(rawPayload: String, subscriptionId: String? = null, defaultGroup: String = "Imported"): List<ProxyNode> {
        val trimmed = rawPayload.trim()
        if (trimmed.isEmpty()) return emptyList()

        val decodedText = if (!trimmed.contains("://")) {
            decodeBase64Relaxed(trimmed) ?: trimmed
        } else {
            trimmed
        }

        val lines = decodedText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()

        return lines.mapNotNull { line -> parseSingleUri(line, subscriptionId, defaultGroup) }
    }

    fun parseSingleUri(uriString: String, subscriptionId: String? = null, defaultGroup: String = "Custom"): ProxyNode? {
        val trimmed = uriString.trim()
        val scheme = trimmed.substringBefore("://", "").lowercase()
        if (scheme.isEmpty()) return null

        return when (scheme) {
            "vmess" -> parseVmess(trimmed, subscriptionId, defaultGroup)
            "vless" -> parseStandardUri(trimmed, NodeProtocol.VLESS, 443, subscriptionId, defaultGroup)
            "trojan" -> parseStandardUri(trimmed, NodeProtocol.TROJAN, 443, subscriptionId, defaultGroup)
            "ss" -> parseShadowsocks(trimmed, subscriptionId, defaultGroup)
            "wg", "wireguard" -> parseStandardUri(trimmed, NodeProtocol.WIREGUARD, 51820, subscriptionId, defaultGroup)
            "awg" -> parseStandardUri(trimmed, NodeProtocol.AMNEZIA_WG, 51820, subscriptionId, defaultGroup)
            "warp" -> parseStandardUri(trimmed, NodeProtocol.WARP, 2408, subscriptionId, defaultGroup)
            "masque" -> parseStandardUri(trimmed, NodeProtocol.MASQUE, 443, subscriptionId, defaultGroup)
            "socks", "socks5" -> parseStandardUri(trimmed, NodeProtocol.SOCKS5, 1080, subscriptionId, defaultGroup)
            "http", "https" -> parseStandardUri(trimmed, NodeProtocol.HTTP, 8080, subscriptionId, defaultGroup)
            else -> null
        }
    }

    fun buildUri(node: ProxyNode): String {
        if (node.rawUri.isNotBlank()) return node.rawUri
        val encodedName = URLEncoder.encode(node.name, "UTF-8").replace("+", "%20")
        val queryParts = mutableListOf<String>()
        if (node.sni.isNotBlank()) queryParts += "sni=${URLEncoder.encode(node.sni, "UTF-8")}"
        if (node.security.isNotBlank()) queryParts += "security=${URLEncoder.encode(node.security, "UTF-8")}"
        if (node.transport.isNotBlank()) queryParts += "type=${URLEncoder.encode(node.transport, "UTF-8")}"
        if (node.path.isNotBlank()) queryParts += "path=${URLEncoder.encode(node.path, "UTF-8")}"
        if (node.alpn.isNotBlank()) queryParts += "alpn=${URLEncoder.encode(node.alpn, "UTF-8")}"
        if (node.echEnabled) queryParts += "ech=1"
        node.extraParams.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) {
                queryParts += "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }
        }
        val query = if (queryParts.isNotEmpty()) "?${queryParts.joinToString("&")}" else ""
        val hostFormatted = if (node.host.contains(':') && !node.host.startsWith("[")) {
            "[${node.host}]"
        } else {
            node.host
        }
        val userPart = if (node.credentialRef.isNotBlank()) "${node.credentialRef}@" else ""
        return "${node.protocol.scheme}://$userPart$hostFormatted:${node.port}$query#$encodedName"
    }

    private fun parseVmess(uri: String, subscriptionId: String?, defaultGroup: String): ProxyNode? {
        val body = uri.removePrefix("vmess://").trim()
        val jsonText = decodeBase64Relaxed(body) ?: return null
        return runCatching {
            val obj = JSONObject(jsonText)
            val host = obj.optString("add").ifBlank { return null }
            val port = obj.optInt("port", 443)
            val name = obj.optString("ps").ifBlank { "VMess $host:$port" }
            val sni = obj.optString("sni").ifBlank { obj.optString("host") }
            val tls = obj.optString("tls").equals("tls", ignoreCase = true)
            val transport = obj.optString("net", "tcp").ifBlank { "tcp" }
            val path = obj.optString("path", "")
            val alpn = obj.optString("alpn", "h2,http/1.1")
            ProxyNode(
                name = name,
                protocol = NodeProtocol.VMESS,
                host = host,
                port = port.coerceIn(1, 65535),
                sni = sni,
                tls = tls,
                security = if (tls) "tls" else "none",
                transport = transport,
                path = path,
                alpn = alpn,
                rawUri = uri,
                subscriptionId = subscriptionId,
                group = defaultGroup,
                credentialRef = obj.optString("id", "")
            )
        }.getOrNull()
    }

    private fun parseShadowsocks(uri: String, subscriptionId: String?, defaultGroup: String): ProxyNode? {
        val withoutScheme = uri.removePrefix("ss://")
        val fragment = withoutScheme.substringAfter("#", "")
        val core = withoutScheme.substringBefore("#")
        val name = decodePercent(fragment).ifBlank { "Shadowsocks" }

        val mainPart = core.substringBefore("?")
        val queryParams = parseQuery(core.substringAfter("?", ""))

        val hostPortStr = if (mainPart.contains("@")) {
            mainPart.substringAfter("@")
        } else {
            val decoded = decodeBase64Relaxed(mainPart) ?: return null
            decoded.substringAfter("@", "")
        }
        val (host, port) = splitHostPort(hostPortStr, 8388) ?: return null

        return ProxyNode(
            name = if (name == "Shadowsocks") "SS $host:$port" else name,
            protocol = NodeProtocol.SHADOWSOCKS,
            host = host,
            port = port,
            sni = queryParams["sni"].orEmpty(),
            tls = queryParams["plugin"]?.contains("tls", ignoreCase = true) == true,
            security = "ss-aead",
            transport = "tcp",
            rawUri = uri,
            subscriptionId = subscriptionId,
            group = defaultGroup,
            extraParams = queryParams
        )
    }

    private fun parseStandardUri(
        uriString: String,
        protocol: NodeProtocol,
        defaultPort: Int,
        subscriptionId: String?,
        defaultGroup: String
    ): ProxyNode? {
        return runCatching {
            val parsed = URI(uriString)
            val host = parsed.host?.trim('[', ']')?.takeIf { it.isNotBlank() } ?: return null
            val port = (if (parsed.port in 1..65535) parsed.port else defaultPort)
            val query = parseQuery(parsed.rawQuery.orEmpty())
            val fragment = decodePercent(parsed.rawFragment.orEmpty())
            val name = fragment.ifBlank { "${protocol.badge} $host:$port" }
            val sni = query["sni"] ?: query["peer"] ?: query["host"] ?: ""
            val security = query["security"]
                ?: if (protocol == NodeProtocol.WIREGUARD || protocol == NodeProtocol.AMNEZIA_WG || protocol == NodeProtocol.WARP) {
                    "noise-ik"
                } else if (protocol == NodeProtocol.SOCKS5 || protocol == NodeProtocol.HTTP) {
                    "none"
                } else {
                    "tls"
                }
            val tls = security.equals("tls", ignoreCase = true) ||
                security.equals("reality", ignoreCase = true) ||
                protocol == NodeProtocol.MASQUE
            val ech = query["ech"] == "1" || query["ech"] == "true" || !query["echConfig"].isNullOrBlank()
            val transport = query["type"] ?: query["transport"] ?: when (protocol) {
                NodeProtocol.WIREGUARD, NodeProtocol.AMNEZIA_WG, NodeProtocol.WARP -> "udp"
                NodeProtocol.MASQUE -> "quic"
                else -> "tcp"
            }

            ProxyNode(
                name = name,
                protocol = protocol,
                host = host,
                port = port,
                sni = sni,
                tls = tls,
                echEnabled = ech,
                security = security,
                transport = transport,
                path = query["path"].orEmpty(),
                alpn = query["alpn"] ?: "h2,http/1.1",
                rawUri = uriString,
                subscriptionId = subscriptionId,
                group = query["group"] ?: defaultGroup,
                credentialRef = parsed.rawUserInfo.orEmpty(),
                extraParams = query.filterKeys {
                    it !in setOf("sni", "security", "type", "transport", "path", "alpn", "group", "ech")
                }
            )
        }.getOrNull()
    }

    private fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        return rawQuery.split("&")
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val k = decodePercent(part.substring(0, idx))
                val v = decodePercent(part.substring(idx + 1))
                k to v
            }.toMap()
    }

    private fun splitHostPort(authority: String, defaultPort: Int): Pair<String, Int>? {
        val trimmed = authority.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("[")) {
            val end = trimmed.indexOf(']')
            if (end <= 1) return null
            val host = trimmed.substring(1, end)
            val port = trimmed.substring(end + 1).removePrefix(":").toIntOrNull() ?: defaultPort
            host to port.coerceIn(1, 65535)
        } else {
            val idx = trimmed.lastIndexOf(':')
            if (idx > 0) {
                val host = trimmed.substring(0, idx)
                val port = trimmed.substring(idx + 1).toIntOrNull() ?: defaultPort
                host to port.coerceIn(1, 65535)
            } else {
                trimmed to defaultPort
            }
        }
    }

    private fun decodePercent(input: String): String {
        if (input.isEmpty()) return ""
        return runCatching { URLDecoder.decode(input, "UTF-8") }.getOrDefault(input)
    }

    private fun decodeBase64Relaxed(raw: String): String? {
        val normalized = raw.replace("\n", "").replace("\r", "").replace(" ", "").trim()
        if (normalized.length < 8) return null
        val padded = when (normalized.length % 4) {
            2 -> "$normalized=="
            3 -> "$normalized="
            else -> normalized
        }
        return runCatching {
            val bytes = try {
                Base64.decode(padded, Base64.DEFAULT)
            } catch (_: Exception) {
                Base64.decode(padded, Base64.URL_SAFE)
            }
            String(bytes, Charsets.UTF_8)
        }.getOrNull()
    }
}
