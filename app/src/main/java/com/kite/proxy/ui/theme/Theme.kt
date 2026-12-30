package com.kite.proxy.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** §7.3 视觉规范 */
object KiteColors {
    val Brand = Color(0xFF4F6BFF)
    val BrandGlow = Color(0xFF6C82FF)
    val Error = Color(0xFFE5484D)
    val Success = Color(0xFF30A46C)
    val Warning = Color(0xFFF5A524)
    val Muted = Color(0xFF8A93A5)

    val DarkBg = Color(0xFF0F1115)
    val DarkCard = Color(0xFF171A21)
    val DarkOutline = Color(0xFF262B36)
    val LightBg = Color(0xFFF6F7FB)
    val LightCard = Color(0xFFFFFFFF)
    val LightOutline = Color(0xFFE5E8F0)
}

private val DarkScheme = darkColorScheme(
    primary = KiteColors.BrandGlow,
    onPrimary = Color.White,
    secondary = KiteColors.Success,
    background = KiteColors.DarkBg,
    surface = KiteColors.DarkCard,
    surfaceVariant = Color(0xFF1E222B),
    onSurface = Color(0xFFF1F3F8),
    onSurfaceVariant = Color(0xFFA1A9BA),
    outline = KiteColors.DarkOutline,
    error = KiteColors.Error,
)

private val LightScheme = lightColorScheme(
    primary = KiteColors.Brand,
    onPrimary = Color.White,
    secondary = KiteColors.Success,
    background = KiteColors.LightBg,
    surface = KiteColors.LightCard,
    surfaceVariant = Color(0xFFEFF1F7),
    onSurface = Color(0xFF171A21),
    onSurfaceVariant = Color(0xFF626B7C),
    outline = KiteColors.LightOutline,
    error = KiteColors.Error,
)

private val KiteTypography = Typography(
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 28.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 21.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
)

@Composable
fun KiteTheme(theme: String = "system", content: @Composable () -> Unit) {
    val dark = when (theme) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    // Material You 动态取色在部分华为 ROM 上不可用，固定品牌色（§5.8）
    MaterialTheme(
        colorScheme = if (dark) DarkScheme else LightScheme,
        typography = KiteTypography,
        content = content,
    )
}
