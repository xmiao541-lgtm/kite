package com.kite.proxy.core

import com.kite.proxy.util.FileLogger
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.json.JSONArray
import org.json.JSONObject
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
 *   - 分组：优先保留订阅作者写好的 proxy-groups（如「节点选择 / 自动选择 / 香港 / 日本」），
 *     只保留成员合法、不依赖 proxy-providers 的 select / url-test / fallback / load-balance 组；
 *     订阅没有分组（或没有可用的手动选择组）时退回 AUTO（自动挑最快）+ PROXY（手动选择）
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

    /** sing-box 生成器与单测共用；只读 */
    val INFO_NODE_KEYWORDS_FOR_TESTS: List<String> = INFO_NODE_KEYWORDS

    private fun isInfoNode(name: String): Boolean {
        val low = name.lowercase()
        return INFO_NODE_KEYWORDS.any { low.contains(it) }
    }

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

    private const val GROUP_AUTO = "AUTO"
    private const val GROUP_MAIN = "PROXY"
    private val GROUP_TYPES = setOf("select", "url-test", "fallback", "load-balance")
    private val BUILTIN_TARGETS = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS")

    /**
     * 不依赖 Geo 数据的国内直连兜底规则。
     *
     * 真机上 GeoSite.dat / geoip.metadb 预取失败时（弱网、镜像不可达），如果只写 GEOSITE,cn，
     * 国内流量会全部落到 MATCH 走代理，表现为「国内 App 发不出消息、一直转圈」。
     * 这里把最常见的国内域名后缀与内网网段写死，保证即使 Geo 缺失国内也能直连。
     */
    private val PRIVATE_CIDRS = listOf(
        "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8",
        "169.254.0.0/16", "100.64.0.0/10", "224.0.0.0/4", "255.255.255.255/32",
    )
    private val CN_DOMAIN_SUFFIXES = listOf(
        "qq.com", "weixin.com", "weixinbridge.com", "servicewechat.com", "wechat.com",
        "tencent.com", "tencent-cloud.net", "gtimg.cn", "gtimg.com", "qpic.cn", "qlogo.cn",
        "tenpay.com", "qcloud.com", "myqcloud.com",
        "baidu.com", "bdstatic.com", "bdimg.com", "baidustatic.com",
        "taobao.com", "tmall.com", "alipay.com", "alipayobjects.com", "aliyun.com",
        "alicdn.com", "aliyuncs.com", "amap.com", "autonavi.com",
        "jd.com", "360buyimg.com", "pinduoduo.com", "yangkeduo.com",
        "bytedance.com", "byteimg.com", "douyin.com", "douyinpic.com", "douyinvod.com",
        "snssdk.com", "ixigua.com", "toutiao.com", "feishu.cn",
        "163.com", "126.com", "126.net", "127.net", "netease.com",
        "bilibili.com", "hdslb.com", "bilivideo.com", "zhihu.com", "zhimg.com",
        "weibo.com", "weibo.cn", "sina.com.cn", "sinaimg.cn", "sohu.com",
        "iqiyi.com", "youku.com", "meituan.com", "meituan.net", "dianping.com",
        "didiglobal.com", "xiaojukeji.com", "xiaohongshu.com", "xhscdn.com",
        "kuaishou.com", "gifshow.com", "xiaomi.com", "mi.com", "miui.com",
        "huawei.com", "hicloud.com", "honor.com", "oppo.com", "vivo.com", "realme.com",
        "alibaba.com", "1688.com", "cainiao.com", "ele.me", "mgtv.com", "le.com",
    )

    /** sing-box 生成器与单测共用；只读 */
    val CN_DOMAINS: List<String> = CN_DOMAIN_SUFFIXES

    private data class KeptGroup(val name: String, val type: String, val map: Map<String, Any?>)

    /**
     * 识别并保留订阅里的策略组（策略组 = Clash 的 proxy-groups）。
     * 只保留能安全落地的组：类型受支持、不引用 proxy-providers（use）、成员都是本次保留的节点/内置目标/其它保留组；
     * 成员被全部过滤掉的组整体丢弃，并迭代到稳定（组引用组的情况）。
     */
    @Suppress("UNCHECKED_CAST")
    private fun keepProxyGroups(raw: Any?, nodeNames: List<String>, testUrl: String): List<KeptGroup> {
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
            val valid = HashSet<String>().apply {
                addAll(nodeNames); addAll(BUILTIN_TARGETS); addAll(kept.keys)
            }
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

        val validAll = HashSet<String>().apply {
            addAll(nodeNames); addAll(BUILTIN_TARGETS); addAll(kept.keys)
        }
        return kept.map { (name, m) ->
            val type = (m["type"] as? String)!!.trim().lowercase()
            val out = LinkedHashMap<String, Any?>(m)
            out["name"] = name
            out["type"] = type
            out["proxies"] = membersOf(name, m, validAll)
            if (type == "url-test" || type == "fallback") {
                if ((out["url"] as? String).isNullOrBlank()) out["url"] = testUrl.ifBlank { HEALTH_CHECK_URL }
                if (out["interval"] == null) out["interval"] = 300
            }
            KeptGroup(name, type, out)
        }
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
        // ---------- 3.1 策略组：保留订阅分组，缺失时退回 AUTO + PROXY ----------
        val keptGroups = keepProxyGroups(root["proxy-groups"], nodeNames, testUrl)
        val entryGroup = keptGroups.firstOrNull { it.type == "select" }?.name ?: GROUP_MAIN
        // 订阅已经自带自动选择组（url-test / fallback）时不再追加内置 AUTO，
        // 否则策略组列表里会出现两个「自动选择」，且入口组里的「自动选择」与 AUTO 出口不一致。
        val autoGroupName = keptGroups.firstOrNull { it.type == "url-test" || it.type == "fallback" }?.name
        val finalGroups = mutableListOf<Map<String, Any?>>()
        finalGroups += keptGroups.map { it.map }
        var builtinAuto: String? = null
        if (autoGroupName == null) {
            builtinAuto = if (keptGroups.any { it.name == GROUP_AUTO }) "KITE-AUTO" else GROUP_AUTO
            finalGroups += linkedMapOf<String, Any?>(
                "name" to builtinAuto,
                "type" to "url-test",
                "url" to testUrl.ifBlank { HEALTH_CHECK_URL },
                "interval" to 300,
                "tolerance" to 50,
                "proxies" to nodeNames,
            )
        }
        if (keptGroups.none { it.type == "select" }) {
            finalGroups += linkedMapOf<String, Any?>(
                "name" to GROUP_MAIN,
                "type" to "select",
                "proxies" to (listOfNotNull(autoGroupName ?: builtinAuto) + nodeNames),
            )
        }
        val groupOrder = listOf(entryGroup) + finalGroups.map { it["name"] as String }.filter { it != entryGroup }
        if (keptGroups.isNotEmpty()) {
            FileLogger.i("cfg", "识别到 ${keptGroups.size} 个策略组：${keptGroups.joinToString("、") { "${it.name}(${it.type})" }}，入口组 $entryGroup")
        } else {
            FileLogger.i("cfg", "订阅没有可用的策略组，使用内置 AUTO + PROXY")
        }

        // 规则：国内直连 + 其余走入口组。
        //
        // 1) 不依赖 Geo 的兜底直连规则永远在最前（内网网段 + .cn + 常见国内域名），
        //    Geo 数据缺失时也不会把国内流量全部甩给代理。
        // 2) GEOIP,cn 只以 no-resolve 形式出现：fake-ip 模式下域名连接不会触发解析，
        //    避免 doh.pub 把 Google 域名解析到国内 CDN IP 而被误判直连；
        //    但 App 自己用 HTTPDNS / 硬编码 IP 直连国内服务器（微信等）时能正确命中直连。
        val rules = mutableListOf<String>()
        if (hasGeoIp) rules.add("GEOIP,private,DIRECT,no-resolve")
        for (cidr in PRIVATE_CIDRS) rules.add("IP-CIDR,$cidr,DIRECT,no-resolve")
        if (hasGeoSite) rules.add("GEOSITE,private,DIRECT")
        rules.add("DOMAIN-SUFFIX,cn,DIRECT")
        for (suffix in CN_DOMAIN_SUFFIXES) rules.add("DOMAIN-SUFFIX,$suffix,DIRECT")
        if (hasGeoSite) rules.add("GEOSITE,cn,DIRECT")
        if (hasGeoIp) rules.add("GEOIP,cn,DIRECT,no-resolve")
        rules.add("MATCH,$entryGroup")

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
            "proxy-groups" to finalGroups,
            "rules" to rules,
        )

        val out = File(dir, "config.yaml")
        out.writeText(dump(config))
        // 仅本地文件：供「导出日志」时读取实时连接表（不含在导出内容里）
        File(dir, "api.json").writeText("""{"port":$port,"secret":"$secret"}""")
        // 供 UI 稳定排序：入口组、策略组顺序、节点顺序（mihomo /proxies 返回的 JSON 对象顺序是随机的）
        val layout = JSONObject().apply {
            put("entry", entryGroup)
            put("groups", JSONArray(groupOrder))
            put("nodes", JSONArray(nodeNames))
            put("kernel", "mihomo")
        }
        File(dir, "groups.json").writeText(layout.toString())
        FileLogger.i("cfg", "配置已生成：规则 ${rules.size} 条，TUN stack=$selectedStack，DNS=$dnsMode(fake-ip=$fakeIp)，入口组 $entryGroup（共 ${finalGroups.size} 个策略组）")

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
