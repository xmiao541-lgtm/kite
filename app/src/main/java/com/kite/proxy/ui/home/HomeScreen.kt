package com.kite.proxy.ui.home

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.service.VpnState
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.components.ChipTone
import com.kite.proxy.ui.components.DelayBadge
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.SegmentedBar
import com.kite.proxy.ui.components.SpeedChart
import com.kite.proxy.ui.components.StatusChip
import com.kite.proxy.ui.theme.KiteColors
import com.kite.proxy.util.Formatters

/**
 * 首页（FlClash Dashboard 风格）：顶部状态大卡 + 圆形开关 + 光晕，
 * 下方模式分段、出口卡与双序列流量卡。
 */
@Composable
fun HomeScreen(
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenNodes: () -> Unit,
    onOpenSettings: () -> Unit,
    keepAliveHint: String? = null,
) {
    val state by KiteStore.ui.collectAsStateWithLifecycle()
    val connected = state.vpnState is VpnState.Connected
    val connecting = state.vpnState is VpnState.Connecting
    val scroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Kite", style = MaterialTheme.typography.headlineMedium)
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

        keepAliveHint?.let {
            KiteCard(accent = true) {
                Text("保活提示", style = MaterialTheme.typography.titleMedium, color = KiteColors.Warning)
                Spacer(Modifier.height(4.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Text(
                    "去设置 → 保活与后台",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable(onClick = onOpenSettings),
                )
            }
        }

        // 状态大卡（FlClash StatusCard）：柔和光晕 + 左侧出口信息 + 右侧圆形开关
        StatusCard(
            connected = connected,
            connecting = connecting,
            state = state,
            onToggle = if (connected) onDisconnect else onConnect,
        )

        SegmentedBar(
            items = listOf("rule" to "规则", "global" to "全局", "direct" to "直连"),
            selected = state.mode,
            enabled = connected,
            onSelect = { KiteStore.setMode(it) },
        )

        // 当前出口卡
        KiteCard(modifier = Modifier.clickable(onClick = onOpenNodes)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("当前出口", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = state.currentNode.ifBlank { "未选择节点" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = if (state.currentNode == "AUTO") {
                            "自动选择最快 · 当前 ${state.autoNode.ifBlank { "检测中" }}"
                        } else "手动指定出口 · 点击切换",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val autoDelay = state.nodes.firstOrNull { it.name == state.autoNode }?.delay
                if (autoDelay != null) DelayBadge(autoDelay)
                Text("›", fontSize = 26.sp, color = MaterialTheme.colorScheme.primary)
            }
        }

        // 流量卡（FlClash TrafficCard）：下载主色 / 上传次级色 + 双折线
        KiteCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("↓ 下载", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Text(
                        Formatters.rate(state.downRate.toDouble()),
                        style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("↑ 上传", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        Formatters.rate(state.upRate.toDouble()),
                        style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            SpeedChart(state.speedHistory, state.upHistory)
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    "本次 ${Formatters.bytes(state.upTotal + state.downTotal)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "活跃连接 ${state.connections}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "今日 ↓ ${Formatters.bytes(state.todayDown)} · ↑ ${Formatters.bytes(state.todayUp)}",
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (state.vpnState is VpnState.Error) {
            Text(
                "提示：若连接成功但浏览器打不开，请在「设置 → 诊断日志」导出脱敏诊断。",
                style = MaterialTheme.typography.bodySmall,
                color = KiteColors.Warning,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun StatusCard(
    connected: Boolean,
    connecting: Boolean,
    state: com.kite.proxy.ui.KiteUiState,
    onToggle: () -> Unit,
) {
    val shape = RoundedCornerShape(KiteColors.CardCorner)
    val glowAlpha by animateFloatAsState(if (connected) 0.24f else 0.07f, label = "glow")
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 0.90f,
        targetValue = 1.10f,
        animationSpec = infiniteRepeatable(tween(1600)),
        label = "pulseScale",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(188.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline, shape),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        KiteColors.Brand.copy(alpha = glowAlpha),
                        KiteColors.Brand.copy(alpha = 0f),
                    ),
                    center = Offset(size.width * 0.82f, size.height * 0.55f),
                    radius = size.width * 0.72f,
                ),
            )
            if (connected) {
                val c = KiteColors.Brand.copy(alpha = glowAlpha * 0.9f)
                drawCircle(
                    color = c.copy(alpha = 0.28f),
                    radius = 54f * pulse,
                    center = Offset(size.width - 76f, size.height / 2),
                )
                drawCircle(
                    color = c,
                    radius = 54f * pulse,
                    center = Offset(size.width - 76f, size.height / 2),
                    style = Stroke(width = 1.6f),
                )
            }
        }
        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                StatusChip(
                    label = if (connected) "隧道已建立" else if (connecting) "正在连接" else "点击开启代理",
                    tone = if (connected) ChipTone.OK else if (connecting) ChipTone.WARN else ChipTone.IDLE,
                    dot = connected,
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = if (state.currentNode.isNotBlank()) state.currentNode else "Kite 代理",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = when (val s = state.vpnState) {
                        is VpnState.Connected -> "已连接 · ${Formatters.duration((System.currentTimeMillis() - state.connectedAt).coerceAtLeast(0))}"
                        is VpnState.Connecting -> "正在建立 TUN 隧道…"
                        is VpnState.Error -> "连接失败：${s.message}"
                        is VpnState.Disconnected -> "保护你的网络流量"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.vpnState is VpnState.Error) {
                        KiteColors.Error
                    } else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
            Spacer(Modifier.width(12.dp))
            ConnectToggle(connected = connected, connecting = connecting, onClick = onToggle)
        }
    }
}

@Composable
private fun ConnectToggle(connected: Boolean, connecting: Boolean, onClick: () -> Unit) {
    val rotation by rememberInfiniteTransition(label = "spin").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1100)),
        label = "spinAngle",
    )
    val spinColor = MaterialTheme.colorScheme.primary
    val idleIconColor = if (connected) Color.White else MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .size(100.dp)
            .clip(CircleShape)
            .background(
                if (connected) Brush.linearGradient(listOf(KiteColors.Brand, KiteColors.BrandGlow))
                else Brush.linearGradient(
                    listOf(
                        MaterialTheme.colorScheme.surfaceVariant,
                        MaterialTheme.colorScheme.surfaceVariant,
                    )
                )
            )
            .border(
                2.dp,
                if (connected) KiteColors.BrandGlow.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outline,
                CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (connecting) {
            Canvas(Modifier.size(38.dp)) {
                drawArc(
                    color = spinColor,
                    startAngle = rotation,
                    sweepAngle = 280f,
                    useCenter = false,
                    style = Stroke(width = 4f, cap = StrokeCap.Round),
                )
            }
        } else {
            Canvas(Modifier.size(40.dp)) {
                val c = if (connected) Color.White else idleIconColor
                drawCircle(color = c, radius = size.minDimension * 0.33f, style = Stroke(width = 4f))
                drawLine(
                    color = c,
                    start = Offset(size.width / 2, size.height * 0.08f),
                    end = Offset(size.width / 2, size.height * 0.46f),
                    strokeWidth = 4f,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}
