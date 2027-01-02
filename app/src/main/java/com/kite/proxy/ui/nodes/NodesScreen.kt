package com.kite.proxy.ui.nodes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.service.VpnState
import com.kite.proxy.ui.GroupItem
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.components.ChipTone
import com.kite.proxy.ui.components.DelayBadge
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.KiteChip
import com.kite.proxy.ui.components.KiteEmptyState
import com.kite.proxy.ui.components.KiteIconBadge
import com.kite.proxy.ui.components.KiteTextField
import com.kite.proxy.ui.components.RegionFlags
import com.kite.proxy.ui.components.SectionTitle
import com.kite.proxy.ui.components.StatusChip
import com.kite.proxy.ui.theme.KiteColors
import com.kite.proxy.ui.theme.KiteIcon
import com.kite.proxy.ui.theme.KiteIcons
import com.kite.proxy.ui.theme.squircle

/**
 * 节点页（第四版）：策略组 + 节点列表。
 * 策略组来自订阅作者写的 proxy-groups（或内置 AUTO / PROXY）：手动组可直接点选，自动组只读展示当前选中。
 */
@Composable
fun NodesScreen() {
    val state by KiteStore.ui.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var sortByDelay by remember { mutableStateOf(false) }
    var protocol by remember { mutableStateOf("") }
    var pickGroup by remember { mutableStateOf<String?>(null) }
    val connected = state.vpnState is VpnState.Connected
    val delays = remember(state.nodes) { state.nodes.associate { it.name to it.delay } }
    val groupNames = remember(state.groups) { state.groups.map { it.name }.toSet() }

    val protocols = remember(state.nodes) {
        state.nodes.map { it.type.uppercase() }.filter { it.isNotBlank() }.distinct().take(6)
    }
    var nodes = state.nodes.filter {
        (query.isBlank() || it.name.contains(query, ignoreCase = true) || it.type.contains(query, ignoreCase = true)) &&
            (protocol.isBlank() || it.type.equals(protocol, ignoreCase = true))
    }
    if (sortByDelay) nodes = nodes.sortedBy { it.delay ?: Int.MAX_VALUE }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("节点", style = MaterialTheme.typography.headlineMedium)
            StatusChip(
                label = if (connected) "${state.groups.size} 组 · ${state.nodes.size} 节点" else "未连接",
                tone = if (connected) ChipTone.OK else ChipTone.IDLE,
                dot = connected,
            )
        }
        Spacer(Modifier.height(12.dp))
        KiteTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = "搜索节点 / 协议",
            leadingIcon = KiteIcons.Search,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KiteChip(
                label = if (sortByDelay) "延迟升序" else "默认排序",
                selected = sortByDelay,
                icon = KiteIcons.Sliders,
                onClick = { sortByDelay = !sortByDelay },
                modifier = Modifier.weight(1f),
            )
            KiteChip(
                label = "测速全部",
                selected = false,
                icon = KiteIcons.Gauge,
                onClick = { KiteStore.testAll() },
                enabled = connected && nodes.isNotEmpty(),
                modifier = Modifier.weight(1f),
            )
        }
        if (protocols.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KiteChip(label = "全部", selected = protocol.isBlank(), onClick = { protocol = "" })
                protocols.forEach { p ->
                    KiteChip(label = p, selected = protocol.equals(p, ignoreCase = true), onClick = { protocol = p })
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "点击策略组或节点切换出口 · 长按节点单独测速",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))

        if (!connected) {
            KiteEmptyState(
                title = "尚未连接",
                icon = KiteIcons.Shield,
                body = "连接后可从内核读取策略组与节点列表，并手动切换出口。",
            )
            return@Column
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.groups.isNotEmpty()) {
                item {
                    SectionTitle("策略组 (${state.groups.size})", trailing = {
                        Text(
                            "当前出口 ${state.entryGroup}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    })
                }
                items(state.groups, key = { "g:${it.name}" }) { g ->
                    GroupCard(
                        group = g,
                        nowDelay = delays[g.now],
                        onClick = { pickGroup = g.name },
                    )
                }
                item { Spacer(Modifier.height(6.dp)) }
            }
            item {
                SectionTitle("节点选择 (${nodes.size})", trailing = {
                    Text(
                        "当前 ${state.currentNode.ifBlank { "—" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                })
            }
            if (nodes.isEmpty()) {
                item {
                    KiteEmptyState(
                        title = if (query.isBlank() && protocol.isBlank()) "暂无节点" else "没有匹配的节点",
                        body = if (query.isBlank() && protocol.isBlank()) {
                            "请前往订阅页导入订阅，或检查当前订阅是否包含可用节点。"
                        } else {
                            "试试清空搜索词或切换协议筛选。"
                        },
                    )
                }
            } else {
                items(nodes, key = { "n:${it.name}" }) { node ->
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

    val picked = state.groups.firstOrNull { it.name == pickGroup }
    if (pickGroup != null && picked != null) {
        GroupOptionsSheet(
            group = picked,
            delays = delays,
            groupNames = groupNames,
            onDismiss = { pickGroup = null },
        )
    }
}

private fun groupTypeLabel(type: String): String = when (type) {
    "Selector" -> "手动"
    "URLTest" -> "自动"
    "Fallback" -> "故障转移"
    "LoadBalance" -> "负载均衡"
    "Relay" -> "链式"
    else -> type
}

@Composable
private fun TypeTag(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            .clip(squircle(6.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun GroupCard(group: GroupItem, nowDelay: Int?, onClick: () -> Unit) {
    val entry = group.isEntry
    KiteCard(
        padding = 0.dp,
        container = if (entry) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else Color.Unspecified,
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KiteIconBadge(
                icon = if (group.type == "Selector") KiteIcons.Globe else KiteIcons.Bolt,
                size = 38.dp,
                tint = if (entry) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                background = if (entry) Color.Transparent else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        group.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (entry) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        groupTypeLabel(group.type),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (entry) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(squircle(6.dp))
                            .background(
                                if (entry) Color.Transparent
                                else MaterialTheme.colorScheme.surfaceContainerHighest
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    "当前 ${group.now.ifBlank { "—" }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (entry) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (nowDelay != null) {
                DelayBadge(nowDelay)
                Spacer(Modifier.width(4.dp))
            }
            KiteIcon(
                KiteIcons.ChevronRight,
                contentDescription = null,
                tint = if (entry) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupOptionsSheet(
    group: GroupItem,
    delays: Map<String, Int?>,
    groupNames: Set<String>,
    onDismiss: () -> Unit,
) {
    val selectable = group.type == "Selector"
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = {
            Box(
                Modifier
                    .padding(vertical = 10.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
            )
        },
    ) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    group.name,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                TypeTag(groupTypeLabel(group.type))
            }
            Spacer(Modifier.height(4.dp))
            Text(
                if (selectable) "手动选择：点选后立即生效" else "${groupTypeLabel(group.type)}组由内核按延迟自动切换，不可手动选择",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            if (group.all.isEmpty()) {
                KiteEmptyState(
                    title = "该策略组暂无可选项",
                    icon = KiteIcons.Globe,
                    body = "订阅更新后重新连接即可刷新策略组成员。",
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(group.all, key = { it }) { option ->
                        val isGroup = option in groupNames
                        val selected = option == group.now
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(squircle(14.dp))
                                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .then(
                                    if (selectable) {
                                        Modifier.clickable {
                                            KiteStore.selectGroupOption(group.name, option)
                                            onDismiss()
                                        }
                                    } else Modifier
                                )
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    option,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                    else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (isGroup) {
                                    Text(
                                        "策略组",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            if (!isGroup) {
                                DelayBadge(delays[option])
                            }
                            if (selected) {
                                Spacer(Modifier.width(8.dp))
                                KiteIcon(
                                    KiteIcons.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                    item { Spacer(Modifier.height(20.dp)) }
                }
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
    val shape = squircle(KiteColors.BlockCorner)
    val flag = remember(name) { RegionFlags.detect(name) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (flag != null) {
                    Text(flag, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (type.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        type.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(squircle(6.dp))
                            .background(
                                if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f)
                                else MaterialTheme.colorScheme.surfaceContainerHighest
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        DelayBadge(delay)
        if (selected) {
            Spacer(Modifier.width(8.dp))
            KiteIcon(
                KiteIcons.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
