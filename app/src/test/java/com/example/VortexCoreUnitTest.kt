package com.example

import com.example.core.PsiphonChainAdapter
import com.example.core.EgressVerifier
import com.example.data.NodeUriParser
import com.example.data.WarpAccountClient
import com.example.diagnostics.StunProber
import com.example.i18n.VortexI18n
import com.example.model.AppLanguage
import com.example.model.NodeProtocol
import com.example.model.PsiphonConfig
import com.example.model.PsiphonProtocol
import com.example.security.LogRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
class VortexCoreUnitTest {

    @Test
    fun parseMultiProtocolUrisAndRoundTrip() {
        val payload = """
            vless://11111111-2222-3333-4444-555555555555@edge.example.com:443?security=tls&sni=cdn.example.com&type=ws&ech=1#Edge%20VLESS
            trojan://secretpass@tr.example.net:8443?sni=tr.example.net#Trojan%20Node
            warp://162.159.192.1:2408#CF%20WARP
            socks5://127.0.0.1:10808#Local%20Socks
        """.trimIndent()

        val nodes = NodeUriParser.parsePayload(payload)
        assertEquals(4, nodes.size)

        assertEquals(NodeProtocol.VLESS, nodes[0].protocol)
        assertEquals("Edge VLESS", nodes[0].name)
        assertEquals("cdn.example.com", nodes[0].sni)
        assertTrue(nodes[0].echEnabled)

        assertEquals(NodeProtocol.TROJAN, nodes[1].protocol)
        assertEquals(8443, nodes[1].port)

        assertEquals(NodeProtocol.WARP, nodes[2].protocol)
        assertEquals(2408, nodes[2].port)

        assertEquals(NodeProtocol.SOCKS5, nodes[3].protocol)
        assertTrue(NodeUriParser.buildUri(nodes[0]).startsWith("vless://"))
    }

    @Test
    fun stunXorMappedAddressIpv4Decoding() {
        val prober = StunProber()
        val txId = ByteArray(12) { (it + 1).toByte() }
        val req = prober.buildBindingRequest(txId)
        assertEquals(20, req.size)

        // Build synthetic RFC 5389 Binding Success response with XOR-MAPPED-ADDRESS = 203.0.113.42:54321
        val magicCookie = 0x2112A442
        val targetPort = 54321
        val xorPort = targetPort xor (magicCookie ushr 16)
        val ip = byteArrayOf(203.toByte(), 0, 113, 42)
        val cookieBytes = ByteBuffer.allocate(4).putInt(magicCookie).array()
        val xorIp = ByteArray(4) { i -> (ip[i].toInt() xor cookieBytes[i].toInt()).toByte() }

        val resp = ByteBuffer.allocate(32).apply {
            putShort(0x0101) // Binding Success
            putShort(12) // Attr length
            putInt(magicCookie)
            put(txId)
            putShort(0x0020) // XOR-MAPPED-ADDRESS
            putShort(8)
            put(0) // reserved
            put(1) // IPv4
            putShort(xorPort.toShort())
            put(xorIp)
        }.array()

        val decoded = prober.parseBindingResponse(resp, resp.size, txId)
        assertNotNull(decoded)
        assertEquals("203.0.113.42", decoded!!.first)
        assertEquals(54321, decoded.second)
    }

    @Test
    fun psiphonRecoveryPrioritizesLastKnownGoodAndRotates() {
        val adapter = PsiphonChainAdapter(EgressVerifier()) {}
        val config = PsiphonConfig(
            enabled = true,
            region = "DE",
            protocolPreference = PsiphonProtocol.QUIC_OSSH,
            lastKnownGoodRegion = "SG",
            lastKnownGoodProtocol = "OSSH"
        )
        val regions = adapter.buildRegionRotation(config)
        assertEquals("SG", regions[0])
        assertEquals("DE", regions[1])
        assertTrue(regions.contains("NL"))

        val protocols = adapter.buildProtocolFallback(config)
        assertEquals(PsiphonProtocol.OSSH, protocols[0])
        assertEquals(PsiphonProtocol.QUIC_OSSH, protocols[1])
    }

    @Test
    fun logRedactorStripsPrivateKeysTokensAndUuids() {
        val raw = "privateKey=bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo= token=superSecret123 uuid=11111111-2222-3333-4444-555555555555"
        val clean = LogRedactor.sanitize(raw)
        assertFalse(clean.contains("bmXOC+F1FxEMF9dyiK2H5"))
        assertFalse(clean.contains("superSecret123"))
        assertFalse(clean.contains("11111111-2222-3333-4444-555555555555"))
    }

    @Test
    fun warpKeypairGenerationProducesValidBase64Keys() {
        val client = WarpAccountClient()
        val (priv, pub) = client.generateCurve25519KeyPair()
        assertEquals(44, priv.length)
        assertEquals(44, pub.length)
        assertTrue(priv.endsWith("="))
        assertTrue(pub.endsWith("="))
    }

    @Test
    fun i18nSupportsEnglishLtrAndPersianRtl() {
        assertFalse(AppLanguage.EN.isRtl)
        assertTrue(AppLanguage.FA.isRtl)
        assertEquals("Connect", VortexI18n.tr(AppLanguage.EN, "nav_connect"))
        assertEquals("اتصال", VortexI18n.tr(AppLanguage.FA, "nav_connect"))
    }
}
