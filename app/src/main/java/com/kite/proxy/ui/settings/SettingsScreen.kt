package com.kite.proxy.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.BuildConfig
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.service.KeepAliveHelper
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.KiteCardDivider
import com.kite.proxy.ui.components.KiteIconBadge
import com.kite.proxy.ui.components.KiteListItem
import com.kite.proxy.ui.components.SectionLabel
import com.kite.proxy.ui.components.SegmentedBar
import com.kite.proxy.ui.logs.LogsScreen
import com.kite.proxy.ui.theme.KiteIconSpec
import com.kite.proxy.ui.theme.KiteIcons
import com.kite.proxy.ui.theme.squircle
import com.kite.proxy.util.HuaweiCompat
import com.kite.proxy.work.SubscriptionUpdateWorker
import kotlinx.coroutines.launch

/**
 * 设置页（第四版，FlClash 风格）：
 * 分组小标题 + 列表卡片（左图标 + 标题/副标题 + 右侧值/开关/箭头），详细配置进入独立子页，
 * 主页面只保留高频开关与入口，不再把所有内容堆在一堆折叠卡里。
 */
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by KiteStore.ui.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()

    var theme by remember { mutableStateOf(SettingsStore.theme) }
    var kernel by remember { mutableStateOf(SettingsStore.kernel) }
    var autoUpdate by remember { mutableStateOf(SettingsStore.autoUpdate) }
    var autoConnect by remember { mutableStateOf(SettingsStore.autoConnectOnBoot) }
    var ignoring by remember { mutableStateOf(KeepAliveHelper.isIgnoringBatteryOptimizations(context)) }
    var status by remember { mutableStateOf<String?>(null) }
    var showLogs by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    var showNetwork by remember { mutableStateOf(false) }
    var showAppProxy by remember { mutableStateOf(false) }

    // 从系统「忽略电池优化」页返回后刷新状态
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        ignoring = KeepAliveHelper.isIgnoringBatteryOptimizations(context)
    }

    if (showLogs) {
        LogsScreen(onBack = { showLogs = false })
        return
    }
    if (showBackup) {
        BackupScreen(onBack = { showBackup = false })
        return
    }
    if (showNetwork) {
        NetworkSettingsScreen(onBack = { showNetwork = false })
        return
    }
    if (showAppProxy) {
        AppProxyScreen(onBack = { showAppProxy = false })
        return
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Spacer(Modifier.height(2.dp))
        Text("设置", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(2.dp))

        // ---------- 快捷工具 ----------
        KiteCard(padding = 0.dp) {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                ToolShortcut(KiteIcons.Document, "实时日志", Modifier.weight(1f)) { showLogs = true }
                ToolShortcut(KiteIcons.Shield, "脱敏诊断", Modifier.weight(1f)) {
                    scope.launch {
                        val (brief, path) = KiteStore.exportDiagnostics(context)
                        val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("kite-log", brief))
                        status = "精简诊断已复制到剪贴板；完整版：$path"
                    }
                }
                ToolShortcut(KiteIcons.Lock, "备份恢复", Modifier.weight(1f)) { showBackup = true }
            }
        }
        status?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }

        // ---------- 通用 ----------
        SectionLabel("通用")
        KiteCard(padding = 0.dp) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("主题", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.weight(1f))
                    Text(
                        when (theme) {
                            "dark" -> "深色"
                            "light" -> "浅色"
                            else -> "跟随系统"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))
                SegmentedBar(
                    items = listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色"),
                    selected = theme,
                    onSelect = { theme = it; SettingsStore.theme = it },
                )
            }
            KiteCardDivider(inset = 16.dp)
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("代理内核", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (state.vpnState is com.kite.proxy.service.VpnState.Connected)
                            "运行中 · ${(state.vpnState as com.kite.proxy.service.VpnState.Connected).kernel}"
                        else "断开后生效",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))
                SegmentedBar(
                    items = listOf("auto" to "自动", "mihomo" to "mihomo", "singbox" to "sing-box"),
                    selected = kernel,
                    onSelect = {
                        kernel = it
                        SettingsStore.kernel = it
                    },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "自动：订阅含 sing-box 独有协议（REALITY/OpenVPN 等）时优先 sing-box；含 ssr/mieru 时用 mihomo",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            KiteCardDivider(inset = 16.dp)
            KiteListItem(
                title = "自动更新订阅",
                subtitle = "后台每 6 小时检查并更新已开启的订阅",
                icon = KiteIcons.Refresh,
                trailing = { Switch(checked = autoUpdate, onCheckedChange = null) },
                showChevron = false,
                onClick = {
                    autoUpdate = !autoUpdate
                    SettingsStore.autoUpdate = autoUpdate
                    SubscriptionUpdateWorker.schedule(context, autoUpdate)
                },
            )
        }

        // ---------- 网络 ----------
        SectionLabel("网络")
        KiteCard(padding = 0.dp) {
            KiteListItem(
                title = "网络与 TUN",
                subtitle = buildString {
                    append(when (SettingsStore.dnsMode) { "udp" -> "本地 UDP"; "custom" -> "自定义 DNS"; else -> "加密 DoH" })
                    append(" · fake-ip ").append(if (SettingsStore.fakeIp) "开" else "关")
                    append(" · ").append(SettingsStore.tunStack)
                },
                icon = KiteIcons.Globe,
                onClick = { showNetwork = true },
            )
            KiteCardDivider()
            KiteListItem(
                title = "分应用代理",
                subtitle = when (SettingsStore.appProxyMode) {
                    "allow" -> "白名单 · 已选 ${SettingsStore.allowedApps.size} 个应用"
                    "deny" -> "黑名单 · 已选 ${SettingsStore.deniedApps.size} 个应用"
                    else -> "全部应用走代理"
                },
                icon = KiteIcons.Sliders,
                onClick = { showAppProxy = true },
            )
        }

        // ---------- 后台与保活 ----------
        SectionLabel("后台与保活")
        KiteCard(padding = 0.dp) {
            KiteListItem(
                title = "忽略电池优化",
                subtitle = if (ignoring) "已忽略，后台可稳定保活" else "未忽略，后台可能被系统冻结",
                icon = KiteIcons.Bolt,
                value = if (ignoring) "已忽略" else "去设置",
                onClick = {
                    KeepAliveHelper.requestIgnoreBattery(context)
                    ignoring = KeepAliveHelper.isIgnoringBatteryOptimizations(context)
                },
            )
            KiteCardDivider()
            KiteListItem(
                title = "开机自动连接",
                subtitle = "仅在开机且上次处于连接状态时恢复代理",
                icon = KiteIcons.Power,
                trailing = { Switch(checked = autoConnect, onCheckedChange = null) },
                showChevron = false,
                onClick = {
                    autoConnect = !autoConnect
                    SettingsStore.autoConnectOnBoot = autoConnect
                },
            )
            if (HuaweiCompat.isHuawei()) {
                KiteCardDivider()
                KiteListItem(
                    title = "华为应用启动管理",
                    subtitle = "改为手动管理，打开自启动 / 关联启动 / 后台活动",
                    icon = KiteIcons.Shield,
                    onClick = {
                        status = if (KeepAliveHelper.openStartupManager(context)) "已打开启动管理" else "未能打开，请手动进入系统设置"
                    },
                )
            }
        }

        // ---------- 关于 ----------
        SectionLabel("关于")
        KiteCard(padding = 0.dp) {
            KiteListItem(
                title = "版本",
                icon = KiteIcons.Info,
                value = "Kite ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                showChevron = false,
            )
            KiteCardDivider()
            KiteListItem(
                title = "代理内核",
                icon = KiteIcons.Bolt,
                value = "mihomo ${state.coreVersion.ifBlank { "未连接" }}",
                showChevron = false,
            )
            KiteCardDivider()
            KiteListItem(
                title = "开源许可",
                icon = KiteIcons.Document,
                subtitle = "GPL-3.0 · 零遥测、零上传 · 基于 MetaCubeX/mihomo",
                showChevron = false,
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ToolShortcut(
    icon: KiteIconSpec,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .clip(squircle(18.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        KiteIconBadge(icon, size = 40.dp)
        Spacer(Modifier.height(8.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1)
    }
}
