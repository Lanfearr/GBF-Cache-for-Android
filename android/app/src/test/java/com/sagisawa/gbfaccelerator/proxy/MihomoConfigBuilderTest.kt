package com.sagisawa.gbfaccelerator.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MihomoConfigBuilderTest {

    private val baseConfig = """
        mode: rule
        log-level: warning
        ipv6: false
        allow-lan: false
        find-process-mode: off

        dns:
          enable: true
          enhanced-mode: fake-ip

        proxies:
          - name: gbf-core
            type: http
            server: 127.0.0.1
            port: 8124

        proxy-groups:
          - name: GBF
            type: select
            proxies:
              - gbf-core
              - DIRECT

        rules:
          - DOMAIN-SUFFIX,granbluefantasy.jp,GBF
          - IP-CIDR,127.0.0.0/8,DIRECT,no-resolve
          - MATCH,DIRECT
    """.trimIndent()

    private val nodes = listOf(
        ProxyNode(
            name = "Node A",
            type = "ss",
            yaml = "name: \"Node A\"\ntype: \"ss\"\nserver: \"1.2.3.4\"\nport: 8388\ncipher: \"aes-128-gcm\"\npassword: \"secret\""
        ),
        ProxyNode(
            name = "Node B",
            type = "trojan",
            yaml = "name: \"Node B\"\ntype: \"trojan\"\nserver: \"example.com\"\nport: 443\npassword: \"pass\""
        )
    )

    @Test
    fun inactiveReturnsOriginalConfig() {
        val result = MihomoConfigBuilder.build(
            baseConfig = baseConfig,
            nodes = nodes,
            proxyActive = false,
            routeAllTraffic = false
        )
        assertEquals(baseConfig, result)
    }

    @Test
    fun activeConfigAddsLoopbackRuleAndAutoGroups() {
        val result = MihomoConfigBuilder.build(
            baseConfig = baseConfig,
            nodes = nodes,
            proxyActive = true,
            routeAllTraffic = false
        )
        assertTrue(result.contains("unified-delay: true"))
        assertFalse(result.contains("mixed-port:"))
        assertTrue(result.contains("name: \"gbf-core\""))
        assertTrue(result.contains("name: \"Node A\""))
        assertTrue(result.contains("name: \"Node B\""))
        assertTrue(result.contains("name: ${MihomoConfigBuilder.GROUP_AUTO}"))
        assertTrue(result.contains("type: url-test"))
        assertTrue(result.contains("name: ${MihomoConfigBuilder.GROUP_UPSTREAM}"))
        assertTrue(result.contains("SRC-IP-CIDR,127.0.0.1/32,${MihomoConfigBuilder.GROUP_UPSTREAM},no-resolve"))
        assertTrue(result.contains("DOMAIN-SUFFIX,granbluefantasy.jp,GBF"))
        assertTrue(result.contains("MATCH,DIRECT"))
        assertFalse(result.contains("MATCH,${MihomoConfigBuilder.GROUP_UPSTREAM}"))
    }

    @Test
    fun allTrafficModeRoutesMatchThroughSubscriptionGroup() {
        val result = MihomoConfigBuilder.build(
            baseConfig = baseConfig,
            nodes = nodes,
            proxyActive = true,
            routeAllTraffic = true
        )
        assertTrue(result.contains("MATCH,${MihomoConfigBuilder.GROUP_UPSTREAM}"))
        assertFalse(result, result.contains("MATCH,DIRECT"))
    }

    @Test
    fun parsesSubscriptionUserInfoAndIntervalHeaders() {
        val quota = SubscriptionFetcher.parseUserInfo(
            "upload=1024; download=2048; total=1048576; expire=1893456000",
            "24"
        )
        assertEquals(1024L, quota.upload)
        assertEquals(2048L, quota.download)
        assertEquals(1048576L, quota.total)
        assertEquals(1893456000000L, quota.expireAt)
        assertEquals(1440, quota.updateIntervalMinutes)

        val empty = SubscriptionFetcher.parseUserInfo(null, null)
        assertEquals(0L, empty.total)
        assertEquals(0L, empty.expireAt)
        assertEquals(null, empty.updateIntervalMinutes)
    }
}
