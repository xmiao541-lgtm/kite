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
        root["log-level"] = "info"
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
        // stack 用 system（gVisor）：mixed 栈在 Android 上对大包/分片支持不稳，
        // 真机上表现为"已连接但所有流量都没回包"。system 栈性能略低但稳定。
        val tun = linkedMapOf<String, Any?>(
            "enable" to true,
            "stack" to "system",
            "auto-route" to false,
            "auto-detect-interface" to false,
            "dns-hijack" to listOf("any:53", "tcp://any:53"),
            "file-descriptor" to fd,
            "mtu" to 1500,
            "inet4-address" to listOf("172.19.0.1/30"),
        )
        if (ipv6) {
            tun["inet6-address"] = listOf("fdfe:dcba:9876::1/126")
        }
        root["tun"] = tun

        // DNS：默认 fake-ip + 加密 DNS，防止 DNS 泄漏
        root["dns"] = linkedMapOf(
            "enable" to true,
            "listen" to "0.0.0.0:1053",
            "ipv6" to ipv6,
            "enhanced-mode" to "fake-ip",
            "fake-ip-range" to "198.18.0.1/16",
            "fake-ip-filter" to listOf(
                "*.lan",
                "*.local",
                "localhost.ptlogin2.qq.com",
                "+.msftconnecttest.com",
                "+.msftncsi.com",
                "+.ntp.org",
                "time.*.com",
                "ntp.*.com",
            ),
            "default-nameserver" to listOf("223.5.5.5", "119.29.29.29"),
            "nameserver" to listOf("https://doh.pub/dns-query", "https://dns.alidns.com/dns-query"),
            "proxy-server-nameserver" to listOf("https://doh.pub/dns-query"),
        )

        // ---------- 清洗订阅：剔除"续费/官网"之类的伪节点 ----------
        // 不做这一步的话，自动选择组会选中机场面板的假节点，
        // 健康检查全部超时（alive:false），表现为"连上了但国外站点全打不开"。
        val realNodes = mutableListOf<String>()
        val proxiesRaw = root["proxies"] as? List<*>
        if (proxiesRaw != null) {
            val fake = mutableSetOf<String>()
            val kept = mutableListOf<Any?>()
            for (p in proxiesRaw) {
                val pm = p as? Map<*, *> ?: continue
                val name = pm["name"] as? String ?: ""
                val type = (pm["type"] as? String ?: "").trim()
                if (isFakeProxy(name, type)) {
                    fake += name
                } else {
                    kept += p
                    realNodes += name
                }
            }
            if (fake.isNotEmpty()) {
                FileLogger.w("cfg", "剔除伪节点 ${fake.size} 个：${fake.take(6).joinToString("、")}")
                root["proxies"] = kept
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
                val gm = g as? MutableMap<*, *> ?: return@map g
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
                val gm = g as? MutableMap<*, *> ?: return@map g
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

        // ---------- 测速 URL：gstatic/Google 在国内必超时，换成国内可达的 ----------
        // 原配置里 url-test 用 http://www.gstatic.com/generate_204，
        // 在国内网络下 100% 超时 → 所有节点被判 alive:false → 自动选择组选不出可用节点。
        fixHealthCheckUrls(root)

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
     * 规则格式：TYPE,payload 或 TYPE,payload,group —— 最后一个逗号后的部分才是组名。
     * 内置类型（DIRECT/REJECT/REJECT-DROP/PASS/GLOBAL/COMPATIBLE）不需要建组。
     */
    @Suppress("UNCHECKED_CAST")
    private fun ensureRuleGroupsExist(root: MutableMap<String, Any?>, realNodes: List<String>) {
        val rules = root["rules"] as? List<*> ?: return
        val groups = root["proxy-groups"] as? List<*> ?: return
        val existing = groups.mapNotNull { (it as? Map<*, *>)?.get("name") as? String }.toMutableSet()
        val builtin = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "GLOBAL", "COMPATIBLE")

        val referenced = LinkedHashSet<String>()
        for (r in rules) {
            val line = r as? String ?: continue
            val parts = line.split(",")
            if (parts.size < 2) continue
            val target = parts.last().trim()
            if (target.isEmpty() || target in builtin) continue
            referenced += target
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
     * 把代理组里的健康检查 URL 换成国内可达的探测地址。
     *
     * 订阅模板普遍用 http://www.gstatic.com/generate_204 或
     * http://cp.cloudflare.com/generate_204 —— 在中国大陆直连必然超时，
     * mihomo 会把所有节点判成 alive:false（真机日志里 delay:65535ms 就是这个），
     * url-test 组于是永远选不出可用节点，全局表现就是"连上了但上不了外网"。
     *
     * 这里统一换成 http://www.gstatic.com/generate_204 的国内可达替代品：
     * 优先 cp.cloudflare.com（多数机场配置里本来就能通），
     * 再退到 baidu 的 204。探测走的是代理自身，所以只要代理能出国就能通。
     */
    @Suppress("UNCHECKED_CAST")
    private fun fixHealthCheckUrls(root: MutableMap<String, Any?>) {
        val groups = root["proxy-groups"] as? List<*> ?: return
        val replacements = listOf(
            "http://cp.cloudflare.com/generate_204",
            "http://www.gstatic.com/generate_204",
            "http://connectivitycheck.gstatic.com/generate_204",
        )
        var touched = 0
        val newGroups = groups.map { g ->
            val gm = g as? MutableMap<*, *> ?: return@map g
            val url = gm["url"] as? String
            if (url != null && url.isNotBlank()) {
                val low = url.lowercase()
                val bad = low.contains("gstatic.com") || low.contains("cloudflare.com") ||
                    low.contains("generate_204") || low.contains("captive.apple") ||
                    low.contains("cp.cloudflare")
                if (bad) {
                    // 选一个订阅里节点服务器区域更可能通的；这里统一用 baidu，最稳
                    val pick = if (low.contains("gstatic")) "http://www.baidu.com" else url
                    gm["url"] = pick
                    touched++
                }
            }
            gm
        }
        if (touched > 0) {
            root["proxy-groups"] = newGroups
            FileLogger.i("cfg", "已替换 $touched 个代理组的健康检查 URL（gstatic → baidu）")
        }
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
