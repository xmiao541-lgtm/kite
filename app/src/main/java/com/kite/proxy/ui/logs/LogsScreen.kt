package com.kite.proxy.ui.logs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.SectionTitle
import com.kite.proxy.util.FileLogger
import com.kite.proxy.util.Redactor
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers

/** 实时日志页（§5.11）：内核日志 / 运行日志、级别过滤、搜索、暂停滚动、复制与脱敏导出。 */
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

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onBack) { Text("返回") }
            OutlinedButton(
                onClick = { paused = !paused; if (paused) frozen = live },
                modifier = Modifier.weight(1f),
            ) { Text(if (paused) "继续滚动" else "暂停滚动") }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("core" to "内核日志", "app" to "运行日志").forEach { (v, label) ->
                OutlinedButton(onClick = { source = v }, modifier = Modifier.weight(1f)) {
                    Text(if (source == v) "✓ $label" else label)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("ALL", "INFO", "DEBUG", "WARN", "ERROR").forEach { v ->
                OutlinedButton(onClick = { level = v }) { Text(if (level == v) "✓ $v" else v) }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("搜索关键字") },
            singleLine = true,
        )
        Spacer(Modifier.height(8.dp))
        KiteCard {
            SectionTitle("日志（${filtered.size} 行${if (paused) " · 已暂停" else " · 实时"}）")
            Spacer(Modifier.height(6.dp))
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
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
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("kite-log", Redactor.sanitize(filtered.joinToString("\n"))))
                    status = "已复制 ${filtered.size} 行脱敏日志"
                },
                modifier = Modifier.weight(1f),
            ) { Text("复制当前日志") }
            OutlinedButton(
                onClick = {
                    scope.launch(Dispatchers.IO) {
                        val (brief, path) = KiteStore.exportDiagnostics(context)
                        val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("kite-log", brief))
                        status = "精简诊断已复制；完整版：$path"
                    }
                },
                modifier = Modifier.weight(1f),
            ) { Text("导出诊断") }
        }
        status?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}
