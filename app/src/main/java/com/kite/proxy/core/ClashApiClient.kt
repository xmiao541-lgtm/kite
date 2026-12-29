package com.kite.proxy.core

import com.kite.proxy.util.FileLogger
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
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
     * GET /connections → 内核当前连接表（含每条连接命中的规则与代理链路）。
     * 用来确认 TUN 是否真的收到了应用流量、分流是否按预期走代理。
     */
    fun connections(): JSONObject? {
        return try {
            val request = Request.Builder()
                .url("http://127.0.0.1:$port/connections")
                .header("Authorization", "Bearer $secret")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    FileLogger.w("api", "GET /connections 失败：HTTP ${response.code}")
                    return null
                }
                val body = response.body?.string() ?: return null
                JSONObject(body)
            }
        } catch (t: Throwable) {
            FileLogger.w("api", "GET /connections 异常：${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /**
     * GET /proxies/{name}/delay 测一个节点/分组的延迟。
     * 返回 Pair(延迟毫秒, 错误信息)：成功时 error 为 null，失败时 delay 为 null。
     *
     * 注意：探测请求是"通过代理节点发出"的，不是国内直连，
     * 所以标准探测地址 http://www.gstatic.com/generate_204 是正确的（海外代理稳定 204）。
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

    /** GET /group/{name}/delay 一次测组内全部成员，返回 节点名→延迟（0=不通） */
    fun groupDelay(name: String, timeoutMs: Int = 6000): Map<String, Int>? {
        return try {
            val url = "http://127.0.0.1:$port/group/".toHttpUrl().newBuilder()
                .addPathSegment(name)
                .addPathSegment("delay")
                .addQueryParameter("url", "http://www.gstatic.com/generate_204")
                .addQueryParameter("timeout", timeoutMs.toString())
                .build()
            val request = Request.Builder().url(url)
                .header("Authorization", "Bearer $secret").build()
            val slowClient = client.newBuilder()
                .readTimeout(timeoutMs + 5000L, TimeUnit.MILLISECONDS).build()
            slowClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) return null
                val obj = JSONObject(body)
                obj.keys().asSequence().associateWith { obj.optInt(it, 0) }
            }
        } catch (t: Throwable) {
            FileLogger.w("api", "GET /group/$name/delay 异常：${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /**
     * PUT /proxies/{name} 切换某个 select 组当前选中的节点/子组。
     *
     * 用途：机场订阅里的主组（🚀 节点选择）默认选中的是订阅文件里第一个成员，
     * 而那第一个成员经常是"续费入口"这类死节点。连接成功后主动把主组
     * 切到 url-test 组（自动选择），可以立刻绕过这个坑。
     */
    fun select(groupName: String, target: String): Boolean {
        return try {
            val url = "http://127.0.0.1:$port/proxies/".toHttpUrl().newBuilder()
                .addPathSegment(groupName)
                .build()
            val body = JSONObject().put("name", target).toString().toByteArray()
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $secret")
                .header("Content-Type", "application/json")
                .put(okhttp3.RequestBody.create("application/json".toMediaTypeOrNull(), body))
                .build()
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    true
                } else {
                    // mihomo 的 400 body 里带原因（例如 {"message":"Selector update error: proxy not exist"}），
                    // 这个信息很关键：切组失败通常意味着目标不在该组的候选列表里。
                    val msg = try {
                        response.body?.string()?.take(160).orEmpty()
                    } catch (_: Throwable) {
                        ""
                    }
                    FileLogger.w(
                        "api",
                        "切换组「$groupName」→ $target 失败：HTTP ${response.code} $msg"
                    )
                    false
                }
            }
        } catch (t: Throwable) {
            FileLogger.w("api", "切换组「$groupName」异常：${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    /**
     * 触发一次健康检查（mihomo 的 /proxies/{name}/healthcheck）。
     * 注意：mihomo v1.19 对分组调用该端点会返回 404，
     * 所以只对叶子节点使用；判断链路是否真通请用 delay()。
     */
    fun healthCheck(name: String): Boolean {
        return try {
            val url = "http://127.0.0.1:$port/proxies/".toHttpUrl().newBuilder()
                .addPathSegment(name)
                .addPathSegment("healthcheck")
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $secret")
                .build()
            client.newCall(request).execute().use { response -> response.isSuccessful }
        } catch (t: Throwable) {
            FileLogger.w("api", "健康检查「$name」异常：${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }


}
