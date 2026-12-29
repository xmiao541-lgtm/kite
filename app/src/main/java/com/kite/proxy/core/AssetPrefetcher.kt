package com.kite.proxy.core

import com.kite.proxy.util.FileLogger
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 内核启动前的"离线数据"准备：
 *
 * mihomo 解析配置时，如果 home 目录里没有 Geo 数据（geoip.metadb / GeoSite.dat），
 * 或者 rule-providers 的规则集文件不存在，就会**同步**去 GitHub 下载。
 * 国内网络基本连不上 raw.githubusercontent.com / github.com release，
 * 这一步会卡住几十秒甚至直接失败，表现为"内核启动超时"或 "can't initial GeoIP"。
 *
 * 所以由 App 提前用 OkHttp 下载好放进 home 目录（优先走 jsDelivr 镜像，失败再回退 GitHub），
 * 内核启动时直接读本地文件，不再联网。
 */
object AssetPrefetcher {
    private const val TAG = "assets"

    /** Geo 数据：本地文件名 → 镜像站上的文件名（mihomo 只认 geoip.metadb / GeoSite.dat 这两个名字） */
    private val GEO_FILES = listOf(
        "geoip.metadb" to "geoip.metadb",
        "GeoSite.dat" to "geosite.dat",
    )

    /** 按顺序尝试的下载源：jsDelivr 两个节点（国内一般可达）→ GitHub 原始地址 */
    private val GEO_BASES = listOf(
        "https://testingcf.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/",
        "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/",
        "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/",
    )

    /** 由 ConfigBuilder 写进 geox-url，内核自己下载时也走镜像（兜底） */
    val GEOX_URL = linkedMapOf(
        "geoip" to GEO_BASES[0] + "geoip.dat",
        "mmdb" to GEO_BASES[0] + "geoip.metadb",
        "geosite" to GEO_BASES[0] + "geosite.dat",
        "asn" to GEO_BASES[0] + "GeoLite2-ASN.mmdb",
    )

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val RAW_GH = Regex("^https://raw\\.githubusercontent\\.com/([^/]+)/([^/]+)/([^/]+)/(.+)$")

    /**
     * 在 ConfigBuilder 解析完用户配置后调用。所有失败只记日志、不抛异常——
     * 下载不到就交给内核自己按 geox-url 再试一次，不能因为预取失败就直接拒绝连接。
     */
    fun prepare(root: Map<String, Any?>, homeDir: File) {
        try {
            ensureGeo(homeDir)
        } catch (t: Throwable) {
            FileLogger.w(TAG, "Geo 预取异常：${t.javaClass.simpleName}: ${t.message}")
        }
        try {
            ensureRuleProviders(root, homeDir)
        } catch (t: Throwable) {
            FileLogger.w(TAG, "规则集预取异常：${t.javaClass.simpleName}: ${t.message}")
        }
    }

    // ---------------------------------------------------------------- Geo

    private fun ensureGeo(homeDir: File) {
        for ((localName, remoteName) in GEO_FILES) {
            val dest = File(homeDir, localName)
            if (dest.exists() && dest.length() > 1_000_000) continue // 已有且大小正常，跳过
            var ok = false
            for (base in GEO_BASES) {
                val url = base + remoteName
                if (download(url, dest, minBytes = 1_000_000)) {
                    ok = true
                    break
                }
            }
            if (!ok) {
                FileLogger.w(TAG, "Geo 数据 $localName 预取失败，启动内核时将由内核自行下载（可能很慢）")
            }
        }
    }

    // ---------------------------------------------------------------- rule-providers

    @Suppress("UNCHECKED_CAST")
    private fun ensureRuleProviders(root: Map<String, Any?>, homeDir: File) {
        val providers = root["rule-providers"] as? Map<String, Any?> ?: return
        for ((name, raw) in providers) {
            val m = raw as? Map<String, Any?> ?: continue
            if ((m["type"] as? String)?.lowercase() != "http") continue
            val url = m["url"] as? String ?: continue
            val relPath = m["path"] as? String ?: continue
            val dest = File(homeDir, relPath.removePrefix("./"))
            // 已有缓存文件就不再重复下载（mihomo 会读本地文件，并在后台按 interval 自行刷新）
            if (dest.exists() && dest.length() > 64) continue

            var ok = false
            for (candidate in mirrorsFor(url)) {
                if (download(candidate, dest, minBytes = 64)) {
                    ok = true
                    break
                }
            }
            if (!ok) {
                FileLogger.w(TAG, "规则集 $name 预取失败（内核会记为 initial rule provider error，相关规则不生效）")
            }
        }
    }

    /** raw.githubusercontent.com 地址改写成 jsDelivr 镜像；其它地址原样返回（镜像失败后仍会试原地址） */
    private fun mirrorsFor(url: String): List<String> {
        val m = RAW_GH.find(url) ?: return listOf(url)
        val (owner, repo, branch, rest) = m.destructured
        return listOf(
            "https://testingcf.jsdelivr.net/gh/$owner/$repo@$branch/$rest",
            "https://fastly.jsdelivr.net/gh/$owner/$repo@$branch/$rest",
            url,
        )
    }

    // ---------------------------------------------------------------- 下载

    /** 下载到 .tmp 再改名，避免半截文件被内核读到。返回是否成功。 */
    private fun download(url: String, dest: File, minBytes: Long): Boolean {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "clash.meta")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    FileLogger.w(TAG, "HTTP ${resp.code}：$url")
                    return false
                }
                val body = resp.body ?: return false
                dest.parentFile?.mkdirs()
                val tmp = File(dest.parentFile, dest.name + ".tmp")
                tmp.outputStream().use { out -> body.byteStream().copyTo(out) }
                val len = tmp.length()
                // 有些镜像对不存在的文件会返回 200 + HTML 错误页，按大小和头部拦一下
                val badHtml = len < 4096 && runCatching {
                    tmp.readText().trimStart().startsWith("<")
                }.getOrDefault(false)
                if (len < minBytes || badHtml) {
                    tmp.delete()
                    FileLogger.w(TAG, "内容异常（${len}B）：$url")
                    return false
                }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                FileLogger.i(TAG, "已下载 ${dest.name}（${len / 1024} KB）")
                true
            }
        } catch (t: Throwable) {
            FileLogger.w(TAG, "下载失败 ${t.javaClass.simpleName}: ${t.message}（$url）")
            false
        }
    }
}
