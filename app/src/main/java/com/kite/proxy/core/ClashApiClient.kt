package com.kite.proxy.core

import com.kite.proxy.util.FileLogger
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * mihomo 本地控制面客户端（阶段 0 只用到 /version 做就绪探测）。
 * 阶段 3 再补 /proxies、/configs、/traffic、/logs。
 */
class ClashApiClient(private val port: Int, private val secret: String) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(1, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var lastError: String? = null

    fun version(): String? {
        return try {
            val request = Request.Builder()
                .url("http://127.0.0.1:$port/version")
                .header("Authorization", "Bearer $secret")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    note("HTTP ${response.code}")
                    return null
                }
                val body = response.body?.string() ?: return null
                val version = Regex("\"version\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                if (version == null) note("响应里没有 version 字段：${body.take(120)}")
                version
            }
        } catch (t: Throwable) {
            note("${t.javaClass.simpleName}: ${t.message ?: ""}")
            null
        }
    }

    /** 只在失败原因变化时写一条日志，避免探测循环刷屏。 */
    private fun note(reason: String) {
        if (reason != lastError) {
            lastError = reason
            FileLogger.w("api", "GET /version 失败（端口 $port）：$reason")
        }
    }
}
