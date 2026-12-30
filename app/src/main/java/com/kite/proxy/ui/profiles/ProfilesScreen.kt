package com.kite.proxy.ui.profiles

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
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.data.prefs.ProfileMeta
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.SectionTitle
import com.kite.proxy.ui.components.StatusDot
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

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        SectionTitle("添加订阅")
        Spacer(Modifier.height(8.dp))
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
        Button(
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
        ) {
            Text(if (busy) "导入中…" else "导入并设为当前")
        }
        error?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        Spacer(Modifier.height(16.dp))
        SectionTitle("我的订阅 (${state.profiles.size})")
        Spacer(Modifier.height(8.dp))

        if (state.profiles.isEmpty()) {
            KiteCard {
                Text("还没有订阅", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "粘贴机场订阅链接或 Clash 配置，Kite 只提取节点，DNS、TUN 与分流规则由客户端自控生成。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
                        onDelete = { KiteStore.deleteProfile(profile.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileCard(
    meta: ProfileMeta,
    active: Boolean,
    onActivate: () -> Unit,
    onUpdate: () -> Unit,
    onDelete: () -> Unit,
) {
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.CHINA) }
    KiteCard {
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
        Spacer(Modifier.height(10.dp))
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
