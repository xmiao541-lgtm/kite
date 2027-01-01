package com.kite.proxy.core

import org.json.JSONObject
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
        // Geo 数据缺失时也必须有国内直连兜底规则，否则国内 App 会全部走代理
        assertEquals("MATCH,PROXY", rules.last())
        assertTrue(rules.contains("DOMAIN-SUFFIX,cn,DIRECT"))
        assertTrue(rules.contains("DOMAIN-SUFFIX,qq.com,DIRECT"))
        assertTrue(rules.contains("IP-CIDR,10.0.0.0/8,DIRECT,no-resolve"))
        // 没有 geo 文件时不生成任何 GEOIP / GEOSITE 规则
        assertFalse(rules.any { it.startsWith("GEOIP,") || it.startsWith("GEOSITE,") })
        assertFalse(text.contains("secret-should-not-appear"))
        assertTrue(text.contains("美国-VLESS-3"))
        File(rt.configPath).delete()
        home.delete()
    }

    private val groupedSubscription = """
proxies:
  - name: "香港01"
    type: vless
    server: hk.example.com
    port: 443
    uuid: 11111111-1111-1111-1111-111111111111
  - name: "日本01"
    type: trojan
    server: jp.example.com
    port: 443
    password: pw
  - name: "剩余流量：100GB"
    type: trojan
    server: info.example.com
    port: 443
    password: pw
proxy-groups:
  - name: "🚀 节点选择"
    type: select
    proxies:
      - "♻️ 自动选择"
      - "🇭🇰 香港"
      - "香港01"
      - "日本01"
      - "不存在的节点"
      - "❌ 坏组"
  - name: "♻️ 自动选择"
    type: url-test
    url: https://www.gstatic.com/generate_204
    interval: 300
    proxies: ["香港01", "日本01", "剩余流量：100GB"]
  - name: "🇭🇰 香港"
    type: select
    proxies: ["香港01"]
  - name: "❌ 坏组"
    type: select
    proxies: ["剩余流量：100GB"]
  - name: "provider组"
    type: select
    use: [some-provider]
  - name: "AUTO"
    type: select
    proxies: ["香港01"]
rules:
  - MATCH,🚀 节点选择
""".trimIndent()

    @Suppress("UNCHECKED_CAST")
    private fun loadConfig(rt: ConfigBuilder.RuntimeConfig): Map<String, Any?> =
        Yaml(SafeConstructor(LoaderOptions())).load<Any?>(File(rt.configPath).readText()) as Map<String, Any?>

    @Test
    fun build_keepsSubscriptionProxyGroups() {
        val home = File(System.getProperty("java.io.tmpdir"), "kite-group-test-${System.nanoTime()}")
        val rt = ConfigBuilder.build(sourceYaml = groupedSubscription, fd = 7, homeDir = home.absolutePath)
        val root = loadConfig(rt)
        val groups = root["proxy-groups"] as List<Map<String, Any?>>
        // 坏组（成员只剩伪节点）、依赖 proxy-providers 的组被丢弃；订阅自带的 AUTO 保留；
        // 订阅已有自动选择组（url-test）时不再追加内置 AUTO，避免两个「自动选择」
        assertEquals(listOf("🚀 节点选择", "♻️ 自动选择", "🇭🇰 香港", "AUTO"), groups.map { it["name"] })
        assertEquals(1, groups.count { it["name"] == "AUTO" })
        assertEquals("select", groups[3]["type"])
        assertEquals(listOf("香港01"), groups[3]["proxies"])
        assertEquals("url-test", groups[1]["type"])
        assertFalse(groups.any { it["name"] == "KITE-AUTO" })
        // 手动组里不存在的节点与已丢弃的组被剔除
        assertEquals(
            listOf("♻️ 自动选择", "🇭🇰 香港", "香港01", "日本01"),
            groups[0]["proxies"],
        )
        assertEquals("url-test", groups[1]["type"])
        assertEquals(listOf("香港01", "日本01"), groups[1]["proxies"])
        assertEquals("select", groups[2]["type"])
        // 入口组 = 订阅里第一个手动组，规则 MATCH 指向它
        assertEquals("MATCH,🚀 节点选择", (root["rules"] as List<String>).last())
        // UI 布局文件
        val layout = JSONObject(File(home, "groups.json").readText())
        assertEquals("🚀 节点选择", layout.getString("entry"))
        val order = layout.getJSONArray("groups").let { a -> (0 until a.length()).map { a.getString(it) } }
        assertEquals(listOf("🚀 节点选择", "♻️ 自动选择", "🇭🇰 香港", "AUTO"), order)
        val nodeOrder = layout.getJSONArray("nodes").let { a -> (0 until a.length()).map { a.getString(it) } }
        assertEquals(listOf("香港01", "日本01"), nodeOrder)
        File(rt.configPath).delete()
        File(home, "groups.json").delete()
        home.delete()
    }

    @Test
    fun build_addsManualProxyGroupWhenNoSelectGroupExists() {
        val yaml = """
proxies:
  - name: "香港01"
    type: trojan
    server: hk.example.com
    port: 443
    password: pw
proxy-groups:
  - name: "自动测速"
    type: url-test
    proxies: ["香港01"]
""".trimIndent()
        val home = File(System.getProperty("java.io.tmpdir"), "kite-group-test-${System.nanoTime()}")
        val rt = ConfigBuilder.build(sourceYaml = yaml, fd = 8, homeDir = home.absolutePath)
        val root = loadConfig(rt)
        val groups = root["proxy-groups"] as List<Map<String, Any?>>
        // 订阅只有自动组、没有手动组：补内置 PROXY 作为入口，成员直接引用订阅的自动组，不再多造一个 AUTO
        assertEquals(listOf("自动测速", "PROXY"), groups.map { it["name"] })
        assertEquals("MATCH,PROXY", (root["rules"] as List<String>).last())
        assertEquals(listOf("自动测速", "香港01"), groups[1]["proxies"])
        File(rt.configPath).delete()
        File(home, "groups.json").delete()
        home.delete()
    }

    @Test
    fun build_addsBuiltinAutoOnlyWhenSubscriptionHasNoAutoGroup() {
        val yaml = """
proxies:
  - name: "香港01"
    type: trojan
    server: hk.example.com
    port: 443
    password: pw
  - name: "日本01"
    type: trojan
    server: jp.example.com
    port: 443
    password: pw
""".trimIndent()
        val home = File(System.getProperty("java.io.tmpdir"), "kite-group-test-${System.nanoTime()}")
        val rt = ConfigBuilder.build(sourceYaml = yaml, fd = 9, homeDir = home.absolutePath)
        val root = loadConfig(rt)
        val groups = root["proxy-groups"] as List<Map<String, Any?>>
        assertEquals(listOf("AUTO", "PROXY"), groups.map { it["name"] })
        assertEquals("url-test", groups[0]["type"])
        assertEquals(listOf("香港01", "日本01"), groups[0]["proxies"])
        assertEquals(listOf("AUTO", "香港01", "日本01"), groups[1]["proxies"])
        assertEquals("MATCH,PROXY", (root["rules"] as List<String>).last())
        File(rt.configPath).delete()
        File(home, "groups.json").delete()
        home.delete()
    }
}
