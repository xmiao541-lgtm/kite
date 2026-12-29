package com.kite.proxy.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.kite.proxy.MainActivity
import com.kite.proxy.R
import com.kite.proxy.core.ClashApiClient
import com.kite.proxy.core.ConfigBuilder
import com.kite.proxy.core.MihomoEngine
import com.kite.proxy.util.FileLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 阶段 0 的最小 VPN 服务：验证 "VpnService 建 TUN → fd 注入 → mihomo 启动 → 能上网" 这条链路。
 *
 * 连接顺序（很重要）：
 *   1. Builder.establish() 拿到 ParcelFileDescriptor
 *   2. detachFd() 取出 fd 数字
 *   3. ConfigBuilder 把 fd 写进 runtime config.yaml 的 tun.file-descriptor
 *   4. MihomoEngine.start() 启动内核（同进程 JNI）
 *   5. 轮询本地控制面 /version 判断就绪
 */
class KiteVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.kite.proxy.action.START"
        const val ACTION_STOP = "com.kite.proxy.action.STOP"

        private const val CHANNEL_ID = "kite_vpn"
        private const val NOTIF_ID = 1001
        private const val TUN_MTU = 9000
        private const val TUN_ADDR = "172.19.0.1"
        private const val TUN_DNS = "172.19.0.2"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pfd: ParcelFileDescriptor? = null

    /** 已连接（控制面就绪） */
    private var running = false

    /** Go 内核已启动（即使还没连上控制面也要在停止时关掉它） */
    private var kernelStarted = false
    private var connecting = false

    /** 内核停止线程还在跑（用于给 stopSelf 一个等待上限，避免 TUN 一直挂着） */
    private val kernelStopping = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 通知是否已经撤过（doStop/onDestroy 会重复调用，避免重复打日志） */
    @Volatile
    private var notifRemoved = false

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                FileLogger.i("vpn", "收到断开请求")
                // 通知先撤掉：不等内核停止（内核停止可能要几秒），保证点"断开"后图标立刻消失
                removeNotificationNow()
                scope.launch {
                    stopVpn()
                    // 等内核线程最多 5 秒；还停不下来就结束进程，让系统回收 TUN fd（否则 VPN 接口会挂着导致断网）
                    var waited = 0
                    while (kernelStopping.get() && waited < 5000) {
                        delay(100)
                        waited += 100
                    }
                    if (kernelStopping.get()) {
                        FileLogger.w("vpn", "内核 5 秒内未停止，结束进程以释放 TUN")
                        android.os.Process.killProcess(android.os.Process.myPid())
                        return@launch
                    }
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            else -> {
                // 必须 5 秒内 startForeground，否则系统会抛 ANR/崩溃
                startForegroundCompat("正在连接…")
                if (!running && !connecting) {
                    connecting = true
                    scope.launch {
                        try {
                            connect()
                        } catch (t: Throwable) {
                            FileLogger.e("vpn", "连接失败", t)
                            VpnController.update(VpnState.Error(t.message ?: "连接失败"))
                            doStop()
                            stopSelf()
                        } finally {
                            connecting = false
                        }
                    }
                }
            }
        }
        return START_STICKY
    }

    private suspend fun connect() {
        VpnController.update(VpnState.Connecting)

        // 0. 清理可能残留的内核状态（上次连接失败/异常退出时）
        try {
            MihomoEngine.stop()
        } catch (_: Throwable) {
        }

        val sourceFile = File(filesDir, "probe-source.yaml")
        if (!sourceFile.exists()) {
            error("还没有配置：请先在首页粘贴 Clash YAML 或订阅链接")
        }
        val source = sourceFile.readText()

        // 1. 建立 TUN（授权已在 Activity 里通过 VpnService.prepare() 完成）
        val builder = Builder()
            .setSession("Kite")
            .setMtu(TUN_MTU)
            .addAddress(TUN_ADDR, 30)
            .addRoute("0.0.0.0", 0)
            // IPv6 也必须进 TUN：只加 IPv4 路由时，App 的 IPv6 流量会绕过 VPN 直连，
            // 表现为国内站正常、国外站打不开（且有泄漏）。内核侧 dns.ipv6=false，
            // 这里捕获 v6 只是为了不让它绕行，实际解析仍走 fake-ip 的 IPv4。
            .addAddress("fdfe:dcba:9876::1", 126)
            .addRoute("::", 0)
            .addDnsServer(TUN_DNS)
            .setBlocking(false)
            .setMetered(false)
            // 本 App 绕过 VPN：内核连代理服务器的 socket 不回环，省掉 protect 回调
            .addDisallowedApplication(packageName)

        val newPfd = builder.establish() ?: error("VPN 授权被拒绝，或已有其他 VPN 正在运行")
        val fd = newPfd.detachFd()
        pfd = newPfd
        FileLogger.i("vpn", "TUN 已建立，fd=$fd")

        // 2. 生成运行时配置（覆写 tun/dns/控制面，保留 proxies/rules；首次会预取 Geo 数据与规则集）
        val home = File(filesDir, "mihomo").apply { mkdirs() }
        FileLogger.i("vpn", "正在准备 Geo 数据与规则集（首次约 13MB，走镜像下载）…")
        val runtime = ConfigBuilder.build(source, fd, home.absolutePath)
        FileLogger.i("vpn", "配置已生成：${runtime.configPath}（控制端口 ${runtime.port}）")

        // 3. 启动内核（JNI 阻塞调用，直到 ApplyConfig 完成）
        MihomoEngine.start(home.absolutePath, runtime.configPath)
        kernelStarted = true
        FileLogger.i("vpn", "mihomo 已启动，开始探测 /version（最多 10 秒）")

        // 4. 等控制面就绪（最多 10 秒）
        val api = ClashApiClient(runtime.port, runtime.secret)
        var version: String? = null
        for (i in 0 until 50) {
            version = api.version()
            if (version != null) break
            delay(200)
        }
        if (version == null) {
            error("内核启动超时：10 秒内控制面未就绪，请查看日志（files/mihomo/logs/core.log）")
        }

        running = true
        VpnController.update(VpnState.Connected(version, runtime.port))
        updateNotification("已连接 · 内核 $version")
        FileLogger.i("vpn", "连接成功，内核版本 $version")

        // 5. 连接后自诊断（不阻塞连接流程）：当前出口节点是谁、这个节点能不能通
        scope.launch { runDiagnostics(api) }
    }

    /** 连接后的自诊断：把每个分组的当前选择、出口节点、节点测速写进日志，用来区分"链路问题"还是"节点本身不通" */
    private suspend fun runDiagnostics(api: ClashApiClient) {
        try {
            val proxies = api.proxies() ?: run {
                FileLogger.w("diag", "读取 /proxies 失败，跳过诊断")
                return
            }
            val groupTypes = setOf("Selector", "URLTest", "Fallback", "LoadBalance")
            val names = proxies.keys().asSequence().toList()
            val groups = names.filter { proxies.optJSONObject(it)?.optString("type") in groupTypes }
            FileLogger.i("diag", "分组 ${groups.size} 个：${groups.joinToString("、")}")

            // 从分组一路跟到最终的叶子节点（例如 便宜机场 → 自动选择 → 美国-HY2-35）
            fun leaf(name: String, depth: Int = 0): String {
                if (depth > 6) return name
                val o = proxies.optJSONObject(name) ?: return name
                val now = o.optString("now")
                return if (o.optString("type") in groupTypes && now.isNotEmpty()) leaf(now, depth + 1) else name
            }

            val egress = LinkedHashSet<String>()
            for (g in groups) {
                val o = proxies.optJSONObject(g) ?: continue
                val now = o.optString("now").ifEmpty { "?" }
                val lf = leaf(g)
                FileLogger.i("diag", "分组「$g」(${o.optString("type")}) 当前 → $now（出口：$lf）")
                // GLOBAL 只是默认分组，规则分流不走它，跳过
                if (g != "GLOBAL" && lf.isNotEmpty() && proxies.optJSONObject(lf)?.optString("type") !in groupTypes) {
                    egress += lf
                }
            }

            // ---------- 自愈：把 select 组切到真正能用的出口 ----------
            // v0.1.10 的做法是"把所有 select 组切到某个 url-test 组"，但有三个坑：
            //  1. PUT /proxies/{group} 只接受该组 all 列表里的值。目标 url-test 组如果
            //     不在该组成员里，接口返回 400 {"message":"proxy not exist"}，切换静默失败。
            //  2. 就算切成功，url-test 组里可能一个活节点都没有（全部 alive:false），
            //     此时内核仍会落到列表第一个死节点，流量还是不通。
            //  3. GLOBAL 是内核内置组，不参与规则分流，切它没有意义。
            //
            // 现在改成：先按"分组测速"找出真正能通的出口，再把每个 select 组直接指向它。
            val pickable = groups.filter { it != "GLOBAL" }.filter { g ->
                val o = proxies.optJSONObject(g) ?: return@filter false
                o.optString("type") in groupTypes
            }

            // 逐个候选分组做真实链路测速（走的是"组当前选择 → 叶子节点"的完整链路）
            var bestGroup: String? = null
            var bestDelay = Int.MAX_VALUE
            for (g in pickable) {
                val (d, err) = api.delay(g, timeoutMs = 8000)
                if (d != null && d < bestDelay) {
                    bestDelay = d
                    bestGroup = g
                    FileLogger.i("diag", "候选组「$g」链路可用 ${d}ms")
                } else {
                    FileLogger.w("diag", "候选组「$g」链路不通：$err")
                }
            }

            val chosen = bestGroup
            if (chosen == null) {
                FileLogger.w("diag", "所有分组链路均不通，请检查节点是否可用/订阅是否过期")
            } else {
                FileLogger.i("diag", "选定可用出口组：「$chosen」（${bestDelay}ms）")
                // 把所有 select 组都指向这个可用组
                for (g in groups) {
                    val o = proxies.optJSONObject(g) ?: continue
                    if (o.optString("type") != "Selector") continue
                    if (g == "GLOBAL") continue
                    val now = o.optString("now")
                    val members = o.optJSONArray("all")?.let { arr ->
                        (0 until arr.length()).mapNotNull { arr.optString(it) }
                    } ?: emptyList()
                    // 目标必须在这个组的候选列表里，否则 PUT 会 400
                    if (chosen !in members) {
                        FileLogger.w("diag", "组「$g」候选里没有「$chosen」，跳过切换")
                        continue
                    }
                    if (now == chosen) continue
                    if (api.select(g, chosen)) {
                        FileLogger.i("diag", "已把组「$g」从「$now」切换到「$chosen」")
                    }
                }
            }
            if (egress.isEmpty()) {
                FileLogger.w("diag", "没有找到可测速的出口节点")
            }

            // ---------- 节点存活普查 ----------
            // 分组测速只测当前出口，分不清"个别节点死"还是"全部节点死"。
            // 对自动组做一次全成员测速，日志里看活节点数量与协议分布。
            val censusGroup = pickable.firstOrNull()
            if (censusGroup != null) {
                val results = api.groupDelay(censusGroup)
                if (results == null) {
                    FileLogger.w("diag", "节点普查失败（group delay 接口无响应）")
                } else {
                    val alive = results.filter { it.value > 0 }.entries.sortedBy { it.value }
                    FileLogger.i(
                        "diag",
                        "节点普查「$censusGroup」：${alive.size}/${results.size} 存活" +
                            if (alive.isEmpty()) "" else "，最快 " + alive.take(5)
                                .joinToString("、") { "${it.key} ${it.value}ms" }
                    )
                }
            }

            // ---------- TUN 数据面自检（v0.1.14） ----------
            // 控制面测速通过 ≠ 用户流量能出去：分组测速走的是内核自己的出站 socket，
            // 不经过 TUN。这里直接把用户真实会访问的域名交给内核做一次"按规则分流"的
            // 完整链路测试，能区分「节点不通」和「TUN/规则没把流量交给代理」。
            for (host in listOf("www.google.com", "www.youtube.com")) {
                val (d, err) = api.delay(
                    chosen ?: "GLOBAL",
                    testUrl = "https://$host/generate_204",
                    timeoutMs = 8000
                )
                if (d != null) {
                    FileLogger.i("diag", "数据面自检 https://$host → 可达 ${d}ms")
                } else {
                    FileLogger.w("diag", "数据面自检 https://$host → 失败：$err")
                }
            }
            // 读一次内核的连接表，确认 TUN 真的收到了应用流量
            val conns = api.connections()
            if (conns == null) {
                FileLogger.w("diag", "读取 /connections 失败（无法确认 TUN 是否收到流量）")
            } else {
                val total = conns.optInt("downloadTotal", -1)
                val upload = conns.optInt("uploadTotal", -1)
                val arr = conns.optJSONArray("connections")
                val n = arr?.length() ?: 0
                FileLogger.i(
                    "diag",
                    "连接表：活跃 $n 条，累计上行 $upload / 下行 $total 字节"
                )
                // 列出前 5 条连接的目标，判断分流是否正确
                if (arr != null) {
                    for (i in 0 until minOf(5, arr.length())) {
                        val c = arr.optJSONObject(i) ?: continue
                        val host = c.optJSONObject("metadata")?.optString("host").orEmpty()
                        val chain = c.optJSONArray("chains")?.let { a ->
                            (0 until a.length()).joinToString("→") { a.optString(it) }
                        }.orEmpty()
                        val rule = c.optString("rule").orEmpty()
                        FileLogger.i("diag", "  连接[$i] $host 规则=$rule 链路=$chain")
                    }
                }
            }
        } catch (t: Throwable) {
            FileLogger.w("diag", "诊断异常：${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private suspend fun stopVpn() {
        withContext(Dispatchers.IO) { doStop() }
    }

    /** 立即移除通知：stopForeground(REMOVE) + 显式 cancel，并把剩余通知数写进日志 */
    private fun removeNotificationNow() {
        if (notifRemoved) return
        notifRemoved = true
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        try {
            getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        } catch (_: Throwable) {
        }
        try {
            NotificationManagerCompat.from(this).cancel(NOTIF_ID)
        } catch (_: Throwable) {
        }
        val left = try {
            getSystemService(NotificationManager::class.java).activeNotifications?.size ?: -1
        } catch (_: Throwable) {
            -2
        }
        FileLogger.i("vpn", "通知已撤除（本应用剩余通知数：$left）")
    }

    /** 幂等：撤通知 → 关 TUN fd → 后台线程停内核 → 状态置为未连接。不会阻塞主线程。 */
    private fun doStop() {
        removeNotificationNow()

        val needKernelStop = kernelStarted || running
        kernelStarted = false
        running = false

        try {
            pfd?.close()
        } catch (_: Throwable) {
        }
        pfd = null

        if (needKernelStop) {
            // 内核停止放到独立线程：Go 侧清理如果卡住，也不能拖住主线程 / stopSelf
            kernelStopping.set(true)
            Thread({
                try {
                    MihomoEngine.stop()
                    FileLogger.i("vpn", "内核已停止")
                } catch (t: Throwable) {
                    FileLogger.e("vpn", "停止内核失败", t)
                } finally {
                    kernelStopping.set(false)
                }
            }, "kite-kernel-stop").start()
        }

        if (VpnController.state.value !is VpnState.Error) {
            VpnController.update(VpnState.Disconnected)
        }
    }

    /** 用户在系统里断开 VPN、或别的 VPN 抢占了连接时回调。 */
    override fun onRevoke() {
        FileLogger.i("vpn", "系统撤回 VPN 授权")
        scope.launch {
            stopVpn()
            stopSelf()
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        doStop()
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "Kite VPN", NotificationManager.IMPORTANCE_LOW).apply {
            description = "代理运行状态"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, KiteVpnService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val openIntent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPending = PendingIntent.getActivity(
            this, 2, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_kite)
            .setContentTitle("Kite")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, "断开", stopPending)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun startForegroundCompat(text: String) {
        val type = if (Build.VERSION.SDK_INT >= 34) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        notifRemoved = false
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(text), type)
    }

    /**
     * 更新通知文字：再次调用 startForeground（同一 id）而不是 NotificationManager.notify()。
     * 用 notify() 会把前台服务通知"降级"成普通通知，部分系统（如 HarmonyOS）之后 stopForeground 就撤不掉了。
     */
    private fun updateNotification(text: String) {
        try {
            startForegroundCompat(text)
        } catch (t: Throwable) {
            FileLogger.w("vpn", "更新通知失败：${t.javaClass.simpleName}: ${t.message}")
        }
    }
}
