package com.kite.proxy.ui

import android.content.Context
import com.kite.proxy.core.ClashApiClient
import com.kite.proxy.data.prefs.ProfileMeta
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.data.traffic.DailyTrafficStore
import com.kite.proxy.parser.FetchedSubscription
import com.kite.proxy.parser.SubscriptionFetcher
import com.kite.proxy.parser.SubscriptionParser
import com.kite.proxy.service.VpnController
import com.kite.proxy.service.VpnState
import com.kite.proxy.service.reconciledVpnState
import com.kite.proxy.util.FileLogger
import com.kite.proxy.util.Redactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class NodeItem(
    val name: String,
    val type: String,
    val delay: Int?,
    val selected: Boolean,
)

data class ProfileUpdateResult(val error: String?, val changed: Boolean)

/** 一条实时连接（来自内核 /connections）：host 优先，缺省时用目标 IP；chain 为实际出口节点 */
data class LiveConn(
    val host: String,
    val network: String,
    val rule: String,
    val chain: String,
    val up: Long,
    val down: Long,
) {
    val total: Long get() = up + down
}

/** 策略组（Clash proxy-group）：type 为内核返回的 Selector / URLTest / Fallback / LoadBalance / Relay */
data class GroupItem(
    val name: String,
    val type: String,
    val now: String,
    val all: List<String>,
    val isEntry: Boolean,
)

private data class GroupLayout(val entry: String, val groups: List<String>, val nodes: List<String>, val kernel: String = "mihomo")

data class KiteUiState(
    val vpnState: VpnState = VpnState.Disconnected,
    val mode: String = "rule",
    val theme: String = "system",
    val currentNode: String = "",
    val autoNode: String = "",
    val nodes: List<NodeItem> = emptyList(),
    val groups: List<GroupItem> = emptyList(),
    val entryGroup: String = "PROXY",
    val upRate: Long = 0,
    val downRate: Long = 0,
    val upTotal: Long = 0,
    val downTotal: Long = 0,
    val todayUp: Long = 0,
    val todayDown: Long = 0,
    val connections: Int = 0,
    val speedHistory: List<Int> = emptyList(),
    val upHistory: List<Int> = emptyList(),
    val connectedAt: Long = 0,
    val liveConns: List<LiveConn> = emptyList(),
    val activeProfile: ProfileMeta? = null,
    val profiles: List<ProfileMeta> = emptyList(),
    val coreVersion: String = "",
    val coreLog: List<String> = emptyList(),
)

/**
 * UI 状态中心：所有页面只读 ui StateFlow、只调这里的方法。
 * 不依赖 ViewModel 库，避免额外依赖；生命周期由 KiteApp 单例持有。
 */
object KiteStore {
    private val _ui = MutableStateFlow(KiteUiState())
    val ui: StateFlow<KiteUiState> = _ui.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    private var appCtx: Context? = null
    private val delayMap = HashMap<String, Int>()
    private val delayLock = Any()

    /** 界面是否在前台：后台时轮询大幅降频（省电，§电量优化） */
    @Volatile
    private var foreground = false

    /** MainActivity / 生命周期注册前后台切换；进入前台后立即触发一次全量轮询 */
    fun setForeground(v: Boolean) {
        val was = foreground
        foreground = v
        if (v && !was) {
            scope.launch { runCatching { poll() } }
        }
    }

    fun start(context: Context) {
        appCtx = context.applicationContext
        _ui.update { it.copy(profiles = SettingsStore.list(), mode = SettingsStore.mode, theme = SettingsStore.theme) }
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (true) {
                try {
                    // 自适应轮询：前台 1.5s 全量；后台连接中 20s 只查流量（省电）；后台未连接 30s
                    val connected = _ui.value.vpnState is VpnState.Connected
                    val light = !foreground && connected
                    poll(light)
                    delay(
                        when {
                            foreground -> 1500L
                            light -> 20_000L
                            else -> 30_000L
                        }
                    )
                } catch (t: Throwable) {
                    FileLogger.e("ui", "状态轮询异常：${t.javaClass.simpleName}: ${t.message}", t)
                }
            }
        }
    }

    fun apiClient(): ClashApiClient? {
        val ctx = appCtx ?: return null
        val f = File(ctx.filesDir, "mihomo/api.json")
        if (!f.exists()) return null
        return runCatching {
            val jo = JSONObject(f.readText())
            ClashApiClient(jo.getInt("port"), jo.getString("secret"))
        }.getOrNull()
    }

    /** 读取配置生成时写下的分组布局（入口组 / 组顺序 / 节点顺序）；旧配置没有该文件时返回 null */
    private fun readLayout(ctx: Context): GroupLayout? {
        val f = File(ctx.filesDir, "mihomo/groups.json")
        if (!f.exists()) return null
        return runCatching {
            val jo = JSONObject(f.readText())
            val groups = jo.optJSONArray("groups")
            val nodes = jo.optJSONArray("nodes")
            GroupLayout(
                entry = jo.optString("entry").ifBlank { "PROXY" },
                groups = (0 until (groups?.length() ?: 0)).mapNotNull { groups?.optString(it) },
                nodes = (0 until (nodes?.length() ?: 0)).mapNotNull { nodes?.optString(it) },
                kernel = jo.optString("kernel").ifBlank { "mihomo" },
            )
        }.getOrNull()
    }

    /**
     * 轮询内核状态。
     * light=true（后台省电模式）：只查 /traffic 维持速率与日流量统计，跳过 proxies/connections/configs。
     * 回到前台的第一拍会以全量模式执行（setForeground 触发）。
     */
    private suspend fun poll(light: Boolean = false) {
        val ctx = appCtx ?: return
        val rawState = VpnController.state.value
        val api = apiClient()
        val coreVersion = if (light) null else api?.version()
        val state = reconciledVpnState(rawState, coreVersion, api?.port ?: 0, readLayout(ctx)?.kernel ?: "mihomo")
        if (state != rawState && state is VpnState.Connected) {
            VpnController.update(state)
            FileLogger.i("ui", "状态已按控制面校正：已连接（内核 ${state.version}，端口 ${state.port}）")
        }

        if (light) {
            // 轻量轮询：只读一帧流量
            val traffic = api?.traffic()
            val up = traffic?.optLong("up", 0) ?: 0
            val down = traffic?.optLong("down", 0) ?: 0
            val (todayUp, todayDown) = DailyTrafficStore.sample(up, down)
            _ui.update { prev ->
                prev.copy(
                    upRate = up,
                    downRate = down,
                    upTotal = traffic?.optLong("upTotal", prev.upTotal) ?: prev.upTotal,
                    downTotal = traffic?.optLong("downTotal", prev.downTotal) ?: prev.downTotal,
                    todayUp = todayUp,
                    todayDown = todayDown,
                    speedHistory = (prev.speedHistory + down.toInt()).takeLast(60),
                    upHistory = (prev.upHistory + up.toInt()).takeLast(60),
                )
            }
            return
        }

        // 内核日志每轮都读（连接失败时也能看到原因）
        val coreFile = File(ctx.filesDir, "mihomo/logs/core.log")
        val coreLog = if (coreFile.exists()) {
            runCatching { coreFile.readLines().takeLast(60) }.getOrDefault(emptyList())
        } else emptyList()

        if (state !is VpnState.Connected) {
            delayMap.clear()
            _ui.update { prev ->
                if (prev.vpnState is VpnState.Connected) DailyTrafficStore.flushOnDisconnect()
                prev.copy(
                    vpnState = state,
                    mode = SettingsStore.mode,
                    theme = SettingsStore.theme,
                    currentNode = "",
                    autoNode = "",
                    nodes = emptyList(),
                    groups = emptyList(),
                    entryGroup = "PROXY",
                    upRate = 0,
                    downRate = 0,
                    upTotal = 0,
                    downTotal = 0,
                    todayUp = DailyTrafficStore.today().first,
                    todayDown = DailyTrafficStore.today().second,
                    connections = 0,
                    speedHistory = emptyList(),
                    upHistory = emptyList(),
                    connectedAt = 0,
                    liveConns = emptyList(),
                    activeProfile = SettingsStore.list().firstOrNull { it.id == SettingsStore.activeId() },
                    coreVersion = "",
                    coreLog = coreLog,
                    profiles = SettingsStore.list(),
                )
            }
            return
        }

        if (api == null) {
            _ui.update { it.copy(vpnState = state, coreLog = coreLog) }
            return
        }
        val px = api.proxies()
        val traffic = api.traffic()
        val conns = api.connections()
        val configs = api.configs()
        val mode = configs?.optString("mode")?.takeIf { it.isNotBlank() } ?: SettingsStore.mode
        val now = synchronized(delayLock) { delayMap.toMap() }

        val layout = readLayout(ctx)
        // 实时连接：按累计流量取前 8 条，供首页迷你列表展示
        val connArr = conns?.optJSONArray("connections")
        val liveConns = if (connArr != null) {
            (0 until connArr.length()).mapNotNull { i ->
                val c = connArr.optJSONObject(i) ?: return@mapNotNull null
                val md = c.optJSONObject("metadata")
                val host = md?.optString("host").orEmpty()
                LiveConn(
                    host = host.ifBlank { md?.optString("destinationIP").orEmpty() },
                    network = md?.optString("network").orEmpty(),
                    rule = c.optString("rule"),
                    chain = c.optJSONArray("chains")?.optString(0).orEmpty(),
                    up = c.optLong("upload"),
                    down = c.optLong("download"),
                )
            }.sortedByDescending { it.total }.take(8)
        } else emptyList()
        _ui.update { prev ->
            var nodes = emptyList<NodeItem>()
            var current = ""
            var auto = ""
            var groups = emptyList<GroupItem>()
            var entryName = layout?.entry ?: "PROXY"
            if (px != null) {
                val groupTypes = setOf("Selector", "URLTest", "Fallback", "LoadBalance", "Relay")
                val ordered = (layout?.groups ?: listOf("PROXY", "AUTO")).filter { px.optJSONObject(it) != null }
                groups = ordered.map { gname ->
                    val o = px.optJSONObject(gname)!!
                    GroupItem(
                        name = gname,
                        type = o.optString("type"),
                        now = o.optString("now"),
                        all = o.optJSONArray("all")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it) } } ?: emptyList(),
                        isEntry = gname == entryName,
                    )
                }
                val entry = groups.firstOrNull { it.isEntry }
                    ?: groups.firstOrNull { it.type == "Selector" }
                    ?: groups.firstOrNull()
                if (entry != null) entryName = entry.name
                // 入口组当前值可能是子策略组（如「节点选择 → 自动选择 → 香港01」），沿链路解析到真实节点
                fun resolve(start: String): String {
                    var cur = start
                    var depth = 0
                    while (depth++ < 8) {
                        val g = groups.firstOrNull { it.name == cur } ?: break
                        val next = g.now
                        if (next.isBlank() || next == cur) break
                        cur = next
                    }
                    return cur
                }
                current = entry?.let { resolve(it.now) } ?: ""
                auto = px.optJSONObject("AUTO")?.optString("now").orEmpty()
                    .ifBlank { groups.firstOrNull { it.type == "URLTest" }?.now.orEmpty() }
                val entryNodes = entry?.all?.filter { px.optJSONObject(it)?.optString("type") !in groupTypes } ?: emptyList()
                val nodeOrder = layout?.nodes?.takeIf { it.isNotEmpty() } ?: entryNodes
                nodes = nodeOrder.filter { px.optJSONObject(it) != null }.map { name ->
                    val hist = px.optJSONObject(name)?.optJSONArray("history")
                    val d = now[name] ?: (
                        if (hist != null && hist.length() > 0)
                            hist.optJSONObject(hist.length() - 1)?.optInt("delay", -1)?.takeIf { it > 0 }
                        else null
                        )
                    NodeItem(
                        name = name,
                        type = px.optJSONObject(name)?.optString("type").orEmpty(),
                        delay = d,
                        selected = name == current,
                    )
                }
            }
            val up = traffic?.optLong("up", 0) ?: 0
            val down = traffic?.optLong("down", 0) ?: 0
            val (todayUp, todayDown) = DailyTrafficStore.sample(up, down)
            val history = (prev.speedHistory + down.toInt()).takeLast(60)
            val upHist = (prev.upHistory + up.toInt()).takeLast(60)
            val connectedAt = if (prev.connectedAt > 0) prev.connectedAt else System.currentTimeMillis()
            prev.copy(
                vpnState = state,
                mode = mode,
                theme = SettingsStore.theme,
                currentNode = current,
                autoNode = auto,
                nodes = nodes,
                groups = groups,
                entryGroup = entryName,
                upRate = up,
                downRate = down,
                upTotal = conns?.optLong("uploadTotal", 0) ?: prev.upTotal,
                downTotal = conns?.optLong("downloadTotal", 0) ?: prev.downTotal,
                todayUp = todayUp,
                todayDown = todayDown,
                connections = conns?.optJSONArray("connections")?.length() ?: 0,
                speedHistory = history,
                upHistory = upHist,
                connectedAt = connectedAt,
                liveConns = liveConns,
                activeProfile = SettingsStore.list().firstOrNull { it.id == SettingsStore.activeId() },
                coreVersion = state.version,
                coreLog = coreLog,
                profiles = SettingsStore.list(),
            )
        }
    }

    /** 手动选节点：优先写入口组（如「节点选择」），其次任一包含该节点的手动组 */
    fun selectNode(name: String) = scope.launch {
        val api = apiClient() ?: return@launch
        val s = _ui.value
        val entry = s.groups.firstOrNull { it.isEntry } ?: s.groups.firstOrNull { it.type == "Selector" }
        val target = when {
            entry != null && name in entry.all -> entry.name
            else -> s.groups.firstOrNull { it.type == "Selector" && name in it.all }?.name ?: "PROXY"
        }
        if (api.select(target, name)) {
            FileLogger.i("ui", "已切换 $target → $name")
            poll()
        } else {
            FileLogger.w("ui", "切换出口失败：$target → $name")
        }
    }

    /** 在指定策略组里手动选择某一项（节点或子策略组） */
    fun selectGroupOption(group: String, option: String) = scope.launch {
        val api = apiClient() ?: return@launch
        if (api.select(group, option)) {
            FileLogger.i("ui", "策略组 $group 选择 → $option")
            poll()
        } else {
            FileLogger.w("ui", "策略组切换失败：$group → $option")
        }
    }

    fun testNode(name: String) = scope.launch {
        val api = apiClient() ?: return@launch
        val (d, err) = api.delay(name, SettingsStore.testUrl, 5000)
        synchronized(delayLock) {
            if (d != null) delayMap[name] = d else delayMap.remove(name)
        }
        if (d == null) FileLogger.w("ui", "测速失败 $name：$err")
        poll()
    }

    fun testAll() = scope.launch {
        val api = apiClient() ?: return@launch
        val names = _ui.value.nodes.map { it.name }
        val sem = Semaphore(8)
        for (name in names) {
            scope.launch {
                sem.withPermit {
                    val (d, _) = api.delay(name, SettingsStore.testUrl, 5000)
                    synchronized(delayLock) {
                        if (d != null) delayMap[name] = d else delayMap.remove(name)
                    }
                    poll()
                }
            }
        }
    }

    fun setMode(mode: String) = scope.launch {
        SettingsStore.mode = mode
        apiClient()?.patchMode(mode)
        poll()
    }

    fun closeConnections() = scope.launch {
        if (apiClient()?.closeAllConnections() == true) {
            FileLogger.i("ui", "已断开全部活动连接")
            poll()
        }
    }

    /** 导入订阅链接 / 粘贴 YAML / 粘贴节点 URI；返回错误文本或 null */
    suspend fun importSource(input: String): String? = withContext(Dispatchers.IO) {
        val raw = input.trim()
        if (raw.isEmpty()) return@withContext "请输入订阅链接或配置内容"
        try {
            val isUrl = raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)
            val fetched = if (isUrl) SubscriptionFetcher.fetch(raw) else FetchedSubscription(raw)
            val yaml = SubscriptionParser.toYaml(fetched.raw)
            val count = SubscriptionParser.nodeCount(yaml)
            if (count == 0) return@withContext "订阅里没有解析到代理节点"
            val host = raw.substringAfter("://").substringBefore('/').take(40)
            val name = fetched.title?.take(60) ?: if (isUrl) host else "手动导入"
            val sourceUrl = if (isUrl) raw else ""
            val meta = SettingsStore.save(name, sourceUrl, yaml, count, fetched.info?.toJson())
            // 兼容旧版服务的兜底文件
            appCtx?.let { File(it.filesDir, "probe-source.yaml").writeText(yaml) }
            FileLogger.i("ui", "已导入订阅「${meta.name}」，${meta.nodeCount} 个节点")
            _ui.update { it.copy(profiles = SettingsStore.list()) }
            null
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            FileLogger.e("ui", "导入订阅失败", t)
            t.message ?: "导入失败"
        }
    }

    suspend fun refreshProfile(id: String): ProfileUpdateResult = withContext(Dispatchers.IO) {
        val profile = SettingsStore.load(id)
            ?: return@withContext ProfileUpdateResult("订阅不存在", false)
        val url = profile.sourceUrl
        if (url.isBlank()) return@withContext ProfileUpdateResult("手动导入的配置无法在线更新", false)
        try {
            val fetched = SubscriptionFetcher.fetch(url)
            val yaml = SubscriptionParser.toYaml(fetched.raw)
            val count = SubscriptionParser.nodeCount(yaml)
            if (count == 0) return@withContext ProfileUpdateResult("远端订阅没有可用节点", false)
            val changed = SettingsStore.updateContent(id, yaml, count, fetched.info?.toJson())
            if (changed && SettingsStore.activeId() == id) {
                appCtx?.let { File(it.filesDir, "probe-source.yaml").writeText(yaml) }
            }
            FileLogger.i("ui", "订阅「${profile.meta.name}」${if (changed) "已更新" else "无变化"}：$count 个节点")
            _ui.update { it.copy(profiles = SettingsStore.list()) }
            ProfileUpdateResult(null, changed)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            FileLogger.w("ui", "更新订阅失败：${t.message}")
            ProfileUpdateResult(t.message ?: "更新失败", false)
        }
    }

    suspend fun updateProfile(id: String): String? = refreshProfile(id).error

    /** 读取订阅明文链接（用于编辑/复制/导出；元数据里的 urlEnc 是 Keystore 加密的） */
    fun profileUrl(id: String): String = runCatching {
        SettingsStore.load(id)?.sourceUrl.orEmpty()
    }.getOrDefault("")

    /** 编辑订阅链接与名称，并立即按新链接拉取更新；返回错误信息（null = 成功） */
    suspend fun editProfileUrl(id: String, name: String, rawUrl: String): String? = withContext(Dispatchers.IO) {
        val url = rawUrl.trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            return@withContext "请输入以 http:// 或 https:// 开头的订阅链接"
        }
        if (SettingsStore.list().none { it.id == id }) return@withContext "订阅不存在"
        try {
            val fetched = SubscriptionFetcher.fetch(url)
            val yaml = SubscriptionParser.toYaml(fetched.raw)
            val count = SubscriptionParser.nodeCount(yaml)
            if (count == 0) return@withContext "新链接没有解析到代理节点"
            val finalName = name.ifBlank { fetched.title ?: url.substringAfter("://").substringBefore('/').take(40) }
            val meta = SettingsStore.updateSourceUrl(id, finalName, url, yaml, count, fetched.info?.toJson())
                ?: return@withContext "订阅不存在"
            if (SettingsStore.activeId() == id) {
                appCtx?.let { File(it.filesDir, "probe-source.yaml").writeText(yaml) }
            }
            FileLogger.i("ui", "已编辑订阅链接「${meta.name}」，$count 个节点")
            _ui.update { it.copy(profiles = SettingsStore.list()) }
            null
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            FileLogger.w("ui", "编辑订阅链接失败：${t.message}")
            t.message ?: "拉取订阅失败"
        }
    }

    /** 导出全部订阅链接：每行一条，注释保留订阅名 */
    fun exportSubscriptionLinks(): String {
        val lines = mutableListOf("# Kite 订阅链接导出")
        for (meta in SettingsStore.list()) {
            val url = profileUrl(meta.id)
            if (url.isNotBlank()) {
                lines += "# ${meta.name}"
                lines += url
            }
        }
        return lines.joinToString("\n") + "\n"
    }

    fun setProfileAutoUpdate(id: String, enabled: Boolean) = scope.launch {
        SettingsStore.setProfileAutoUpdate(id, enabled)
        _ui.update { it.copy(profiles = SettingsStore.list()) }
    }

    fun setActiveProfile(id: String) = scope.launch {
        SettingsStore.setActiveId(id)
        val profile = SettingsStore.load(id)
        if (profile != null) {
            appCtx?.let { File(it.filesDir, "probe-source.yaml").writeText(profile.content) }
        }
        _ui.update { it.copy(profiles = SettingsStore.list()) }
    }

    fun deleteProfile(id: String) = scope.launch {
        SettingsStore.delete(id)
        _ui.update { it.copy(profiles = SettingsStore.list()) }
    }

    /** 生成脱敏诊断：返回 (精简剪贴板文本, 完整文件路径)；控制面请求必须在 IO 线程执行 */
    suspend fun exportDiagnostics(context: Context): Pair<String, String> = withContext(Dispatchers.IO) {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        val kiteAll = runCatching { File(context.filesDir, "logs/kite.log").readText() }.getOrDefault("（无）")
        val coreAll = runCatching { File(context.filesDir, "mihomo/logs/core.log").readText() }.getOrDefault("（无）")
        val coreHead = coreAll.lines().take(40).joinToString("\n")
        val cfgAll = runCatching { File(context.filesDir, "mihomo/config.yaml").readText() }.getOrDefault("（无）")

        var inProxies = false
        val topKey = Regex("^[A-Za-z0-9_.-]+:(\\s|$)")
        val cfgBrief = cfgAll.lines().filter { line ->
            when {
                line == "proxies:" -> { inProxies = true; false }
                inProxies && topKey.matches(line) -> { inProxies = false; true }
                inProxies -> false
                else -> true
            }
        }.joinToString("\n")

        val api = apiClient()
        val live = StringBuilder()
        if (api == null) {
            live.appendLine("控制面未就绪（无 api.json）")
        } else {
            val px = api.proxies()
            if (px == null) {
                live.appendLine("GET /proxies 失败（控制面不可达）")
            } else {
                val entryName = readLayout(context)?.entry ?: "PROXY"
                live.appendLine("入口组 $entryName 当前选择: ${px.optJSONObject(entryName)?.optString("now").orEmpty()}")
                val autoName = _ui.value.groups.firstOrNull { it.type == "URLTest" || it.type == "Fallback" }?.name
                live.appendLine("自动组 ${autoName ?: "无"} 当前出口: ${autoName?.let { px.optJSONObject(it)?.optString("now") }.orEmpty()}")
            }
            val conns = api.connections()
            if (conns == null) {
                live.appendLine("GET /connections 失败（控制面不可达）")
            } else {
                val arr = conns.optJSONArray("connections")
                live.appendLine("实时连接: ${arr?.length() ?: 0} 条")
                if (arr != null) {
                    for (i in 0 until minOf(10, arr.length())) {
                        val c = arr.optJSONObject(i) ?: continue
                        val host = c.optJSONObject("metadata")?.optString("host").orEmpty()
                        val chain = c.optJSONArray("chains")?.let { a ->
                            (0 until a.length()).joinToString("→") { a.optString(it) }
                        }.orEmpty()
                        live.appendLine("  [$i] $host 规则=${c.optString("rule")} 链路=$chain")
                    }
                }
            }
        }

        val full = buildString {
            appendLine("===== Kite 诊断导出（完整）=====")
            appendLine("时间: ${fmt.format(Date())}  状态: ${VpnController.state.value}")
            appendLine("模式: ${_ui.value.mode}  当前节点: ${_ui.value.currentNode}")
            appendLine("===== 运行日志 =====").appendLine(kiteAll)
            appendLine("===== 内核日志（启动阶段）=====").appendLine(coreHead)
            appendLine("===== 内核日志（全量）=====").appendLine(coreAll)
            appendLine("===== 导出瞬间连接表 =====").appendLine(live.toString())
            appendLine("===== 配置（省略节点明细）=====").appendLine(cfgBrief)
        }
        val ext = context.getExternalFilesDir(null)
        val savedPath = if (ext != null) {
            val out = File(ext, "kite-log-full.txt")
            out.parentFile?.mkdirs()
            out.writeText(Redactor.sanitize(full))
            out.absolutePath
        } else "（无外部目录）"

        val brief = buildString {
            appendLine("===== Kite 诊断（精简，完整版见 $savedPath）=====")
            appendLine("时间: ${fmt.format(Date())}  状态: ${VpnController.state.value}")
            appendLine("模式: ${_ui.value.mode}  当前节点: ${_ui.value.currentNode}")
            appendLine("===== 运行日志（最后 50 行）=====")
            appendLine(kiteAll.lines().takeLast(50).joinToString("\n"))
            appendLine("===== 内核日志（启动阶段前 40 行）=====")
            appendLine(coreHead)
            appendLine("===== 内核日志（最后 30 行）=====")
            appendLine(coreAll.lines().takeLast(30).joinToString("\n"))
            appendLine("===== 导出瞬间连接表 =====")
            appendLine(live.toString())
            appendLine("===== 配置（省略节点明细）=====")
            appendLine(cfgBrief)
        }
        val safeBrief = Redactor.sanitize(brief)
        FileLogger.i("ui", "诊断已复制（精简 ${safeBrief.length / 1024} KB），完整版：$savedPath")
        safeBrief to savedPath
    }
}
