package com.kite.proxy.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** sing-box 配置生成器：与 ConfigBuilderTest 平行的用例集 */
class SingBoxConfigBuilderTest {

    /** 带策略组的订阅（与 ConfigBuilderTest.groupedSubscription 对齐） */
    private val groupedSubscription = """
proxies:
  - name: "🇭🇰 香港01"
    type: trojan
    server: hk.example.com
    port: 443
    password: pass1
    sni: hk.example.com
    skip-cert-verify: false
  - name: "🇯🇵 日本01"
    type: vmess
    server: jp.example.com
    port: 443
    uuid: 11111111-2222-3333-4444-555555555555
    alterId: 0
    cipher: auto
    tls: true
    servername: jp.example.com
    network: ws
    ws-opts:
      path: /ws
  - name: "🇺🇸 美国01"
    type: vless
    server: us.example.com
    port: 443
    uuid: aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee
    flow: xtls-rprx-vision
    tls: true
    reality-opts:
      public-key: pubkey123
      short-id: "0123"
    client-fingerprint: chrome
  - name: "公告：剩余流量"
    type: trojan
    server: info.example.com
    port: 443
    password: x
proxy-groups:
  - name: "🚀 节点选择"
    type: select
    proxies:
      - "♻️ 自动选择"
      - "🇭🇰 香港01"
      - "🇯🇵 日本01"
      - "🇺🇸 美国01"
  - name: "♻️ 自动选择"
    type: url-test
    url: https://www.gstatic.com/generate_204
    interval: 300
    proxies:
      - "🇭🇰 香港01"
      - "🇯🇵 日本01"
      - "🇺🇸 美国01"
  - name: "伪组"
    type: select
    proxies:
      - "公告：剩余流量"
  - name: "AUTO"
    type: url-test
    use:
      - provider1
    proxies:
      - "🇭🇰 香港01"
"""

    private fun build(yaml: String): Pair<JSONObject, File> {
        val home = File.createTempFile("sbtest", "").parentFile
        val dir = File(home, "sbtest-${System.nanoTime()}").apply { mkdirs() }
        val rt = SingBoxConfigBuilder.build(yaml, dir.absolutePath, testUrl = "https://t.example/204")
        val cfg = JSONObject(File(rt.configPath).readText())
        return cfg to dir
    }

    @Test
    fun build_convertsNodesGroupsAndRules() {
        val (cfg, dir) = build(groupedSubscription)
        try {
            // 节点：公告伪节点被剔除；3 个真实节点 + 2 组 + direct
            val outbounds = cfg.getJSONArray("outbounds")
            val tags = (0 until outbounds.length()).map { outbounds.getJSONObject(it).optString("tag") }
            assertEquals(listOf("🇭🇰 香港01", "🇯🇵 日本01", "🇺🇸 美国01", "🚀 节点选择", "♻️ 自动选择", "direct"), tags)

            // trojan / vmess(ws) / vless(reality) 字段平移
            val trojan = outbounds.getJSONObject(0)
            assertEquals("trojan", trojan.optString("type"))
            assertEquals("pass1", trojan.optString("password"))
            assertEquals(true, trojan.getJSONObject("tls").optBoolean("enabled"))

            val vmess = outbounds.getJSONObject(1)
            assertEquals("vmess", vmess.optString("type"))
            assertEquals("auto", vmess.optString("security"))
            assertEquals("/ws", vmess.getJSONObject("transport").optString("path"))

            val vless = outbounds.getJSONObject(2)
            assertEquals("vless", vless.optString("type"))
            assertEquals("xtls-rprx-vision", vless.optString("flow"))
            val reality = vless.getJSONObject("tls").getJSONObject("reality")
            assertEquals("pubkey123", reality.optString("public_key"))
            assertEquals("0123", reality.optString("short_id"))

            // 组：select→selector，url-test→urltest；订阅自带的 AUTO(use) 组被丢弃且不补内置 AUTO
            val entry = outbounds.getJSONObject(3)
            assertEquals("selector", entry.optString("type"))
            val entryMembers = entry.getJSONArray("outbounds")
            assertEquals(listOf("♻️ 自动选择", "🇭🇰 香港01", "🇯🇵 日本01", "🇺🇸 美国01"), (0 until entryMembers.length()).map { entryMembers.getString(it) })

            val urltest = outbounds.getJSONObject(4)
            assertEquals("urltest", urltest.optString("type"))

            // 路由：sniff → hijack-dns → clash mode → 私网 → 国内直连 → final 入口组
            val rules = cfg.getJSONObject("route").getJSONArray("rules")
            val actions = (0 until rules.length()).map { rules.getJSONObject(it).optString("action", "") }
            assertTrue(actions.contains("sniff"))
            assertTrue(actions.contains("hijack-dns"))
            val final = cfg.getJSONObject("route").optString("final")
            assertEquals("🚀 节点选择", final)

            // layout：入口组、组顺序、节点顺序
            val layout = JSONObject(File(File(dir.parentFile, "mihomo"), "groups.json").readText())
            assertEquals("🚀 节点选择", layout.optString("entry"))
            assertEquals("singbox", layout.optString("kernel"))
            val layoutGroups = layout.getJSONArray("groups")
            assertEquals(listOf("🚀 节点选择", "♻️ 自动选择"), (0 until layoutGroups.length()).map { layoutGroups.getString(it) })
            val layoutNodes = layout.getJSONArray("nodes")
            assertEquals(3, layoutNodes.length())

            // clash_api 控制面 + fake-ip DNS
            val clashApi = cfg.getJSONObject("experimental").getJSONObject("clash_api")
            assertTrue(clashApi.optString("external_controller").startsWith("127.0.0.1:"))
            val dns = cfg.getJSONObject("dns")
            assertFalse(dns.has("fakeip")) // 1.14 已移除顶层 dns.fakeip
            val dnsServers = dns.getJSONArray("servers")
            val types = (0 until dnsServers.length()).map { dnsServers.getJSONObject(it).optString("type") }
            assertTrue(types.contains("fakeip"))
            val fakeIpServer = (0 until dnsServers.length()).map { dnsServers.getJSONObject(it) }
                .first { it.optString("type") == "fakeip" }
            assertEquals("198.19.0.0/16", fakeIpServer.optString("inet4_range"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun build_addsBuiltinAutoAndProxyWhenNoSelectGroup() {
        val yaml = """
proxies:
  - name: "香港01"
    type: trojan
    server: hk.example.com
    port: 443
    password: pass1
"""
        val (cfg, dir) = build(yaml)
        try {
            val outbounds = cfg.getJSONArray("outbounds")
            val tags = (0 until outbounds.length()).map { outbounds.getJSONObject(it).optString("tag") }
            // 补内置 AUTO(urltest) + PROXY(selector)
            assertTrue(tags.contains("AUTO"))
            assertTrue(tags.contains("PROXY"))
            val proxy = outbounds.getJSONObject(tags.indexOf("PROXY"))
            assertEquals("selector", proxy.optString("type"))
            val members = proxy.getJSONArray("outbounds")
            assertEquals("AUTO", members.getString(0))
            assertEquals("香港01", members.getString(1))
            val final = cfg.getJSONObject("route").optString("final")
            assertEquals("PROXY", final)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun build_plainHttpNode_doesNotEnableTls() {
        val yaml = """
proxies:
  - name: "明文HTTP"
    type: http
    server: 10.0.2.2
    port: 10888
  - name: "带TLS的HTTP"
    type: http
    server: proxy.example.com
    port: 443
    tls: true
    sni: proxy.example.com
"""
        val (cfg, dir) = build(yaml)
        try {
            val outbounds = cfg.getJSONArray("outbounds")
            val plain = outbounds.getJSONObject(0)
            assertEquals("http", plain.optString("type"))
            assertFalse("明文 HTTP 节点不应自动启用 TLS", plain.has("tls"))
            val secured = outbounds.getJSONObject(1)
            assertTrue("显式 tls: true 应启用 TLS", secured.has("tls"))
            assertEquals("proxy.example.com", secured.getJSONObject("tls").optString("server_name"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun build_withoutFakeIp_omitsFakeipDnsServer() {
        val home = File.createTempFile("sbtest2", "").parentFile
        val dir = File(home, "sbtest-${System.nanoTime()}").apply { mkdirs() }
        try {
            val rt = SingBoxConfigBuilder.build(groupedSubscription, dir.absolutePath, fakeIp = false)
            val cfg = JSONObject(File(rt.configPath).readText())
            val dns = cfg.getJSONObject("dns")
            assertFalse(dns.has("fakeip"))
            val types = (0 until dns.getJSONArray("servers").length()).map {
                dns.getJSONArray("servers").getJSONObject(it).optString("type")
            }
            assertTrue(!types.contains("fakeip"))
            assertNotNull(cfg.getJSONObject("route").optString("final"))
        } finally {
            dir.deleteRecursively()
        }
    }
}

/** 内核自动选择：按订阅协议类型分流 */
class KernelSelectorTest {
    @Test
    fun resolve_auto_defaultsToMihomo() {
        val yaml = """
proxies:
  - name: a
    type: trojan
"""
        assertEquals(KernelSelector.MIHOMO, KernelSelector.resolve("auto", yaml))
    }

    @Test
    fun resolve_auto_singboxWhenMihomoOnlyProtocolsMissing() {
        val yaml = """
proxies:
  - name: a
    type: trojan
  - name: b
    type: openvpn
"""
        assertEquals(KernelSelector.SINGBOX, KernelSelector.resolve("auto", yaml))
    }

    @Test
    fun resolve_auto_mihomoWinsWhenSingboxCannotHandleAll() {
        val yaml = """
proxies:
  - name: a
    type: openvpn
  - name: b
    type: ssr
"""
        assertEquals(KernelSelector.MIHOMO, KernelSelector.resolve("auto", yaml))
    }

    @Test
    fun resolve_explicitPrefIsRespected() {
        val yaml = "proxies:\n  - name: a\n    type: trojan\n"
        assertEquals(KernelSelector.SINGBOX, KernelSelector.resolve("singbox", yaml))
        assertEquals(KernelSelector.MIHOMO, KernelSelector.resolve("mihomo", yaml))
    }
}
