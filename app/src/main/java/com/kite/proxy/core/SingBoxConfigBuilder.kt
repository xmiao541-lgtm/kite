package com.kite.proxy.core

import com.kite.proxy.util.FileLogger
import org.json.JSONArray
import org.json.JSONObject
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.File
import java.security.SecureRandom

/**
 * sing-box 配置生成器（第二内核）。
 *
 * 与 [ConfigBuilder]（mihomo）同一套设计原则：**只从订阅里取代理节点，其余全部由 Kite 自己生成**。
 * 输出 sing-box 1.14 JSON 配置：
 *   - 节点 → outbounds（Clash 字段平移：ss/vmess/vless/trojan/http/socks5/hysteria/hysteria2/tuic/wireguard/ssh/anytls/snell）
 *   - 策略组 → selector / urltest（fallback、load-balance 降级为 urltest，日志说明）
 *   - 规则 → route.rules（内网直连 + 国内域名直连 + 可选 .srs 规则集 + MATCH 入口组）
 *   - DNS → fake-ip（A/AAAA 走 fakeip，其余与国内域名走直连 DNS，代理服务器域名经 outbound:any 直连解析）
 *   - 控制面 → experimental.clash_api（与 mihomo 兼容的 REST API，复用 ClashApiClient）
 *   - TUN → inbound tun（地址与 Android VpnService 侧 openTun 回调严格一致）
 */
object SingBoxConfigBuilder {
    data class RuntimeConfig(
        val configPath: String,
        val port: Int,
        val secret: String,
        val homeDir: String,
        val nodeCount: Int,
    )

    /** sing-box 支持的代理协议类型（Clash YAML 里可表达的部分） */
    private val SUPPORTED_TYPES = setOf(
        "ss", "vmess", "vless", "trojan", "snell", "hysteria", "hysteria2",
        "tuic", "wireguard", "ssh", "anytls", "http", "socks5",
    )

    private val INFO_NODE_KEYWORDS = ConfigBuilder.INFO_NODE_KEYWORDS_FOR_TESTS

    private const val HEALTH_CHECK_URL = "https://www.gstatic.com/generate_204"

    private const val TUN_ADDR_CIDR = "198.18.0.1/30"
    private const val TUN_ADDR_V6_CIDR = "fdfe:dcba:9876::1/126"

    private val GROUP_TYPES = setOf("select", "url-test", "fallback", "load-balance")
    private val BUILTIN_TARGETS = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS")

    /** 内置出站 tag：Clash 的 DIRECT/REJECT 语义映射 */
    private const val TAG_DIRECT = "direct"
    private const val TAG_BLOCK = "block"

    /** 兜底国内域名（与 ConfigBuilder 共用同一份清单） */
    private val CN_DOMAIN_SUFFIXES: List<String> get() = ConfigBuilder.CN_DOMAINS

    private data class KeptGroup(val name: String, val type: String, val map: Map<String, Any?>)

    @Suppress("UNCHECKED_CAST")
    fun build(
        sourceYaml: String,
        homeDir: String,
        ipv6: Boolean = false,
        stack: String = "mixed",
        testUrl: String = HEALTH_CHECK_URL,
        dnsMode: String = "doh",
        customDns: String = "",
        fakeIp: Boolean = true,
    ): RuntimeConfig {
        val loader = Yaml(SafeConstructor(LoaderOptions()))
        val root = loader.load<Any?>(sourceYaml) as? MutableMap<String, Any?>
            ?: throw IllegalArgumentException("订阅不是有效的 YAML 映射")
        val rawProxies = root["proxies"] as? List<*>
            ?: throw IllegalArgumentException("订阅里没有 proxies 段，无法提取节点")

        // ---------- 1. 提取真实节点（与 ConfigBuilder 相同的过滤规则） ----------
        val nodes = mutableListOf<Map<String, Any?>>()
        val seen = HashSet<String>()
        var skipped = 0
        val droppedByType = mutableListOf<String>()
        for (item in rawProxies) {
            val pm = item as? Map<*, *> ?: continue
            val name = pm["name"] as? String
            val type = (pm["type"] as? String ?: "").trim().lowercase()
            val server = pm["server"] as? String ?: ""
            val port = (pm["port"] as? Number)?.toInt() ?: 0
            if (name.isNullOrBlank() || server.isBlank() || port !in 1..65535) {
                skipped++
                continue
            }
            val low = name.lowercase()
            if (INFO_NODE_KEYWORDS.any { low.contains(it) }) continue
            if (!seen.add(name)) {
                skipped++
                continue
            }
            if (type !in SUPPORTED_TYPES) {
                droppedByType += "$name($type)"
                continue
            }
            nodes.add(LinkedHashMap(pm as Map<String, Any?>))
        }
        if (nodes.isEmpty()) {
            throw IllegalArgumentException("sing-box 内核：订阅里没有可用代理节点（共 ${rawProxies.size} 条）")
        }
        if (droppedByType.isNotEmpty()) {
            FileLogger.w("sb-cfg", "sing-box 不支持以下节点类型，已跳过：${droppedByType.joinToString("、")}")
        }
        val nodeNames = nodes.map { it["name"] as String }
        FileLogger.i("sb-cfg", "sing-box：从订阅提取 ${nodes.size} 个节点（跳过 $skipped 条）")

        val dir = File(homeDir).apply { mkdirs() }
        val port = (20000..29999).random()
        val secret = randomHex(32)

        // ---------- 2. 规则集：本地 .srs（存在才引用；由 Geo 预取下载） ----------
        val hasGeositeCn = File(dir, "geosite-cn.srs").length() > 1000
        val hasGeoipCn = File(dir, "geoip-cn.srs").length() > 1000
        if (!hasGeositeCn || !hasGeoipCn) {
            FileLogger.i("sb-cfg", "sing-box 规则集缺失（geosite-cn=$hasGeositeCn, geoip-cn=$hasGeoipCn），使用内置国内域名兜底直连")
        }

        // ---------- 3. outbounds：节点 + 策略组 ----------
        val kept = keepGroups(root["proxy-groups"], nodeNames, testUrl)
        if (kept.isNotEmpty()) {
            FileLogger.i(
                "sb-cfg",
                "sing-box 识别到 ${kept.size} 个策略组：${kept.joinToString("、") { "${it.name}(${it.type})" }}，" +
                    "入口组 ${kept.firstOrNull { it.type == "select" }?.name ?: "PROXY"}"
            )
        } else {
            FileLogger.i("sb-cfg", "sing-box：订阅没有可用的策略组，使用内置 AUTO + PROXY")
        }
        val groupOutbounds = buildGroupOutbounds(kept, nodeNames, testUrl)
        val entry = entryGroupName ?: "PROXY"

        val outbounds = JSONArray()
        for (n in nodes) {
            val ob = outboundOf(n) ?: continue
            outbounds.put(ob)
        }
        for (g in groupOutbounds) outbounds.put(g)
        outbounds.put(JSONObject().put("type", "direct").put("tag", TAG_DIRECT))

        // ---------- 4. DNS ----------
        val (nsServers, _) = ConfigBuilder.resolveDns(dnsMode, customDns)
        val dnsServers = JSONArray()
        // 直连 DNS：取第一个非 DoH 项（UDP），没有就固定 223.5.5.5
        val directServer = nsServers.firstOrNull { !it.startsWith("https://", true) } ?: "223.5.5.5"
        // 不设 detour：sing-box 1.14 禁止 DNS transport detour 到空的 direct outbound
        // （"detour to an empty direct outbound makes no sense"），留空即走系统直连拨号
        dnsServers.put(
            JSONObject()
                .put("type", "udp")
                .put("tag", "dns-direct")
                .put("server", directServer)
        )
        // 远程 DNS：DoH 优先（经代理），否则 UDP 直连兜底
        val remoteDoh = nsServers.firstOrNull { it.startsWith("https://", true) }
        if (remoteDoh != null) {
            val u = java.net.URI(remoteDoh)
            dnsServers.put(
                JSONObject()
                    .put("type", "https")
                    .put("tag", "dns-remote")
                    .put("server", u.host ?: "doh.pub")
                    .put("path", (u.path?.takeIf { it.isNotBlank() } ?: "/dns-query"))
                    .put("detour", entry)
            )
        } else {
            dnsServers.put(
                JSONObject()
                    .put("type", "udp")
                    .put("tag", "dns-remote")
                    .put("server", "8.8.8.8")
                    .put("detour", entry)
            )
        }
        val dnsRules = JSONArray()
        // 代理服务器自身的域名解析必须直连，避免回环
        dnsRules.put(JSONObject().put("outbound", "any").put("server", "dns-direct"))
        dnsRules.put(JSONObject().put("clash_mode", "Direct").put("server", "dns-direct"))
        dnsRules.put(JSONObject().put("clash_mode", "Global").put("server", "dns-remote"))
        val qt = JSONArray().put("A").put("AAAA")
        val cnDomains = JSONArray(CN_DOMAIN_SUFFIXES).put("cn")
        if (hasGeositeCn) {
            dnsRules.put(
                JSONObject().put("rule_set", JSONArray().put("geosite-cn")).put("query_type", qt).put("server", "dns-direct")
            )
        }
        dnsRules.put(JSONObject().put("domain_suffix", cnDomains).put("query_type", qt).put("server", "dns-direct"))
        if (fakeIp) {
            // sing-box 1.14：fakeip 是 dns server（inet4_range 直接在 server 对象里），
            // 旧的顶层 dns.fakeip 块已在 1.14 移除，带上会报 "legacy DNS fakeip options are deprecated"
            val fakeIpServer = JSONObject()
                .put("type", "fakeip")
                .put("tag", "dns-fakeip")
                // 必须避开 198.18.0.1/30（TUN 地址）与 198.18.0.2（虚拟 DNS）：
                // sing-box 在路由规则前对 fakeip 段内目标查表，若 DNS 地址落在段内会直接报
                // "missing fakeip record" 导致 DNS 全部失败
                .put("inet4_range", "198.19.0.0/16")
            if (ipv6) fakeIpServer.put("inet6_range", "fc00::/18")
            dnsServers.put(fakeIpServer)
            dnsRules.put(JSONObject().put("query_type", qt).put("server", "dns-fakeip"))
        }
        val dns = JSONObject()
            .put("servers", dnsServers)
            .put("rules", dnsRules)
            .put("final", "dns-direct")
            .put("independent_cache", true)

        // ---------- 5. 路由规则 ----------
        val routeRules = JSONArray()
        routeRules.put(JSONObject().put("action", "sniff"))
        routeRules.put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))
        routeRules.put(JSONObject().put("clash_mode", "Direct").put("outbound", TAG_DIRECT))
        routeRules.put(JSONObject().put("clash_mode", "Global").put("outbound", entry))
        routeRules.put(JSONObject().put("ip_is_private", true).put("outbound", TAG_DIRECT))
        routeRules.put(JSONObject().put("domain_suffix", cnDomains).put("outbound", TAG_DIRECT))
        if (hasGeositeCn) {
            routeRules.put(JSONObject().put("rule_set", JSONArray().put("geosite-cn")).put("outbound", TAG_DIRECT))
        }
        if (hasGeoipCn) {
            routeRules.put(
                JSONObject().put("rule_set", JSONArray().put("geoip-cn")).put("outbound", TAG_DIRECT).put("action", "route")
            )
        }

        val ruleSets = JSONArray()
        if (hasGeositeCn) {
            ruleSets.put(
                JSONObject()
                    .put("type", "local")
                    .put("tag", "geosite-cn")
                    .put("format", "binary")
                    .put("path", File(dir, "geosite-cn.srs").absolutePath)
            )
        }
        if (hasGeoipCn) {
            ruleSets.put(
                JSONObject()
                    .put("type", "local")
                    .put("tag", "geoip-cn")
                    .put("format", "binary")
                    .put("path", File(dir, "geoip-cn.srs").absolutePath)
            )
        }

        // ---------- 6. inbound tun ----------
        val tunAddress = JSONArray().put(TUN_ADDR_CIDR)
        if (ipv6) tunAddress.put(TUN_ADDR_V6_CIDR)
        val selectedStack = stack.lowercase().takeIf { it in setOf("mixed", "gvisor", "system") } ?: "mixed"
        val tunIn = JSONObject()
            .put("type", "tun")
            .put("tag", "tun-in")
            .put("address", tunAddress)
            .put("mtu", 9000)
            .put("auto_route", false)   // 路由由 Android VpnService 管理
            .put("stack", selectedStack)

        // ---------- 7. 组装 ----------
        val config = JSONObject()
            .put("log", JSONObject().put("level", "info").put("timestamp", true))
            .put("inbounds", JSONArray().put(tunIn))
            .put("outbounds", outbounds)
            .put("route",
                JSONObject()
                    .put("rules", routeRules)
                    .put("final", entry)
                    .put("auto_detect_interface", true)
                    .put("default_domain_resolver", "dns-direct")
            )
            .put("dns", dns)
            .put("experimental",
                JSONObject()
                    .put("clash_api",
                        JSONObject()
                            .put("external_controller", "127.0.0.1:$port")
                            .put("secret", secret)
                            .put("default_mode", "Rule")
                    )
                    .put("cache_file", JSONObject().put("enabled", true).put("path", File(dir, "cache.db").absolutePath))
            )
        if (ruleSets.length() > 0) {
            config.getJSONObject("route").put("rule_set", ruleSets)
        }

        val out = File(dir, "config.json")
        out.writeText(config.toString(2))
        // 与 mihomo 共用控制面索引与布局文件（KiteStore 只认 files/mihomo/）
        val ctl = File(dir.parentFile ?: dir, "mihomo").apply { mkdirs() }
        File(ctl, "api.json").writeText("""{"port":$port,"secret":"$secret"}""")
        val layout = JSONObject().apply {
            put("entry", entry)
            put("groups", JSONArray(groupOrder))
            put("nodes", JSONArray(nodeNames))
            put("kernel", "singbox")
        }
        File(ctl, "groups.json").writeText(layout.toString())
        FileLogger.i("sb-cfg", "sing-box 配置已生成：${nodeNames.size} 节点 / ${groupOutbounds.size} 组，控制端口 $port，入口组 $entry，fake-ip=$fakeIp")

        return RuntimeConfig(
            configPath = out.absolutePath,
            port = port,
            secret = secret,
            homeDir = dir.absolutePath,
            nodeCount = nodeNames.size,
        )
    }

    private var entryGroupName: String? = null
    private var groupOrder: List<String> = emptyList()

    // ---------- 节点转换 ----------

    private fun str(m: Map<String, Any?>, vararg keys: String): String? {
        for (k in keys) {
            val v = m[k]
            if (v is String && v.isNotBlank()) return v
            if (v is Number) return v.toString()
        }
        return null
    }

    private fun bool(m: Map<String, Any?>, key: String): Boolean = m[key] == true

    private fun intOr(m: Map<String, Any?>, key: String, def: Int?): Int? = (m[key] as? Number)?.toInt() ?: def

    private fun tlsBlock(m: Map<String, Any?>, hostFallback: String, enabled: Boolean? = null, alpnDefault: List<String>? = null): JSONObject? {
        val explicitSni = str(m, "servername", "sni")
        val sni = explicitSni ?: hostFallback
        val insecure = bool(m, "skip-cert-verify")
        // 只有显式 tls/sni/skip-cert-verify 才启用 TLS；hostFallback 仅作为开启 TLS 后的 server_name 兜底，
        // 否则明文 http/socks5/vmess 节点会被误加 tls 块（例如 http 10.0.2.2:10888 会去 TLS 握手）。
        val on = enabled ?: (m["tls"] == true || !explicitSni.isNullOrBlank() || insecure)
        if (!on) return null
        val tls = JSONObject().put("enabled", true).put("server_name", sni)
        if (insecure) tls.put("insecure", true)
        val alpn = (m["alpn"] as? List<*>)?.mapNotNull { it as? String }
        if (!alpn.isNullOrEmpty()) tls.put("alpn", JSONArray(alpn)) else if (alpnDefault != null) tls.put("alpn", JSONArray(alpnDefault))
        val fp = str(m, "client-fingerprint")
        if (fp != null) tls.put("utls", JSONObject().put("enabled", true).put("fingerprint", fp))
        val rp = m["reality-opts"] as? Map<*, *>
        if (rp != null) {
            val reality = JSONObject().put("enabled", true)
            (rp["public-key"] as? String)?.let { reality.put("public_key", it) }
            (rp["short-id"] as? String)?.let { reality.put("short_id", it) }
            tls.put("reality", reality)
        }
        return tls
    }

    /** Clash 的 network/ws-opts/grpc-opts → sing-box transport */
    private fun transportOf(m: Map<String, Any?>): JSONObject? {
        val network = (m["network"] as? String)?.lowercase() ?: return null
        val t = when (network) {
            "ws" -> {
                val ws = m["ws-opts"] as? Map<*, *>
                val o = JSONObject().put("type", "ws")
                o.put("path", (ws?.get("path") as? String) ?: "/")
                val headers = ws?.get("headers") as? Map<*, *>
                if (headers != null && headers.isNotEmpty()) {
                    val h = JSONObject()
                    for ((k, v) in headers) if (k is String) h.put(k, v.toString())
                    o.put("headers", h)
                }
                (ws?.get("max-early-data") as? Number)?.let { o.put("max_early_data", it.toInt()) }
                (ws?.get("early-data-header-name") as? String)?.let { o.put("early_data_header_name", it) }
                o
            }
            "grpc" -> {
                val g = m["grpc-opts"] as? Map<*, *>
                JSONObject()
                    .put("type", "grpc")
                    .put("service_name", (g?.get("grpc-service-name") as? String) ?: "")
            }
            "h2", "http" -> {
                val h2 = m["h2-opts"] as? Map<*, *> ?: m["http-opts"] as? Map<*, *>
                val o = JSONObject().put("type", "http")
                val host = (h2?.get("host") as? List<*>)?.mapNotNull { it as? String }
                if (!host.isNullOrEmpty()) o.put("host", JSONArray(host))
                (h2?.get("path") as? String)?.let { o.put("path", it) }
                o
            }
            else -> return null
        }
        return t
    }

    /** Clash 代理节点 → sing-box outbound；不支持/缺关键字段返回 null */
    private fun outboundOf(m: Map<String, Any?>): JSONObject? {
        val name = m["name"] as? String ?: return null
        val type = (m["type"] as? String ?: "").trim().lowercase()
        val server = m["server"] as? String ?: return null
        val port = (m["port"] as? Number)?.toInt() ?: return null
        val ob = JSONObject().put("tag", name)
        try {
            when (type) {
                "ss" -> {
                    ob.put("type", "shadowsocks")
                        .put("server", server).put("server_port", port)
                        .put("method", str(m, "cipher") ?: return null)
                        .put("password", str(m, "password") ?: "")
                    val plugin = str(m, "plugin")
                    val opts = m["plugin-opts"] as? Map<*, *>
                    if (plugin != null && opts != null) {
                        when (plugin) {
                            "obfs" -> {
                                ob.put("plugin", "obfs-local")
                                ob.put("plugin_opts", "obfs=${opts["mode"] ?: "http"};obfs-host=${opts["host"] ?: ""}")
                            }
                            "v2ray-plugin" -> {
                                ob.put("plugin", "v2ray-plugin")
                                val parts = mutableListOf<String>()
                                parts += "mode=${opts["mode"] ?: "websocket"}"
                                (opts["host"] as? String)?.let { parts += "host=$it" }
                                (opts["path"] as? String)?.let { parts += "path=$it" }
                                if (opts["tls"] == true) parts += "tls"
                                ob.put("plugin_opts", parts.joinToString(";"))
                            }
                        }
                    }
                }
                "vmess" -> {
                    ob.put("type", "vmess")
                        .put("server", server).put("server_port", port)
                        .put("uuid", str(m, "uuid") ?: return null)
                        .put("security", str(m, "cipher") ?: "auto")
                        .put("alter_id", intOr(m, "alterId", 0) ?: 0)
                    tlsBlock(m, server)?.let { ob.put("tls", it) }
                    transportOf(m)?.let { ob.put("transport", it) }
                }
                "vless" -> {
                    ob.put("type", "vless")
                        .put("server", server).put("server_port", port)
                        .put("uuid", str(m, "uuid") ?: return null)
                        .put("packet_encoding", "xudp")
                    val flow = str(m, "flow")
                    if (flow?.contains("vision") == true) ob.put("flow", flow)
                    tlsBlock(m, server, enabled = true)?.let { ob.put("tls", it) }
                    transportOf(m)?.let { ob.put("transport", it) }
                }
                "trojan" -> {
                    ob.put("type", "trojan")
                        .put("server", server).put("server_port", port)
                        .put("password", str(m, "password") ?: return null)
                    tlsBlock(m, server, enabled = true)?.let { ob.put("tls", it) }
                    transportOf(m)?.let { ob.put("transport", it) }
                }
                "http" -> {
                    ob.put("type", "http")
                        .put("server", server).put("server_port", port)
                    str(m, "username")?.let { ob.put("username", it) }
                    str(m, "password")?.let { ob.put("password", it) }
                    tlsBlock(m, server, enabled = if (m["tls"] == true) true else null)?.let { ob.put("tls", it) }
                }
                "socks5" -> {
                    ob.put("type", "socks").put("version", "5")
                        .put("server", server).put("server_port", port)
                    str(m, "username")?.let { ob.put("username", it) }
                    str(m, "password")?.let { ob.put("password", it) }
                }
                "hysteria2" -> {
                    ob.put("type", "hysteria2")
                        .put("server", server).put("server_port", port)
                        .put("password", str(m, "password", "auth") ?: "")
                    if (str(m, "obfs") == "salamander") {
                        ob.put("obfs", JSONObject().put("type", "salamander").put("password", str(m, "obfs-password") ?: ""))
                    }
                    tlsBlock(m, server, enabled = true, alpnDefault = listOf("h3"))?.let { ob.put("tls", it) }
                }
                "hysteria" -> {
                    ob.put("type", "hysteria")
                        .put("server", server).put("server_port", port)
                        .put("auth_str", str(m, "auth-str", "auth") ?: "")
                    intOr(m, "up", null)?.let { ob.put("up_mbps", it) }
                    intOr(m, "down", null)?.let { ob.put("down_mbps", it) }
                    tlsBlock(m, server, enabled = true, alpnDefault = listOf("h3"))?.let { ob.put("tls", it) }
                }
                "tuic" -> {
                    ob.put("type", "tuic")
                        .put("server", server).put("server_port", port)
                        .put("uuid", str(m, "uuid") ?: "")
                        .put("password", str(m, "password") ?: "")
                    str(m, "congestion-controller")?.let { ob.put("congestion_control", it) }
                    str(m, "udp-relay-mode")?.let { ob.put("udp_relay_mode", it) }
                    tlsBlock(m, server, enabled = true, alpnDefault = listOf("h3"))?.let { ob.put("tls", it) }
                }
                "wireguard" -> {
                    ob.put("type", "wireguard")
                        .put("server", server).put("server_port", port)
                        .put("private_key", str(m, "private-key") ?: return null)
                        .put("peer_public_key", str(m, "public-key") ?: return null)
                    val local = mutableListOf<String>()
                    (m["ip"] as? String)?.let { local += it }
                    (m["ipv6"] as? String)?.let { local += it }
                    if (local.isNotEmpty()) ob.put("local_address", JSONArray(local))
                    str(m, "preshared-key")?.let { ob.put("preshared_key", it) }
                    ob.put("mtu", intOr(m, "mtu", 1420) ?: 1420)
                    (m["reserved"] as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }?.let {
                        ob.put("reserved", JSONArray(it))
                    }
                }
                "ssh" -> {
                    ob.put("type", "ssh")
                        .put("server", server).put("server_port", port)
                        .put("user", str(m, "user") ?: "root")
                    str(m, "password")?.let { ob.put("password", it) }
                    str(m, "private-key")?.let { ob.put("private_key", it) }
                }
                "anytls" -> {
                    ob.put("type", "anytls")
                        .put("server", server).put("server_port", port)
                        .put("password", str(m, "password") ?: "")
                    tlsBlock(m, server, enabled = true)?.let { ob.put("tls", it) }
                }
                "snell" -> {
                    ob.put("type", "snell")
                        .put("server", server).put("server_port", port)
                        .put("psk", str(m, "psk") ?: return null)
                    ob.put("version", intOr(m, "version", 4) ?: 4)
                }
                else -> return null
            }
        } catch (t: Throwable) {
            FileLogger.w("sb-cfg", "节点 $name($type) 转换失败：${t.message}")
            return null
        }
        return ob
    }

    // ---------- 策略组转换 ----------

    /**
     * 与 ConfigBuilder.keepProxyGroups 相同的过滤/迭代逻辑，返回保留的订阅组。
     * fallback / load-balance 在 sing-box 里降级为 urltest（日志说明）。
     */
    @Suppress("UNCHECKED_CAST")
    private fun keepGroups(raw: Any?, nodeNames: List<String>, testUrl: String): List<KeptGroup> {
        val list = raw as? List<*> ?: return emptyList()
        val candidates = LinkedHashMap<String, Map<String, Any?>>()
        for (item in list) {
            val m = item as? Map<String, Any?> ?: continue
            val name = (m["name"] as? String)?.trim().orEmpty()
            val type = (m["type"] as? String)?.trim()?.lowercase().orEmpty()
            if (name.isEmpty() || type !in GROUP_TYPES) continue
            if (m["use"] != null) continue
            if (name in candidates) continue
            candidates[name] = m
        }
        if (candidates.isEmpty()) return emptyList()

        fun membersOf(name: String, m: Map<String, Any?>, valid: Set<String>): List<String> {
            val out = LinkedHashSet<String>()
            if (m["include-all"] == true || m["include-all-proxies"] == true) out.addAll(nodeNames)
            val rawMembers = m["proxies"] as? List<*> ?: emptyList<Any?>()
            for (x in rawMembers) {
                val s = (x as? String)?.trim().orEmpty()
                if (s.isNotEmpty() && s != name && s in valid) out.add(s)
            }
            return out.toList()
        }

        val kept = LinkedHashMap(candidates)
        var rounds = 0
        var changed = true
        while (changed && rounds++ < 6) {
            changed = false
            val valid = HashSet<String>().apply { addAll(nodeNames); addAll(BUILTIN_TARGETS); addAll(kept.keys) }
            val it = kept.entries.iterator()
            while (it.hasNext()) {
                val (name, m) = it.next()
                if (membersOf(name, m, valid).isEmpty()) {
                    it.remove()
                    changed = true
                }
            }
        }
        if (kept.isEmpty()) return emptyList()

        val validAll = HashSet<String>().apply { addAll(nodeNames); addAll(BUILTIN_TARGETS); addAll(kept.keys) }
        return kept.map { (name, m) ->
            val type = (m["type"] as? String)!!.trim().lowercase()
            KeptGroup(name, type, m + ("members" to membersOf(name, m, validAll)))
        }
    }

    private fun buildGroupOutbounds(
        kept: List<KeptGroup>,
        nodeNames: List<String>,
        testUrl: String,
    ): List<JSONObject> {
        val groupOutbounds = mutableListOf<JSONObject>()
        val order = mutableListOf<String>()
        val autoName = kept.firstOrNull { it.type == "url-test" || it.type == "fallback" }?.name
        var builtinAuto: String? = null
        if (autoName == null) {
            builtinAuto = if (kept.any { it.name == "AUTO" }) "KITE-AUTO" else "AUTO"
            groupOutbounds.add(
                JSONObject()
                    .put("type", "urltest")
                    .put("tag", builtinAuto)
                    .put("outbounds", JSONArray(nodeNames.ifEmpty { listOf(TAG_DIRECT) }))
                    .put("url", testUrl.ifBlank { HEALTH_CHECK_URL })
                    .put("interval", "5m")
                    .put("tolerance", 50)
            )
            order.add(builtinAuto)
        }

        for (g in kept) {
            val members = (g.map["members"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList()
            // 成员映射：DIRECT→direct，REJECT*→block，其余原样（组或节点 tag）
            val outTags = members.map { member ->
                when (member) {
                    "DIRECT" -> TAG_DIRECT
                    "REJECT", "REJECT-DROP", "PASS" -> TAG_BLOCK
                    else -> member
                }
            }.ifEmpty { listOf(TAG_DIRECT) }
            val type = when (g.type) {
                "select" -> "selector"
                else -> {
                    if (g.type != "url-test") {
                        FileLogger.i("sb-cfg", "sing-box 无 ${g.type} 组，${g.name} 降级为 urltest")
                    }
                    "urltest"
                }
            }
            val ob = JSONObject()
                .put("type", type)
                .put("tag", g.name)
                .put("outbounds", JSONArray(outTags))
            if (type == "urltest") {
                ob.put("url", testUrl.ifBlank { HEALTH_CHECK_URL })
                ob.put("interval", "5m")
                ob.put("tolerance", 50)
            } else {
                ob.put("interrupt_exist_connections", false)
            }
            groupOutbounds.add(ob)
            order.add(g.name)
        }
        // 订阅没有任何手动组时补一个 PROXY（与 ConfigBuilder 行为一致）
        if (kept.none { it.type == "select" }) {
            val autoTag = autoName ?: builtinAuto
            val ob = JSONObject()
                .put("type", "selector")
                .put("tag", "PROXY")
                .put("outbounds", JSONArray().apply {
                    if (autoTag != null) put(autoTag)
                    for (t in kept.map { it.name }) put(t)
                    for (n in nodeNames) put(n)
                })
                .put("interrupt_exist_connections", false)
            groupOutbounds.add(ob)
            order.add(0, "PROXY")
            entryGroupName = "PROXY"
        } else {
            entryGroupName = kept.firstOrNull { it.type == "select" }?.name
                ?: kept.firstOrNull()?.name
                ?: "PROXY"
        }
        groupOrder = listOf(entryGroupName!!) + order.filter { it != entryGroupName }
        return groupOutbounds
    }

    private fun randomHex(bytes: Int): String {
        val data = ByteArray(bytes)
        SecureRandom().nextBytes(data)
        return data.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }
}
