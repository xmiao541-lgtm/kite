package com.kite.proxy.ui.home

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kite.proxy.service.VpnState
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.KiteUiState
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.SpeedChart
import com.kite.proxy.ui.components.StatusDot
import com.kite.proxy.ui.theme.KiteColors
import com.kite.proxy.util.Formatters
import androidx.compose.animation.core.animateFloat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Kite", style = MaterialTheme.typography.headlineMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusDot(connected)
                Text(
                    when (val s = state.vpnState) {
                        is VpnState.Disconnected -> "未连接"
                        is VpnState.Connecting -> "连接中"
                        is VpnState.Connected -> "已连接"
                        is VpnState.Error -> "异常"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        keepAliveHint?.let {
            KiteCard {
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

        // 大圆连接按钮 + 呼吸光环
        ConnectButton(
            connected = connected,
            connecting = connecting,
            onClick = if (connected) onDisconnect else onConnect,
        )
        Text(
            text = when (val s = state.vpnState) {
                is VpnState.Connected -> "已连接 · ${Formatters.duration((System.currentTimeMillis() - state.connectedAt).coerceAtLeast(0))}"
                is VpnState.Connecting -> "正在建立 TUN 隧道…"
                is VpnState.Error -> "连接失败：${s.message}"
                is VpnState.Disconnected -> "点击连接"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (state.vpnState is VpnState.Error) KiteColors.Error else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        // 当前节点卡片
        KiteCard(modifier = Modifier.clickable(onClick = onOpenNodes)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = state.currentNode.ifBlank { "未选择节点" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (state.currentNode == "AUTO") {
                            "自动选择最快 · 当前 ${state.autoNode.ifBlank { "检测中" }}"
                        } else {
                            "手动指定出口"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("⌄", fontSize = 22.sp, color = MaterialTheme.colorScheme.primary)
            }
        }

        // 模式分段按钮
        ModeSelector(
            mode = state.mode,
            enabled = connected,
            onSelect = { KiteStore.setMode(it) },
        )

        // 实时速率与折线
        KiteCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("↓ 下载", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        Formatters.rate(state.downRate.toDouble()),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("↑ 上传", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        Formatters.rate(state.upRate.toDouble()),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            SpeedChart(state.speedHistory)
            Spacer(Modifier.height(10.dp))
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
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (state.vpnState is VpnState.Error) {
            Text(
                "提示：若连接成功但浏览器打不开，请在「设置 → 导出诊断」查看连接表与内核日志。",
                style = MaterialTheme.typography.bodySmall,
                color = KiteColors.Warning,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ConnectButton(connected: Boolean, connecting: Boolean, onClick: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val pulse by transition.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(tween(1400)),
        label = "pulseScale",
    )
    val ringColor = if (connected) KiteColors.Brand else KiteColors.Muted
    val ringAlpha by animateFloatAsState(if (connected) 0.42f else 0.15f, label = "ringAlpha")

    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(132.dp)) {
        if (connected) {
            Canvas(Modifier.size((118 * pulse).dp)) {
                drawCircle(color = ringColor.copy(alpha = ringAlpha * 0.35f), radius = size.minDimension / 2)
                drawCircle(
                    color = ringColor.copy(alpha = ringAlpha),
                    radius = size.minDimension / 2 - 2f,
                    style = Stroke(width = 2f),
                )
            }
        }
        Box(
            modifier = Modifier
                .size(104.dp)
                .clip(CircleShape)
                .background(if (connected) KiteColors.Brand else MaterialTheme.colorScheme.surface)
                .border(2.dp, if (connected) KiteColors.Brand else MaterialTheme.colorScheme.outline, CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (connecting) {
                Canvas(Modifier.size(36.dp)) {
                    drawArc(
                        color = Color.White,
                        startAngle = 0f,
                        sweepAngle = 270f,
                        useCenter = false,
                        style = Stroke(width = 4f, cap = StrokeCap.Round),
                    )
                }
            } else {
                Canvas(Modifier.size(40.dp)) {
                    val c = if (connected) Color.White else ringColor
                    drawCircle(
                        color = c,
                        radius = size.minDimension * 0.33f,
                        style = Stroke(width = 4f),
                    )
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
}

@Composable
private fun ModeSelector(mode: String, enabled: Boolean, onSelect: (String) -> Unit) {
    val items = listOf("rule" to "规则", "global" to "全局", "direct" to "直连")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(4.dp),
    ) {
        items.forEach { (value, label) ->
            val active = mode == value
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable(enabled = enabled) { onSelect(value) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
