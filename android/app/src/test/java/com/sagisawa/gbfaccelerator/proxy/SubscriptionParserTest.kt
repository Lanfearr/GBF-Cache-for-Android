package com.sagisawa.gbfaccelerator.proxy

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class SubscriptionParserTest {

    private fun b64(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

    @Test
    fun parsesClashYamlAndRenamesReservedNames() {
        val yaml = """
            port: 7890
            proxies:
              - name: DIRECT
                type: ss
                server: 1.2.3.4
                port: 8388
                cipher: aes-128-gcm
                password: secret
              - {name: Node A, type: vmess, server: example.com, port: 443, uuid: 11111111-1111-1111-1111-111111111111, alterId: 0, cipher: auto}
            rules:
              - MATCH,DIRECT
        """.trimIndent()

        val parsed = SubscriptionParser.parse(yaml)
        assertEquals(2, parsed.nodes.size)
        assertEquals("DIRECT (2)", parsed.nodes[0].name)
        assertEquals("ss", parsed.nodes[0].type)
        assertEquals("Node A", parsed.nodes[1].name)
        assertEquals("vmess", parsed.nodes[1].type)
        assertTrue(parsed.nodes[0].yaml.contains("name: \"DIRECT (2)\""))
        assertTrue(parsed.nodes[1].yaml.contains("name: Node A"))
    }

    @Test
    fun parsesBase64V2RaySubscriptionForSupportedProtocols() {
        val vmessJson = JSONObject()
            .put("v", "2")
            .put("ps", "VMess Node")
            .put("add", "vmess.example.com")
            .put("port", "443")
            .put("id", "11111111-1111-1111-1111-111111111111")
            .put("aid", "0")
            .put("scy", "auto")
            .put("net", "ws")
            .put("type", "none")
            .put("host", "cdn.example.com")
            .put("path", "/ws")
            .put("tls", "tls")
            .put("sni", "vmess.example.com")
        val ssUserInfo = b64("aes-256-gcm:secret")
        val links = listOf(
            "vmess://" + b64(vmessJson.toString()),
            "vless://22222222-2222-2222-2222-222222222222@vless.example.com:443?encryption=none&security=tls&sni=vless.example.com&type=ws&host=vless.example.com&path=%2Fws#VLESS%20Node",
            "trojan://password@trojan.example.com:443?sni=trojan.example.com&allowInsecure=1#Trojan%20Node",
            "ss://$ssUserInfo@1.2.3.4:8388#SS%20Node",
            "hysteria2://authpass@hy2.example.com:443?sni=hy2.example.com&insecure=1&obfs=salamander&obfs-password=obfs#HY2%20Node",
            "tuic://33333333-3333-3333-3333-333333333333:tuicpass@tuic.example.com:443?sni=tuic.example.com&alpn=h3&congestion-controller=bbr#TUIC%20Node"
        )
        val body = b64(links.joinToString("\n"))

        val parsed = SubscriptionParser.parse(body)
        assertEquals(6, parsed.nodes.size)
        val byName = parsed.nodes.associateBy { it.name }
        assertNotNull(byName["VMess Node"])
        assertNotNull(byName["VLESS Node"])
        assertNotNull(byName["Trojan Node"])
        assertNotNull(byName["SS Node"])
        assertNotNull(byName["HY2 Node"])
        assertNotNull(byName["TUIC Node"])

        assertTrue(byName.getValue("VMess Node").yaml.contains("type: \"vmess\""))
        assertTrue(byName.getValue("VMess Node").yaml.contains("network: \"ws\""))
        assertTrue(byName.getValue("VMess Node").yaml.contains("uuid: \"11111111-1111-1111-1111-111111111111\""))
        assertTrue(byName.getValue("VLESS Node").yaml.contains("type: \"vless\""))
        assertTrue(byName.getValue("VLESS Node").yaml.contains("tls: true"))
        assertTrue(byName.getValue("Trojan Node").yaml.contains("password: \"password\""))
        assertTrue(byName.getValue("SS Node").yaml.contains("cipher: \"aes-256-gcm\""))
        assertTrue(byName.getValue("SS Node").yaml.contains("password: \"secret\""))
        assertTrue(byName.getValue("HY2 Node").yaml.contains("type: \"hysteria2\""))
        assertTrue(byName.getValue("HY2 Node").yaml.contains("obfs-password: \"obfs\""))
        assertTrue(byName.getValue("TUIC Node").yaml.contains("type: \"tuic\""))
        assertTrue(byName.getValue("TUIC Node").yaml.contains("password: \"tuicpass\""))
    }

    @Test
    fun resolvesProxyProvidersInClashYaml() {
        val main = """
            proxy-providers:
              provider-a:
                type: http
                url: "https://example.com/sub.yaml"
                interval: 3600
            proxies:
              - name: Inline
                type: ss
                server: 1.2.3.4
                port: 8388
                cipher: aes-128-gcm
                password: p
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val provider = """
            proxies:
              - name: Provider Node
                type: ss
                server: 5.6.7.8
                port: 8388
                cipher: aes-128-gcm
                password: p
        """.trimIndent()

        var requested: String? = null
        val parsed = SubscriptionParser.parse(main) { url ->
            requested = url
            provider
        }
        assertEquals("https://example.com/sub.yaml", requested)
        assertEquals(listOf("Inline", "Provider Node"), parsed.nodes.map { it.name })
    }

    @Test
    fun rejectsUnknownContent() {
        val parsed = SubscriptionParser.parse("not a subscription")
        assertTrue(parsed.nodes.isEmpty())
        assertFalse(parsed.warnings.isEmpty())
    }
}
