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
     * GET /proxies/{name}/delay 测一个节点的延迟。
     * 返回 Pair(延迟毫秒, 错误信息)：成功时 error 为 null，失败时 delay 为 null。
     *
     * 默认探测地址改成 http://www.baidu.com：订阅模板惯用的
     * gstatic.com/generate_204 在国内直连必超时（真机日志 delay:65535ms），
     * 会把所有节点误判成 alive:false。
     */
    fun delay(
        name: String,
        testUrl: String = "http://www.baidu.com",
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
                    FileLogger.w("api", "切换组「$groupName」→ $target 失败：HTTP ${response.code}")
                    false
                }
            }
        } catch (t: Throwable) {
            FileLogger.w("api", "切换组「$groupName」异常：${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    /**
     * 用 mihomo 的控制面发一个真实 HTTP 请求，验证"这台设备能不能真的通过代理访问外网"。
     *
     * mihomo 的控制面支持 /proxies/{name}/… 之外的接口不便直接用，
     * 但它内建了一个"任意 URL 代理请求"的能力：把目标 URL 作为 query 传给控制面
     * 并不存在，因此这里改走它暴露的 mixed-port 不合适（我们把 mixed-port 置 0 了）。
     *
     * 所以这里用最直接的办法：用 OkHttp 通过 TUN（因为本 App 不在 disallowed 列表之外时，
     * 它的 socket 走系统路由 → 被本 App 自己的 VPN 接管 → 进入 mihomo TUN → 出代理）。
     * 这样一次请求就能同时验证：TUN 是否通 + 规则是否命中 + 出口节点是否可用。
     */
    fun fetchThroughTun(url: String, timeoutMs: Int = 8000): Pair<Int?, String?> {
        return try {
            val c = client.newBuilder()
                .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .callTimeout((timeoutMs + 2000).toLong(), TimeUnit.MILLISECONDS)
                .proxy(java.net.Proxy.NO_PROXY)
                .build()
            val request = Request.Builder().url(url).build()
            c.newCall(request).execute().use { response ->
                val code = response.code
                val body = response.body?.string().orEmpty()
                if (code in 200..399) {
                    Pair(code, null)
                } else {
                    Pair(code, "HTTP $code")
                }
            }
        } catch (t: Throwable) {
            Pair(null, "${t.javaClass.simpleName}: ${t.message}")
        }
    }
}
