package com.kite.proxy.ui.logs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.components.KiteButton
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.KiteChip
import com.kite.proxy.ui.components.KiteEmptyState
import com.kite.proxy.ui.components.SectionTitle
import com.kite.proxy.ui.theme.KiteIcon
import com.kite.proxy.ui.theme.KiteIcons
import com.kite.proxy.ui.theme.squircle
import com.kite.proxy.util.FileLogger
import com.kite.proxy.util.Redactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 实时日志页第二版：胶囊筛选 + 统一空态 + 一键脱敏导出。 */
@Composable
fun LogsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by KiteStore.ui.collectAsStateWithLifecycle()
    val appLines by FileLogger.lines.collectAsStateWithLifecycle()
    var source by remember { mutableStateOf("core") }
    var level by remember { mutableStateOf("ALL") }
    var query by remember { mutableStateOf("") }
    var paused by remember { mutableStateOf(false) }
    var frozen by remember { mutableStateOf<List<String>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    val live = if (source == "core") state.coreLog else appLines
    val lines = if (paused) frozen else live

    LaunchedEffect(paused, live) {
        if (!paused) frozen = live
    }

    val filtered = remember(lines, level, query) {
        lines.filter { line ->
            val low = line.lowercase()
            val levelOk = when (level) {
                "INFO" -> low.contains("[info]") || low.contains(" i/")
                "DEBUG" -> low.contains("[debug]")
                "WARN" -> low.contains("[warning]") || low.contains(" w/")
                "ERROR" -> low.contains("[error]") || low.contains(" e/")
                else -> true
            }
            levelOk && (query.isBlank() || low.contains(query.lowercase()))
        }
    }

    LaunchedEffect(filtered.size) {
        if (!paused && filtered.isNotEmpty()) {
            runCatching { listState.scrollToItem(filtered.lastIndex) }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KiteButton(text = "返回", icon = KiteIcons.ArrowLeft, onClick = onBack, secondary = true, modifier = Modifier.weight(1f))
            KiteButton(
                text = if (paused) "继续滚动" else "暂停滚动",
                icon = if (paused) KiteIcons.Play else KiteIcons.Pause,
                onClick = { paused = !paused; if (paused) frozen = live },
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KiteChip(label = "内核日志", selected = source == "core", onClick = { source = "core" }, modifier = Modifier.weight(1f))
            KiteChip(label = "运行日志", selected = source == "app", onClick = { source = "app" }, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf("ALL", "INFO", "DEBUG", "WARN", "ERROR").forEach { v ->
                KiteChip(label = v, selected = level == v, onClick = { level = v })
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("搜索关键字", style = MaterialTheme.typography.bodyMedium) },
            leadingIcon = {
                KiteIcon(
                    KiteIcons.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            },
            shape = squircle(14.dp),
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                cursorColor = MaterialTheme.colorScheme.primary,
            ),
        )
        Spacer(Modifier.height(8.dp))
        KiteCard {
            SectionTitle("日志（${filtered.size} 行${if (paused) " · 已暂停" else " · 实时"}）")
            Spacer(Modifier.height(6.dp))
            if (filtered.isEmpty()) {
                KiteEmptyState(
                    title = if (lines.isEmpty()) "暂无日志" else "没有匹配的日志",
                    icon = KiteIcons.Document,
                    body = if (lines.isEmpty()) "连接开始后这里会实时显示脱敏后的日志。" else "调整级别或清空搜索关键字再试。",
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                ) {
                    itemsIndexed(filtered) { _, line ->
                        Text(
                            Redactor.sanitize(line),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KiteButton(
                text = "复制当前日志",
                icon = KiteIcons.Copy,
                onClick = {
                    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("kite-log", Redactor.sanitize(filtered.joinToString("\n"))))
                    status = "已复制 ${filtered.size} 行脱敏日志"
                },
                modifier = Modifier.weight(1f),
                secondary = true,
            )
            KiteButton(
                text = "导出诊断",
                icon = KiteIcons.Document,
                onClick = {
                    scope.launch(Dispatchers.IO) {
                        val (brief, path) = KiteStore.exportDiagnostics(context)
                        val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("kite-log", brief))
                        status = "精简诊断已复制；完整版：$path"
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }
        status?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}
