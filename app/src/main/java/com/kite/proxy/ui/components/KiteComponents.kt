package com.kite.proxy.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kite.proxy.ui.theme.KiteColors

@Composable
fun KiteCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp))
            .padding(16.dp),
        content = content,
    )
}

@Composable
fun SectionTitle(text: String, trailing: @Composable (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium)
        trailing?.invoke()
    }
}

@Composable
fun DelayBadge(delay: Int?) {
    val (text, color) = when {
        delay == null || delay <= 0 -> "—" to KiteColors.Muted
        delay < 100 -> "${delay} ms" to KiteColors.Success
        delay < 300 -> "${delay} ms" to KiteColors.Warning
        else -> "${delay} ms" to KiteColors.Error
    }
    Text(
        text = text,
        color = color,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
    )
}

@Composable
fun SettingSwitch(
    title: String,
    summary: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (summary != null) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun SettingRow(
    title: String,
    value: String,
    summary: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (summary != null) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 60 秒滚动速率折线（§7.2） */
@Composable
fun SpeedChart(values: List<Int>, modifier: Modifier = Modifier) {
    val lineColor = MaterialTheme.colorScheme.primary
    val fillColor = lineColor.copy(alpha = 0.16f)
    Canvas(modifier = modifier
        .fillMaxWidth()
        .height(64.dp)
        .clip(RoundedCornerShape(10.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant)) {
        val w = size.width
        val h = size.height
        val maxV = (values.maxOrNull() ?: 0).coerceAtLeast(1024)
        val pts = values.takeLast(60)
        if (pts.size >= 2) {
            val step = w / 59f
            val path = Path()
            val area = Path()
            pts.forEachIndexed { i, v ->
                val x = i * (w / (pts.size - 1).coerceAtLeast(1).toFloat())
                val y = h - (v.toFloat() / maxV) * (h - 8f) - 4f
                if (i == 0) {
                    path.moveTo(x, y)
                    area.moveTo(x, h)
                    area.lineTo(x, y)
                } else {
                    path.lineTo(x, y)
                    area.lineTo(x, y)
                }
            }
            area.lineTo(w, h)
            area.close()
            drawPath(area, fillColor)
            drawPath(path, lineColor, style = Stroke(width = 2f, cap = StrokeCap.Round))
        } else {
            drawLine(
                color = lineColor.copy(alpha = 0.3f),
                start = Offset(0f, h / 2),
                end = Offset(w, h / 2),
                strokeWidth = 1f,
            )
        }
    }
}

/** 底部导航图标（无额外图标库依赖） */
@Composable
fun TabIcon(tab: Int, active: Boolean) {
    val color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(24.dp)) {
        when (tab) {
            0 -> { // 首页：电源圆环
                drawCircle(color = color, radius = size.minDimension * 0.36f, style = Stroke(2.2f))
                drawLine(
                    color = color,
                    start = Offset(size.width / 2, size.height * 0.16f),
                    end = Offset(size.width / 2, size.height * 0.5f),
                    strokeWidth = 2.2f,
                    cap = StrokeCap.Round,
                )
            }
            1 -> { // 节点：三条横线 + 圆点
                for (i in 0..2) {
                    val y = size.height * (0.25f + i * 0.25f)
                    drawCircle(color = color, radius = 2.4f, center = Offset(size.width * 0.18f, y))
                    drawLine(
                        color = color,
                        start = Offset(size.width * 0.32f, y),
                        end = Offset(size.width * 0.86f, y),
                        strokeWidth = 2f,
                        cap = StrokeCap.Round,
                    )
                }
            }
            2 -> { // 订阅：堆叠卡片
                drawRoundRect(
                    color = color,
                    topLeft = Offset(size.width * 0.18f, size.height * 0.30f),
                    size = androidx.compose.ui.geometry.Size(size.width * 0.64f, size.height * 0.50f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(4f),
                    style = Stroke(2f),
                )
                drawLine(
                    color = color,
                    start = Offset(size.width * 0.30f, size.height * 0.22f),
                    end = Offset(size.width * 0.70f, size.height * 0.22f),
                    strokeWidth = 2f,
                    cap = StrokeCap.Round,
                )
            }
            else -> { // 设置：滑块
                for (i in 0..1) {
                    val y = size.height * (0.34f + i * 0.32f)
                    drawLine(
                        color = color,
                        start = Offset(size.width * 0.14f, y),
                        end = Offset(size.width * 0.86f, y),
                        strokeWidth = 2f,
                        cap = StrokeCap.Round,
                    )
                    drawCircle(
                        color = color,
                        radius = 3.6f,
                        center = Offset(size.width * (0.38f + i * 0.24f), y),
                    )
                }
            }
        }
    }
}

@Composable
fun StatusDot(active: Boolean) {
    Box(
        modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(if (active) KiteColors.Success else KiteColors.Muted)
    )
}
