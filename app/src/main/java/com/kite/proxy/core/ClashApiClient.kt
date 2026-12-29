package com.kite.proxy.core

import com.kite.proxy.util.FileLogger
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * mihomo 本地控制面客户端。
 * 阶段 0：/version 就绪探测；/proxies、/proxies/{name}/delay 用于连接后的自诊断。
 * 阶段 3 再补 /configs、/traffic、/logs。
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

    /** GET /proxies → 返回 "proxies" 对象（key 为节点/分组名，含 type、now 等字段）；失败返回 null */
    fun proxies(): JSONObject? {
        return try {
            val request = Request.Builder()
                .url("http://127.0.0.1:$port/proxies")
                .header("Authorization", "Bearer $secret")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    FileLogger.w("api", "GET /proxies 失败：HTTP ${response.code}")
                    return null
                }
                val body = response.body?.string() ?: return null
                JSONObject(body).optJSONObject("proxies")
            }
        } catch (t: Throwable) {
            FileLogger.w("api", "GET /proxies 异常：${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /**
     * GET /proxies/{name}/delay 测一个节点的延迟。
     * 返回 Pair(延迟毫秒, 错误信息)：成功时 error 为 null，失败时 delay 为 null。
     */
    fun delay(
        name: String,
        testUrl: String = "http://www.gstatic.com/generate_204",
        timeoutMs: Int = 5000,
    ): Pair<Int?, String?> {
        return try {
            val url = "http://127.0.0.1:$port/proxies/".toHttpUrl().newBuilder()
                .addPathSegment(name)
                .addPathSegment("delay")
                .addQueryParameter("url", testUrl)
                .addQueryParameter("timeout", timeoutMs.toString())
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $secret")
                .build()
            // 测速本身最长 timeoutMs，客户端读超时要放宽，否则会先于服务端报超时
            val slowClient = client.newBuilder()
                .readTimeout(timeoutMs + 3000L, TimeUnit.MILLISECONDS)
                .build()
            slowClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val msg = runCatching { JSONObject(body).optString("message") }.getOrNull().orEmpty()
                    return Pair(null, if (msg.isNotEmpty()) msg else "HTTP ${response.code}")
                }
                val d = runCatching { JSONObject(body).optInt("delay", -1) }.getOrDefault(-1)
                if (d > 0) Pair(d, null) else Pair(null, "响应里没有 delay：${body.take(80)}")
            }
        } catch (t: Throwable) {
            Pair(null, "${t.javaClass.simpleName}: ${t.message}")
        }
    }
}
