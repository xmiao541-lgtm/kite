package com.kite.proxy.core

import com.kite.proxy.util.FileLogger
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.File
import java.security.SecureRandom

/**
 * Kite v0.2 —— 极简配置生成器。
 *
 * 设计原则只有一条：**只从订阅里取代理节点，其余全部由 Kite 自己生成**。
 *
 * 旧版把订阅的 dns / rules / proxy-groups / rule-providers 整包继承，再打 8 层补丁
 * （剔伪节点、补规则组、重排 select 首位、改 DNS listen、切组自愈……），
 * 任何一层不匹配就表现为「连上了但国外站点打不开」。
 *
 * 现在订阅只作为「节点清单」使用：
 *   - DNS 由 Kite 配成 fake-ip + 国内加密 DNS，域名解析永不污染
 *   - 规则只有国内直连 + MATCH,PROXY，国外流量一律走代理
 *   - 分组只有 AUTO（自动挑最快活节点）和 PROXY（可手动选节点）
 *   - 不引用任何 rule-providers，不依赖订阅作者怎么写配置
 */
object ConfigBuilder {
    data class RuntimeConfig(
        val configPath: String,
        val port: Int,
        val secret: String,
        val homeDir: String,
        val nodeCount: Int,
    )

    /** mihomo 支持的代理协议类型。 */
    private val SUPPORTED_TYPES = setOf(
        "ss", "ssr", "vmess", "vless", "trojan", "snell", "hysteria", "hysteria2",
        "tuic", "wireguard", "ssh", "anytls", "mieru", "juicity", "h3", "http", "socks5",
    )

    /**
     * 机场在节点列表开头塞的「公告伪节点」关键词。
     *
     * 实测订阅（2026-12-30）证明这些不是纯文本，而是**结构完整的 trojan 节点**：
     *   name: 官网/续费入口：https://203.174.83.109:8447
     *   type: trojan / server: 123.dnscloudcloud.top / port: 443 / password: ... / sni: 149710.1987611.xyz
     * 它们排在 proxies[0..3]，连不通且没有真实落地，但 AUTO 组启动时会默认选中第一个，
     * 直接导致「节点全部 alive、出口自检却失败」。因此必须按名字剔除，不能只看结构。
     */
    private val INFO_NODE_KEYWORDS = listOf(
        "官网", "续费", "官方", "剩余", "流量", "到期", "重置", "套餐", "订阅",
        "邀请", "客服", "群组", "防失联", "教程", "说明", "网址", "面板", "充值", "过期",
        "http://", "https://",
        "expire", "renew", "traffic", "subscribe", "invite",
    )

    private fun isInfoNode(name: String): Boolean {
        val low = name.lowercase()
        return INFO_NODE_KEYWORDS.any { low.contains(it) }
    }

    private const val GROUP_AUTO = "AUTO"
    private const val GROUP_MAIN = "PROXY"
    private const val HEALTH_CHECK_URL = "https://www.gstatic.com/generate_204"
    private val STACKS = setOf("mixed", "gvisor", "system")
    private val DEFAULT_DOH = listOf("https://doh.pub/dns-query", "https://dns.alidns.com/dns-query")
    private val DEFAULT_UDP = listOf("223.5.5.5", "119.29.29.29")
    private val IPV4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
    private val IPV6 = Regex("^[0-9a-fA-F:]+$")

    /** 校验并解析自定义 DNS 条目（IPv4 / IPv6 / https:// DoH URL），非法项忽略。 */
    fun parseCustomDns(raw: String): List<String> {
        val out = LinkedHashSet<String>()
        for (token in raw.split(Regex("[\\s,;]+"))) {
            val s = token.trim()
            if (s.isEmpty()) continue
            val ok = when {
                s.startsWith("https://", ignoreCase = true) -> s.length > "https://".length && s.contains('.')
                IPV4.matches(s) -> s.split('.').all { it.toInt() in 0..255 }
                s.contains(':') && IPV6.matches(s) -> true
                else -> false
            }
            if (ok) out.add(s) else FileLogger.w("cfg", "忽略非法自定义 DNS 项：$s")
        }
        return out.toList()
    }

    /** 返回 (nameserver, proxy-server-nameserver)；供设置页预览与单测使用。 */
    fun resolveDns(mode: String, custom: String): Pair<List<String>, List<String>> {
        val ns = when (mode) {
            "udp" -> DEFAULT_UDP
            "custom" -> parseCustomDns(custom).ifEmpty { DEFAULT_DOH }
            else -> DEFAULT_DOH
        }
        val proxyNs = listOf(ns.firstOrNull { !it.startsWith("https://", ignoreCase = true) } ?: DEFAULT_DOH.first())
        return ns to proxyNs
    }

    @Suppress("UNCHECKED_CAST")
    fun build(
        sourceYaml: String,
        fd: Int,
        homeDir: String,
        ipv6: Boolean = false,
        stack: String = "mixed",
        testUrl: String = HEALTH_CHECK_URL,
        mode: String = "rule",
        dnsMode: String = "doh",
        customDns: String = "",
        fakeIp: Boolean = true,
    ): RuntimeConfig {
        val loader = Yaml(SafeConstructor(LoaderOptions()))
        val root = loader.load<Any?>(sourceYaml) as? MutableMap<String, Any?>
            ?: throw IllegalArgumentException("订阅不是有效的 YAML 映射")
        val rawProxies = root["proxies"] as? List<*>
            ?: throw IllegalArgumentException("订阅里没有 proxies 段，无法提取节点")

        // ---------- 1. 提取真实节点 ----------
        // 判断标准是结构（有 type/server/port），不是名字关键词。
        // 机场塞的「剩余流量」「官网续费」之类没有 server/port，自然被过滤掉。
        val nodes = mutableListOf<MutableMap<String, Any?>>()
        val seen = HashSet<String>()
        var skipped = 0
        val droppedInfo = mutableListOf<String>()
        for (item in rawProxies) {
            val pm = item as? Map<*, *> ?: continue
            val name = pm["name"] as? String
            val type = (pm["type"] as? String ?: "").trim().lowercase()
            val server = pm["server"] as? String ?: ""
            val port = (pm["port"] as? Number)?.toInt() ?: 0
            if (name.isNullOrBlank() || type !in SUPPORTED_TYPES || server.isBlank() || port !in 1..65535) {
                skipped++
                continue
            }
            if (isInfoNode(name)) {
                droppedInfo += name
                continue
            }
            if (!seen.add(name)) {
                skipped++
                continue
            }
            @Suppress("UNCHECKED_CAST")
            val clean = LinkedHashMap<String, Any?>(pm as Map<String, Any?>)
            // hysteria2 的 ports 端口跳跃在真机上会随机试端口导致全超时，只用单端口 port
            clean.remove("ports")
            nodes.add(clean)
        }
        if (nodes.isEmpty()) {
            throw IllegalArgumentException("订阅里没有可用代理节点（共 ${rawProxies.size} 条）")
        }
        if (droppedInfo.isNotEmpty()) {
            FileLogger.w("cfg", "剔除 ${droppedInfo.size} 个公告伪节点：${droppedInfo.joinToString("、")}")
        }
        val nodeNames = nodes.map { it["name"] as String }
        FileLogger.i("cfg", "从订阅提取 ${nodes.size} 个节点（跳过 $skipped 条非代理项）")

        // ---------- 2. 读取 Geo 数据（预取必须在 TUN 建立之前完成，见 KiteVpnService.connect） ----------
        // 本 App 不再被 addDisallowedApplication 排除，TUN 建立后内核启动前的网络请求会
        // 因 DNS 指向尚未就绪的 TUN 而失败，所以 Geo 下载绝不能放在这里。
        val dir = File(homeDir).apply { mkdirs() }
        val hasGeoSite = File(dir, "GeoSite.dat").length() > 100_000
        val hasGeoIp = File(dir, "geoip.metadb").length() > 100_000
        FileLogger.i("cfg", "Geo 数据：GeoSite=$hasGeoSite, GeoIP=$hasGeoIp")

        // ---------- 3. 生成配置（参数严格对齐 docs/ARCHITECTURE.md §5.2 / §5.3） ----------
        val port = (20000..29999).random()
        val secret = randomHex(32)

        val (nameserver, proxyServerNameserver) = resolveDns(dnsMode, customDns)
        val dns = linkedMapOf<String, Any?>(
            "enable" to true,
            "listen" to "0.0.0.0:1053",
            "ipv6" to ipv6,
            "enhanced-mode" to if (fakeIp) "fake-ip" else "normal",
            // fake-ip-range 必须保留：mihomo v1.19.32 的 parseTun 从它派生 TUN 地址 198.18.0.1/30，
            // 与 Android VpnService 的地址严格对齐。
            "fake-ip-range" to "198.18.0.1/16",
            "fake-ip-filter" to listOf(
                "*.lan", "*.local", "localhost.ptlogin2.qq.com",
                "+.msftconnecttest.com", "+.msftncsi.com", "+.ntp.org",
                "time.*.com", "ntp.*.com",
            ),
            "default-nameserver" to DEFAULT_UDP,
            "nameserver" to nameserver,
            "proxy-server-nameserver" to proxyServerNameserver,
        )

        val selectedStack = stack.lowercase().takeIf { it in STACKS } ?: "mixed"
        val tun = linkedMapOf<String, Any?>(
            "enable" to true,
            "stack" to selectedStack,
            "auto-route" to false,            // 路由由 Android VpnService 管理
            "auto-detect-interface" to false,
            "dns-hijack" to listOf("any:53", "tcp://any:53"),
            "file-descriptor" to fd,
            "mtu" to 9000,
            // mihomo v1.19.32 会忽略此项并从 fake-ip-range 强制派生 198.18.0.1/30，
            // 这里显式写一致的值，避免与 VpnService 地址产生歧义。
            "inet4-address" to listOf("198.18.0.1/30"),
        )
        if (ipv6) tun["inet6-address"] = listOf("fdfe:dcba:9876::1/126")

        // 默认规则（国内直连）；Geo 数据缺失时降级为全局代理，保证国外站点可用。
        //
        // 注意：fake-ip 模式下绝不能放 GEOIP,cn,DIRECT。
        // GeoIP 规则会强制解析域名真实 IP，而国内 DoH 常把 www.gstatic.com / dl.google.com
        // 解析到国内 CDN IP（GeoIP=cn），导致 Google 域名命中 GEOIP,cn 被直连、无法访问。
        // 国内直连只按 GEOSITE,cn 判断域名；其余一律走 MATCH,PROXY。
        val rules = mutableListOf<String>()
        if (hasGeoIp) rules.add("GEOIP,private,DIRECT,no-resolve")
        if (hasGeoSite) rules.add("GEOSITE,private,DIRECT")
        if (hasGeoSite) rules.add("GEOSITE,cn,DIRECT")
        rules.add("MATCH,$GROUP_MAIN")

        val config = linkedMapOf<String, Any?>(
            "mixed-port" to 0,
            "allow-lan" to false,
            "bind-address" to "127.0.0.1",
            "external-controller" to "127.0.0.1:$port",
            "secret" to secret,
            "mode" to mode,
            "log-level" to "info",
            "ipv6" to ipv6,
            "unified-delay" to true,
            "tcp-concurrent" to true,
            "find-process-mode" to "off",
            "profile" to linkedMapOf(
                "store-selected" to true,
                "store-fake-ip" to true,
            ),
            "geox-url" to AssetPrefetcher.GEOX_URL,
            "tun" to tun,
            "dns" to dns,
            "proxies" to nodes,
            "proxy-groups" to listOf(
                linkedMapOf<String, Any?>(
                    "name" to GROUP_AUTO,
                    "type" to "url-test",
                    "url" to testUrl.ifBlank { HEALTH_CHECK_URL },
                    "interval" to 300,
                    "tolerance" to 50,
                    "proxies" to nodeNames,
                ),
                linkedMapOf<String, Any?>(
                    "name" to GROUP_MAIN,
                    "type" to "select",
                    "proxies" to (listOf(GROUP_AUTO) + nodeNames),
                ),
            ),
            "rules" to rules,
        )

        val out = File(dir, "config.yaml")
        out.writeText(dump(config))
        // 仅本地文件：供「导出日志」时读取实时连接表（不含在导出内容里）
        File(dir, "api.json").writeText("""{"port":$port,"secret":"$secret"}""")
        FileLogger.i("cfg", "配置已生成：规则 ${rules.size} 条，TUN stack=$selectedStack，DNS=$dnsMode(fake-ip=$fakeIp)，出口组 $GROUP_MAIN → $GROUP_AUTO")

        return RuntimeConfig(
            configPath = out.absolutePath,
            port = port,
            secret = secret,
            homeDir = dir.absolutePath,
            nodeCount = nodes.size,
        )
    }

    private fun dump(root: Map<String, Any?>): String {
        val options = DumperOptions().apply {
            setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK)
            setPrettyFlow(true)
            setWidth(4096)
            setIndent(2)
        }
        return Yaml(options).dump(root)
    }

    private fun randomHex(bytes: Int): String {
        val data = ByteArray(bytes)
        SecureRandom().nextBytes(data)
        return data.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }
}
