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
import com.kite.proxy.core.AssetPrefetcher
import com.kite.proxy.core.ClashApiClient
import com.kite.proxy.core.ConfigBuilder
import com.kite.proxy.core.KernelSelector
import com.kite.proxy.core.MihomoEngine
import com.kite.proxy.core.SingBoxConfigBuilder
import com.kite.proxy.core.SingBoxEngine
import com.kite.proxy.core.SingBoxPlatform
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.util.FileLogger
import com.kite.proxy.util.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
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
        const val ACTION_RELOAD = "com.kite.proxy.action.RELOAD"

        private const val CHANNEL_ID = "kite_vpn"
        private const val NOTIF_ID = 1001
        private const val TUN_MTU = 9000
        // mihomo v1.19.32 的 config.parseTun 强制从 dns.fake-ip-range 派生 TUN IPv4：
        // netip.PrefixFrom(fakeIPRange.Addr(), 30) = 198.18.0.1/30，并忽略 tun.inet4-address。
        // 因此 Android VpnService 必须用同一地址，否则内核 bind 198.18.0.1:0 失败、TUN 栈起不来。
        // 与 FlClash TunAddresses.kt 的默认 (198.18.0.1/30, DNS 198.18.0.2) 完全一致。
        private const val TUN_ADDR = "198.18.0.1"
        private const val TUN_DNS = "198.18.0.2"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var notifJob: Job? = null
    private var pfd: ParcelFileDescriptor? = null

    /** 当前使用的内核（连接时决定；双内核 §改造） */
    private var engine = KernelSelector.MIHOMO

    /** sing-box 平台实现（openTun 产出的 pfd 由它持有） */
    private var singBoxPlatform: SingBoxPlatform? = null

    /** detachFd() 后内核持有的真实 fd；pfd.close() 不会关闭它，必须显式 Os.close(fd)（mihomo 路径） */
    private var tunFd = -1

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
            ACTION_RELOAD -> {
                FileLogger.i("vpn", "收到重载配置请求")
                startForegroundCompat("正在重载订阅…")
                if (!connecting) {
                    connecting = true
                    scope.launch {
                        try {
                            doStop()
                            var waited = 0
                            while (kernelStopping.get() && waited < 8000) {
                                delay(100)
                                waited += 100
                            }
                            connect()
                        } catch (t: Throwable) {
                            FileLogger.e("vpn", "重载失败", t)
                            VpnController.update(VpnState.Error(t.message ?: "重载失败"))
                            doStop()
                            stopSelf()
                        } finally {
                            connecting = false
                        }
                    }
                }
                return START_STICKY
            }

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
                } else if (running) {
                    // 服务被复用但 VpnController 状态丢失（进程重建 / START_STICKY 恢复）：
                    // 以控制面为准重新同步，避免「能上网但界面显示未连接」。
                    // 内核从 groups.json 恢复（进程重建后 engine 字段会回到默认值）
                    engine = lastEngineFromLayout()
                    val api = apiClientFromFiles()
                    val v = api?.version()
                    if (v != null) {
                        VpnController.update(VpnState.Connected(v, api.port, engine))
                        updateNotification("已连接 · 内核 $v")
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun apiClientFromFiles(): ClashApiClient? {
        val f = File(filesDir, "mihomo/api.json")
        if (!f.exists()) return null
        return runCatching {
            val jo = org.json.JSONObject(f.readText())
            ClashApiClient(jo.getInt("port"), jo.getString("secret"))
        }.getOrNull()
    }

    /** 从 groups.json 恢复上一次连接使用的内核（进程重建时 engine 字段不可靠） */
    private fun lastEngineFromLayout(): String {
        return runCatching {
            val f = File(filesDir, "mihomo/groups.json")
            if (f.exists()) org.json.JSONObject(f.readText()).optString("kernel") else ""
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: KernelSelector.MIHOMO
    }

    private suspend fun connect() {
        VpnController.update(VpnState.Connecting)

        val source = SettingsStore.activeContent {
            val f = File(filesDir, "probe-source.yaml")
            if (f.exists()) f.readText() else ""
        }
        if (source.isBlank()) {
            error("还没有订阅：请先在「订阅」页添加订阅链接或粘贴配置")
        }

        // 双内核：按用户设置（auto/mihomo/singbox）与订阅协议类型选择
        engine = KernelSelector.resolve(SettingsStore.kernel, source)
        FileLogger.i("vpn", "本次连接使用内核：$engine")

        if (engine == KernelSelector.SINGBOX) connectSingBox(source) else connectMihomo(source)
    }

    /** mihomo 路径（原有流程不变） */
    private suspend fun connectMihomo(source: String) {
        // 0. 清理可能残留的内核状态（上次连接失败/异常退出时）
        try {
            MihomoEngine.stop()
        } catch (_: Throwable) {
        }
        runCatching { SingBoxEngine.stop() }

        val ipv6 = SettingsStore.ipv6
        val stack = SettingsStore.tunStack
        val home = File(filesDir, "mihomo").apply { mkdirs() }

        // 0.5 先预取 Geo 数据：此时 TUN 还没建立，本 App 走物理网卡，DNS 正常。
        // 一旦 TUN 建立、而内核尚未启动，任何本 App 的域名解析都会指向虚拟 DNS 198.18.0.2 且超时。
        AssetPrefetcher.prepareGeo(home)

        // 1. 建立 TUN（授权已在 Activity 里通过 VpnService.prepare() 完成）
        val builder = Builder()
            .setSession("Kite")
            .setMtu(TUN_MTU)
            .addAddress(TUN_ADDR, 30)
            .addRoute("0.0.0.0", 0)
            .addRoute(TUN_DNS, 32)
            .addDnsServer(TUN_DNS)
            .setBlocking(false)
            .setMetered(false)
        if (ipv6) {
            builder.addAddress("fdfe:dcba:9876::1", 126).addRoute("::", 0)
        }
        // 与 FlClash / ClashMetaForAndroid 一致：本 App 不排除出 VPN，
        // 内核出站 socket 由 dialer.DefaultSocketHook → VpnService.protect(fd) 标记绕过 TUN。
        applyPerApp(builder)

        val newPfd = builder.establish() ?: error("VPN 授权被拒绝，或已有其他 VPN 正在运行")
        val fd = newPfd.detachFd()
        tunFd = fd
        pfd = newPfd
        FileLogger.i("vpn", "TUN 已建立，fd=$fd, ipv6=$ipv6, stack=$stack")

        // 2. 生成运行时配置（只取订阅里的节点，其余由 Kite 自控生成）
        val runtime = ConfigBuilder.build(
            sourceYaml = source,
            fd = fd,
            homeDir = home.absolutePath,
            ipv6 = ipv6,
            stack = stack,
            testUrl = SettingsStore.testUrl,
            mode = SettingsStore.mode,
            dnsMode = SettingsStore.dnsMode,
            customDns = SettingsStore.customDns,
            fakeIp = SettingsStore.fakeIp,
        )
        FileLogger.i("vpn", "配置已生成：${runtime.nodeCount} 个节点（控制端口 ${runtime.port}）")
        SettingsStore.lastConnected = true

        // 3. 启动内核（JNI 阻塞调用，直到 ApplyConfig 完成）
        // protect 回调必须在本 App 的 socket 进入内核前注册：dialer.DefaultSocketHook 会在
        // 内核每次 Dial / ListenPacket 时调用，把 fd 交给 VpnService.protect 绕过 TUN。
        MihomoEngine.start(home.absolutePath, runtime.configPath, MihomoEngine.Protector { fd ->
            protect(fd)
        })
        kernelStarted = true
        FileLogger.i("vpn", "mihomo 已启动（${MihomoEngine.protectStats()}），开始探测 /version（最多 10 秒）")

        // 4. 等控制面就绪（最多 10 秒）
        awaitControlPlane(runtime.port, runtime.secret)
        running = true
        val version = apiClientFromFiles()?.version().orEmpty().ifBlank { "mihomo" }
        VpnController.update(VpnState.Connected(version, runtime.port, KernelSelector.MIHOMO))
        updateNotification("已连接 · 内核 $version")
        FileLogger.i("vpn", "连接成功，内核版本 $version")

        // 5. 通知栏实时速率（§5.6：10 秒节流，§电量优化）
        startTrafficNotification(runtime.port, runtime.secret)
        // 6. 连接后出口自检（不阻塞连接流程）
        scope.launch { checkEgress(apiClientFromFiles() ?: return@launch) }
    }

    /** sing-box 路径：TUN 由内核 openTun 回调建立（控制反转） */
    private suspend fun connectSingBox(source: String) {
        // 0. 清理残留
        runCatching { MihomoEngine.stop() }
        SingBoxEngine.stop()
        singBoxPlatform?.closeTun()
        singBoxPlatform = null

        val ipv6 = SettingsStore.ipv6
        val stack = SettingsStore.tunStack
        val home = File(filesDir, "singbox").apply { mkdirs() }
        // srs 规则集预取（TUN 建立前；失败降级为内置国内域名直连）
        AssetPrefetcher.prepareSrs(home)

        // 1. 生成 sing-box JSON 配置（不含 TUN fd；openTun 回调时建立）
        val runtime = SingBoxConfigBuilder.build(
            sourceYaml = source,
            homeDir = home.absolutePath,
            ipv6 = ipv6,
            stack = stack,
            testUrl = SettingsStore.testUrl,
            dnsMode = SettingsStore.dnsMode,
            customDns = SettingsStore.customDns,
            fakeIp = SettingsStore.fakeIp,
        )
        FileLogger.i("vpn", "sing-box 配置已生成：${runtime.nodeCount} 个节点（控制端口 ${runtime.port}）")
        SettingsStore.lastConnected = true

        // 2. 初始化并启动内核（StartOrReloadService 内部回调 openTun 完成 VPN 隧道建立）
        SingBoxEngine.setup(this)
        val platform = SingBoxPlatform(this)
        singBoxPlatform = platform
        SingBoxEngine.start(
            configJson = File(runtime.configPath).readText(),
            platform = platform,
            context = this,
        )
        kernelStarted = true
        FileLogger.i("vpn", "sing-box 已启动，开始探测 /version（最多 10 秒）")

        // 3. 等控制面就绪（sing-box clash_api 与 mihomo REST 兼容）
        awaitControlPlane(runtime.port, runtime.secret)
        running = true
        val version = ClashApiClient(runtime.port, runtime.secret).version()
            ?: SingBoxEngine.version().ifBlank { "sing-box" }
        VpnController.update(VpnState.Connected(version, runtime.port, KernelSelector.SINGBOX))
        updateNotification("已连接 · 内核 $version")
        FileLogger.i("vpn", "连接成功，内核版本 $version")

        // 4. 通知栏速率 + 出口自检
        startTrafficNotification(runtime.port, runtime.secret)
        scope.launch { checkEgress(ClashApiClient(runtime.port, runtime.secret)) }
    }

    private suspend fun awaitControlPlane(port: Int, secret: String) {
        val api = ClashApiClient(port, secret)
        var version: String? = null
        for (i in 0 until 50) {
            version = api.version()
            if (version != null) break
            delay(200)
        }
        if (version == null) {
            error("内核启动超时：10 秒内控制面未就绪，请查看日志（files/ 下的 core.log）")
        }
    }

    /** VpnService.Builder 的分应用代理（两个内核共用同一份设置） */
    private fun applyPerApp(builder: Builder) {
        when (SettingsStore.appProxyMode) {
            "allow" -> {
                (SettingsStore.allowedApps + packageName).forEach {
                    runCatching { builder.addAllowedApplication(it) }
                }
            }
            "deny" -> {
                (SettingsStore.deniedApps - packageName).forEach {
                    runCatching { builder.addDisallowedApplication(it) }
                }
            }
            else -> Unit
        }
    }

    /** 通知栏速率刷新：只读 /traffic 第一帧，10 秒节流（§电量优化：2s→10s）；断开时由 doStop 取消。 */
    private fun startTrafficNotification(port: Int, secret: String) {
        notifJob?.cancel()
        val api = ClashApiClient(port, secret)
        notifJob = scope.launch {
            while (true) {
                delay(10_000)
                val t = api.traffic() ?: continue
                val down = t.optLong("down", 0)
                val up = t.optLong("up", 0)
                updateNotification("↓ ${Formatters.rate(down.toDouble())} · ↑ ${Formatters.rate(up.toDouble())}")
            }
        }
    }

    /** 连接后出口自检：确认入口组当前出口能访问 Google，并输出连接表验证 TUN 分流。 */
    private suspend fun checkEgress(api: ClashApiClient) {
        try {
            // url-test 首轮健康检查要几秒；启动瞬间自动组 now 还是成员列表第一个，
            // 过早测速会测到尚未被替换的初始节点，产生假失败。
            delay(5000)
            val proxies = api.proxies()
            // 入口组与自动组以配置生成时写下的 groups.json 为准（不再假定一定有 AUTO / PROXY）
            val layout = runCatching {
                val f = File(filesDir, "mihomo/groups.json")
                if (f.exists()) org.json.JSONObject(f.readText()) else null
            }.getOrNull()
            val entryName = layout?.optString("entry")?.takeIf { it.isNotBlank() } ?: "PROXY"
            val layoutGroups = layout?.optJSONArray("groups")?.let { a ->
                (0 until a.length()).mapNotNull { a.optString(it) }
            } ?: emptyList()
            val entry = proxies?.optJSONObject(entryName)
            val autoName = layoutGroups.firstOrNull { g ->
                val t = proxies?.optJSONObject(g)?.optString("type")
                t == "URLTest" || t == "Fallback"
            }
            val auto = autoName?.let { proxies?.optJSONObject(it) }
            FileLogger.i(
                "diag",
                "出口组 $entryName → ${entry?.optString("now").orEmpty()}，" +
                    "自动组 ${autoName ?: "无"} → ${auto?.optString("now").orEmpty()}"
            )
            val probeUrl = SettingsStore.testUrl.ifBlank { "https://www.gstatic.com/generate_204" }
            val probeTarget = entryName
            var (d, err) = api.delay(
                probeTarget,
                testUrl = probeUrl,
                timeoutMs = 8000,
            )
            if (d == null) {
                delay(3000)
                val retry = api.delay(
                    probeTarget,
                    testUrl = probeUrl,
                    timeoutMs = 8000,
                )
                d = retry.first
                err = retry.second
            }
            if (d != null) FileLogger.i("diag", "Google 出口自检：可达 ${d}ms")
            else FileLogger.w("diag", "Google 出口自检：失败 $err")

            FileLogger.i("diag", "内核 ${MihomoEngine.protectStats()}")
            val conns = api.connections() ?: return
            val arr = conns.optJSONArray("connections")
            FileLogger.i("diag", "连接表：活跃 ${arr?.length() ?: 0} 条")
            if (arr != null) {
                for (i in 0 until minOf(5, arr.length())) {
                    val c = arr.optJSONObject(i) ?: continue
                    val host = c.optJSONObject("metadata")?.optString("host").orEmpty()
                    val chain = c.optJSONArray("chains")?.let { a ->
                        (0 until a.length()).joinToString("→") { a.optString(it) }
                    }.orEmpty()
                    FileLogger.i("diag", "  连接[$i] $host 规则=${c.optString("rule")} 链路=$chain")
                }
            }
        } catch (t: Throwable) {
            FileLogger.w("diag", "自检异常：${t.javaClass.simpleName}: ${t.message}")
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
        notifJob?.cancel()
        notifJob = null

        val needKernelStop = kernelStarted || running
        kernelStarted = false
        running = false
        if (needKernelStop) SettingsStore.lastConnected = false

        // 断开立即删除控制面索引：轮询随即停止把已停服务误判为「已连接」
        runCatching { File(filesDir, "mihomo/api.json").delete() }

        try {
            pfd?.close()
        } catch (_: Throwable) {
        }
        pfd = null
        val fdToClose = tunFd
        tunFd = -1

        if (needKernelStop) {
            // 内核停止放到独立线程：Go 侧清理如果卡住，也不能拖住主线程 / stopSelf
            kernelStopping.set(true)
            Thread({
                try {
                    when (engine) {
                        KernelSelector.SINGBOX -> {
                            SingBoxEngine.stop()
                            // sing-box：fd 由 platform 持有的 pfd 管理，closeService 后统一关闭
                            singBoxPlatform?.closeTun()
                            singBoxPlatform = null
                        }
                        else -> {
                            MihomoEngine.stop()
                        }
                    }
                    FileLogger.i("vpn", "内核已停止（$engine）")
                } catch (t: Throwable) {
                    FileLogger.e("vpn", "停止内核失败", t)
                } finally {
                    // 注意（mihomo）：fd 交给内核后由 mihomo 在 Shutdown 时自己关闭。
                    // 这里绝对不能再 ParcelFileDescriptor.adoptFd(fd).close()：
                    // 该 fd 仍带 fdsan 所有权标记，adoptFd 会触发 fdsan abort（SIGABRT），
                    // 表现就是「点断开连接时 App 闪退」（Android 13 模拟器已复现并抓到堆栈）。
                    kernelStopping.set(false)
                }
            }, "kite-kernel-stop").start()
        } else if (fdToClose >= 0) {
            // 内核从未启动过：fd 刚 detach 出来、没交给 Go 也没被复用，adopt 后关闭即可
            runCatching { ParcelFileDescriptor.adoptFd(fdToClose).close() }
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
