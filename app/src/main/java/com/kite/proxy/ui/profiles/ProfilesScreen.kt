package com.kite.proxy.ui.profiles

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.data.prefs.ProfileMeta
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.parser.SubscriptionInfo
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.components.CollapsibleCard
import com.kite.proxy.ui.components.KiteButton
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.KiteEmptyState
import com.kite.proxy.ui.components.SectionTitle
import com.kite.proxy.ui.components.SettingSwitch
import com.kite.proxy.ui.components.StatusDot
import com.kite.proxy.ui.theme.KiteIcons
import com.kite.proxy.util.Formatters
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ProfilesScreen() {
    val state by KiteStore.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<ProfileMeta?>(null) }
    val context = LocalContext.current
    // 文件导入：SAF 选择本地 YAML / 配置文件
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            error = null
            try {
                val text = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: "无法读取所选文件"
                error = KiteStore.importSource(text)
            } catch (t: Throwable) {
                error = "读取文件失败：${t.message ?: t.javaClass.simpleName}"
            }
            busy = false
        }
    }

    if (showScanner) {
        QrScanScreen(
            onResult = { text ->
                showScanner = false
                input = text
                scope.launch {
                    busy = true
                    error = KiteStore.importSource(text)
                    if (error == null) input = ""
                    busy = false
                }
            },
            onBack = { showScanner = false },
        )
        return
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("订阅", style = MaterialTheme.typography.headlineMedium)
            if (state.profiles.isNotEmpty()) {
                Text(
                    "${state.profiles.size} 个订阅",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        CollapsibleCard(
            title = "添加订阅",
            summary = "链接 / YAML / 文件 / 扫码",
            defaultExpanded = state.profiles.isEmpty(),
            icon = KiteIcons.Subscription,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("订阅链接 / Clash YAML / 节点 URI") },
                placeholder = { Text("https://example.com/sub 或 proxies: ...") },
                minLines = 3,
                maxLines = 6,
            )
            Spacer(Modifier.height(8.dp))
            KiteButton(
                text = if (busy) "导入中…" else "导入并设为当前",
                icon = KiteIcons.Download,
                onClick = {
                    scope.launch {
                        busy = true
                        error = KiteStore.importSource(input)
                        if (error == null) input = ""
                        busy = false
                    }
                },
                enabled = !busy && input.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KiteButton(
                    text = "扫码导入",
                    icon = KiteIcons.Search,
                    onClick = { showScanner = true },
                    modifier = Modifier.weight(1f),
                    secondary = true,
                )
                KiteButton(
                    text = "文件导入",
                    icon = KiteIcons.Document,
                    onClick = { filePicker.launch(arrayOf("*/*")) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    secondary = true,
                )
            }
            error?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }

        Spacer(Modifier.height(16.dp))
        SectionTitle("我的订阅 (${state.profiles.size})")
        Spacer(Modifier.height(8.dp))

        if (state.profiles.isEmpty()) {
            KiteEmptyState(
                title = "还没有订阅",
                icon = KiteIcons.Subscription,
                body = "在上方粘贴机场订阅链接、导入本地配置文件或扫码。Kite 只提取节点，DNS、TUN 与分流规则由客户端自控生成。",
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(state.profiles, key = { it.id }) { profile ->
                    ProfileCard(
                        meta = profile,
                        active = profile.id == SettingsStore.activeId(),
                        onActivate = { KiteStore.setActiveProfile(profile.id) },
                        onUpdate = {
                            scope.launch {
                                busy = true
                                error = KiteStore.updateProfile(profile.id)
                                busy = false
                            }
                        },
                        onDelete = { pendingDelete = profile },
                        onToggleAutoUpdate = { on ->
                            KiteStore.setProfileAutoUpdate(profile.id, on)
                        },
                    )
                }
            }
        }
    }

    pendingDelete?.let { meta ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除订阅") },
            text = { Text("确定删除「${meta.name}」吗？该订阅的节点与配置将从本机移除。") },
            confirmButton = {
                TextButton(onClick = {
                    KiteStore.deleteProfile(meta.id)
                    pendingDelete = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ProfileCard(
    meta: ProfileMeta,
    active: Boolean,
    onActivate: () -> Unit,
    onUpdate: () -> Unit,
    onDelete: () -> Unit,
    onToggleAutoUpdate: (Boolean) -> Unit,
) {
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.CHINA) }
    val dayFmt = remember { SimpleDateFormat("yyyy-MM-dd", Locale.CHINA) }
    val info = SubscriptionInfo.fromJson(meta.userInfo)
    KiteCard(accent = active) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(active)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    meta.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                )
                Text(
                    "${meta.nodeCount} 个节点 · 更新于 ${fmt.format(Date(meta.updatedAt))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (active) {
                Text("当前", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (info != null) {
            Spacer(Modifier.height(8.dp))
            if (info.total > 0) {
                val barColor = if (info.expired || info.usagePercent >= 0.9f) {
                    MaterialTheme.colorScheme.error
                } else if (info.usagePercent >= 0.7f) {
                    MaterialTheme.colorScheme.onTertiaryContainer
                } else {
                    MaterialTheme.colorScheme.primary
                }
                LinearProgressIndicator(
                    progress = { info.usagePercent },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(2.dp)),
                    color = barColor,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
            }
            val lines = mutableListOf<String>()
            if (info.total > 0) {
                lines += "已用 ${Formatters.bytes(info.used)} / ${Formatters.bytes(info.total)} · 剩余 ${Formatters.bytes(info.remaining)}"
            }
            if (info.expire > 0) {
                val days = (info.expire * 1000L - System.currentTimeMillis()) / 86_400_000L
                lines += if (info.expired) {
                    "已于 ${dayFmt.format(Date(info.expire * 1000L))} 到期"
                } else {
                    "到期 ${dayFmt.format(Date(info.expire * 1000L))}（剩余 $days 天）"
                }
            }
            if (lines.isNotEmpty()) {
                Text(
                    lines.joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (info.expired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        SettingSwitch(
            title = "自动更新此订阅",
            checked = meta.autoUpdate,
            onCheckedChange = onToggleAutoUpdate,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!active) {
                OutlinedButton(onClick = onActivate) { Text("设为当前") }
            }
            if (meta.urlEnc.isNotBlank()) {
                OutlinedButton(onClick = onUpdate) { Text("立即更新") }
            }
            OutlinedButton(onClick = onDelete) { Text("删除") }
        }
    }
}
