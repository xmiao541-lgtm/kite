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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.service.VpnController
import com.kite.proxy.service.VpnState
import com.kite.proxy.util.FileLogger
import com.kite.proxy.util.SourceLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProbeScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by VpnController.state.collectAsStateWithLifecycle()
    val logs by FileLogger.lines.collectAsStateWithLifecycle()

    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var coreLogs by remember { mutableStateOf<List<String>>(emptyList()) }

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
        topBar = { TopAppBar(title = { Text("Kite · 阶段 0 探针") }) }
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
                        text = "链路：VpnService → TUN fd → mihomo → fake-ip DNS",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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
                                // 阶段 0 只认 Clash YAML；base64 包裹的 YAML 也顺手解一下
                                val yaml = when {
                                    fetched.contains("proxies:") -> fetched
                                    else -> try {
                                        String(Base64.decode(fetched.trim(), Base64.DEFAULT))
                                            .takeIf { it.contains("proxies:") }
                                    } catch (_: Throwable) {
                                        null
                                    }
                                } ?: run {
                                    message = "阶段 0 仅支持 Clash YAML（含 proxies: 段）或返回 YAML 的订阅链接；单节点链接与二维码在阶段 2 支持"
                                    return@launch
                                }
                                File(context.filesDir, "probe-source.yaml").writeText(yaml)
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
                        try {
                            val sb = StringBuilder()
                            sb.appendLine("===== Kite 诊断导出 =====")
                            sb.appendLine("时间: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date())}")
                            sb.appendLine("状态: $state")
                            sb.appendLine()
                            sb.appendLine("===== 运行日志 (kite.log 最后200行) =====")
                            val kiteLog = File(context.filesDir, "logs/kite.log")
                            if (kiteLog.exists()) sb.appendLine(kiteLog.readLines().takeLast(200).joinToString("\n")) else sb.appendLine("（无）")
                            sb.appendLine()
                            sb.appendLine("===== 内核日志 (core.log 最后200行) =====")
                            val coreLog = File(context.filesDir, "mihomo/logs/core.log")
                            if (coreLog.exists()) sb.appendLine(coreLog.readLines().takeLast(200).joinToString("\n")) else sb.appendLine("（无）")
                            sb.appendLine()
                            sb.appendLine("===== 运行时配置 dns/tun 段（不含节点凭据） =====")
                            val cfg = File(context.filesDir, "mihomo/config.yaml")
                            if (cfg.exists()) {
                                var inSection = false
                                for (line in cfg.readLines()) {
                                    if (line.matches(Regex("^(dns|tun):.*"))) inSection = true
                                    else if (line.matches(Regex("^[A-Za-z_-]+:.*"))) inSection = false
                                    if (inSection) sb.appendLine(line)
                                }
                            } else sb.appendLine("（无）")

                            val text = sb.toString()

                            // 1) 复制到剪贴板：最稳，不受存储权限限制
                            val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                            cm?.setPrimaryClip(
                                android.content.ClipData.newPlainText("kite-log", text.take(900_000))
                            )

                            // 2) 同时落盘到 App 外部目录（无需权限），文件管理器可找到
                            val ext = context.getExternalFilesDir(null)
                            var savedPath = "（仅剪贴板）"
                            if (ext != null) {
                                val out = File(ext, "kite-log.txt")
                                out.parentFile?.mkdirs()
                                out.writeText(text)
                                savedPath = out.absolutePath
                            }
                            FileLogger.i(
                                "ui",
                                "诊断已导出：已复制到剪贴板（${text.length / 1024} KB），文件 $savedPath"
                            )
                        } catch (t: Throwable) {
                            FileLogger.e("ui", "导出诊断失败", t)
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
