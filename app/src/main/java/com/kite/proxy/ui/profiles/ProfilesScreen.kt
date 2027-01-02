package com.kite.proxy.ui.profiles

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.ui.text.style.TextOverflow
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

private fun copyText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm?.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun readClipboard(context: Context): String {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return ""
    val clip = cm.primaryClip ?: return ""
    if (clip.itemCount == 0) return ""
    return clip.getItemAt(0).text?.toString()?.trim().orEmpty()
}

@Composable
fun ProfilesScreen() {
    val state by KiteStore.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<ProfileMeta?>(null) }
    var pendingEdit by remember { mutableStateOf<ProfileMeta?>(null) }
    var showExport by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // 文件导入：SAF 选择本地 YAML / 配置文件
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            error = null
            status = null
            try {
                val text = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: "无法读取所选文件"
                error = KiteStore.importSource(text)
                if (error == null) status = "已导入文件订阅"
            } catch (t: Throwable) {
                error = "读取文件失败：${t.message ?: t.javaClass.simpleName}"
            }
            busy = false
        }
    }
    // 导出全部订阅链接到 .txt
    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        showExport = false
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = KiteStore.exportSubscriptionLinks()
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(text.toByteArray(Charsets.UTF_8))
                }
                status = "已导出订阅链接"
            }.onFailure { t ->
                status = "导出失败：${t.message ?: t.javaClass.simpleName}"
            }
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
                    if (error == null) {
                        input = ""
                        status = "扫码导入成功"
                    }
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
                        error = null
                        status = null
                        error = KiteStore.importSource(input)
                        if (error == null) {
                            input = ""
                            status = "订阅已导入"
                        }
                        busy = false
                    }
                },
                enabled = !busy && input.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KiteButton(
                    text = "粘贴",
                    icon = KiteIcons.Document,
                    onClick = {
                        val clip = readClipboard(context)
                        if (clip.isBlank()) status = "剪贴板为空或不是文本"
                        else {
                            input = clip
                            status = "已粘贴到输入框"
                        }
                    },
                    modifier = Modifier.weight(1f),
                    secondary = true,
                )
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
        SectionTitle(
            "我的订阅 (${state.profiles.size})",
            trailing = {
                if (state.profiles.any { KiteStore.profileUrl(it.id).isNotBlank() }) {
                    TextButton(
                        onClick = { showExport = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) { Text("导出链接", style = MaterialTheme.typography.labelMedium) }
                }
            },
        )
        status?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
        }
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
                        url = KiteStore.profileUrl(profile.id),
                        active = profile.id == SettingsStore.activeId(),
                        onActivate = { KiteStore.setActiveProfile(profile.id) },
                        onEdit = { pendingEdit = profile },
                        onCopyUrl = {
                            copyText(context, "Kite 订阅链接", KiteStore.profileUrl(profile.id))
                            status = "已复制「${profile.name}」的订阅链接"
                        },
                        onUpdate = {
                            scope.launch {
                                busy = true
                                error = KiteStore.updateProfile(profile.id)
                                if (error == null) status = "订阅已更新"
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

    pendingEdit?.let { meta ->
        EditSubscriptionDialog(
            meta = meta,
            initialUrl = KiteStore.profileUrl(meta.id),
            context = context,
            onDismiss = { pendingEdit = null },
            onSave = { name, url ->
                scope.launch {
                    busy = true
                    error = KiteStore.editProfileUrl(meta.id, name, url)
                    if (error == null) {
                        pendingEdit = null
                        status = "订阅链接已更新"
                    }
                    busy = false
                }
            },
        )
    }

    if (showExport) {
        AlertDialog(
            onDismissRequest = { showExport = false },
            title = { Text("导出订阅链接") },
            text = { Text("选择导出方式。链接来自本机 Keystore 加密存储，导出文件为明文，请妥善保管。") },
            confirmButton = {
                TextButton(onClick = {
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA).format(Date())
                    exportPicker.launch("kite-subscriptions-$stamp.txt")
                }) { Text("导出为 .txt") }
            },
            dismissButton = {
                TextButton(onClick = {
                    val text = KiteStore.exportSubscriptionLinks()
                    if (text.lines().filter { it.startsWith("http") }.isEmpty()) {
                        status = "没有可导出的订阅链接"
                    } else {
                        copyText(context, "Kite 订阅链接", text)
                        status = "已复制全部订阅链接"
                    }
                    showExport = false
                }) { Text("复制到剪贴板") }
            },
        )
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
                    status = "已删除「${meta.name}」"
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun EditSubscriptionDialog(
    meta: ProfileMeta,
    initialUrl: String,
    context: Context,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var name by remember { mutableStateOf(meta.name) }
    var url by remember { mutableStateOf(initialUrl) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑订阅链接") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("订阅名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("订阅链接") },
                    placeholder = { Text("https://example.com/sub") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    onClick = {
                        val clip = readClipboard(context)
                        if (clip.isNotBlank()) url = clip
                    },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                ) { Text("从剪贴板粘贴", style = MaterialTheme.typography.labelMedium) }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, url) }, enabled = url.isNotBlank()) { Text("保存并更新") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileCard(
    meta: ProfileMeta,
    url: String,
    active: Boolean,
    onActivate: () -> Unit,
    onEdit: () -> Unit,
    onCopyUrl: () -> Unit,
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
        if (url.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val actionPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            if (!active) {
                TextButton(onClick = onActivate, contentPadding = actionPadding) { Text("设为当前", style = MaterialTheme.typography.labelMedium) }
            }
            TextButton(onClick = onEdit, contentPadding = actionPadding) { Text("编辑链接", style = MaterialTheme.typography.labelMedium) }
            if (url.isNotBlank()) {
                TextButton(onClick = onCopyUrl, contentPadding = actionPadding) { Text("复制链接", style = MaterialTheme.typography.labelMedium) }
                TextButton(onClick = onUpdate, contentPadding = actionPadding) { Text("立即更新", style = MaterialTheme.typography.labelMedium) }
            }
            TextButton(onClick = onDelete, contentPadding = actionPadding) {
                Text("删除", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
