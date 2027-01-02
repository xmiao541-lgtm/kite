package com.kite.proxy.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kite.proxy.ui.theme.KiteColors
import com.kite.proxy.ui.theme.KiteIcon
import com.kite.proxy.ui.theme.KiteIconSpec
import com.kite.proxy.ui.theme.KiteIcons
import com.kite.proxy.ui.theme.squircle

/**
 * FlClash 风格组件：深度来自色调（Page / Card / Block），卡片无描边无阴影，
 * 圆角统一走连续圆角 squircle。
 */

/** 分层卡片：默认 surface（Card 层），accent 用主色容器着色 */
@Composable
fun KiteCard(
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    container: Color = Color.Unspecified,
    padding: Dp = 18.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = squircle(KiteColors.CardCorner)
    val bg = when {
        container != Color.Unspecified -> container
        accent -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
        else -> MaterialTheme.colorScheme.surface
    }
    var m = modifier.fillMaxWidth().clip(shape)
    if (onClick != null) m = m.clickable(onClick = onClick)
    Column(
        modifier = m.background(bg).padding(padding),
        content = content,
    )
}

/** 小图标徽章：主色容器底 + 主色图标 */
@Composable
fun KiteIconBadge(
    icon: KiteIconSpec,
    tint: Color = MaterialTheme.colorScheme.primary,
    background: Color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
    size: Dp = 36.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(squircle(size * 0.32f))
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        KiteIcon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.56f))
    }
}

/** 可折叠分组卡：箭头旋转 + 展开/收起动画 */
@Composable
fun CollapsibleCard(
    title: String,
    summary: String? = null,
    defaultExpanded: Boolean = false,
    icon: KiteIconSpec? = null,
    trailing: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(defaultExpanded) }
    val arrow by animateFloatAsState(if (expanded) 180f else 0f, tween(220), label = "collapseArrow")
    KiteCard(padding = 16.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                KiteIconBadge(icon, size = 34.dp)
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (summary != null && !expanded) {
                    Spacer(Modifier.height(1.dp))
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
            Spacer(Modifier.width(6.dp))
            KiteIcon(
                KiteIcons.ChevronDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp).rotate(arrow),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(180)) + expandVertically(),
            exit = fadeOut(tween(140)) + shrinkVertically(),
        ) {
            Column {
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(14.dp))
                content()
            }
        }
    }
}

/** 统一可选胶囊：扁平色调（选中 = 主色容器，未选中 = Block 层），不使用渐变与描边 */
@Composable
fun KiteChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: KiteIconSpec? = null,
    compact: Boolean = false,
) {
    val shape = squircle(10.dp)
    val bg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        label = "chipBg",
    )
    val fg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "chipFg",
    )
    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (compact) 6.dp else 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            KiteIcon(
                icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(5.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}

/** 统一空态：Block 层图标徽章 + 标题 + 说明 + 可选操作按钮 */
@Composable
fun KiteEmptyState(
    title: String,
    body: String,
    icon: KiteIconSpec = KiteIcons.Info,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        KiteIconBadge(
            icon = icon,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            background = MaterialTheme.colorScheme.surfaceContainerHighest,
            size = 56.dp,
        )
        Spacer(Modifier.height(14.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (actionText != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            KiteButton(text = actionText, onClick = onAction, secondary = true)
        }
    }
}

@Composable
fun SectionTitle(text: String, trailing: @Composable (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium)
        trailing?.invoke()
    }
}

/** 状态胶囊：ok / warn / error / idle */
@Composable
fun StatusChip(
    label: String,
    tone: ChipTone = ChipTone.IDLE,
    dot: Boolean = false,
    icon: KiteIconSpec? = null,
) {
    val (fg, bg) = when (tone) {
        ChipTone.OK -> MaterialTheme.colorScheme.secondary to MaterialTheme.colorScheme.secondaryContainer
        ChipTone.WARN -> MaterialTheme.colorScheme.onTertiaryContainer to MaterialTheme.colorScheme.tertiaryContainer
        ChipTone.ERROR -> MaterialTheme.colorScheme.error to MaterialTheme.colorScheme.errorContainer
        ChipTone.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerHighest
    }
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (dot) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(fg))
        }
        if (icon != null) {
            KiteIcon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(13.dp))
        }
        Text(label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

enum class ChipTone { OK, WARN, ERROR, IDLE }

/** 延迟色标 */
@Composable
fun DelayBadge(delay: Int?) {
    // 延迟颜色分级：绿 <200ms 优 / 黄 <500ms 一般 / 红 ≥500ms 差；超时与未测为灰
    val (text, fg, bg) = when {
        delay == null -> Triple("—", MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceVariant)
        delay < 0 -> Triple("超时", MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.errorContainer)
        delay < 200 -> Triple("$delay ms", MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.secondaryContainer)
        delay < 500 -> Triple("$delay ms", MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.tertiaryContainer)
        else -> Triple("$delay ms", MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.errorContainer)
    }
    Text(
        text = text,
        color = fg,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        maxLines = 1,
        modifier = Modifier
            .clip(squircle(8.dp))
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
    icon: KiteIconSpec? = null,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(46.dp),
        shape = squircle(14.dp),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp, 0.dp, 0.dp),
        colors = if (secondary) {
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurface,
            )
        } else {
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
        },
    ) {
        if (icon != null) {
            KiteIcon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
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
    val outer = squircle(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(outer)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(4.dp),
    ) {
        items.forEach { (value, label) ->
            val active = value == selected
            val bg by animateColorAsState(
                if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                label = "segBg",
            )
            val fg by animateColorAsState(
                if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                label = "segFg",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(squircle(10.dp))
                    .background(bg)
                    .clickable(enabled = enabled) { onSelect(value) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = fg,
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

/** 双序列速率图：Block 层底色 + 主色/绿色折线 + 轻量渐变填充 */
@Composable
fun SpeedChart(
    downHistory: List<Int>,
    upHistory: List<Int> = emptyList(),
    modifier: Modifier = Modifier,
    chartHeight: Dp = 84.dp,
) {
    val downColor = MaterialTheme.colorScheme.primary
    val upColor = MaterialTheme.colorScheme.secondary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val canvasShape = squircle(14.dp)
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(chartHeight)
            .clip(canvasShape)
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
                    val y = h - (v.toFloat() / maxV) * (h - 14f) - 7f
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
            drawPath(
                area,
                Brush.verticalGradient(
                    listOf(downColor.copy(alpha = 0.24f), downColor.copy(alpha = 0f)),
                ),
            )
            drawPath(p, downColor, style = Stroke(width = 2.4f, cap = StrokeCap.Round))
        }
        if (up.size >= 2) {
            drawPath(pathOf(up), upColor.copy(alpha = 0.85f), style = Stroke(width = 1.8f, cap = StrokeCap.Round))
        }
        if (down.size < 2 && up.size < 2) {
            drawLine(gridColor, Offset(0f, h / 2), Offset(w, h / 2), strokeWidth = 1f)
        }
    }
}

/** 底部导航图标 */
@Composable
fun TabIcon(tab: Int, active: Boolean) {
    val icon = when (tab) {
        0 -> KiteIcons.Home
        1 -> KiteIcons.Nodes
        2 -> KiteIcons.Subscription
        else -> KiteIcons.Settings
    }
    KiteIcon(
        icon,
        contentDescription = null,
        tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(23.dp),
    )
}


/** 设置分组标题：卡片外的灰色小标题（FlClash 风格分组） */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 6.dp, top = 6.dp),
    )
}

/** 设置列表项：左侧线性图标 + 标题/副标题 + 右侧值或开关 + 箭头 */
@Composable
fun KiteListItem(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: KiteIconSpec? = null,
    value: String? = null,
    trailing: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    showChevron: Boolean = onClick != null,
) {
    var m = modifier.fillMaxWidth()
    if (onClick != null) m = m.clickable(onClick = onClick)
    Row(
        modifier = m.padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            KiteIcon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Spacer(Modifier.height(1.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (value != null) {
            Spacer(Modifier.width(10.dp))
            Text(
                value,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        }
        if (showChevron) {
            Spacer(Modifier.width(4.dp))
            KiteIcon(
                KiteIcons.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** 卡片内分隔线：默认与标题文字左对齐（让开 22dp 图标 + 14dp 间距） */
@Composable
fun KiteCardDivider(inset: Dp = 52.dp) {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant,
        modifier = Modifier.padding(start = inset, end = 16.dp),
    )
}

/** 色调填充输入框：无边框、Block 层底色，与 FlClash 的输入框一致 */
@Composable
fun KiteTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    leadingIcon: KiteIconSpec? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 4,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        placeholder = { Text(placeholder, style = MaterialTheme.typography.bodyMedium) },
        leadingIcon = if (leadingIcon != null) {
            {
                KiteIcon(
                    leadingIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        } else {
            null
        },
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        visualTransformation = visualTransformation,
        shape = squircle(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Color.Transparent,
            unfocusedBorderColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            cursorColor = MaterialTheme.colorScheme.primary,
        ),
    )
}

/** 子页面头部：圆形返回键 + 标题 */
@Composable
fun KiteSubPageHeader(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            KiteIcon(
                KiteIcons.ArrowLeft,
                contentDescription = "返回",
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
fun StatusDot(active: Boolean) {
    Box(
        modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(if (active) MaterialTheme.colorScheme.secondary else KiteColors.Muted),
    )
}
