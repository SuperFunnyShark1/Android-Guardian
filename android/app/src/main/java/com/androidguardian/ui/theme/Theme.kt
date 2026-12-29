package com.androidguardian.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val ObsidianBg = Color(0xFF0E1014)
val SurfaceSlate = Color(0xFF171B22)
val SurfaceVariantSlate = Color(0xFF212630)
val AccentAmber = Color(0xFFE0A458)
val AccentEmerald = Color(0xFF52B788)
val DangerCrimson = Color(0xFFD9534F)
val TextPrimary = Color(0xFFECEEF2)
val TextMuted = Color(0xFF9AA3B2)

private val GuardianDarkColors = darkColorScheme(
    primary = AccentAmber,
    onPrimary = Color(0xFF1B1306),
    secondary = AccentEmerald,
    onSecondary = Color(0xFF091A12),
    error = DangerCrimson,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = SurfaceSlate,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceVariantSlate,
    onSurfaceVariant = TextMuted
)

val QuotePassageStyle = TextStyle(
    fontFamily = FontFamily.Serif,
    fontWeight = FontWeight.Normal,
    fontSize = 20.sp,
    lineHeight = 30.sp,
    color = TextPrimary
)

val QuoteAttributionStyle = TextStyle(
    fontFamily = FontFamily.Serif,
    fontStyle = FontStyle.Italic,
    fontWeight = FontWeight.Medium,
    fontSize = 14.sp,
    lineHeight = 20.sp,
    color = AccentAmber
)

val QuoteInputStyle = TextStyle(
    fontFamily = FontFamily.Serif,
    fontWeight = FontWeight.Normal,
    fontSize = 16.sp,
    lineHeight = 24.sp,
    color = TextPrimary
)

private val GuardianTypography = Typography(
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp)
)

@Composable
fun AndroidGuardianTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = GuardianDarkColors,
        typography = GuardianTypography,
        content = content
    )
}
