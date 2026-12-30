package com.kite.proxy.ui.nodes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.service.VpnState
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.KiteUiState
import com.kite.proxy.ui.components.DelayBadge
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.SectionTitle
import com.kite.proxy.ui.components.StatusDot
import com.kite.proxy.ui.theme.KiteColors

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun NodesScreen() {
    val state by KiteStore.ui.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var sortByDelay by remember { mutableStateOf(false) }
    val connected = state.vpnState is VpnState.Connected

    var nodes = state.nodes.filter {
        query.isBlank() || it.name.contains(query, ignoreCase = true) || it.type.contains(query, ignoreCase = true)
    }
    if (sortByDelay) {
        nodes = nodes.sortedBy { it.delay ?: Int.MAX_VALUE }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                label = { Text("搜索节点 / 协议") },
                singleLine = true,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { sortByDelay = !sortByDelay },
                enabled = connected,
            ) {
                Text(if (sortByDelay) "延迟升序" else "默认排序")
            }
            Button(
                onClick = { KiteStore.testAll() },
                enabled = connected && nodes.isNotEmpty(),
            ) {
                Text("测速全部")
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "点击切换出口 · 长按单独测速",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))

        if (!connected) {
            KiteCard {
                Text("尚未连接", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "连接后可从内核读取节点列表、延迟并手动切换出口。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Column
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                KiteCard {
                    SectionTitle("自动选择组 (AUTO)")
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusDot(state.autoNode.isNotBlank())
                        Text(
                            state.autoNode.ifBlank { "正在检测最快节点…" },
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(onClick = { KiteStore.testNode("AUTO") }) { Text("测速") }
                    }
                }
            }
            item {
                SectionTitle("节点选择 (${nodes.size})", trailing = {
                    Text("当前 ${state.currentNode.ifBlank { "—" }}", style = MaterialTheme.typography.bodySmall, color = KiteColors.Muted)
                })
                Spacer(Modifier.height(4.dp))
            }
            items(nodes, key = { it.name }) { node ->
                NodeRow(
                    name = node.name,
                    type = node.type,
                    delay = node.delay,
                    selected = node.selected,
                    onClick = { KiteStore.selectNode(node.name) },
                    onLongClick = { KiteStore.testNode(node.name) },
                )
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun NodeRow(
    name: String,
    type: String,
    delay: Int?,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(selected)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
            )
            if (type.isNotBlank()) {
                Text(
                    type.uppercase(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        DelayBadge(delay)
    }
}
