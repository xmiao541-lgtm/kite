package com.kite.proxy.ui.components

import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kite.proxy.ui.theme.KiteColors

/** FlClash 风格分层卡片：28dp 连续圆角 + 柔和阴影 + 细描边 */
@Composable
fun KiteCard(
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(KiteColors.CardCorner)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(
                width = if (accent) 1.5.dp else 1.dp,
                color = if (accent) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline,
                shape = shape,
            )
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

/** FlClash 风格状态胶囊（DashboardChip）：ok / warn / idle */
@Composable
fun StatusChip(
    label: String,
    tone: ChipTone = ChipTone.IDLE,
    dot: Boolean = false,
) {
    val (fg, bg) = when (tone) {
        ChipTone.OK -> KiteColors.Success to MaterialTheme.colorScheme.secondaryContainer
        ChipTone.WARN -> KiteColors.Warning to MaterialTheme.colorScheme.tertiaryContainer
        ChipTone.ERROR -> KiteColors.Error to MaterialTheme.colorScheme.errorContainer
        ChipTone.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceVariant
    }
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (dot) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(fg))
        }
        Text(label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

enum class ChipTone { OK, WARN, ERROR, IDLE }

/**
 * 延迟色标（对齐 FlClash lib/ui/delay_color.dart）：
 * null → 灰色「—」；<0 → error；<600 → success；>=600 → warning。
 */
@Composable
fun DelayBadge(delay: Int?) {
    val (text, fg, bg) = when {
        delay == null -> Triple("—", KiteColors.Muted, Color.Transparent)
        delay < 0 -> Triple("超时", KiteColors.Error, MaterialTheme.colorScheme.errorContainer)
        delay < 600 -> Triple("$delay ms", KiteColors.Success, MaterialTheme.colorScheme.secondaryContainer)
        else -> Triple("$delay ms", KiteColors.Warning, MaterialTheme.colorScheme.tertiaryContainer)
    }
    Text(
        text = text,
        color = fg,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    )
}

@Composable
fun KiteButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    secondary: Boolean = false,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(46.dp),
        shape = RoundedCornerShape(KiteColors.ControlCorner),
        colors = if (secondary) {
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface,
            )
        } else {
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
        },
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

/** 统一分段控件（模式、DNS、TUN 栈、主题、分应用） */
@Composable
fun SegmentedBar(
    items: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(KiteColors.ControlCorner))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(4.dp),
    ) {
        items.forEach { (value, label) ->
            val active = value == selected
            val bg by animateFloatAsState(if (active) 1f else 0f, label = "seg")
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (bg > 0.5f) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable(enabled = enabled) { onSelect(value) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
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
            .padding(vertical = 8.dp),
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
            .padding(vertical = 8.dp),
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

/**
 * FlClash 风格双序列速率图：下载主色（带渐变填充）、上传次级色（半透明主色），
 * 单调折线与柔和网格线。
 */
@Composable
fun SpeedChart(
    downHistory: List<Int>,
    upHistory: List<Int> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val downColor = MaterialTheme.colorScheme.primary
    val upColor = downColor.copy(alpha = 0.45f)
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(84.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        val w = size.width
        val h = size.height
        for (i in 1..3) {
            val y = h * i / 4f
            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
        }
        val down = downHistory.takeLast(60)
        val up = upHistory.takeLast(60)
        val maxV = (down.maxOrNull() ?: 0).coerceAtLeast(
            (up.maxOrNull() ?: 0)
        ).coerceAtLeast(8 * 1024).toFloat()
        fun pathOf(values: List<Int>): Path {
            val p = Path()
            if (values.size >= 2) {
                val step = w / (values.size - 1).coerceAtLeast(1)
                values.forEachIndexed { i, v ->
                    val x = i * step
                    val y = h - (v.toFloat() / maxV) * (h - 12f) - 6f
                    if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                }
            }
            return p
        }
        if (down.size >= 2) {
            val p = pathOf(down)
            val area = Path().apply {
                addPath(p)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(area, Brush.verticalGradient(listOf(downColor.copy(alpha = 0.26f), downColor.copy(alpha = 0f))))
            drawPath(p, downColor, style = Stroke(width = 2.4f, cap = StrokeCap.Round))
        }
        if (up.size >= 2) {
            drawPath(pathOf(up), upColor, style = Stroke(width = 2f, cap = StrokeCap.Round))
        }
        if (down.size < 2 && up.size < 2) {
            drawLine(gridColor, Offset(0f, h / 2), Offset(w, h / 2), strokeWidth = 1f)
        }
    }
}

/** 底部导航图标（无额外图标库依赖） */
@Composable
fun TabIcon(tab: Int, active: Boolean) {
    val color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(24.dp)) {
        when (tab) {
            0 -> {
                drawCircle(color = color, radius = size.minDimension * 0.36f, style = Stroke(2.2f))
                drawLine(
                    color = color,
                    start = Offset(size.width / 2, size.height * 0.16f),
                    end = Offset(size.width / 2, size.height * 0.5f),
                    strokeWidth = 2.2f,
                    cap = StrokeCap.Round,
                )
            }
            1 -> {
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
            2 -> {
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
            else -> {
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
