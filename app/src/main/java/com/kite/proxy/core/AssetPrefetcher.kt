package com.kite.proxy.core

import com.kite.proxy.util.FileLogger
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 内核启动前预取 Geo 数据（geoip.metadb / GeoSite.dat）。
 *
 * mihomo 解析配置时如果 home 目录缺少 Geo 数据，会同步去 GitHub 下载，
 * 国内网络基本连不上，导致启动卡住或 GEOIP/GEOSITE 规则失效。
 * 这里提前用 OkHttp 走 jsDelivr 镜像下载好。
 *
 * 新版配置不引用任何 rule-providers，所以不再处理规则集预取。
 */
object AssetPrefetcher {
    private const val TAG = "assets"

    private val GEO_FILES = listOf(
        "geoip.metadb" to "geoip.metadb",
        "GeoSite.dat" to "geosite.dat",
    )

    private val GEO_BASES = listOf(
        "https://testingcf.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/",
        "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/",
        "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/",
    )

    /** 内核自己下载 Geo 时的兜底地址 */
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

    /** 每个文件最多试 3 个源；失败只记日志，不阻断连接（规则会降级）。 */
    fun prepareGeo(homeDir: File) {
        for ((localName, remoteName) in GEO_FILES) {
            val dest = File(homeDir, localName)
            if (dest.exists() && dest.length() > 100_000) continue
            var ok = false
            for (base in GEO_BASES) {
                if (download(base + remoteName, dest, minBytes = 100_000)) {
                    ok = true
                    break
                }
            }
            if (!ok) FileLogger.w(TAG, "Geo 数据 $localName 预取失败（国内直连规则将降级）")
        }
    }

    /** sing-box 规则集（.srs）：geosite-cn + geoip-cn；失败降级为内置国内域名直连 */
    private val SRS_BASES = listOf(
        "https://testingcf.jsdelivr.net/gh/SagerNet/sing-geosite@rule-set/release/",
        "https://github.com/SagerNet/sing-geosite/releases/latest/download/",
    )
    private val SRS_GEOIP_BASES = listOf(
        "https://testingcf.jsdelivr.net/gh/SagerNet/sing-geoip@rule-set/release/",
        "https://github.com/SagerNet/sing-geoip/releases/latest/download/",
    )

    fun prepareSrs(homeDir: File) {
        val geosite = File(homeDir, "geosite-cn.srs")
        if (!(geosite.exists() && geosite.length() > 1000)) {
            for (base in SRS_BASES) {
                if (download(base + "geosite-cn.srs", geosite, minBytes = 1000)) break
            }
        }
        val geoip = File(homeDir, "geoip-cn.srs")
        if (!(geoip.exists() && geoip.length() > 1000)) {
            for (base in SRS_GEOIP_BASES) {
                if (download(base + "geoip-cn.srs", geoip, minBytes = 1000)) break
            }
        }
    }

    private fun download(url: String, dest: File, minBytes: Long): Boolean {
        return try {
            val req = Request.Builder().url(url).header("User-Agent", "clash.meta").build()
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
