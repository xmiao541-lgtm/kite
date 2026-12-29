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

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                scope.launch {
                    stopVpn()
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
    }

    private suspend fun stopVpn() {
        withContext(Dispatchers.IO) { doStop() }
    }

    /** 幂等：内核 stop → 关闭 TUN fd → 移除通知。 */
    private fun doStop() {
        if (kernelStarted || running) {
            try {
                MihomoEngine.stop()
                FileLogger.i("vpn", "内核已停止")
            } catch (t: Throwable) {
                FileLogger.e("vpn", "停止内核失败", t)
            }
            kernelStarted = false
        }
        running = false
        try {
            pfd?.close()
        } catch (_: Throwable) {
        }
        pfd = null
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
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
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(text), type)
    }

    private fun updateNotification(text: String) {
        try {
            NotificationManagerCompat.from(this).notify(NOTIF_ID, buildNotification(text))
        } catch (_: Throwable) {
        }
    }
}
