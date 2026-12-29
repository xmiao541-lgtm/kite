package com.kite.proxy.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 把用户输入变成"配置源文本"：
 *  - http(s) 链接 → 拉取订阅内容
 *  - 其它 → 当作 Clash YAML 原文
 */
object SourceLoader {
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    suspend fun load(input: String): String = withContext(Dispatchers.IO) {
        val text = input.trim()
        if (text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)) {
            val request = Request.Builder()
                .url(text)
                .header("User-Agent", "clash.meta")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    // 把服务端返回的正文（如 {"message":"token is error"}）带出来，方便判断是链接失效还是客户端问题
                    val body = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                    val brief = body.replace(Regex("\\s+"), " ").trim().take(160)
                    error("订阅拉取失败：HTTP ${response.code}" + if (brief.isNotEmpty()) "（$brief）" else "")
                }
                response.body?.string() ?: error("订阅返回空内容")
            }
        } else {
            text
        }
    }
}
