package com.kite.proxy.parser

import android.util.Base64
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.Yaml
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * 订阅内容嗅探与解析（§5.5）。
 * 统一把 Clash YAML / base64 URI 列表 / 单条 URI 转成 Clash YAML 原文。
 */
object SubscriptionParser {
    enum class Kind { CLASH_YAML, URI_LIST, URL, UNKNOWN }

    private val URI_SCHEMES = listOf(
        "vless://", "vmess://", "trojan://", "ss://", "ssr://",
        "hysteria2://", "hy2://", "hysteria://", "tuic://", "anytls://",
        "socks5://", "http://", "https://",
    )

    private fun isProxyUri(line: String): Boolean {
        val l = line.trim().lowercase(Locale.US)
        return URI_SCHEMES.any { l.startsWith(it) } &&
            !l.startsWith("http://") && !l.startsWith("https://")
    }

    fun sniff(raw: String): Kind {
        val text = raw.trim()
        if (text.isEmpty()) return Kind.UNKNOWN
        if (text.contains("proxies:") || text.contains("proxy-groups:")) return Kind.CLASH_YAML
        if (isProxyUri(text) || text.lines().any { isProxyUri(it) }) return Kind.URI_LIST
        if (text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)) {
            return Kind.URL
        }
        // base64 包裹的 YAML 或 URI 列表
        val decoded = runCatching {
            String(Base64.decode(text, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull() ?: return Kind.UNKNOWN
        return when (sniff(decoded)) {
            Kind.CLASH_YAML, Kind.URI_LIST -> sniff(decoded)
            else -> Kind.UNKNOWN
        }
    }

    /** 把任意支持的订阅内容转成 Clash YAML 原文；URL 由调用方先拉取。 */
    fun toYaml(raw: String): String {
        val text = raw.trim()
        if (text.contains("proxies:")) return text
        var decoded = text
        if (!isProxyUri(text) && text.lines().none { isProxyUri(it) }) {
            decoded = runCatching {
                String(Base64.decode(text, Base64.DEFAULT), Charsets.UTF_8)
            }.getOrDefault(text)
        }
        if (decoded.contains("proxies:")) return decoded
        val proxies = decoded.lines()
            .map { it.trim() }
            .filter { isProxyUri(it) }
            .mapNotNull { uriToProxy(it) }
        require(proxies.isNotEmpty()) { "无法识别订阅内容：既不是 Clash YAML，也不是有效的节点 URI 列表" }
        val opts = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            width = 4096
            indent = 2
        }
        return Yaml(opts).dump(mapOf("proxies" to proxies))
    }

    fun nodeCount(yaml: String): Int {
        val root = runCatching {
            Yaml().load<Any?>(yaml) as? Map<*, *>
        }.getOrNull() ?: return 0
        return (root["proxies"] as? List<*>)?.size ?: 0
    }

    private fun query(uri: URI): Map<String, String> {
        val q = uri.rawQuery ?: return emptyMap()
        val out = HashMap<String, String>()
        for (part in q.split("&")) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            if (idx < 0) out[part] = ""
            else out[part.substring(0, idx)] = runCatching {
                URLDecoder.decode(part.substring(idx + 1), "UTF-8")
            }.getOrDefault(part.substring(idx + 1))
        }
        return out
    }

    private fun b64(s: String): String = runCatching {
        val padded = s.replace('-', '+').replace('_', '/')
        val out = Base64.decode(padded, Base64.URL_SAFE or Base64.NO_WRAP)
        String(out, Charsets.UTF_8)
    }.getOrDefault(s)

    /** 单条节点 URI → mihomo proxy Map；不支持的协议返回 null。 */
    fun uriToProxy(raw: String): Map<String, Any?>? {
        val line = raw.trim()
        val scheme = line.substringBefore("://").lowercase(Locale.US)
        return when (scheme) {
            "vless" -> parseVless(line)
            "vmess" -> parseVmess(line)
            "trojan" -> parseTrojan(line)
            "ss" -> parseSs(line)
            "hysteria2", "hy2" -> parseHysteria2(line)
            "tuic" -> parseTuic(line)
            "anytls" -> parseAnyTls(line)
            else -> null
        }
    }

    private fun common(name: String?, type: String): MutableMap<String, Any?> = linkedMapOf(
        "name" to (name?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?: "节点-$type"),
        "type" to type,
        "udp" to true,
    )

    private fun parseVless(line: String): Map<String, Any?>? {
        val u = runCatching { URI(line) }.getOrNull() ?: return null
        val q = query(u)
        val m = common(u.fragment, "vless")
        m["uuid"] = u.userInfo.substringBefore(':')
        m["server"] = u.host ?: return null
        m["port"] = u.port
        q["flow"]?.let { m["flow"] = it }
        q["encryption"]?.let { m["encryption"] = it }
        q["sni"]?.let { m["servername"] = it }
        q["type"]?.let { m["network"] = it }
        if (q["security"] == "tls" || q["security"] == "reality") m["tls"] = true
        if (q["security"] == "reality") {
            m["reality-opts"] = linkedMapOf(
                "public-key" to (q["pbk"] ?: ""),
                "short-id" to (q["sid"] ?: ""),
            )
            q["fp"]?.let { m["client-fingerprint"] = it }
        }
        if (m["network"] == "ws") {
            m["ws-opts"] = linkedMapOf(
                "path" to (q["path"] ?: "/"),
                "headers" to linkedMapOf("Host" to (q["host"] ?: "")),
            )
        }
        return m
    }

    private fun parseVmess(line: String): Map<String, Any?>? {
        val u = runCatching { URI(line) }.getOrNull() ?: return null
        val q = query(u)
        val m = common(u.fragment, "vmess")
        m["uuid"] = u.userInfo.substringBefore(':')
        m["server"] = u.host ?: return null
        m["port"] = u.port
        m["alterId"] = q["aid"]?.toIntOrNull() ?: 0
        m["cipher"] = q["encryption"] ?: "auto"
        q["sni"]?.let { m["servername"] = it }
        q["type"]?.let { m["network"] = it }
        if (q["security"] == "tls") m["tls"] = true
        if (m["network"] == "ws") {
            m["ws-opts"] = linkedMapOf(
                "path" to (q["path"] ?: "/"),
                "headers" to linkedMapOf("Host" to (q["host"] ?: "")),
            )
        }
        return m
    }

    private fun parseTrojan(line: String): Map<String, Any?>? {
        val u = runCatching { URI(line) }.getOrNull() ?: return null
        val q = query(u)
        val m = common(u.fragment, "trojan")
        m["password"] = u.userInfo.substringBefore(':')
        m["server"] = u.host ?: return null
        m["port"] = u.port
        m["sni"] = q["sni"] ?: u.host
        q["type"]?.let { m["network"] = it }
        if (q["allowInsecure"] == "1") m["skip-cert-verify"] = true
        if (m["network"] == "ws") {
            m["ws-opts"] = linkedMapOf(
                "path" to (q["path"] ?: "/"),
                "headers" to linkedMapOf("Host" to (q["host"] ?: "")),
            )
        }
        return m
    }

    private fun parseSs(line: String): Map<String, Any?>? {
        val u = runCatching { URI(line) }.getOrNull() ?: return null
        val m = common(u.fragment, "ss")
        val cred = u.userInfo
        val decoded = b64(cred)
        val methodPass = if (decoded.contains(':')) decoded else cred
        val idx = methodPass.indexOf(':')
        if (idx < 0) return null
        m["cipher"] = methodPass.substring(0, idx)
        m["password"] = methodPass.substring(idx + 1)
        m["server"] = u.host ?: return null
        m["port"] = u.port
        return m
    }

    private fun parseHysteria2(line: String): Map<String, Any?>? {
        val u = runCatching { URI(line) }.getOrNull() ?: return null
        val q = query(u)
        val m = common(u.fragment, "hysteria2")
        m["password"] = u.userInfo.substringBefore(':')
        m["server"] = u.host ?: return null
        m["port"] = u.port
        q["sni"]?.let { m["sni"] = it }
        if (q["insecure"] == "1") m["skip-cert-verify"] = true
        if (q["obfs"] == "salamander") {
            m["obfs"] = "salamander"
            q["obfs-password"]?.let { m["obfs-password"] = it }
        }
        return m
    }

    private fun parseTuic(line: String): Map<String, Any?>? {
        val u = runCatching { URI(line) }.getOrNull() ?: return null
        val q = query(u)
        val m = common(u.fragment, "tuic")
        val parts = u.userInfo.split(":")
        if (parts.size < 2) return null
        m["uuid"] = parts[0]
        m["password"] = parts[1]
        m["server"] = u.host ?: return null
        m["port"] = u.port
        q["sni"]?.let { m["sni"] = it }
        q["congestion_control"]?.let { m["congestion-control"] = it }
        if (q["alpn"] != null) m["alpn"] = q["alpn"]!!.split(",")
        if (q["insecure"] == "1") m["skip-cert-verify"] = true
        return m
    }

    private fun parseAnyTls(line: String): Map<String, Any?>? {
        val u = runCatching { URI(line) }.getOrNull() ?: return null
        val q = query(u)
        val m = common(u.fragment, "anytls")
        m["password"] = u.userInfo.substringBefore(':')
        m["server"] = u.host ?: return null
        m["port"] = u.port
        q["sni"]?.let { m["sni"] = it }
        q["fp"]?.let { m["client-fingerprint"] = it }
        if (q["insecure"] == "1") m["skip-cert-verify"] = true
        return m
    }
}
