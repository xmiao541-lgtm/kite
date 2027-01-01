package com.kite.proxy.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * 视觉规范（第四版，对齐 FlClash 实机）：
 * 1. 深度来自色调而不是描边：Page → Card → Block 三级明暗递进，卡片无边框、无阴影；
 * 2. 单一主色（Material You Blue 预设）+ 中性灰阶，不使用渐变与发光；
 * 3. 连续圆角（超椭圆 squircle），卡片 26dp / 块 16dp / 控件 12dp；
 * 4. 字重收敛：标题 SemiBold、正文 Regular、辅助 Medium，不再满屏 Bold。
 * Material You 动态取色在部分华为 ROM 上不可用，固定品牌色（§5.8）。
 */
object KiteColors {
    // 主色（浅色 / 深色两套，深色下主色变亮）
    val Brand = Color(0xFF0B57D0)
    val BrandGlow = Color(0xFFA8C7FA)
    val Accent = Color(0xFF1E8E3E)
    val Error = Color(0xFFBA1A1A)
    val Success = Color(0xFF1E8E3E)
    val Warning = Color(0xFFB06000)
    val Muted = Color(0xFF74777F)

    // 浅色：Page 94 / Card 98 / Block 94（块比卡片略灰，形成层级）
    val LightBg = Color(0xFFF0F1F5)
    val LightCard = Color(0xFFFFFFFF)
    val LightTone = Color(0xFFF2F3F7)
    val LightTone2 = Color(0xFFE7E9EF)
    // 深色：Page 最暗 / Card 略亮 / Block 回落到更暗
    val DarkBg = Color(0xFF0F1013)
    val DarkCard = Color(0xFF1B1C20)
    val DarkTone = Color(0xFF141518)
    val DarkTone2 = Color(0xFF282A2F)

    val CardCorner = 26.dp
    val BlockCorner = 16.dp
    val ControlCorner = 12.dp
}

/**
 * 连续圆角形状（squircle）：用超椭圆 |x|^4 + |y|^4 = 1 采样四角，
 * 边缘到圆角平滑过渡，避免普通圆弧"拐弯太硬"。
 */
class ContinuousCornerShape(private val radius: Dp) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val r = with(density) { radius.toPx() }.coerceIn(0f, minOf(size.width, size.height) / 2f)
        if (r <= 0.5f) return Outline.Rectangle(Rect(Offset.Zero, size))
        val w = size.width
        val h = size.height
        val path = Path()
        val exponent = 0.5f // 2 / n，n = 4
        val steps = 10

        fun corner(cx: Float, cy: Float, sx: Float, sy: Float, from: Float, to: Float) {
            for (i in 1..steps) {
                val t = from + (to - from) * i / steps
                val c = cos(t).coerceAtLeast(0f).pow(exponent)
                val s = sin(t).coerceAtLeast(0f).pow(exponent)
                path.lineTo(cx + sx * r * c, cy + sy * r * s)
            }
        }

        path.moveTo(r, 0f)
        path.lineTo(w - r, 0f)
        corner(w - r, r, 1f, -1f, HALF_PI, 0f)          // 右上
        path.lineTo(w, h - r)
        corner(w - r, h - r, 1f, 1f, 0f, HALF_PI)       // 右下
        path.lineTo(r, h)
        corner(r, h - r, -1f, 1f, HALF_PI, 0f)          // 左下
        path.lineTo(0f, r)
        corner(r, r, -1f, -1f, 0f, HALF_PI)             // 左上
        path.close()
        return Outline.Generic(path)
    }
}

private const val HALF_PI = (Math.PI / 2.0).toFloat()

/** 连续圆角简写：squircle(26.dp) */
fun squircle(radius: Dp): Shape = ContinuousCornerShape(radius)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFA8C7FA),
    onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF0842A0),
    onPrimaryContainer = Color(0xFFD3E3FD),
    secondary = Color(0xFF7DD89A),
    onSecondary = Color(0xFF0B3D1F),
    secondaryContainer = Color(0xFF1E4630),
    onSecondaryContainer = Color(0xFFB6F0C6),
    tertiary = Color(0xFFFFD9A0),
    onTertiary = Color(0xFF4A3413),
    tertiaryContainer = Color(0xFF4A3413),
    onTertiaryContainer = Color(0xFFFFD9A0),
    background = KiteColors.DarkBg,
    onBackground = Color(0xFFE4E5E9),
    surface = KiteColors.DarkCard,
    onSurface = Color(0xFFE4E5E9),
    surfaceVariant = KiteColors.DarkTone,
    onSurfaceVariant = Color(0xFF9BA0A8),
    surfaceContainerLowest = Color(0xFF0B0C0E),
    surfaceContainerLow = Color(0xFF17181C),
    surfaceContainer = KiteColors.DarkCard,
    surfaceContainerHigh = Color(0xFF222429),
    surfaceContainerHighest = KiteColors.DarkTone2,
    outline = Color(0xFF3A3D44),
    outlineVariant = Color(0xFF26282D),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF5C1A16),
    onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFE4E5E9),
    inverseOnSurface = Color(0xFF1B1C20),
    inversePrimary = KiteColors.Brand,
)

private val LightScheme = lightColorScheme(
    primary = KiteColors.Brand,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD3E3FD),
    onPrimaryContainer = Color(0xFF041E49),
    secondary = KiteColors.Success,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCF3E3),
    onSecondaryContainer = Color(0xFF0A3D1E),
    tertiary = Color(0xFF8A5000),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFDE7C8),
    onTertiaryContainer = Color(0xFF6A3D00),
    background = KiteColors.LightBg,
    onBackground = Color(0xFF1A1C20),
    surface = KiteColors.LightCard,
    onSurface = Color(0xFF1A1C20),
    surfaceVariant = KiteColors.LightTone,
    onSurfaceVariant = Color(0xFF5F636B),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F8FA),
    surfaceContainer = KiteColors.LightCard,
    surfaceContainerHigh = KiteColors.LightTone,
    surfaceContainerHighest = KiteColors.LightTone2,
    outline = Color(0xFFC9CCD4),
    outlineVariant = Color(0xFFE8EAEF),
    error = KiteColors.Error,
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    inverseSurface = Color(0xFF2F3033),
    inverseOnSurface = Color(0xFFF1F0F4),
    inversePrimary = KiteColors.BrandGlow,
)

private val KiteTypography = Typography(
    headlineMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 26.sp, letterSpacing = (-0.2).sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 21.sp, letterSpacing = (-0.1).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 20.sp, letterSpacing = 0.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, letterSpacing = 0.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, letterSpacing = 0.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, letterSpacing = 0.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, letterSpacing = 0.1.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 0.2.sp),
)

private val KiteShapes = Shapes(
    // MaterialTheme.shapes 要求 CornerBasedShape；组件内统一使用 squircle() 连续圆角
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(KiteColors.BlockCorner),
    extraLarge = RoundedCornerShape(KiteColors.CardCorner),
)

@Composable
fun KiteTheme(theme: String = "system", content: @Composable () -> Unit) {
    val dark = when (theme) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (dark) DarkScheme else LightScheme,
        typography = KiteTypography,
        shapes = KiteShapes,
        content = content,
    )
}
