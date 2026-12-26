package com.tvapp.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme as TvMaterialTheme
import androidx.tv.material3.Typography as TvTypography
import androidx.tv.material3.darkColorScheme as tvDarkColorScheme
import androidx.compose.material3.LocalContentColor as M3LocalContentColor
import androidx.compose.material3.MaterialTheme as M3MaterialTheme
import androidx.compose.material3.darkColorScheme as m3DarkColorScheme

/**
 * WCAG AAA 10-foot TV dark palette (neutral charcoal-obsidian surfaces with pure white
 * primary text, high-contrast silver secondary text, crisp cyan focus accents, and warm gold pins).
 */
object TvColors {
    val Background = Color(0xFF0A0D14)
    val Surface = Color(0xFF151B26)
    val SurfaceElevated = Color(0xFF1F2937)
    val SurfaceFocused = Color(0xFF283548)
    val Border = Color(0xFF2E3B52)
    val Accent = Color(0xFF38BDF8)
    val AccentMuted = Color(0xFF0EA5E9)
    val PinGold = Color(0xFFFBBF24)
    val LiveRed = Color(0xFFF87171)
    val LiveBadge = Color(0xFFDC2626)
    val Success = Color(0xFF4ADE80)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFD1D9E6)
    val TextMuted = Color(0xFF9AA7BD)
}

private val TvDarkColorScheme = tvDarkColorScheme(
    primary = TvColors.Accent,
    onPrimary = TvColors.Background,
    primaryContainer = Color(0xFF0C4A6E),
    onPrimaryContainer = TvColors.TextPrimary,
    secondary = TvColors.PinGold,
    onSecondary = TvColors.Background,
    background = TvColors.Background,
    onBackground = TvColors.TextPrimary,
    surface = TvColors.Surface,
    onSurface = TvColors.TextPrimary,
    surfaceVariant = TvColors.SurfaceElevated,
    onSurfaceVariant = TvColors.TextSecondary,
    border = TvColors.Border,
    borderVariant = TvColors.Accent,
    error = TvColors.LiveRed,
    onError = Color.White
)

private val M3DarkColorScheme = m3DarkColorScheme(
    primary = TvColors.Accent,
    onPrimary = TvColors.Background,
    primaryContainer = Color(0xFF0C4A6E),
    onPrimaryContainer = TvColors.TextPrimary,
    secondary = TvColors.PinGold,
    onSecondary = TvColors.Background,
    background = TvColors.Background,
    onBackground = TvColors.TextPrimary,
    surface = TvColors.Surface,
    onSurface = TvColors.TextPrimary,
    surfaceVariant = TvColors.SurfaceElevated,
    onSurfaceVariant = TvColors.TextSecondary,
    outline = TvColors.Border,
    error = TvColors.LiveRed,
    onError = Color.White
)

private val TvAppTypography = TvTypography(
    displaySmall = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Bold, color = TvColors.TextPrimary),
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TvColors.TextPrimary),
    headlineSmall = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = TvColors.TextPrimary),
    titleLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = TvColors.TextPrimary),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, color = TvColors.TextPrimary),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, color = TvColors.TextPrimary),
    bodyMedium = TextStyle(fontSize = 13.5.sp, fontWeight = FontWeight.Normal, color = TvColors.TextSecondary),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TvColors.TextPrimary),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, color = TvColors.TextSecondary)
)

@Composable
fun TvAppTheme(content: @Composable () -> Unit) {
    // Provide BOTH Material3 (compose) and TV Material3 themes so no Text/Icon can ever fall back to Color.Black!
    M3MaterialTheme(colorScheme = M3DarkColorScheme) {
        TvMaterialTheme(
            colorScheme = TvDarkColorScheme,
            typography = TvAppTypography
        ) {
            CompositionLocalProvider(M3LocalContentColor provides TvColors.TextPrimary) {
                content()
            }
        }
    }
}
