package com.kite.proxy.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.VpnService
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.util.FileLogger
import libbox.CommandClient
import libbox.CommandClientHandler
import libbox.CommandClientOptions
import libbox.CommandServer
import libbox.Libbox
import libbox.LogEntry
import libbox.LogIterator
import libbox.OverrideOptions
import libbox.PlatformInterface
import libbox.SetupOptions
import java.io.File

/**
 * sing-box 引擎封装（第二内核）。
 *
 * 与 MihomoEngine 对齐的生命周期：setup → start(config) → stop。
 * 差异：TUN 由内核回调 [SingBoxPlatform.openTun] 建立（控制反转），VpnService 建
 * 隧道发生在 startOrReloadService 内部；fd 由 libbox 内部 dup，宿主持有的
 * ParcelFileDescriptor 在 closeService 之后关闭即可，不参与 adoptFd 游戏
 * （规避 mihomo 路径踩过的 fdsan 坑）。
 */
object SingBoxEngine {
    const val TAG = "sbox"

    @Volatile
    private var setupDone = false

    @Volatile
    private var server: CommandServer? = null

    @Volatile
    private var logClient: CommandClient? = null

    fun version(): String = runCatching { Libbox.version() }.getOrDefault("")

    /** 初始化 libbox 目录（幂等；切换内核 / 重连不会重复 setup） */
    fun setup(context: Context) {
        if (setupDone) return
        synchronized(this) {
            if (setupDone) return
            val base = File(context.filesDir, "singbox").apply { mkdirs() }
            val work = File(base, "work").apply { mkdirs() }
            val temp = File(context.cacheDir, "singbox").apply { mkdirs() }
            val opts = SetupOptions().apply {
                basePath = base.absolutePath
                workingPath = work.absolutePath
                tempPath = temp.absolutePath
                fixAndroidStack = true
            }
            Libbox.setup(opts)
            setupDone = true
            FileLogger.i(TAG, "libbox 已初始化（${version()}）")
        }
    }

    /**
     * 启动内核。platform 由 VpnService 实现（openTun / protect）。
     * 返回后控制面（clash_api）可能还没就绪，调用方需轮询 /version。
     */
    fun start(configJson: String, platform: PlatformInterface, context: Context) {
        stop()
        val handler = Handler()
        val cs = CommandServer(handler, platform)
        cs.start()
        server = cs
        // 注意：libbox 的 StartOrReloadService 直接解引用 options，不能传 null
        cs.startOrReloadService(configJson, OverrideOptions())
        // 日志订阅必须在 startOrReloadService 之后：否则实例尚未创建，
        // GetDefaultLogLevel 返回 os.ErrInvalid 导致命令通道立刻断开
        startLogClient(context)
        FileLogger.i(TAG, "sing-box 已启动")
    }

    /** 停止内核（幂等，线程安全；耗时操作，调用方放后台线程） */
    fun stop() {
        runCatching { logClient?.disconnect() }
        logClient = null
        val s = server
        server = null
        if (s != null) {
            runCatching { s.closeService() }.onFailure { FileLogger.w(TAG, "closeService: ${it.message}") }
            runCatching { s.close() }
            FileLogger.i(TAG, "sing-box 已停止")
        }
    }

    /** 是否已启动 */
    val isRunning: Boolean get() = server != null

    /** 订阅 libbox 日志流，写入 files/singbox/logs/core.log（与 mihomo 的 core.log 对齐） */
    private fun startLogClient(context: Context) {
        val logFile = File(File(context.filesDir, "singbox"), "logs").apply { mkdirs() }
            .let { File(it, "core.log") }
        runCatching { logFile.writeText("") }
        val handler = object : CommandClientHandler {
            override fun writeLogs(messages: LogIterator?) {
                if (messages == null) return
                runCatching {
                    val sb = StringBuilder()
                    for (i in 0 until messages.len()) {
                        val e = messages.next() as? LogEntry ?: continue
                        sb.append(e.message).append('\n')
                    }
                    logFile.appendText(sb.toString())
                }
            }
            override fun clearLogs() { runCatching { logFile.writeText("") } }
            override fun connected() {}
            override fun disconnected(message: String?) {
                FileLogger.i(TAG, "命令通道断开：${message ?: ""}")
            }
            override fun initializeClashMode(modeList: libbox.StringIterator?, currentMode: String?) {}
            override fun updateClashMode(newMode: String?) {}
            override fun setDefaultLogLevel(level: Int) {}
            override fun writeStatus(message: libbox.StatusMessage?) {}
            override fun writeGroups(message: libbox.OutboundGroupIterator?) {}
            override fun writeOutbounds(message: libbox.OutboundGroupItemIterator?) {}
            override fun writeConnectionEvents(events: libbox.ConnectionEvents?) {}
        }
        val options = CommandClientOptions().apply { addCommand(Libbox.CommandLog) }
        val client = CommandClient(handler, options)
        client.connect()
        logClient = client
    }

    /** CommandServerHandler：内核自主退出时通知 VpnController */
    private class Handler : libbox.CommandServerHandler {
        override fun serviceStop() {
            FileLogger.i(TAG, "内核服务已退出")
            com.kite.proxy.service.VpnController.update(com.kite.proxy.service.VpnState.Disconnected)
        }
        override fun serviceReload() {}
        override fun getSystemProxyStatus(): libbox.SystemProxyStatus =
            libbox.SystemProxyStatus().apply {
                available = false
                enabled = false
            }
        override fun setSystemProxyEnabled(enabled: Boolean) {}
        override fun writeDebugMessage(message: String) {
            FileLogger.i(TAG, "debug: $message")
        }
        override fun connectSSHAgent(): Int = -1
        override fun triggerNativeCrash() {}
    }
}

/**
 * libbox.PlatformInterface 的 Kite 实现：把 VpnService 的能力（建 TUN / protect）交给内核。
 * 只实现核心路径；bridge / shell / tailscale 等高级特性一律返回空实现。
 */
class SingBoxPlatform(private val service: VpnService) : PlatformInterface {
    private val tag = "sbox-if"
    private var tunPfd: java.io.Closeable? = null
    private var tunFd: Int = -1

    fun closeTun() {
        FileLogger.i(tag, "protect 统计 ok=$protectOk fail=$protectFail")
        runCatching { tunPfd?.close() }
        tunPfd = null
        tunFd = -1
    }

    override fun openTun(options: libbox.TunOptions): Int {
        val builder = service.Builder()
            .setSession("Kite")
            .setMtu(options.mtu)
            // 地址与 SingBoxConfigBuilder 生成的 tun.address 严格一致
            .addAddress("198.18.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addRoute("198.18.0.2", 32)
            .addDnsServer("198.18.0.2")
            .setBlocking(false)
            .setMetered(false)
        if (options.inet6Address?.hasNext() == true || options.inet6RouteAddress?.hasNext() == true) {
            builder.addAddress("fdfe:dcba:9876::1", 126).addRoute("::", 0)
        }
        // 分应用代理：始终把 Kite 自身排除在 VPN 路由之外。
        // Android 上 sing-box 禁止 route.auto_detect_interface，ProtectFunc() 不会挂到出站 socket，
        // 若不排除自身，内核发往代理的出站包会被 TUN 重新捕获形成回环（官方 libbox Android 同样排除自身包名）。
        when (SettingsStore.appProxyMode) {
            "allow" -> {
                SettingsStore.allowedApps.forEach {
                    runCatching { builder.addAllowedApplication(it) }
                }
            }
            "deny" -> {
                (SettingsStore.deniedApps + service.packageName).forEach {
                    runCatching { builder.addDisallowedApplication(it) }
                }
            }
            else -> builder.addDisallowedApplication(service.packageName)
        }
        val pfd = builder.establish() ?: error("VPN 授权被拒绝，或已有其他 VPN 正在运行")
        tunPfd = pfd
        tunFd = pfd.fd
        FileLogger.i(tag, "openTun 完成 fd=${pfd.fd} mtu=${options.mtu}")
        // libbox 内部会 dup 该 fd；宿主保留 pfd 引用，停止时统一关闭
        return tunFd
    }

    private var protectOk = 0
    private var protectFail = 0

    override fun autoDetectInterfaceControl(fd: Int) {
        if (service.protect(fd)) {
            protectOk++
            if (protectOk == 1 || protectOk % 20 == 0) FileLogger.i(tag, "protect ok=$protectOk fd=$fd")
        } else {
            protectFail++
            FileLogger.w(tag, "protect 失败 fd=$fd")
            throw IllegalStateException("protect failed")
        }
    }

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true
    override fun includeAllNetworks(): Boolean = false
    override fun underNetworkExtension(): Boolean = false
    override fun underAppStore(): Boolean = false
    override fun usePlatformBridge(): Boolean = false
    override fun usePlatformShell(): Boolean = false

    override fun localDNSTransport(): libbox.LocalDNSTransport? = null
    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int,
    ): libbox.ConnectionOwner =
        // libbox 的 platformInterfaceWrapper.FindConnectionOwner 会直接解引用返回值，
        // 返回 null 会触发 Go nil pointer panic；无法归属时返回空对象即可
        libbox.ConnectionOwner().apply {
            userId = -1
            userName = ""
            processPath = ""
            setAndroidPackageNames(stringIter(emptyList()))
        }

    private fun stringIter(values: List<String>): libbox.StringIterator =
        object : libbox.StringIterator {
            private var pos = 0
            override fun len(): Int = values.size
            override fun hasNext(): Boolean = pos < values.size
            override fun next(): String = values[pos++]
        }

    override fun getInterfaces(): libbox.NetworkInterfaceIterator {
        val list = ArrayList<libbox.NetworkInterface>()
        runCatching {
            for (ni in java.net.NetworkInterface.getNetworkInterfaces()) {
                if (ni.name == "tun0" || ni.isLoopback) continue
                val addrs = ArrayList<String>()
                for (ia in ni.interfaceAddresses) {
                    val addr = ia.address
                    if (addr is java.net.Inet4Address || addr is java.net.Inet6Address) {
                        // Java 的 Inet6Address.hostAddress 可能带 %iface 区域后缀，
                        // libbox 用 netip.MustParsePrefix 解析，IPv6 zone 会 panic
                        val host = addr.hostAddress?.substringBefore('%') ?: continue
                        addrs.add("$host/${ia.networkPrefixLength}")
                    }
                }
                var flags = 0
                if (ni.isUp) flags = flags or 0x1 or 0x40 // IFF_UP | IFF_RUNNING
                if (ni.isLoopback) flags = flags or 0x8 else flags = flags or 0x2 or 0x1000
                val type = when {
                    ni.name.startsWith("wlan") -> Libbox.InterfaceTypeWIFI
                    ni.name.startsWith("rmnet") || ni.name.startsWith("ccmn") -> Libbox.InterfaceTypeCellular
                    ni.name.startsWith("eth") -> Libbox.InterfaceTypeEthernet
                    else -> Libbox.InterfaceTypeOther
                }
                list.add(
                    libbox.NetworkInterface().apply {
                        index = ni.index
                        mtu = ni.mtu
                        name = ni.name
                        addresses = stringIter(addrs)
                        this.flags = flags
                        this.type = type
                        dnsServer = stringIter(emptyList())
                        gateway = stringIter(emptyList())
                        metered = false
                    }
                )
            }
        }.onFailure { FileLogger.w(tag, "枚举网卡失败：${it.message}") }
        return object : libbox.NetworkInterfaceIterator {
            private var pos = 0
            override fun hasNext(): Boolean = pos < list.size
            override fun next(): libbox.NetworkInterface = list[pos++]
        }
    }

    override fun readWIFIState(): libbox.WIFIState? = null
    override fun clearDNSCache() {}
    override fun sendNotification(notification: libbox.Notification?) {}
    override fun cancelNotification(identifier: String?, typeId: Int) {}
    private var defaultIfListener: libbox.InterfaceUpdateListener? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /**
     * libbox 的 UsePlatformNetworkInterfaces() 恒为 true，且默认接口完全由
     * [startDefaultInterfaceMonitor] 上报；不实现会让所有出站报
     * "no available network interface"。
     */
    override fun startDefaultInterfaceMonitor(listener: libbox.InterfaceUpdateListener?) {
        defaultIfListener = listener
        registerMyInterface("tun0")
        val cm = service.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = reportDefaultInterface(cm)
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
                reportDefaultInterface(cm)
            override fun onLost(network: Network) = reportDefaultInterface(cm)
        }
        networkCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
        reportDefaultInterface(cm)
    }

    private fun reportDefaultInterface(cm: ConnectivityManager) {
        val listener = defaultIfListener ?: return
        val active = runCatching { cm.activeNetwork }.getOrNull() ?: return
        val lp = cm.getLinkProperties(active) ?: return
        val name = lp.interfaceName ?: return
        // VPN 建立后 Android 会把 tun0 作为默认网络；绝不能把 tun0 上报给内核，
        // 否则出站流量会被绑回 TUN 形成回环，应保持底层物理网卡（eth0/wlan0）作为默认出口
        if (name == "tun0") {
            FileLogger.i(tag, "忽略 VPN 自身默认网卡 $name")
            return
        }
        val index = runCatching { java.net.NetworkInterface.getByName(name)?.index ?: -1 }.getOrDefault(-1)
        val metered = runCatching { cm.isActiveNetworkMetered }.getOrDefault(false)
        FileLogger.i(tag, "默认网卡更新：$name index=$index metered=$metered")
        runCatching { listener.updateDefaultInterface(name, index, metered, false) }
    }

    override fun closeDefaultInterfaceMonitor(listener: libbox.InterfaceUpdateListener?) {
        val cm = service.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        networkCallback?.let { cb -> runCatching { cm?.unregisterNetworkCallback(cb) } }
        networkCallback = null
        if (defaultIfListener === listener) defaultIfListener = null
    }
    override fun startNeighborMonitor(listener: libbox.NeighborUpdateListener?) {}
    override fun closeNeighborMonitor(listener: libbox.NeighborUpdateListener?) {}
    override fun registerMyInterface(name: String?) {}
    override fun createBridge(options: libbox.BridgeOptions?): libbox.BridgeSession? = null
    override fun openShellSession(
        user: libbox.PlatformUser?,
        name: String?,
        arguments: libbox.StringIterator?,
        workingDirectory: String?,
        stdIn: Int,
        stdOut: Int,
    ): libbox.ShellSession? = null
    override fun lookupUser(sourceAddress: String?): libbox.PlatformUser? = null
    override fun lookupSFTPServer(): String? = null
    override fun readSystemSSHHostKey(): String? = null
    override fun tailscaleHostname(): String? = null
    override fun checkPlatformShell() {}
}
