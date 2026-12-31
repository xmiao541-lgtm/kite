package com.kite.proxy.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 视觉规范（§7.3），并按 FlClash Dashboard 的分层圆角与色调校准：
 * page / card / tone / tone2 四级 surface，连续大圆角（大卡 28dp、块 20dp、按钮 14dp）。
 * Material You 动态取色在部分华为 ROM 上不可用，固定品牌色（§5.8）。
 */
object KiteColors {
    val Brand = Color(0xFF4F6BFF)
    val BrandGlow = Color(0xFF6C82FF)
    val Error = Color(0xFFE5484D)
    val Success = Color(0xFF30A46C)
    val Warning = Color(0xFFF5A524)
    val Muted = Color(0xFF8A93A5)

    val DarkBg = Color(0xFF0F1115)
    val DarkCard = Color(0xFF171A21)
    val DarkTone = Color(0xFF1E222B)
    val DarkTone2 = Color(0xFF252A35)
    val LightBg = Color(0xFFF6F7FB)
    val LightCard = Color(0xFFFFFFFF)
    val LightTone = Color(0xFFEFF1F7)
    val LightTone2 = Color(0xFFE7EAF3)

    val CardCorner = 28.dp
    val BlockCorner = 20.dp
    val ControlCorner = 14.dp
}

private val DarkScheme = darkColorScheme(
    primary = KiteColors.BrandGlow,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF28356B),
    onPrimaryContainer = Color(0xFFDCE3FF),
    secondary = KiteColors.Success,
    secondaryContainer = Color(0xFF1B3B2C),
    onSecondaryContainer = Color(0xFFB8EBD0),
    background = KiteColors.DarkBg,
    surface = KiteColors.DarkCard,
    surfaceVariant = KiteColors.DarkTone,
    surfaceContainerHighest = KiteColors.DarkTone2,
    onSurface = Color(0xFFF1F3F8),
    onSurfaceVariant = Color(0xFF9BA4B5),
    outline = Color(0xFF2E3442),
    outlineVariant = Color(0xFF242936),
    error = KiteColors.Error,
    errorContainer = Color(0xFF4A2226),
)

private val LightScheme = lightColorScheme(
    primary = KiteColors.Brand,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE5EAFF),
    onPrimaryContainer = Color(0xFF2A3E9E),
    secondary = KiteColors.Success,
    secondaryContainer = Color(0xFFE2F6EC),
    onSecondaryContainer = Color(0xFF145333),
    background = KiteColors.LightBg,
    surface = KiteColors.LightCard,
    surfaceVariant = KiteColors.LightTone,
    surfaceContainerHighest = KiteColors.LightTone2,
    onSurface = Color(0xFF171A21),
    onSurfaceVariant = Color(0xFF626B7C),
    outline = Color(0xFFE3E7F0),
    outlineVariant = Color(0xFFECEFF6),
    error = KiteColors.Error,
    errorContainer = Color(0xFFFDE8E9),
)

private val KiteTypography = Typography(
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 28.sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 23.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 21.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp),
)

private val KiteShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(KiteColors.ControlCorner),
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
