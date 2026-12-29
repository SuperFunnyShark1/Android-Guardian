package com.androidguardian.ui.theme

import android.app.Activity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

enum class GuardianThemeMode {
    DefaultDark,
    QotdLight,
    ChallengeObsidian
}

// Default Dark palette
val ObsidianBg = Color(0xFF0E1014)
val SurfaceSlate = Color(0xFF171B22)
val SurfaceVariantSlate = Color(0xFF212630)
val AccentAmber = Color(0xFFE0A458)
val AccentEmerald = Color(0xFF52B788)
val DangerCrimson = Color(0xFFD9534F)
val TextPrimary = Color(0xFFECEEF2)
val TextMuted = Color(0xFF9AA3B2)

// Radiant Dawn Light palette (Quote of the Day)
val QotdBg = Color(0xFFFBF7EE)
val QotdSidebar = Color(0xFFF3ECDC)
val QotdCard = Color(0xFFFFFFFF)
val QotdCardWarm = Color(0xFFFFF9EC)
val QotdBorder = Color(0xFFE6D5B0)
val QotdGold = Color(0xFFC98A1C)
val QotdGoldDeep = Color(0xFF9A630A)
val QotdSunbeam = Color(0xFFF2B738)
val QotdInk = Color(0xFF1E1B16)
val QotdMuted = Color(0xFF5F5544)
val QotdHopeGreen = Color(0xFF1D7A4C)

// Pitch-Black Obsidian palette (Active Challenges)
val ChBgBlack = Color(0xFF070708)
val ChSidebarBlack = Color(0xFF040405)
val ChSurface = Color(0xFF0E0E10)
val ChSurfaceDeep = Color(0xFF09090B)
val ChBorder = Color(0xFF242428)
val ChBorderStrong = Color(0xFF3D3D44)
val ChCrimson = Color(0xFFC23B33)
val ChEmber = Color(0xFFD48A29)
val ChBtnFill = Color(0xFF19191D)
val ChText = Color(0xFFEAE8E3)
val ChMuted = Color(0xFF8A8884)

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
    onSurfaceVariant = TextMuted,
    outline = Color(0xFF2E3542)
)

private val QotdLightColors = lightColorScheme(
    primary = QotdGold,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = QotdCardWarm,
    onPrimaryContainer = QotdInk,
    secondary = QotdHopeGreen,
    onSecondary = Color(0xFFFFFFFF),
    tertiary = QotdSunbeam,
    error = ChCrimson,
    background = QotdBg,
    onBackground = QotdInk,
    surface = QotdCard,
    onSurface = QotdInk,
    surfaceVariant = QotdCardWarm,
    onSurfaceVariant = QotdMuted,
    outline = QotdBorder
)

private val ChallengeObsidianColors = darkColorScheme(
    primary = ChEmber,
    onPrimary = Color(0xFF0D0802),
    primaryContainer = ChBtnFill,
    onPrimaryContainer = ChText,
    secondary = AccentEmerald,
    onSecondary = Color(0xFF08140E),
    error = ChCrimson,
    onError = Color(0xFFFFFFFF),
    background = ChBgBlack,
    onBackground = ChText,
    surface = ChSurface,
    onSurface = ChText,
    surfaceVariant = ChSurfaceDeep,
    onSurfaceVariant = ChMuted,
    outline = ChBorder
)

val LocalGuardianThemeMode = staticCompositionLocalOf { GuardianThemeMode.DefaultDark }

val QuotePassageStyle = TextStyle(
    fontFamily = FontFamily.Serif,
    fontWeight = FontWeight.Normal,
    fontSize = 20.sp,
    lineHeight = 30.sp
)

val QuoteAttributionStyle = TextStyle(
    fontFamily = FontFamily.Serif,
    fontStyle = FontStyle.Italic,
    fontWeight = FontWeight.Medium,
    fontSize = 14.sp,
    lineHeight = 20.sp
)

val QuoteInputStyle = TextStyle(
    fontFamily = FontFamily.Serif,
    fontWeight = FontWeight.Normal,
    fontSize = 16.sp,
    lineHeight = 24.sp
)

private val GuardianTypography = Typography(
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp)
)

fun colorSchemeForMode(mode: GuardianThemeMode): ColorScheme = when (mode) {
    GuardianThemeMode.DefaultDark -> GuardianDarkColors
    GuardianThemeMode.QotdLight -> QotdLightColors
    GuardianThemeMode.ChallengeObsidian -> ChallengeObsidianColors
}

@Composable
fun AndroidGuardianTheme(
    mode: GuardianThemeMode = GuardianThemeMode.DefaultDark,
    content: @Composable () -> Unit
) {
    val colorScheme = colorSchemeForMode(mode)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val barColor = when (mode) {
                    GuardianThemeMode.QotdLight -> QotdSidebar
                    GuardianThemeMode.ChallengeObsidian -> ChSidebarBlack
                    GuardianThemeMode.DefaultDark -> ObsidianBg
                }
                @Suppress("DEPRECATION")
                window.statusBarColor = barColor.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = barColor.toArgb()
                val controller = WindowCompat.getInsetsController(window, view)
                val isLight = mode == GuardianThemeMode.QotdLight
                controller.isAppearanceLightStatusBars = isLight
                controller.isAppearanceLightNavigationBars = isLight
            }
        }
    }

    CompositionLocalProvider(LocalGuardianThemeMode provides mode) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = GuardianTypography,
            content = content
        )
    }
}
