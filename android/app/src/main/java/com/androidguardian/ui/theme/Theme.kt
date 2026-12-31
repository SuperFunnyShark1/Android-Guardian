package com.androidguardian.ui.theme

import android.app.Activity
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.androidguardian.R

enum class AppThemePreference(val id: String, val displayName: String, val subtitle: String) {
    AUTO("auto", "Auto (Seasonal)", "Oct: Halloween • Dec: Christmas"),
    DEFAULT("default", "Default", "Starry Night + Dawn Daily"),
    CHRISTMAS("christmas", "Christmas", "Snow, Pine, Crimson & Gold (Dec)"),
    HALLOWEEN("halloween", "Halloween", "Pumpkin, Midnight & Violet (Oct)");

    companion object {
        fun fromId(raw: String?): AppThemePreference =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

enum class ResolvedAppTheme {
    DEFAULT,
    CHRISTMAS,
    HALLOWEEN
}

enum class GuardianThemeMode {
    DefaultDark,
    QotdLight,
    ChallengeObsidian,
    Christmas,
    Halloween
}

@Immutable
data class GuardianSemanticColors(
    val accent: Color,
    val success: Color,
    val danger: Color,
    val cardSurface: Color,
    val cardBorder: Color?,
    val navContainer: Color,
    val navSelectedIcon: Color,
    val navSelectedText: Color,
    val navUnselected: Color,
    val navIndicator: Color,
    val statusBar: Color,
    val isLight: Boolean
)

fun resolveEffectiveTheme(preference: AppThemePreference, monthValue: Int): ResolvedAppTheme =
    when (preference) {
        AppThemePreference.AUTO -> when (monthValue) {
            12 -> ResolvedAppTheme.CHRISTMAS
            10 -> ResolvedAppTheme.HALLOWEEN
            else -> ResolvedAppTheme.DEFAULT
        }
        AppThemePreference.DEFAULT -> ResolvedAppTheme.DEFAULT
        AppThemePreference.CHRISTMAS -> ResolvedAppTheme.CHRISTMAS
        AppThemePreference.HALLOWEEN -> ResolvedAppTheme.HALLOWEEN
    }

const val TAB_DAILY = 0
const val TAB_ALARMS = 1
const val TAB_OVERVIEW = 2
const val TAB_BLOCKLIST = 3
const val TAB_CHALLENGE = 4
const val TAB_YT_REELS = 5
const val TAB_SETUP = 6

/**
 * Daily Quote (tab 0) and Challenges (tab 4) are strict sanctuary screens:
 * never apply seasonal colors, animations, or tap/tab SFX to them.
 */
fun isThemeFxAllowedForTab(selectedTab: Int): Boolean =
    selectedTab != TAB_DAILY && selectedTab != TAB_CHALLENGE

fun isTouchFxAllowed(selectedTab: Int, resolvedAppTheme: ResolvedAppTheme): Boolean =
    isThemeFxAllowedForTab(selectedTab) && resolvedAppTheme != ResolvedAppTheme.DEFAULT

fun resolveScreenThemeMode(
    selectedTab: Int,
    hasActiveChallenge: Boolean,
    resolvedAppTheme: ResolvedAppTheme
): GuardianThemeMode = when {
    selectedTab == TAB_DAILY -> GuardianThemeMode.QotdLight
    selectedTab == TAB_CHALLENGE && hasActiveChallenge -> GuardianThemeMode.ChallengeObsidian
    selectedTab == TAB_CHALLENGE -> GuardianThemeMode.DefaultDark
    resolvedAppTheme == ResolvedAppTheme.CHRISTMAS -> GuardianThemeMode.Christmas
    resolvedAppTheme == ResolvedAppTheme.HALLOWEEN -> GuardianThemeMode.Halloween
    else -> GuardianThemeMode.DefaultDark
}

// Default Dark palette (Starry Night)
val ObsidianBg = Color(0xFF0E1014)
val SurfaceSlate = Color(0xFF171B22)
val SurfaceVariantSlate = Color(0xFF212630)
val AccentAmber = Color(0xFFE0A458)
val AccentEmerald = Color(0xFF52B788)
val DangerCrimson = Color(0xFFD9534F)
val TextPrimary = Color(0xFFFFFFFF)
val TextMuted = Color(0xFFE4EAF5)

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
val ChText = Color(0xFFFFFFFF)
val ChMuted = Color(0xFFB5B2AC)
val AlarmMutedGold = Color(0xFFC9A24B)
val AlarmGoldSurface = Color(0xFF1F190D)

// Christmas palette (December — Pine Evergreen, Santa Crimson & Starlight Gold)
val XmasBg = Color(0xFF0A2317)
val XmasNav = Color(0xFF3A0F16)
val XmasSurface = Color(0xFF143626)
val XmasSurfaceVariant = Color(0xFF28181D)
val XmasHollyRed = Color(0xFFE53935)
val XmasGold = Color(0xFFFFD166)
val XmasEmerald = Color(0xFF39C97E)
val XmasText = Color(0xFFFFFFFF)
val XmasMuted = Color(0xFFECF7F1)
val XmasOutline = Color(0xFFD4A74A)

// Halloween palette (October — Haunted Midnight, Pumpkin Orange & Spectral Violet)
val HallowBg = Color(0xFF100B16)
val HallowNav = Color(0xFF150E1E)
val HallowSurface = Color(0xFF1B1325)
val HallowSurfaceVariant = Color(0xFF271C36)
val HallowPumpkin = Color(0xFFFF7A1A)
val HallowViolet = Color(0xFFA77BFF)
val HallowMint = Color(0xFF5CE0A0)
val HallowText = Color(0xFFFFFFFF)
val HallowMuted = Color(0xFFF3ECFA)
val HallowOutline = Color(0xFF3A2A4F)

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

private val ChristmasDarkColors = darkColorScheme(
    primary = XmasHollyRed,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF4F171D),
    onPrimaryContainer = Color(0xFFFFE4E2),
    secondary = XmasGold,
    onSecondary = Color(0xFF261803),
    tertiary = XmasEmerald,
    onTertiary = Color(0xFF062014),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2B0606),
    background = XmasBg,
    onBackground = XmasText,
    surface = XmasSurface,
    onSurface = XmasText,
    surfaceVariant = XmasSurfaceVariant,
    onSurfaceVariant = XmasMuted,
    outline = XmasOutline
)

private val HalloweenDarkColors = darkColorScheme(
    primary = HallowPumpkin,
    onPrimary = Color(0xFF1F0D00),
    primaryContainer = Color(0xFF42210A),
    onPrimaryContainer = Color(0xFFFFDFC7),
    secondary = HallowViolet,
    onSecondary = Color(0xFF170B2B),
    tertiary = HallowMint,
    onTertiary = Color(0xFF062116),
    error = Color(0xFFFF4D5A),
    onError = Color(0xFF2B0409),
    background = HallowBg,
    onBackground = HallowText,
    surface = HallowSurface,
    onSurface = HallowText,
    surfaceVariant = HallowSurfaceVariant,
    onSurfaceVariant = HallowMuted,
    outline = HallowOutline
)

private val DefaultSemanticColors = GuardianSemanticColors(
    accent = AccentAmber,
    success = AccentEmerald,
    danger = DangerCrimson,
    cardSurface = SurfaceSlate.copy(alpha = 0.90f),
    cardBorder = Color(0xFF2A3548).copy(alpha = 0.78f),
    navContainer = SurfaceSlate,
    navSelectedIcon = AccentAmber,
    navSelectedText = TextPrimary,
    navUnselected = Color(0xFFDCE3F0),
    navIndicator = SurfaceVariantSlate,
    statusBar = ObsidianBg,
    isLight = false
)

private val QotdSemanticColors = GuardianSemanticColors(
    accent = QotdGoldDeep,
    success = QotdHopeGreen,
    danger = ChCrimson,
    cardSurface = QotdCard,
    cardBorder = QotdBorder,
    navContainer = QotdSidebar,
    navSelectedIcon = QotdGoldDeep,
    navSelectedText = QotdInk,
    navUnselected = QotdMuted,
    navIndicator = QotdCardWarm,
    statusBar = QotdSidebar,
    isLight = true
)

private val ChallengeSemanticColors = GuardianSemanticColors(
    accent = ChEmber,
    success = AccentEmerald,
    danger = ChCrimson,
    cardSurface = ChSurface,
    cardBorder = ChBorder,
    navContainer = ChSidebarBlack,
    navSelectedIcon = ChEmber,
    navSelectedText = ChText,
    navUnselected = ChMuted,
    navIndicator = ChBtnFill,
    statusBar = ChSidebarBlack,
    isLight = false
)

private val ChristmasSemanticColors = GuardianSemanticColors(
    accent = XmasGold,
    success = XmasEmerald,
    danger = Color(0xFFFF6B6B),
    cardSurface = XmasSurface.copy(alpha = 0.90f),
    cardBorder = XmasGold.copy(alpha = 0.50f),
    navContainer = XmasNav,
    navSelectedIcon = XmasGold,
    navSelectedText = XmasText,
    navUnselected = Color(0xFFF5D8DD),
    navIndicator = Color(0xFF163B2A),
    statusBar = XmasBg,
    isLight = false
)

private val HalloweenSemanticColors = GuardianSemanticColors(
    accent = HallowPumpkin,
    success = HallowMint,
    danger = Color(0xFFFF4D5A),
    cardSurface = HallowSurface.copy(alpha = 0.90f),
    cardBorder = HallowOutline.copy(alpha = 0.85f),
    navContainer = HallowNav,
    navSelectedIcon = HallowPumpkin,
    navSelectedText = HallowText,
    navUnselected = Color(0xFFE5D8F2),
    navIndicator = HallowSurfaceVariant,
    statusBar = HallowBg,
    isLight = false
)

val LocalGuardianThemeMode = staticCompositionLocalOf { GuardianThemeMode.DefaultDark }
val LocalGuardianColors = staticCompositionLocalOf { DefaultSemanticColors }

val SatoshiFontFamily = FontFamily(
    Font(R.font.satoshi_regular, FontWeight.Normal),
    Font(R.font.satoshi_medium, FontWeight.Medium),
    Font(R.font.satoshi_bold, FontWeight.SemiBold),
    Font(R.font.satoshi_bold, FontWeight.Bold)
)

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

private val ReadableDarkTextShadow = Shadow(
    color = Color(0xFF000000),
    offset = Offset(0f, 1.5f),
    blurRadius = 3.5f
)

@Composable
fun guardianCardColors(
    containerColor: Color = LocalGuardianColors.current.cardSurface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface
): CardColors = CardDefaults.cardColors(
    containerColor = containerColor,
    contentColor = contentColor
)

fun typographyForMode(mode: GuardianThemeMode): Typography {
    val textShadow: Shadow? = when (mode) {
        GuardianThemeMode.DefaultDark,
        GuardianThemeMode.Christmas,
        GuardianThemeMode.Halloween -> ReadableDarkTextShadow
        GuardianThemeMode.QotdLight,
        GuardianThemeMode.ChallengeObsidian -> null
    }
    return Typography(
        displayLarge = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.Bold, shadow = textShadow),
        displayMedium = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.Bold, shadow = textShadow),
        displaySmall = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.Bold, shadow = textShadow),
        headlineLarge = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.Bold, shadow = textShadow),
        headlineMedium = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp, shadow = textShadow),
        headlineSmall = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp, shadow = textShadow),
        titleLarge = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 24.sp, shadow = textShadow),
        titleMedium = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp, shadow = textShadow),
        titleSmall = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp, shadow = textShadow),
        bodyLarge = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 22.sp, shadow = textShadow),
        bodyMedium = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp, shadow = textShadow),
        bodySmall = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp, shadow = textShadow),
        // Keep button labelLarge unshadowed so dark text on filled amber/pumpkin buttons stays crisp
        labelLarge = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp, shadow = null),
        labelMedium = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, shadow = textShadow),
        labelSmall = TextStyle(fontFamily = SatoshiFontFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp, shadow = textShadow)
    )
}

@Composable
fun OutlinedGuardianText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.headlineSmall,
    fillColor: Color = Color.Unspecified,
    outlineColor: Color = Color(0xF2000000),
    outlineWidthDp: Dp = 3.dp,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip
) {
    val isLight = LocalGuardianColors.current.isLight
    if (isLight) {
        Text(
            text = text,
            modifier = modifier,
            style = style,
            color = fillColor,
            maxLines = maxLines,
            overflow = overflow
        )
        return
    }
    val effectiveFill = if (fillColor != Color.Unspecified) fillColor else Color.White
    val strokePx = with(LocalDensity.current) { outlineWidthDp.toPx() }
    Box(modifier = modifier) {
        Text(
            text = text,
            color = outlineColor,
            style = style.copy(
                shadow = null,
                drawStyle = Stroke(width = strokePx, join = StrokeJoin.Round)
            ),
            maxLines = maxLines,
            overflow = overflow,
            modifier = Modifier.clearAndSetSemantics {}
        )
        Text(
            text = text,
            color = effectiveFill,
            style = style,
            maxLines = maxLines,
            overflow = overflow
        )
    }
}

fun colorSchemeForMode(mode: GuardianThemeMode): ColorScheme = when (mode) {
    GuardianThemeMode.DefaultDark -> GuardianDarkColors
    GuardianThemeMode.QotdLight -> QotdLightColors
    GuardianThemeMode.ChallengeObsidian -> ChallengeObsidianColors
    GuardianThemeMode.Christmas -> ChristmasDarkColors
    GuardianThemeMode.Halloween -> HalloweenDarkColors
}

fun semanticColorsForMode(mode: GuardianThemeMode): GuardianSemanticColors = when (mode) {
    GuardianThemeMode.DefaultDark -> DefaultSemanticColors
    GuardianThemeMode.QotdLight -> QotdSemanticColors
    GuardianThemeMode.ChallengeObsidian -> ChallengeSemanticColors
    GuardianThemeMode.Christmas -> ChristmasSemanticColors
    GuardianThemeMode.Halloween -> HalloweenSemanticColors
}

@Composable
fun AndroidGuardianTheme(
    mode: GuardianThemeMode = GuardianThemeMode.DefaultDark,
    content: @Composable () -> Unit
) {
    val colorScheme = colorSchemeForMode(mode)
    val semantics = semanticColorsForMode(mode)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                @Suppress("DEPRECATION")
                window.statusBarColor = semantics.statusBar.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = semantics.navContainer.toArgb()
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = semantics.isLight
                controller.isAppearanceLightNavigationBars = semantics.isLight
            }
        }
    }

    CompositionLocalProvider(
        LocalGuardianThemeMode provides mode,
        LocalGuardianColors provides semantics
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typographyForMode(mode),
            content = content
        )
    }
}
