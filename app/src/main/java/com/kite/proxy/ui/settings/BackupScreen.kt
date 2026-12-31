package com.kite.proxy.ui.settings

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.kite.proxy.data.backup.BackupManager
import com.kite.proxy.ui.components.KiteButton
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.SectionTitle
import com.kite.proxy.ui.components.SegmentedBar
import com.kite.proxy.ui.theme.KiteColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 口令加密备份恢复（§5.6 / §5.10）：SAF 读写 .kitebak，不经过网络。 */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("merge") }
    var status by remember { mutableStateOf<String?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            status = runCatching {
                val n = BackupManager.export(context, uri, password)
                "备份成功：已导出 $n 个订阅"
            }.getOrElse { "备份失败：${it.message}" }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            status = runCatching {
                val n = BackupManager.import(
                    context,
                    uri,
                    password,
                    replace = mode == "replace",
                )
                "恢复成功：导入 $n 个订阅（${if (mode == "replace") "覆盖" else "合并"}），重新连接后生效"
            }.getOrElse { "恢复失败：${it.message}" }
        }
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onBack) { Text("返回") }
            Text("备份与恢复", style = MaterialTheme.typography.headlineSmall)
        }
        KiteCard {
            SectionTitle("口令加密 .kitebak")
            Spacer(Modifier.height(6.dp))
            Text(
                "使用 PBKDF2-HMAC-SHA256（20 万次）派生密钥 + AES-256-GCM 加密订阅原文与设置，文件仅保存在本机，不上传。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("备份口令（至少 6 位，请牢记）") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(KiteColors.ControlCorner),
            )
            Spacer(Modifier.height(12.dp))
            Text("恢复方式", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(6.dp))
            SegmentedBar(
                items = listOf("merge" to "合并（去重）", "replace" to "覆盖（含设置）"),
                selected = mode,
                onSelect = { mode = it },
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KiteButton(
                    text = "导出备份",
                    onClick = {
                        val stamp = SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date())
                        exportLauncher.launch("kite-backup-$stamp.kitebak")
                    },
                    enabled = password.length >= 6,
                    modifier = Modifier.weight(1f),
                )
                KiteButton(
                    text = "导入恢复",
                    onClick = { importLauncher.launch(arrayOf("*/*")) },
                    enabled = password.length >= 6,
                    secondary = true,
                    modifier = Modifier.weight(1f),
                )
            }
            status?.let {
                Spacer(Modifier.height(10.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
