package com.kite.proxy.core

import com.kite.proxy.util.FileLogger
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.File
import java.security.SecureRandom

/**
 * 把用户配置源（Clash YAML）合并成内核真正运行的 runtime/config.yaml。
 *
 * 合并策略：
 *  - 保留用户的 proxies / proxy-groups / rules / rule-providers / proxy-providers
 *  - 覆写 tun / dns / 控制面 / 模式 / 日志等"客户端必须掌控"的键
 *  - 注入本次连接的 TUN fd（tun.file-descriptor）
 */
object ConfigBuilder {
    /**
     * 删除内核的选择缓存（cache.db / cache.db-shm / cache.db-wal）。
     * 只删选择缓存，不动 Geo 数据和规则集缓存——那两样下载要 13MB。
     */
    private fun clearSelectionCache(homeDir: String) {
        val dir = File(homeDir)
        for (name in listOf("cache.db", "cache.db-shm", "cache.db-wal")) {
            val f = File(dir, name)
            try {
                if (f.exists() && f.delete()) {
                    FileLogger.i("cfg", "已清除选择缓存 $name")
                }
            } catch (t: Throwable) {
                FileLogger.w("cfg", "清除 $name 失败：${t.message}")
            }
        }
    }

    /**
     * 真实可用的代理协议。其余（http / socks5 / wireguard 伪装 / unsupported 等）一律剔除。
     */
    private val REAL_PROXY_TYPES = setOf(
        "ss", "ssr", "vmess", "vless", "trojan", "snell", "hysteria", "hysteria2",
        "tuic", "wireguard", "ssh", "anytls", "mieru", "juicity", "h3",
    )

    /** 节点名里的可疑关键词：命中即视为伪节点（机场的续费提示/流量提示等）。 */
    private val FAKE_NAME_KEYWORDS = listOf(
        "续费", "官网", "官方", "流量", "到期", "群组", "邀请", "订阅", "充值",
        "客服", "防失联", "教程", "使用说明", "剩余", "重置", "网址", "面板",
        "expire", "renew", "traffic", "subscribe", "invite", "telegram", "过期",
    )

    /** 单个节点是否是伪节点。 */
    private fun isFakeProxy(name: String, type: String): Boolean {
        if (type.lowercase() !in REAL_PROXY_TYPES) return true
        val t = name.trim()
        if (t.startsWith("http://") || t.startsWith("https://") ||
            t.contains("：https://") || t.contains(":https://") ||
            t.contains("：http://") || t.contains(":http://")
        ) return true
        val low = name.lowercase()
        return FAKE_NAME_KEYWORDS.any { low.contains(it.lowercase()) }
    }

    data class RuntimeConfig(
        val configPath: String,
        val port: Int,
        val secret: String,
        val homeDir: String,
    )

    @Suppress("UNCHECKED_CAST")
    fun build(sourceYaml: String, fd: Int, homeDir: String, ipv6: Boolean = false): RuntimeConfig {
        val loader = Yaml(SafeConstructor(LoaderOptions()))
        val root = loader.load<Any?>(sourceYaml) as? MutableMap<String, Any?>
            ?: throw IllegalArgumentException("配置不是有效的 YAML 映射（顶层需要是 key: value）")
        if (root["proxies"] == null && root["proxy-providers"] == null) {
            throw IllegalArgumentException("配置里没有 proxies 段，无法作为 Clash 配置使用")
        }

        val port = (20000..29999).random()
        val secret = randomHex(16)

        // ---------- 覆写：客户端必须掌控的键 ----------
        root["mixed-port"] = 0
        root["allow-lan"] = false
        root["bind-address"] = "127.0.0.1"
        root["external-controller"] = "127.0.0.1:$port"
        root["secret"] = secret
        root["mode"] = "rule"
        // log-level 保留订阅原值（订阅常写 debug，排错时能看出内核到底在连什么）
        if (root["log-level"] == null) root["log-level"] = "info"
        root["ipv6"] = ipv6
        root["unified-delay"] = true
        root["tcp-concurrent"] = true
        root["find-process-mode"] = "off"
        root["profile"] = linkedMapOf(
            "store-selected" to true,
            "store-fake-ip" to true,
        )

        // ---------- 清掉历史选择缓存 ----------
        // profile.store-selected=true 会把分组选择写进 cache.db。
        // 如果上一次连接时选中的是"续费入口"这类伪节点，
        // 即使本轮配置已把它剔除，内核启动时仍会尝试恢复那个选择 → 出口依旧是死节点。
        // 这里在生成配置前删掉缓存，让所有组回到"第一个成员"，即自动选择组。
        clearSelectionCache(homeDir)

        // TUN：fd 由 VpnService.establish() 拿到后注入，路由由 Android 层管
        // stack 用 mixed：TCP 走 system 栈、UDP 走 gVisor。纯 system 栈在 Android
        // 上 UDP（QUIC / DNS / Hysteria2 类流量）回包不稳，是"已连接但国外站
        // 打不开"的常见原因；mixed 是 FlClash 等成熟客户端的默认选择。
        // 注意：mixed/gvisor 需要内核以 -tags with_gvisor 编译（见 CI workflow），
        // 没带这个 tag 时内核会直接报错起不来，所以两处必须一起改。
        val tun = linkedMapOf<String, Any?>(
            "enable" to true,
            "stack" to "mixed",
            "auto-route" to false,
            "auto-detect-interface" to false,
            "dns-hijack" to listOf("any:53", "tcp://any:53"),
            "file-descriptor" to fd,
            "mtu" to 9000,
            "inet4-address" to listOf("172.19.0.1/30"),
            // 与 VpnService.Builder 的 IPv6 地址/路由对应，捕获 v6 防绕行泄漏
            "inet6-address" to listOf("fdfe:dcba:9876::1/126"),
        )
        root["tun"] = tun

        // ---------- DNS：保留订阅原配置，只补客户端必需的键 ----------
        // v0.1.11 之前这里无条件覆盖整个 dns 段，是"国外站点打不开"的真正根因：
        // 机场订阅的 dns 段往往带 nameserver-policy（geosite:cn 走国内 DNS、其余走
        // 1.1.1.1 等国外 DNS）、respect-rules、fake-ip-filter-mode 等分流关键项。
        // 整段覆盖成固定的 doh.pub/alidns 后，国外域名被国内 DNS 解析成污染 IP，
        // 规则匹配不到正确结果 —— 表现为"国内能开、国外打不开"，而别的客户端正常。
        ensureDns(root, ipv6)

        // ---------- 嗅探：IP 直连时也能按域名分流 ----------
        // fake-ip 模式下大部分连接带域名；但 App 用 IP 直连 / DoH 时只有 IP，
        // 没有 sniffer 就只能靠 GEOIP/MATCH，国外流量容易落错组。只补缺失项，
        // override-destination=false 保证不改写目标地址（避免证书/重定向问题）。
        if (root["sniffer"] == null) {
            root["sniffer"] = linkedMapOf(
                "enable" to true,
                "override-destination" to false,
                "sniff" to linkedMapOf(
                    "TLS" to linkedMapOf("ports" to listOf(443, 8443)),
                    "HTTP" to linkedMapOf("ports" to listOf(80, "8080-8880")),
                    "QUIC" to linkedMapOf("ports" to listOf(443, 8443)),
                ),
                "skip-domain" to listOf("+.push.apple.com"),
            )
        }

        // ---------- 清洗订阅：剔除"续费/官网"之类的伪节点 ----------
        // 不做这一步的话，自动选择组会选中机场面板的假节点，
        // 健康检查全部超时（alive:false），表现为"连上了但国外站点全打不开"。
        val realNodes = mutableListOf<String>()
        val proxiesRaw = root["proxies"] as? List<*>
        if (proxiesRaw != null) {
            val fake: MutableSet<String> = LinkedHashSet()
            val kept = mutableListOf<Any?>()
            var hopStripped = 0
            for (p in proxiesRaw) {
                val pm = p as? Map<*, *> ?: continue
                val name = pm["name"] as? String ?: ""
                val type = (pm["type"] as? String ?: "").trim()
                if (isFakeProxy(name, type)) {
                    fake += name
                } else {
                    // ---------- 去掉端口跳跃（v0.1.13 关键修复） ----------
                    // 真机 core.log 里同一 IP 反复出现不同端口
                    // （165.227.53.172:32062 → 32594，167.71.151.150:32806 → 32808 → 32179），
                    // 这是 hysteria2 的 ports 端口跳跃：内核在 23000-33000 范围里随机试端口，
                    // 全部超时后 "Exiting hop loop"，节点全判死 → 国外站点打不开。
                    // 而 ports 是 mihomo 独有扩展，v2rayNG / Shadowrocket 等客户端不认它、
                    // 只用 port 单端口，所以"别的软件正常、这个 App 不行"。
                    // 这里删掉 ports，强制内核只拨订阅里的 port。
                    val mutable = p as? MutableMap<String, Any?>
                    if (mutable != null && mutable.remove("ports") != null) {
                        hopStripped++
                    }
                    kept += p
                    realNodes += name
                }
            }
            if (fake.isNotEmpty()) {
                FileLogger.w("cfg", "剔除伪节点 ${fake.size} 个：${fake.take(6).joinToString("、")}")
                root["proxies"] = kept
            }
            if (hopStripped > 0) {
                FileLogger.i("cfg", "已关闭 $hopStripped 个节点的端口跳跃（ports），改用单端口 port 直连")
            }
        }

        // 清掉代理组/代理提供器里指向伪节点的引用
        // 注意：组里的 proxies 列表可能合法地引用"其它组"（如 ♻️ 自动选择）、
        // 以及内置目标（DIRECT / REJECT）。这些必须保留，只删真正指向伪节点的。
        val groupsRaw = root["proxy-groups"] as? List<*>
        if (groupsRaw != null && realNodes.isNotEmpty()) {
            val builtinTargets = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "GLOBAL", "COMPATIBLE")
            val groupNames = groupsRaw.mapNotNull { (it as? Map<*, *>)?.get("name") as? String }.toSet()
            val valid = realNodes.toSet() + groupNames + builtinTargets
            val cleanedGroups = groupsRaw.map { g ->
                val gm = g as? MutableMap<String, Any?> ?: return@map g
                val list = gm["proxies"] as? List<*> ?: return@map g
                val cleaned = list.filter { it !is String || it in valid }
                if (cleaned.size != list.size) {
                    gm["proxies"] = cleaned
                    FileLogger.w(
                        "cfg",
                        "组「${gm["name"]}」剔除无效引用 ${list.size - cleaned.size} 个"
                    )
                }
                gm
            }
            // 自动测速/故障转移组若被清空，补回全部真实节点
            val fixed = cleanedGroups.map { g ->
                val gm = g as? MutableMap<String, Any?> ?: return@map g
                val type = (gm["type"] as? String ?: "").lowercase()
                if (type == "url-test" || type == "fallback") {
                    val list = gm["proxies"] as? List<*>
                    if (list.isNullOrEmpty()) {
                        gm["proxies"] = realNodes
                        FileLogger.w("cfg", "组「${gm["name"]}」候选为空，已回填 ${realNodes.size} 个节点")
                    }
                }
                gm
            }
            root["proxy-groups"] = fixed
        }

        // ---------- 健康检查 URL：保留订阅原值 ----------
        // 重要：健康检查请求是通过代理节点发出去的（不是国内直连），
        // 因此订阅里的 http://www.gstatic.com/generate_204 才是正确选择——
        // 海外代理访问它稳定返回 204；改成 baidu 反而会因海外 IP 访问百度 80 端口超时
        // 导致所有节点被误判 alive:false。除非订阅没写 url，才补默认值。
        ensureHealthCheckUrl(root)

        // 没写 rules 时补一条兜底，否则内核无法分流
        val rules = root["rules"] as? List<*>
        if (rules.isNullOrEmpty()) {
            val groups = root["proxy-groups"] as? List<*>
            val firstGroupName = (groups?.firstOrNull() as? Map<*, *>)?.get("name") as? String
            root["rules"] = listOf("MATCH,${firstGroupName ?: "DIRECT"}")
        }

        // ---------- 组名对齐：rules 里引用的组必须真实存在 ----------
        // 机场订阅常见"规则引用了订阅里没有的组名"（例如规则写 🐟 漏网之鱼，
        // 但 proxy-groups 里只有 自动选择）。mihomo 遇到不存在的组会跳过该规则，
        // 流量就落到 DIRECT —— 表现为"连上了但国外站点全打不开"。
        ensureRuleGroupsExist(root, realNodes)

        // ---------- select 组默认选中项修正（v0.1.11 关键修复） ----------
        // mihomo 的 select 组启动时默认选中"成员列表里的第一个"（不是订阅作者期望的那个）。
        // 机场订阅里 select 组的第一个成员常常是：
        //   a) 伪节点（续费入口/剩余流量…）——虽然上面已剔除，但剔除后第一个成员
        //      变成某个具体节点，而这个节点可能正好是不通的那台；
        //   b) DIRECT（全球直连组）——国外流量全部直连，表现为"连上了但国外站点打不开"；
        //   c) 一个名字像组、实际是叶子节点的项。
        // 结果：内核起来后 select.now 落到死节点或 DIRECT，规则再正确也没用。
        //
        // 修复：把"自动选择组"（url-test / fallback）插到 select 成员列表最前面，
        // 这样默认 now 就是自动测速组，由它挑最快的活节点。
        // 必须放在 ensureRuleGroupsExist 之后——它新建的 select 组也要一起修正。
        preferAutoGroupFirst(root, realNodes)

        // Geo 数据下载源：默认的 github.com 在国内基本连不上，统一指向 jsDelivr 镜像
        root["geox-url"] = AssetPrefetcher.GEOX_URL

        // ---------- 落盘（保留上一份可用配置） ----------
        val dir = File(homeDir).apply { mkdirs() }

        // 提前把 Geo 数据与规则集下载到 home 目录，避免内核启动时同步联网卡住（详见 AssetPrefetcher）
        AssetPrefetcher.prepare(root, dir)

        val out = File(dir, "config.yaml")
        val bak = File(dir, "config.yaml.bak")
        if (out.exists()) {
            try {
                bak.delete()
                out.copyTo(bak)
            } catch (_: Throwable) {
            }
        }
        out.writeText(dump(root))

        return RuntimeConfig(
            configPath = out.absolutePath,
            port = port,
            secret = secret,
            homeDir = dir.absolutePath,
        )
    }

    /**
     * 保证 rules 里引用的每个代理组都真实存在。
     *
     * 规则格式：
     *   MATCH,组名                          → 2 段，组名在 parts[1]
     *   DOMAIN-SUFFIX,xxx,组名,no-resolve    → 4 段，组名在 parts[2]，末尾是规则选项
     *   GEOIP,CN,组名,no-resolve             → 4 段，组名在 parts[2]，末尾是规则选项
     *
     * 必须从后往前跳过 no-resolve 这类规则选项，否则会把「no-resolve」误当成组名
     * 创建出一个假组（v0.1.9 就是这么污染了 33 个节点的配置）。
     */
    @Suppress("UNCHECKED_CAST")
    private fun ensureRuleGroupsExist(root: MutableMap<String, Any?>, realNodes: List<String>) {
        val rules = root["rules"] as? List<*> ?: return
        val groups = root["proxy-groups"] as? List<*> ?: return
        val existing = groups.mapNotNull { (it as? Map<*, *>)?.get("name") as? String }.toMutableSet()
        val builtin = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "GLOBAL", "COMPATIBLE")
        val ruleOptions = setOf("no-resolve", "no-resolve-ipv6")

        val referenced: MutableSet<String> = LinkedHashSet()
        for (r in rules) {
            val line = r as? String ?: continue
            val parts = line.split(",")
            if (parts.size < 2) continue
            // 从后往前找第一个"不是规则选项"的字段，即为目标组名
            val target = parts.asReversed().firstOrNull { it.trim().lowercase() !in ruleOptions }?.trim()
                ?: continue
            if (target.isEmpty() || target in builtin) continue
            referenced.add(target)
        }

        val missing = referenced.filterNot { it in existing }
        if (missing.isEmpty()) return

        // 缺失的组：建一个 select 组，成员是全部真实节点（没有真实节点就退回 DIRECT）
        val fallback = realNodes.ifEmpty { listOf("DIRECT") }
        val newGroups = groups.toMutableList()
        for (name in missing) {
            newGroups.add(
                linkedMapOf<String, Any?>(
                    "name" to name,
                    "type" to "select",
                    "proxies" to fallback,
                )
            )
            FileLogger.w("cfg", "规则引用了不存在的组「$name」，已自动创建并填入 ${fallback.size} 个节点")
        }
        root["proxy-groups"] = newGroups
    }

    /**
     * 保证 DNS 配置可用，但**绝不覆盖订阅已有的分流关键项**。
     *
     * 客户端必须掌控的只有：
     *   - enable=true（否则 TUN 里没有 DNS）
     *   - listen（内核 DNS 监听地址，需要能收到 TUN 劫持来的请求）
     *
     * 订阅自己写的 nameserver / nameserver-policy / respect-rules /
     * fake-ip-filter / default-nameserver / direct-nameserver 等一律原样保留——
     * 这些是机场针对"国内直连、国外走代理"精心配好的分流规则，覆盖掉就会
     * 出现"连上了但国外站点打不开"。
     */
    @Suppress("UNCHECKED_CAST")
    private fun ensureDns(root: MutableMap<String, Any?>, ipv6: Boolean) {
        val dns = root["dns"] as? MutableMap<String, Any?>
        if (dns == null) {
            // 订阅完全没写 dns 段：给一份最小可用配置（fake-ip + 国内加密 DNS）
            root["dns"] = linkedMapOf(
                "enable" to true,
                "listen" to "0.0.0.0:1053",
                "ipv6" to ipv6,
                "enhanced-mode" to "fake-ip",
                "fake-ip-range" to "198.18.0.1/16",
                "default-nameserver" to listOf("223.5.5.5", "119.29.29.29"),
                "nameserver" to listOf("https://doh.pub/dns-query", "https://dns.alidns.com/dns-query"),
            )
            FileLogger.i("cfg", "订阅无 dns 段，已注入最小 DNS 配置")
            return
        }

        // 订阅有 dns 段：只补缺失的必需键，其余原样保留
        val kept = mutableListOf<String>()
        val added = mutableListOf<String>()

        if (dns["enable"] != true) {
            dns["enable"] = true
            added += "enable"
        }
        // listen 必须能收到 TUN 劫持的 DNS 请求；订阅常写 127.0.0.1:1053，
        // 在 TUN 场景下要改成 0.0.0.0 才能收到来自 TUN 网段的查询。
        val listen = dns["listen"] as? String
        if (listen.isNullOrBlank()) {
            dns["listen"] = "0.0.0.0:1053"
            added += "listen"
        } else if (listen.startsWith("127.0.0.1")) {
            dns["listen"] = listen.replace("127.0.0.1", "0.0.0.0")
            added += "listen(127.0.0.1→0.0.0.0)"
        }
        // TUN 场景强制 fake-ip：订阅若写 redir-host，App 拿到真实 IP 后
        // 域名规则全部失效、只能靠 GEOIP/MATCH，国外流量落错组打不开。
        // 成熟客户端（FlClash/CMFA）在 TUN 下都覆写为 fake-ip，这里照做，
        // 并把订阅原值记进日志方便排查。
        val origMode = dns["enhanced-mode"]
        if (origMode != "fake-ip") {
            dns["enhanced-mode"] = "fake-ip"
            added += "enhanced-mode($origMode→fake-ip)"
        }
        if (dns["fake-ip-range"] == null) {
            dns["fake-ip-range"] = "198.18.0.1/16"
            added += "fake-ip-range"
        }
        if (dns["fake-ip-filter"] == null) {
            dns["fake-ip-filter"] = listOf(
                "*.lan", "*.local", "*.localhost", "+.push.apple.com",
                "time.*.com", "ntp.*.com", "*.ntp.org",
            )
            added += "fake-ip-filter"
        }
        // respect-rules=true 时 DNS 查询本身也要走规则分流，国外 DoH
        // nameserver 会先经代理组出去，组里首节点不通时 DNS 全挂，
        // 表现为所有国外站打不开。关掉它，DNS 直连解析、流量再分流。
        if (dns["respect-rules"] == true) {
            dns["respect-rules"] = false
            added += "respect-rules(true→false)"
        }
        if (dns["ipv6"] != false) {
            dns["ipv6"] = false
            added += "ipv6(false)"
        }
        FileLogger.i("cfg", "DNS nameserver=${dns["nameserver"]} proxy-server-nameserver=${dns["proxy-server-nameserver"]}")
        // 记录保留了哪些关键分流项，方便排查
        for (key in listOf(
            "nameserver-policy", "respect-rules", "nameserver",
            "direct-nameserver", "proxy-server-nameserver", "fake-ip-filter",
            "fake-ip-filter-mode", "default-nameserver", "use-hosts",
        )) {
            if (dns[key] != null) kept += key
        }
        FileLogger.i(
            "cfg",
            "DNS：保留订阅原配置[${kept.joinToString(",")}]" +
                if (added.isEmpty()) "" else "，仅补充[${added.joinToString(",")}]"
        )
    }

    /**
     * 让 select 组的默认选中项落到"自动选择组"上。
     *
     * mihomo 的 select 组在配置加载时选中 members[0]。订阅作者通常把想选的组放在
     * 第一位，但机场为了做"落地页"往往塞一个伪节点或者 DIRECT 在第一位。
     * 我们的做法：
     *  1. 找出所有 url-test / fallback 组（自动测速组）；
     *  2. 对每个 select 组，若它本来就有自动组做成员 → 把该自动组挪到列表最前；
     *     若它没有 → 自动把第一个自动组插入最前（前提是该组至少有真实节点候选）；
     *  3. 这样内核启动时 select.now = 自动组，由自动组按健康检查挑最快的活节点。
     *
     * 同时把 select 组里的 DIRECT 从首位挪走——除非该组里根本没有其它候选
     * （例如"全球直连"组本来就只有 DIRECT），否则第一位不该是 DIRECT。
     */
    @Suppress("UNCHECKED_CAST")
    private fun preferAutoGroupFirst(root: MutableMap<String, Any?>, realNodes: List<String>) {
        val groups = root["proxy-groups"] as? List<*> ?: return
        val autoGroupNames = groups
            .mapNotNull { g ->
                val gm = g as? Map<*, *> ?: return@mapNotNull null
                val t = (gm["type"] as? String ?: "").lowercase()
                val n = gm["name"] as? String ?: return@mapNotNull null
                if (t == "url-test" || t == "fallback") n else null
            }
        if (autoGroupNames.isEmpty()) {
            FileLogger.w("cfg", "订阅里没有 url-test/fallback 自动组，无法自动修正 select 默认项")
            return
        }

        for (g in groups) {
            val gm = g as? MutableMap<String, Any?> ?: continue
            val type = (gm["type"] as? String ?: "").lowercase()
            if (type != "select") continue
            val name = gm["name"] as? String ?: continue
            // "全球直连"/"拦截"/"净化"这类语义组不改，尊重订阅作者的意图
            if (isIntentionalDirectGroup(name)) continue
            val list = (gm["proxies"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList()
            if (list.isEmpty()) continue

            val ordered = list.toMutableList()
            val changed = StringBuilder()

            // 1) 已有的自动组 → 提到最前
            val existingAuto = autoGroupNames.filter { it in ordered }
            if (existingAuto.isNotEmpty()) {
                val pick = existingAuto.first()
                ordered.remove(pick)
                ordered.add(0, pick)
                changed.append("自动组「$pick」提到首位")
            } else if (realNodes.isNotEmpty()) {
                // 2) 没有自动组成员 → 插入第一个自动组（该自动组要有真实节点可挑）
                val auto = autoGroupNames.firstOrNull { candidate ->
                    val ag = groups.firstOrNull { (it as? Map<*, *>)?.get("name") == candidate }
                    val gm2 = ag as? Map<*, *>
                    val members = (gm2?.get("proxies") as? List<*>)?.mapNotNull { it as? String } ?: emptyList()
                    members.any { it in realNodes }
                }
                if (auto != null) {
                    ordered.add(0, auto)
                    changed.append("插入自动组「$auto」")
                }
            }

            // 3) DIRECT 不该占首位（除非该组真的只剩 DIRECT）
            if (ordered.size > 1 && ordered.first() == "DIRECT") {
                val idx = ordered.indexOfFirst { it != "DIRECT" }
                if (idx > 0) {
                    val d = ordered.removeAt(idx)
                    ordered.add(0, d)
                    changed.append("「$d」替换首位 DIRECT")
                }
            }

            if (changed.isNotEmpty() && ordered != list) {
                gm["proxies"] = ordered
                FileLogger.i("cfg", "组「$name」默认项调整：$changed")
            }
        }
    }

    /**
     * 这些组是"语义组"：组名叫直连/拦截/净化，成员本来就该是 DIRECT / REJECT。
     * 对它们改默认项没有意义，反而会破坏订阅作者的意图。
     */
    private fun isIntentionalDirectGroup(name: String): Boolean {
        val n = name.lowercase()
        return n.contains("直连") || n.contains("拦截") || n.contains("阻断") ||
            n.contains("净化") || n.contains("广告") || n.contains("reject") ||
            n.contains("direct") || n.contains("block")
    }

    /**
     * url-test / fallback 组若没写 url，补一个标准探测地址。
     * 注意不要覆盖订阅已有的 url：健康检查走代理出站，订阅自带的
     * http://www.gstatic.com/generate_204 是正确的（海外代理访问稳定 204）。
     */
    @Suppress("UNCHECKED_CAST")
    private fun ensureHealthCheckUrl(root: MutableMap<String, Any?>) {
        val groups = root["proxy-groups"] as? List<*> ?: return
        var touched = 0
        for (g in groups) {
            val gm = g as? MutableMap<String, Any?> ?: continue
            val type = (gm["type"] as? String ?: "").lowercase()
            if (type != "url-test" && type != "fallback") continue
            val url = gm["url"] as? String
            if (url.isNullOrBlank()) {
                gm["url"] = "http://www.gstatic.com/generate_204"
                touched++
            }
        }
        if (touched > 0) FileLogger.i("cfg", "已为 $touched 个代理组补默认健康检查 URL")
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
