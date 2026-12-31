package com.kite.proxy.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.File

class ConfigBuilderTest {

    private val sampleSubscription = """
proxies:
  - name: "官网/续费入口：https://203.174.83.109:8447"
    type: trojan
    server: 123.dnscloudcloud.top
    port: 443
    password: secret-should-not-appear
  - name: "美国-VLESS-3"
    type: vless
    server: sg22.dnscloudcloud.top
    port: 56702
    uuid: 00000000-0000-0000-0000-000000000000
  - name: "美国-VLESS-3"
    type: vless
    server: duplicated.example.com
    port: 443
    uuid: duplicate
""".trimIndent()

    @Test
    fun resolveDns_defaultModes() {
        val (doh, dohProxy) = ConfigBuilder.resolveDns("doh", "")
        assertEquals(listOf("https://doh.pub/dns-query", "https://dns.alidns.com/dns-query"), doh)
        assertEquals(listOf("https://doh.pub/dns-query"), dohProxy)

        val (udp, udpProxy) = ConfigBuilder.resolveDns("udp", "")
        assertEquals(listOf("223.5.5.5", "119.29.29.29"), udp)
        assertEquals(listOf("223.5.5.5"), udpProxy)
    }

    @Test
    fun parseCustomDns_filtersInvalidEntries() {
        val parsed = ConfigBuilder.parseCustomDns(
            "1.1.1.1, 2606:4700:4700::1111\nhttps://cloudflare-dns.com/dns-query\n999.1.1.1 http://plain.example.com"
        )
        assertEquals(
            listOf("1.1.1.1", "2606:4700:4700::1111", "https://cloudflare-dns.com/dns-query"),
            parsed,
        )
        val fallback = ConfigBuilder.resolveDns("custom", "bad-dns-entry")
        assertTrue(fallback.first.contains("https://doh.pub/dns-query"))
    }

    @Test
    fun build_generatesValidYamlWithDnsSettings() {
        val home = File(System.getProperty("java.io.tmpdir"), "kite-config-test-${System.nanoTime()}")
        val rt = ConfigBuilder.build(
            sourceYaml = sampleSubscription,
            fd = 42,
            homeDir = home.absolutePath,
            dnsMode = "custom",
            customDns = "1.1.1.1\nhttps://cloudflare-dns.com/dns-query",
            fakeIp = false,
        )
        assertEquals(1, rt.nodeCount)
        val text = File(rt.configPath).readText()
        @Suppress("UNCHECKED_CAST")
        val root = Yaml(SafeConstructor(LoaderOptions())).load<Any?>(text) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val dns = root["dns"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val tun = root["tun"] as Map<String, Any?>
        assertEquals("normal", dns["enhanced-mode"])
        assertEquals(listOf("1.1.1.1", "https://cloudflare-dns.com/dns-query"), dns["nameserver"])
        assertEquals(listOf("1.1.1.1"), dns["proxy-server-nameserver"])
        assertEquals(42, tun["file-descriptor"])
        assertEquals(listOf("198.18.0.1/30"), tun["inet4-address"])
        @Suppress("UNCHECKED_CAST")
        val rules = root["rules"] as List<String>
        assertEquals(listOf("MATCH,PROXY"), rules)
        assertFalse(text.contains("secret-should-not-appear"))
        assertTrue(text.contains("美国-VLESS-3"))
        File(rt.configPath).delete()
        home.delete()
    }
}
