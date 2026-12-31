package com.kite.proxy.parser

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * 订阅流量/到期信息（§1.4 / §5.5，对齐 v2rayNG 的 subscription-userinfo 解析）。
 * expire 为 Unix 秒；total / upload / download 为字节。
 */
data class SubscriptionInfo(
    val upload: Long = 0,
    val download: Long = 0,
    val total: Long = 0,
    val expire: Long = 0,
) {
    val used: Long get() = upload + download
    val remaining: Long get() = if (total > 0) (total - used).coerceAtLeast(0) else -1L
    val usagePercent: Float get() = if (total > 0) (used.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
    val expired: Boolean get() = expire > 0 && expire * 1000L < System.currentTimeMillis()

    fun toJson(): String = JSONObject()
        .put("upload", upload)
        .put("download", download)
        .put("total", total)
        .put("expire", expire)
        .toString()

    companion object {
        fun fromJson(json: String?): SubscriptionInfo? {
            if (json.isNullOrBlank()) return null
            return runCatching {
                val o = JSONObject(json)
                SubscriptionInfo(
                    upload = o.optLong("upload"),
                    download = o.optLong("download"),
                    total = o.optLong("total"),
                    expire = o.optLong("expire"),
                )
            }.getOrNull()
        }
    }
}

data class FetchedSubscription(
    val raw: String,
    val title: String? = null,
    val info: SubscriptionInfo? = null,
)

/**
 * 订阅拉取（§5.5）：UA 伪装、解析 subscription-userinfo / profile-title / Content-Disposition。
 * 纯 JVM 解析函数可单测，网络部分用 OkHttp。
 */
object SubscriptionFetcher {
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /** 解析 `subscription-userinfo: upload=..; download=..; total=..; expire=..` */
    fun parseUserInfo(header: String?): SubscriptionInfo? {
        if (header.isNullOrBlank()) return null
        val kv = HashMap<String, String>()
        for (part in header.split(';')) {
            val idx = part.indexOf('=')
            if (idx > 0) kv[part.substring(0, idx).trim().lowercase()] = part.substring(idx + 1).trim()
        }
        fun num(key: String): Long = kv[key]?.toDoubleOrNull()?.let {
            if (it.isFinite() && it > 0) it.toLong() else 0L
        } ?: 0L
        val upload = num("upload")
        val download = num("download")
        val total = num("total")
        val expire = num("expire")
        if (upload == 0L && download == 0L && total == 0L && expire == 0L) return null
        return SubscriptionInfo(upload, download, total, expire)
    }

    /** 解析 `profile-title: base64:...` 或 `Content-Disposition: attachment; filename="..."` */
    fun parseTitle(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val text = header.trim()
        if (text.startsWith("base64:", ignoreCase = true)) {
            val encoded = text.substring(7).trim().trim('"')
            val decoded = runCatching {
                String(Base64.getMimeDecoder().decode(encoded), Charsets.UTF_8)
            }.getOrNull()
            if (!decoded.isNullOrBlank()) return decoded.trim()
        }
        val fn = Regex("""filename\*?=(?:UTF-8''|\"\")?\"?([^\";]+)\"?""", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.get(1)?.trim()
        if (!fn.isNullOrBlank()) return fn
        return text.trim('"').takeIf { it.isNotBlank() }
    }

    suspend fun fetch(url: String): FetchedSubscription = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "clash.meta")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val body = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                val brief = body.replace(Regex("\\s+"), " ").trim().take(160)
                error("订阅拉取失败：HTTP ${response.code}" + if (brief.isNotEmpty()) "（$brief）" else "")
            }
            val info = parseUserInfo(response.header("subscription-userinfo"))
            val title = parseTitle(response.header("profile-title"))
                ?: parseTitle(response.header("Content-Disposition"))
            val raw = response.body?.string() ?: error("订阅返回空内容")
            FetchedSubscription(raw, title, info)
        }
    }
}
