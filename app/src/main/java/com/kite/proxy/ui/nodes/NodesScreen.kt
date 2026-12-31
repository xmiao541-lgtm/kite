package com.kite.proxy.ui.nodes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import com.kite.proxy.ui.components.ChipTone
import com.kite.proxy.ui.components.DelayBadge
import com.kite.proxy.ui.components.KiteButton
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.SectionTitle
import com.kite.proxy.ui.components.StatusChip
import com.kite.proxy.ui.components.StatusDot
import com.kite.proxy.ui.theme.KiteColors

/** 节点页（FlClash 代理组风格）：分组卡片、协议胶囊、延迟色标、选中态描边。 */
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
    if (sortByDelay) nodes = nodes.sortedBy { it.delay ?: Int.MAX_VALUE }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("节点", style = MaterialTheme.typography.headlineMedium)
            StatusChip(
                label = "${state.nodes.size} 个节点",
                tone = if (connected) ChipTone.OK else ChipTone.IDLE,
                dot = connected,
            )
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("搜索节点 / 协议") },
            shape = RoundedCornerShape(KiteColors.ControlCorner),
            singleLine = true,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KiteButton(
                text = if (sortByDelay) "✓ 延迟升序" else "默认排序",
                onClick = { sortByDelay = !sortByDelay },
                enabled = connected,
                secondary = true,
                modifier = Modifier.weight(1f),
            )
            KiteButton(
                text = "测速全部",
                onClick = { KiteStore.testAll() },
                enabled = connected && nodes.isNotEmpty(),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "点击切换出口 · 长按单独测速",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))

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
                    SectionTitle("自动选择组", trailing = {
                        StatusChip("AUTO", tone = ChipTone.OK, dot = true)
                    })
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusDot(state.autoNode.isNotBlank())
                        Text(
                            state.autoNode.ifBlank { "正在检测最快节点…" },
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                        )
                        val autoDelay = state.nodes.firstOrNull { it.name == state.autoNode }?.delay
                        DelayBadge(autoDelay)
                        KiteButton(text = "测速", onClick = { KiteStore.testNode("AUTO") }, secondary = true)
                    }
                }
            }
            item {
                Spacer(Modifier.height(6.dp))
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
    val shape = RoundedCornerShape(KiteColors.BlockCorner)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surface)
            .border(
                if (selected) 1.5.dp else 1.dp,
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline,
                shape,
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(4.dp)
                .clip(CircleShape)
                .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
            )
            if (type.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    type.uppercase(),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        DelayBadge(delay)
    }
}
