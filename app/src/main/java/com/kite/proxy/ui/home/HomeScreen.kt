package com.kite.proxy.ui.home

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.data.prefs.ProfileMeta
import com.kite.proxy.parser.SubscriptionInfo
import com.kite.proxy.service.VpnState
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.LiveConn
import com.kite.proxy.ui.components.ChipTone
import com.kite.proxy.ui.components.DelayBadge
import com.kite.proxy.ui.components.KiteButton
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.KiteEmptyState
import com.kite.proxy.ui.components.KiteIconBadge
import com.kite.proxy.ui.components.SegmentedBar
import com.kite.proxy.ui.components.SpeedChart
import com.kite.proxy.ui.components.StatusChip
import com.kite.proxy.ui.theme.KiteColors
import com.kite.proxy.ui.theme.KiteIcon
import com.kite.proxy.ui.theme.KiteIcons
import com.kite.proxy.ui.theme.squircle
import com.kite.proxy.util.Formatters

/**
 * 首页（第四版，对齐 FlClash 实机）：
 * 单列卡片流 —— 顶栏 → 连接状态卡（大电源键 + 三指标）→ 当前节点 / 代理模式 → 实时流量 → 异常态。
 * 深度只来自色调（Page / Card / Block），不使用渐变与描边；仅调整界面，不改变代理逻辑。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenNodes: () -> Unit,
    onOpenProfiles: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenKeepAlive: () -> Unit,
    onExportDiagnostics: () -> Unit,
    keepAliveHint: String? = null,
) {
    val state by KiteStore.ui.collectAsStateWithLifecycle()
    val connected = state.vpnState is VpnState.Connected
    val connecting = state.vpnState is VpnState.Connecting
    val scroll = rememberScrollState()
    var showQuickPicker by remember { mutableStateOf(false) }
    val currentDelay = state.nodes.firstOrNull { it.name == state.currentNode }?.delay
        ?: state.nodes.firstOrNull { it.name == state.autoNode }?.delay
    val entry = state.groups.firstOrNull { it.isEntry } ?: state.groups.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(2.dp))
        // 顶栏：应用名 + 运行状态
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KiteIconBadge(KiteIcons.Kite, size = 34.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Kite", style = MaterialTheme.typography.titleLarge)
                Text(
                    "轻量 · 安全 · 可控",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusChip(
                label = when (state.vpnState) {
                    is VpnState.Disconnected -> "未连接"
                    is VpnState.Connecting -> "连接中"
                    is VpnState.Connected -> "运行中"
                    is VpnState.Error -> "异常"
                },
                tone = when (state.vpnState) {
                    is VpnState.Connected -> ChipTone.OK
                    is VpnState.Connecting -> ChipTone.WARN
                    is VpnState.Error -> ChipTone.ERROR
                    else -> ChipTone.IDLE
                },
                dot = connected,
            )
        }

        // 1. 连接状态卡：电源键居中 + 状态 + 三指标
        ConnectionCard(
            state = state,
            connected = connected,
            connecting = connecting,
            currentDelay = currentDelay,
            onToggle = if (connected) onDisconnect else onConnect,
        )

        // 2. 订阅信息卡（Karing 式）：当前订阅的流量配额与到期时间
        state.activeProfile?.let { profile -> SubscriptionCard(profile, onClick = onOpenProfiles) }

        // 3. 保活提示：一行轻量提示条
        keepAliveHint?.let {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(squircle(16.dp))
                    .background(MaterialTheme.colorScheme.tertiaryContainer)
                    .clickable(onClick = onOpenKeepAlive)
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KiteIcon(
                    KiteIcons.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "未忽略电池优化，后台可能被冻结",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                Text(
                    "去设置",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }

        // 3. 代理卡：当前节点 + 代理模式
        KiteCard(padding = 0.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showQuickPicker = true }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KiteIconBadge(KiteIcons.Globe, size = 38.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (entry != null && entry.now.isNotBlank() && entry.now != state.currentNode)
                            "当前节点 · ${entry.now}"
                        else "当前节点",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        state.currentNode.ifBlank { "未选择节点" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (currentDelay != null) {
                    DelayBadge(currentDelay)
                    Spacer(Modifier.width(4.dp))
                }
                KiteIcon(
                    KiteIcons.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "代理模式",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        when (state.mode) {
                            "global" -> "所有流量走代理"
                            "direct" -> "所有流量直连"
                            else -> "按规则分流"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(10.dp))
                SegmentedBar(
                    items = listOf("rule" to "规则", "global" to "全局", "direct" to "直连"),
                    selected = state.mode,
                    onSelect = { KiteStore.setMode(it) },
                    enabled = connected,
                )
            }
        }

        // 4. 实时流量卡
        KiteCard {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("实时流量", style = MaterialTheme.typography.titleMedium)
                Text(
                    "活跃连接 ${state.connections}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        KiteIcon(
                            KiteIcons.Download,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "下载",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        Formatters.rate(state.downRate.toDouble()),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontFeatureSettings = "tnum",
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        KiteIcon(
                            KiteIcons.Upload,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "上传",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        Formatters.rate(state.upRate.toDouble()),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontFeatureSettings = "tnum",
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            SpeedChart(state.speedHistory, state.upHistory, chartHeight = 76.dp)
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "今日 ↓ ${Formatters.bytes(state.todayDown)}  ↑ ${Formatters.bytes(state.todayUp)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "本次 ${Formatters.bytes(state.downTotal + state.upTotal)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }

        // 5. 实时连接迷你列表（FlClash 式）：谁在连接、走了哪个节点、用了多少流量
        if (connected && state.liveConns.isNotEmpty()) {
            LiveConnectionsCard(
                conns = state.liveConns,
                total = state.connections,
            )
        }

        // 6. 异常态：错误容器着色 + 导出诊断
        val errorState = state.vpnState as? VpnState.Error
        if (errorState != null) {
            KiteCard(container = MaterialTheme.colorScheme.errorContainer) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    KiteIcon(
                        KiteIcons.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "连接异常",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    errorState.message.ifBlank { "若连接成功但浏览器打不开，请导出脱敏诊断。" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                )
                Spacer(Modifier.height(12.dp))
                KiteButton(
                    text = "导出脱敏诊断",
                    icon = KiteIcons.Document,
                    onClick = onExportDiagnostics,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    if (showQuickPicker) {
        NodeQuickPicker(
            onDismiss = { showQuickPicker = false },
            onOpenNodes = {
                showQuickPicker = false
                onOpenNodes()
            },
        )
    }
}

@Composable
private fun ConnectionCard(
    state: com.kite.proxy.ui.KiteUiState,
    connected: Boolean,
    connecting: Boolean,
    currentDelay: Int?,
    onToggle: () -> Unit,
) {
    KiteCard(padding = 20.dp) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(2.dp))
            PowerButton(connected = connected, connecting = connecting, onClick = onToggle)
            Spacer(Modifier.height(14.dp))
            Text(
                text = when (state.vpnState) {
                    is VpnState.Connected -> "已连接"
                    is VpnState.Connecting -> "连接中"
                    is VpnState.Error -> "连接失败"
                    is VpnState.Disconnected -> "未连接"
                },
                style = MaterialTheme.typography.headlineSmall,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = when (val s = state.vpnState) {
                    is VpnState.Connected ->
                        "${state.currentNode.ifBlank { "节点选择中" }} · 已连接 ${Formatters.duration((System.currentTimeMillis() - state.connectedAt).coerceAtLeast(0))}"
                    is VpnState.Connecting -> "正在建立 TUN 隧道…"
                    is VpnState.Error -> s.message.ifBlank { "请重试或导出诊断" }
                    is VpnState.Disconnected -> "轻触电源键开启代理"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(18.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Metric("出口延迟", if (currentDelay != null) "$currentDelay ms" else "—", Modifier.weight(1f))
                MetricDivider()
                Metric("今日流量", Formatters.bytes(state.todayDown + state.todayUp), Modifier.weight(1f))
                MetricDivider()
                Metric("活跃连接", "${state.connections}", Modifier.weight(1f))
            }
            if (connected && state.coreVersion.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Text(
                    "内核 ${state.coreVersion}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun MetricDivider() {
    Box(
        Modifier
            .width(1.dp)
            .height(26.dp)
            .background(MaterialTheme.colorScheme.outlineVariant),
    )
}

@Composable
private fun PowerButton(connected: Boolean, connecting: Boolean, onClick: () -> Unit) {
    val rotation by rememberInfiniteTransition(label = "spin").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
        label = "spinAngle",
    )
    val halo = if (connected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent
    val circle = when {
        connected -> MaterialTheme.colorScheme.primary
        connecting -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val iconTint = when {
        connected -> MaterialTheme.colorScheme.onPrimary
        connecting -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.primary
    }
    Box(
        modifier = Modifier
            .size(104.dp)
            .clip(CircleShape)
            .background(halo)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(circle),
            contentAlignment = Alignment.Center,
        ) {
            if (connecting) {
                val ring = MaterialTheme.colorScheme.primary
                Canvas(Modifier.size(76.dp)) {
                    val stroke = 3.dp.toPx()
                    drawArc(
                        color = ring,
                        startAngle = rotation,
                        sweepAngle = 110f,
                        useCenter = false,
                        topLeft = Offset(stroke, stroke),
                        size = Size(size.width - stroke * 2, size.height - stroke * 2),
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            }
            KiteIcon(
                KiteIcons.Power,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(32.dp),
            )
        }
    }
}

@Composable
private fun SubscriptionCard(profile: ProfileMeta, onClick: () -> Unit) {
    val info = remember(profile.userInfo) { SubscriptionInfo.fromJson(profile.userInfo) }
    val dayFmt = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA) }
    KiteCard(padding = 0.dp, onClick = onClick) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KiteIconBadge(KiteIcons.Subscription, size = 38.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    profile.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    if (profile.nodeCount > 0) "当前订阅 · ${profile.nodeCount} 个节点" else "当前订阅",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            KiteIcon(
                KiteIcons.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
        if (info != null && (info.total > 0 || info.expire > 0)) {
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Column(Modifier.padding(horizontal = 16.dp, vertical = 13.dp)) {
                if (info.total > 0) {
                    val barColor = when {
                        info.expired || info.usagePercent >= 0.9f -> MaterialTheme.colorScheme.error
                        info.usagePercent >= 0.7f -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.primary
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "已用 ${Formatters.bytes(info.used)} / ${Formatters.bytes(info.total)}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "${(info.usagePercent * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFeatureSettings = "tnum",
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = barColor,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { info.usagePercent },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                        color = barColor,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
                if (info.expire > 0) {
                    Spacer(if (info.total > 0) Modifier.height(8.dp) else Modifier.height(2.dp))
                    val days = (info.expire * 1000L - System.currentTimeMillis()) / 86_400_000L
                    Text(
                        if (info.expired) "已于 ${dayFmt.format(java.util.Date(info.expire * 1000L))} 到期，请续费后更新订阅"
                        else "到期 ${dayFmt.format(java.util.Date(info.expire * 1000L))} · 剩余 $days 天",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = if (info.expired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveConnectionsCard(conns: List<LiveConn>, total: Int) {
    KiteCard {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("实时连接", style = MaterialTheme.typography.titleMedium)
            Text(
                "共 $total 条 · 按流量排序",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(10.dp))
        conns.take(6).forEachIndexed { i, c ->
            if (i > 0) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.padding(vertical = 7.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        c.host.ifBlank { "未知目标" },
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(1.dp))
                    val ruleLabel = when {
                        c.chain.isNotBlank() && c.rule.isNotBlank() -> "${c.rule} → ${c.chain}"
                        c.chain.isNotBlank() -> c.chain
                        c.rule.isNotBlank() -> c.rule
                        else -> ""
                    }
                    if (ruleLabel.isNotBlank()) {
                        Text(
                            ruleLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    "↓${Formatters.bytes(c.down)} ↑${Formatters.bytes(c.up)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (conns.size > 6) {
            Spacer(Modifier.height(8.dp))
            Text(
                "仅显示流量前 6 条连接",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NodeQuickPicker(
    onDismiss: () -> Unit,
    onOpenNodes: () -> Unit,
) {
    val state by KiteStore.ui.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    val entry = state.groups.firstOrNull { it.isEntry } ?: state.groups.firstOrNull()
    val groupNames = remember(state.groups) { state.groups.map { it.name }.toSet() }
    val nodeByName = remember(state.nodes) { state.nodes.associateBy { it.name } }
    val options: List<String> = entry?.all?.takeIf { it.isNotEmpty() } ?: state.nodes.map { it.name }
    val filtered = options.filter { opt ->
        query.isBlank() || opt.contains(query, ignoreCase = true) ||
            (nodeByName[opt]?.type?.contains(query, ignoreCase = true) == true)
    }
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
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("选择节点", style = MaterialTheme.typography.titleLarge)
                Text(
                    "全部节点 ›",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable(onClick = onOpenNodes),
                )
            }
            Spacer(Modifier.height(12.dp))
            if (options.size > 8) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text("搜索节点", style = MaterialTheme.typography.bodyMedium)
                    },
                    leadingIcon = {
                        KiteIcon(
                            KiteIcons.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    singleLine = true,
                    shape = squircle(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        cursorColor = MaterialTheme.colorScheme.primary,
                    ),
                )
                Spacer(Modifier.height(10.dp))
            }
            if (filtered.isEmpty()) {
                KiteEmptyState(
                    title = "暂无可选节点",
                    icon = KiteIcons.Globe,
                    body = "连接后可从内核读取节点；若还没有订阅，请先前往订阅页导入。",
                    actionText = "前往订阅页",
                    onAction = onOpenNodes,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(filtered, key = { it }) { opt ->
                        val isGroup = opt in groupNames
                        val node = nodeByName[opt]
                        val selected = if (entry != null) opt == entry.now else node?.selected == true
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(squircle(14.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primaryContainer
                                    else Color.Transparent,
                                )
                                .clickable {
                                    if (entry != null) KiteStore.selectGroupOption(entry.name, opt)
                                    else KiteStore.selectNode(opt)
                                    onDismiss()
                                }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    opt,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                    else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val sub = when {
                                    isGroup -> "策略组"
                                    node != null && node.type.isNotBlank() -> node.type.uppercase()
                                    else -> ""
                                }
                                if (sub.isNotBlank()) {
                                    Text(
                                        sub,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            if (!isGroup && node != null) {
                                DelayBadge(node.delay)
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
