package com.kite.proxy.ui.settings

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.BuildConfig
import com.kite.proxy.core.ConfigBuilder
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.service.KeepAliveHelper
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.components.KiteButton
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.SectionTitle
import com.kite.proxy.ui.components.SegmentedBar
import com.kite.proxy.ui.components.SettingSwitch
import com.kite.proxy.ui.logs.LogsScreen
import com.kite.proxy.util.FileLogger
import com.kite.proxy.util.HuaweiCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class InstalledApp(val label: String, val pkg: String)

/** 设置页（FlClash 风格分组卡片 + 统一分段控件） */
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by KiteStore.ui.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()

    var ipv6 by remember { mutableStateOf(SettingsStore.ipv6) }
    var stack by remember { mutableStateOf(SettingsStore.tunStack) }
    var testUrl by remember { mutableStateOf(SettingsStore.testUrl) }
    var autoUpdate by remember { mutableStateOf(SettingsStore.autoUpdate) }
    var theme by remember { mutableStateOf(SettingsStore.theme) }
    var appProxy by remember { mutableStateOf(SettingsStore.appProxyMode) }
    var showAppPicker by remember { mutableStateOf(false) }
    var appQuery by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
    var allowSet by remember { mutableStateOf(SettingsStore.allowedApps) }
    var denySet by remember { mutableStateOf(SettingsStore.deniedApps) }
    var status by remember { mutableStateOf<String?>(null) }
    var showLogs by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    var dnsMode by remember { mutableStateOf(SettingsStore.dnsMode) }
    var customDns by remember { mutableStateOf(SettingsStore.customDns) }
    var fakeIp by remember { mutableStateOf(SettingsStore.fakeIp) }

    if (showLogs) {
        LogsScreen(onBack = { showLogs = false })
        return
    }
    if (showBackup) {
        BackupScreen(onBack = { showBackup = false })
        return
    }

    LaunchedEffect(showAppPicker) {
        if (!showAppPicker || apps.isNotEmpty()) return@LaunchedEffect
        apps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter { it.packageName != context.packageName }
                .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 || pm.checkPermission(Manifest.permission.INTERNET, it.packageName) == PackageManager.PERMISSION_GRANTED }
                .map { app ->
                    InstalledApp(
                        label = runCatching { pm.getApplicationLabel(app).toString() }.getOrDefault(app.packageName),
                        pkg = app.packageName,
                    )
                }
                .sortedBy { it.label }
                .take(300)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("设置", style = MaterialTheme.typography.headlineMedium)

        status?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }

        // ---------- 网络 ----------
        KiteCard {
            SectionTitle("网络与 TUN")
            Spacer(Modifier.height(10.dp))
            SettingSwitch(
                title = "IPv6",
                summary = "开启后同时接管 IPv6 路由；部分网络异常时可关闭",
                checked = ipv6,
                onCheckedChange = {
                    ipv6 = it
                    SettingsStore.ipv6 = it
                    status = "已保存，重新连接后生效"
                },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(10.dp))
            Text("TUN 栈", style = MaterialTheme.typography.bodyMedium)
            Text(
                "mixed 为架构默认；若数据面异常可切 gvisor / system 实测",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            SegmentedBar(
                items = listOf("mixed" to "mixed", "gvisor" to "gvisor", "system" to "system"),
                selected = stack,
                onSelect = {
                    stack = it
                    SettingsStore.tunStack = it
                    status = "已切换 TUN 栈为 $it，重新连接后生效"
                },
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = testUrl,
                onValueChange = { testUrl = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("健康检查 / 测速 URL") },
                singleLine = true,
            )
            Spacer(Modifier.height(6.dp))
            KiteButton(
                text = "保存测速地址",
                onClick = {
                    SettingsStore.testUrl = testUrl.ifBlank { "https://www.gstatic.com/generate_204" }
                    status = "测速地址已保存"
                },
                modifier = Modifier.fillMaxWidth(),
                secondary = true,
            )
            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(10.dp))
            Text("DNS 解析", style = MaterialTheme.typography.bodyMedium)
            Text(
                "加密 DoH 可防 DNS 污染；若某网络下 DoH 不通可切本地 UDP 或自定义。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            SegmentedBar(
                items = listOf("doh" to "加密 DoH", "udp" to "本地 UDP", "custom" to "自定义"),
                selected = dnsMode,
                onSelect = {
                    dnsMode = it
                    SettingsStore.dnsMode = it
                    status = "DNS 模式已切换，重新连接后生效"
                },
            )
            if (dnsMode == "custom") {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = customDns,
                    onValueChange = { customDns = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("自定义 DNS（每行一个，支持 IP 或 https:// DoH）") },
                    minLines = 2,
                    maxLines = 4,
                )
                Spacer(Modifier.height(6.dp))
                val preview = ConfigBuilder.resolveDns("custom", customDns).first
                Text(
                    "当前生效：${preview.joinToString("、")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                KiteButton(
                    text = "保存自定义 DNS",
                    onClick = { SettingsStore.customDns = customDns; status = "自定义 DNS 已保存" },
                    modifier = Modifier.fillMaxWidth(),
                    secondary = true,
                )
            }
            Spacer(Modifier.height(6.dp))
            SettingSwitch(
                title = "fake-ip 模式",
                summary = "开启时按域名分流（推荐）；关闭后 DNS 返回真实 IP，兼容部分游戏/局域网",
                checked = fakeIp,
                onCheckedChange = {
                    fakeIp = it
                    SettingsStore.fakeIp = it
                    status = "fake-ip 已${if (it) "开启" else "关闭"}，重新连接后生效"
                },
            )
            Spacer(Modifier.height(8.dp))
            KiteButton(
                text = "断开全部活动连接",
                onClick = { KiteStore.closeConnections() },
                modifier = Modifier.fillMaxWidth(),
                secondary = true,
            )
        }

        // ---------- 分应用代理 ----------
        KiteCard {
            SectionTitle("分应用代理")
            Spacer(Modifier.height(10.dp))
            SegmentedBar(
                items = listOf("off" to "全部", "allow" to "白名单", "deny" to "黑名单"),
                selected = appProxy,
                onSelect = {
                    appProxy = it
                    SettingsStore.appProxyMode = it
                    status = "分应用模式已保存，重新连接后生效"
                },
            )
            if (appProxy != "off") {
                Spacer(Modifier.height(10.dp))
                KiteButton(
                    text = if (showAppPicker) "收起应用列表" else "选择应用（已选 ${if (appProxy == "allow") allowSet.size else denySet.size}）",
                    onClick = { showAppPicker = !showAppPicker },
                    modifier = Modifier.fillMaxWidth(),
                    secondary = true,
                )
                if (showAppPicker) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = appQuery,
                        onValueChange = { appQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("搜索应用") },
                        singleLine = true,
                    )
                    val selected = if (appProxy == "allow") allowSet else denySet
                    val filtered = apps.filter {
                        appQuery.isBlank() || it.label.contains(appQuery, ignoreCase = true) || it.pkg.contains(appQuery, ignoreCase = true)
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        filtered.forEach { app ->
                            val checked = app.pkg in selected
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { on ->
                                        val next = selected.toMutableSet()
                                        if (on) next.add(app.pkg) else next.remove(app.pkg)
                                        if (appProxy == "allow") {
                                            allowSet = next
                                            SettingsStore.allowedApps = next
                                        } else {
                                            denySet = next
                                            SettingsStore.deniedApps = next
                                        }
                                    },
                                )
                                Text(app.label, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // ---------- 订阅与外观 ----------
        KiteCard {
            SectionTitle("订阅与外观")
            Spacer(Modifier.height(10.dp))
            SettingSwitch(
                title = "自动更新订阅",
                summary = "后台每 6 小时检查并更新已开启自动更新的订阅（原文 Keystore 加密存储）",
                checked = autoUpdate,
                onCheckedChange = {
                    autoUpdate = it
                    SettingsStore.autoUpdate = it
                    com.kite.proxy.work.SubscriptionUpdateWorker.schedule(context, it)
                },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(10.dp))
            Text("主题", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            SegmentedBar(
                items = listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色"),
                selected = theme,
                onSelect = { theme = it; SettingsStore.theme = it },
            )
        }

        // ---------- 备份与恢复 ----------
        KiteCard {
            SectionTitle("备份与恢复", trailing = {
                Text("口令加密", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            })
            Spacer(Modifier.height(6.dp))
            Text(
                "将订阅原文与设置导出为 .kitebak 口令加密文件，换机后可恢复，全程离线。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            KiteButton(
                text = "导出 / 恢复备份",
                onClick = { showBackup = true },
                modifier = Modifier.fillMaxWidth(),
                secondary = true,
            )
        }

        // ---------- 保活 ----------
        KiteCard {
            SectionTitle("保活与后台")
            Spacer(Modifier.height(10.dp))
            val ignoring = KeepAliveHelper.isIgnoringBatteryOptimizations(context)
            Text(
                "电池优化：${if (ignoring) "已忽略 ✓" else "未忽略（可能导致后台断连）"}",
                style = MaterialTheme.typography.bodySmall,
            )
            if (!ignoring) {
                Spacer(Modifier.height(8.dp))
                KiteButton(onClick = { KeepAliveHelper.requestIgnoreBattery(context) }, text = "忽略电池优化")
            }
            Spacer(Modifier.height(6.dp))
            SettingSwitch(
                title = "开机自动连接",
                summary = "默认关闭；开启后仅在开机且上次处于连接态时恢复代理",
                checked = SettingsStore.autoConnectOnBoot,
                onCheckedChange = { SettingsStore.autoConnectOnBoot = it },
            )
            if (HuaweiCompat.isHuawei()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "华为设备请将 Kite 的「应用启动管理」改为手动管理，并打开自启动 / 关联启动 / 后台活动，且在最近任务中下拉锁定。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                KiteButton(
                    text = "打开华为应用启动管理",
                    onClick = {
                        status = if (KeepAliveHelper.openStartupManager(context)) "已打开启动管理" else "未能打开，请手动进入设置"
                    },
                    secondary = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // ---------- 日志 ----------
        KiteCard {
            SectionTitle("诊断日志", trailing = {
                Text("脱敏导出", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            })
            Spacer(Modifier.height(10.dp))
            KiteButton(
                text = "复制诊断日志（脱敏）",
                onClick = {
                    scope.launch {
                        val (brief, path) = KiteStore.exportDiagnostics(context)
                        val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("kite-log", brief))
                        status = "精简诊断已复制到剪贴板；完整版：$path"
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            KiteButton(
                text = "打开实时日志（过滤 / 搜索 / 暂停 / 复制）",
                onClick = { showLogs = true },
                modifier = Modifier.fillMaxWidth(),
                secondary = true,
            )
        }

        // ---------- 关于 ----------
        KiteCard {
            SectionTitle("关于")
            Spacer(Modifier.height(8.dp))
            Text("Kite ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodyMedium)
            Text("内核 mihomo ${state.coreVersion.ifBlank { "未连接" }}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "GPL-3.0 · 零遥测、零上传 · 基于 MetaCubeX/mihomo",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "最近运行日志：${FileLogger.lines.value.takeLast(1).firstOrNull().orEmpty()}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}
