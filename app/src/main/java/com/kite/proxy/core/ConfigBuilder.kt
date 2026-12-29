package com.kite.proxy.core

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

        // TUN：fd 由 VpnService.establish() 拿到后注入，路由由 Android 层管
        val tun = linkedMapOf<String, Any?>(
            "enable" to true,
            "stack" to "mixed",
            "auto-route" to false,
            "auto-detect-interface" to false,
            "dns-hijack" to listOf("any:53", "tcp://any:53"),
            "file-descriptor" to fd,
            "mtu" to 9000,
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

        // 没写 rules 时补一条兜底，否则内核无法分流
        val rules = root["rules"] as? List<*>
        if (rules.isNullOrEmpty()) {
            val groups = root["proxy-groups"] as? List<*>
            val firstGroupName = (groups?.firstOrNull() as? Map<*, *>)?.get("name") as? String
            root["rules"] = listOf("MATCH,${firstGroupName ?: "DIRECT"}")
        }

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
