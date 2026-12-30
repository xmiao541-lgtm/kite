package com.kite.proxy

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.core.ClashApiClient
import com.kite.proxy.service.VpnController
import com.kite.proxy.service.VpnState
import com.kite.proxy.util.FileLogger
import com.kite.proxy.util.SourceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            KiteTheme {
                ProbeScreen()
            }
        }
    }
}

@Composable
private fun KiteTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) {
        darkColorScheme(
            primary = Color(0xFF6C82FF),
            background = Color(0xFF0F1115),
            surface = Color(0xFF171A21),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF4F6BFF),
            background = Color(0xFFF6F7FB),
            surface = Color(0xFFFFFFFF),
        )
    }
    MaterialTheme(colorScheme = colors, content = content)
}

private fun fmtBytes(n: Int): String {
    if (n <= 0) return "0 B"
    val v = n.toDouble()
    return when {
        v >= 1024 * 1024 * 1024 -> "%.2f GB".format(v / (1024 * 1024 * 1024))
        v >= 1024 * 1024 -> "%.1f MB".format(v / (1024 * 1024))
        v >= 1024 -> "%.1f KB".format(v / 1024)
        else -> "$n B"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProbeScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by VpnController.state.collectAsStateWithLifecycle()
    val logs by FileLogger.lines.collectAsStateWithLifecycle()

    val prefs = remember {
        context.getSharedPreferences("kite", android.content.Context.MODE_PRIVATE)
    }
    var input by remember { mutableStateOf(prefs.getString("source", "").orEmpty()) }
    var message by remember { mutableStateOf<String?>(null) }
    var coreLogs by remember { mutableStateOf<List<String>>(emptyList()) }
    var nodeNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var nodeDelays by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var selectedNode by remember { mutableStateOf("AUTO") }
    var nodeMenuOpen by remember { mutableStateOf(false) }
    var trafficText by remember { mutableStateOf("↑ 0 B / ↓ 0 B") }

    fun apiClient(): ClashApiClient? {
        val f = File(context.filesDir, "mihomo/api.json")
        if (!f.exists()) return null
        val jo = org.json.JSONObject(f.readText())
        return ClashApiClient(jo.getInt("port"), jo.getString("secret"))
    }

    fun loadNodes() {
        scope.launch(Dispatchers.IO) {
            try {
                val api = apiClient() ?: return@launch
                val px = api.proxies() ?: return@launch
                val group = px.optJSONObject("PROXY") ?: return@launch
                val arr = group.optJSONArray("all")
                val names = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.optString(it) }
                val now = group.optString("now").orEmpty()
                val delays = HashMap<String, Int>()
                for (name in names) {
                    val hist = px.optJSONObject(name)?.optJSONArray("history") ?: continue
                    if (hist.length() == 0) continue
                    val d = hist.optJSONObject(hist.length() - 1)?.optInt("delay", -1) ?: -1
                    if (d > 0) delays[name] = d
                }
                withContext(Dispatchers.Main) {
                    nodeNames = names
                    nodeDelays = delays
                    if (now.isNotEmpty()) selectedNode = now
                }
            } catch (t: Throwable) {
                FileLogger.w("ui", "读取节点列表失败：${t.message}")
            }
        }
    }

    fun selectNode(name: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val api = apiClient() ?: return@launch
                if (api.select("PROXY", name)) {
                    withContext(Dispatchers.Main) { selectedNode = name }
                    FileLogger.i("ui", "已切换出口 → $name")
                } else {
                    FileLogger.w("ui", "切换出口失败：$name")
                }
            } catch (t: Throwable) {
                FileLogger.w("ui", "切换出口异常：${t.message}")
            }
        }
    }

    // 连接成功后加载节点列表（等首轮健康检查完成，能带出延迟）；断开时清空
    LaunchedEffect(state) {
        if (state is VpnState.Connected) {
            delay(6000)
            loadNodes()
        } else {
            nodeNames = emptyList()
            nodeDelays = emptyMap()
        }
    }

    // 每 2 秒刷新累计流量
    LaunchedEffect(state) {
        if (state is VpnState.Connected) {
            while (true) {
                val conns = withContext(Dispatchers.IO) { apiClient()?.connections() }
                val up = conns?.optInt("uploadTotal", 0) ?: 0
                val down = conns?.optInt("downloadTotal", 0) ?: 0
                trafficText = "↑ ${fmtBytes(up)}  ↓ ${fmtBytes(down)}"
                delay(2000)
            }
        } else {
            trafficText = "↑ 0 B  ↓ 0 B"
        }
    }

    // 每秒读一次内核日志尾部（files/mihomo/logs/core.log），方便在界面直接看 mihomo 的连接/规则日志
    LaunchedEffect(Unit) {
        val coreFile = File(context.filesDir, "mihomo/logs/core.log")
        while (true) {
            coreLogs = try {
                if (coreFile.exists()) coreFile.readLines().takeLast(30) else emptyList()
            } catch (_: Throwable) {
                emptyList()
            }
            delay(1000)
        }
    }

    // 系统 VPN 授权结果
    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            VpnController.start(context)
        } else {
            message = "VPN 授权被拒绝，无法建立 TUN"
        }
    }

    // Android 13+ 通知权限（不授权也不影响前台服务运行，只是通知不显示）
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun connectWithPermission() {
        val prepareIntent = VpnService.prepare(context)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            VpnController.start(context)
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Kite · 代理") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ---------- 状态卡片 ----------
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = when (val s = state) {
                            is VpnState.Disconnected -> "未连接"
                            is VpnState.Connecting -> "正在连接…"
                            is VpnState.Connected -> "已连接 · 内核 ${s.version} · 控制端口 ${s.port}"
                            is VpnState.Error -> "连接失败：${s.message}"
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "链路：TUN(gVisor) → mihomo → 国外流量走代理",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state is VpnState.Connected) {
                        Text(
                            text = "流量 $trafficText  ·  出口 $selectedNode",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            // ---------- 手动选择出口节点 ----------
            if (nodeNames.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("出口节点", fontWeight = FontWeight.SemiBold)
                    Button(onClick = { nodeMenuOpen = true }) {
                        Text(
                            text = if (selectedNode == "AUTO") "AUTO · 自动选最快" else selectedNode,
                            maxLines = 1,
                        )
                    }
                    OutlinedButton(onClick = { loadNodes() }) {
                        Text("刷新")
                    }
                    DropdownMenu(
                        expanded = nodeMenuOpen,
                        onDismissRequest = { nodeMenuOpen = false },
                    ) {
                        nodeNames.forEach { name ->
                            val delay = nodeDelays[name]?.let { "${it}ms" } ?: "—"
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        when {
                                            name == "AUTO" -> "AUTO · 自动选最快节点"
                                            name == selectedNode -> "$name  ✓  $delay"
                                            else -> "$name  $delay"
                                        }
                                    )
                                },
                                onClick = {
                                    nodeMenuOpen = false
                                    selectNode(name)
                                },
                            )
                        }
                    }
                }
            }

            // ---------- 配置输入 ----------
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("粘贴 Clash YAML 或订阅链接") },
                placeholder = { Text("https://example.com/sub  或  proxies: ...") },
                minLines = 4,
                maxLines = 8,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        scope.launch {
                            try {
                                message = null
                                val raw = input.trim()
                                if (raw.isEmpty()) {
                                    message = "请先粘贴 Clash YAML 或订阅链接"
                                    return@launch
                                }
                                val fetched = SourceLoader.load(raw)
                                // 只认 Clash YAML；base64 包裹的 YAML 也顺手解一下
                                val yaml = when {
                                    fetched.contains("proxies:") -> fetched
                                    else -> try {
                                        String(Base64.decode(fetched.trim(), Base64.DEFAULT))
                                            .takeIf { it.contains("proxies:") }
                                    } catch (_: Throwable) {
                                        null
                                    }
                                } ?: run {
                                    message = "仅支持 Clash YAML 订阅（含 proxies: 段）或返回 YAML 的订阅链接"
                                    return@launch
                                }
                                File(context.filesDir, "probe-source.yaml").writeText(yaml)
                                prefs.edit().putString("source", raw).apply()
                                FileLogger.i("ui", "配置已保存（${yaml.length} 字符），准备连接")
                                connectWithPermission()
                            } catch (t: Throwable) {
                                FileLogger.e("ui", "加载配置失败", t)
                                message = t.message ?: "加载配置失败"
                            }
                        }
                    },
                    enabled = state !is VpnState.Connecting && state !is VpnState.Connected,
                ) {
                    Text("保存并连接")
                }

                OutlinedButton(
                    onClick = { VpnController.stop(context) },
                    enabled = state is VpnState.Connected || state is VpnState.Connecting,
                ) {
                    Text("断开")
                }

                OutlinedButton(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            try {
                                val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA)
                                val kiteAll = runCatching { File(context.filesDir, "logs/kite.log").readText() }.getOrDefault("（无）")
                                val coreAll = runCatching { File(context.filesDir, "mihomo/logs/core.log").readText() }.getOrDefault("（无）")
                                val coreHead = coreAll.lines().take(40).joinToString("\n")
                                val cfgAll = runCatching { File(context.filesDir, "mihomo/config.yaml").readText() }.getOrDefault("（无）")

                                // 省略 proxies 顶层列表：- name / 缩进字段全部跳过，直到下一个顶层 key
                                val topKey = Regex("^[A-Za-z0-9_.-]+:(\\s|$)")
                                var inProxies = false
                                val cfgBrief = cfgAll.lines().filter { line ->
                                    when {
                                        line == "proxies:" -> { inProxies = true; false }
                                        inProxies && topKey.matches(line) -> { inProxies = false; true }
                                        inProxies -> false
                                        else -> true
                                    }
                                }.joinToString("\n")

                                // 导出瞬间抓控制面状态与连接表（用户在 Chrome 访问后再导出）
                                val live = StringBuilder()
                                val api = apiClient()
                                if (api == null) {
                                    live.appendLine("控制面未就绪（无 api.json）")
                                } else {
                                    val px = api.proxies()
                                    if (px == null) {
                                        live.appendLine("GET /proxies 失败（控制面不可达）")
                                    } else {
                                        live.appendLine("PROXY 当前选择: ${px.optJSONObject("PROXY")?.optString("now").orEmpty()}")
                                        live.appendLine("AUTO 当前出口: ${px.optJSONObject("AUTO")?.optString("now").orEmpty()}")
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

                                val full = StringBuilder()
                                    .appendLine("===== Kite 诊断导出（完整）=====")
                                    .appendLine("时间: ${fmt.format(java.util.Date())}  状态: $state")
                                    .appendLine("===== 运行日志 =====").appendLine(kiteAll)
                                    .appendLine("===== 内核日志（启动阶段）=====").appendLine(coreHead)
                                    .appendLine("===== 内核日志（全量）=====").appendLine(coreAll)
                                    .appendLine("===== 导出瞬间连接表 =====").appendLine(live.toString())
                                    .appendLine("===== 配置（省略节点明细）=====").appendLine(cfgBrief)
                                    .toString()

                                val ext = context.getExternalFilesDir(null)
                                val savedPath = if (ext != null) {
                                    val out = File(ext, "kite-log-full.txt")
                                    out.parentFile?.mkdirs()
                                    out.writeText(full)
                                    out.absolutePath
                                } else "（无外部目录）"

                                val brief = StringBuilder()
                                    .appendLine("===== Kite 诊断（精简，完整版见 $savedPath）=====")
                                    .appendLine("时间: ${fmt.format(java.util.Date())}  状态: $state")
                                    .appendLine("===== 运行日志（最后 50 行）=====")
                                    .appendLine(kiteAll.lines().takeLast(50).joinToString("\n"))
                                    .appendLine("===== 内核日志（启动阶段前 40 行）=====")
                                    .appendLine(coreHead)
                                    .appendLine("===== 内核日志（最后 30 行）=====")
                                    .appendLine(coreAll.lines().takeLast(30).joinToString("\n"))
                                    .appendLine("===== 导出瞬间连接表 =====")
                                    .appendLine(live.toString())
                                    .appendLine("===== 配置（省略节点明细）=====")
                                    .appendLine(cfgBrief)
                                    .toString()

                                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("kite-log", brief))
                                FileLogger.i("ui", "诊断已复制（精简 ${brief.length / 1024} KB），完整版：$savedPath")
                            } catch (t: Throwable) {
                                FileLogger.e("ui", "导出诊断失败", t)
                            }
                        }
                    },
                ) {
                    Text("导出日志")
                }
            }

            message?.let {
                Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            }

            // ---------- 运行日志（最近 40 行；文件在 files/logs/kite.log） ----------
            Text("运行日志", fontWeight = FontWeight.SemiBold)
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 360.dp),
            ) {
                Column(Modifier.padding(8.dp)) {
                    logs.takeLast(40).forEach { line ->
                        Text(
                            text = line,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                    }
                }
            }

            // ---------- 内核日志（core.log 最近 30 行，mihomo 自己的连接/规则输出） ----------
            Text("内核日志（core.log）", fontWeight = FontWeight.SemiBold)
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 320.dp),
            ) {
                Column(Modifier.padding(8.dp)) {
                    if (coreLogs.isEmpty()) {
                        Text(
                            text = "（还没有内核日志）",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                    }
                    coreLogs.forEach { line ->
                        Text(
                            text = line,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                    }
                }
            }
        }
    }
}
