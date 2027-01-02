package com.kite.proxy.core

/**
 * 内核选择器（双内核）：
 *  - mihomo（默认）：Clash 生态最全（ssr / mieru / juicity 等独占协议），配置为 YAML
 *  - sing-box：协议前沿（REALITY/Hysteria2/TUIC/OpenVPN/Snell v5），配置为 JSON
 *
 * auto 模式按订阅节点类型自动选择：哪个内核支持全部节点就用哪个；
 * 双方都支持或都缺时优先 mihomo（生态兼容性最好）。
 */
object KernelSelector {
    const val MIHOMO = "mihomo"
    const val SINGBOX = "singbox"
    const val AUTO = "auto"

    /** sing-box 支持、mihomo 不支持的协议（出现在订阅里时自动切 sing-box） */
    val MIHOMO_MISSING = setOf("openvpn", "openconnect", "tailscale")

    /** mihomo 支持、sing-box 不支持的协议（出现在订阅里时必须用 mihomo） */
    val SINGBOX_MISSING = setOf("ssr", "mieru", "juicity", "h3")

    /**
     * 返回实际使用的内核。
     * @param kernelPref 用户设置：auto / mihomo / singbox
     * @param sourceYaml 订阅原始 YAML（节点类型决定 auto 分流）
     */
    fun resolve(kernelPref: String, sourceYaml: String): String {
        val pref = kernelPref.trim().lowercase()
        if (pref == MIHOMO || pref == SINGBOX) return pref
        val types = extractTypes(sourceYaml)
        val onlySingbox = types.any { it in MIHOMO_MISSING }
        val onlyMihomo = types.any { it in SINGBOX_MISSING }
        val picked = when {
            onlySingbox && !onlyMihomo -> SINGBOX
            else -> MIHOMO
        }
        if (types.any { it in MIHOMO_MISSING || it in SINGBOX_MISSING }) {
            com.kite.proxy.util.FileLogger.i(
                "kernel",
                "自动选择内核：$picked（节点类型 ${types.joinToString("、")}）"
            )
        }
        return picked
    }

    /** 从订阅 YAML 里提取全部节点类型（容忍坏行，解析失败返回空集 → 默认 mihomo） */
    fun extractTypes(sourceYaml: String): Set<String> {
        return runCatching {
            val loader = org.yaml.snakeyaml.Yaml(org.yaml.snakeyaml.constructor.SafeConstructor(org.yaml.snakeyaml.LoaderOptions()))
            val root = loader.load<Any?>(sourceYaml) as? Map<*, *> ?: return emptySet()
            val proxies = root["proxies"] as? List<*> ?: return emptySet()
            proxies.mapNotNull { p ->
                (p as? Map<*, *>)?.get("type") as? String
            }.map { it.trim().lowercase() }.toSet()
        }.getOrDefault(emptySet())
    }
}
