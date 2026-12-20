package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.model.AppLanguage
import com.example.model.ThemeVariant

@Immutable
data class VortexExtendedColors(
    val cardBorder: Color,
    val emerald: Color,
    val emeraldContainer: Color,
    val amber: Color,
    val amberContainer: Color,
    val coral: Color,
    val coralContainer: Color,
    val cyan: Color,
    val isDark: Boolean
)

val LocalVortexColors = staticCompositionLocalOf {
    VortexExtendedColors(
        cardBorder = ObsidianBorder,
        emerald = TelemetryEmerald,
        emeraldContainer = TelemetryEmeraldBg,
        amber = TelemetryAmber,
        amberContainer = TelemetryAmberBg,
        coral = TelemetryCoral,
        coralContainer = TelemetryCoralBg,
        cyan = TelemetryCyan,
        isDark = true
    )
}

private val VortexDarkScheme = darkColorScheme(
    primary = VortexOrange,
    onPrimary = Color(0xFF140900),
    primaryContainer = VortexOrangeContainerDark,
    onPrimaryContainer = VortexOrangeBright,
    secondary = VortexAmber,
    onSecondary = Color(0xFF190C00),
    secondaryContainer = Color(0xFF281E12),
    onSecondaryContainer = VortexAmber,
    tertiary = TelemetryCyan,
    background = ObsidianBg,
    onBackground = ObsidianText,
    surface = ObsidianSurface,
    onSurface = ObsidianText,
    surfaceVariant = ObsidianSurfaceHigh,
    onSurfaceVariant = ObsidianTextMuted,
    outline = ObsidianBorder,
    error = TelemetryCoral,
    onError = Color.White,
    errorContainer = TelemetryCoralBg,
    onErrorContainer = Color(0xFFFCA5A5)
)

private val AmoledPitchScheme = VortexDarkScheme.copy(
    background = AmoledBg,
    surface = AmoledSurface,
    surfaceVariant = AmoledSurfaceHigh,
    outline = AmoledBorder
)

private val SlateContrastScheme = VortexDarkScheme.copy(
    primary = VortexOrangeBright,
    background = SlateBg,
    surface = SlateSurface,
    surfaceVariant = SlateSurfaceHigh,
    outline = SlateBorder
)

private val DaylightBentoScheme = lightColorScheme(
    primary = VortexOrangeDeep,
    onPrimary = Color.White,
    primaryContainer = VortexOrangeContainerLight,
    onPrimaryContainer = Color(0xFF6B2200),
    secondary = Color(0xFFC26100),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFEDD5),
    onSecondaryContainer = Color(0xFF5A2B00),
    tertiary = Color(0xFF0284C7),
    background = DaylightBg,
    onBackground = DaylightText,
    surface = DaylightSurface,
    onSurface = DaylightText,
    surfaceVariant = DaylightSurfaceHigh,
    onSurfaceVariant = DaylightTextMuted,
    outline = DaylightBorder,
    error = Color(0xFFDC2626),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D)
)

private val VortexShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun VortexTheme(
    variant: ThemeVariant = ThemeVariant.VORTEX_DARK,
    language: AppLanguage = AppLanguage.EN,
    content: @Composable () -> Unit
) {
    val isDark = variant != ThemeVariant.DAYLIGHT_BENTO
    val colorScheme = when (variant) {
        ThemeVariant.VORTEX_DARK -> VortexDarkScheme
        ThemeVariant.AMOLED_PITCH -> AmoledPitchScheme
        ThemeVariant.SLATE_CONTRAST -> SlateContrastScheme
        ThemeVariant.DAYLIGHT_BENTO -> DaylightBentoScheme
    }

    val extended = if (isDark) {
        VortexExtendedColors(
            cardBorder = colorScheme.outline,
            emerald = TelemetryEmerald,
            emeraldContainer = TelemetryEmeraldBg,
            amber = TelemetryAmber,
            amberContainer = TelemetryAmberBg,
            coral = TelemetryCoral,
            coralContainer = TelemetryCoralBg,
            cyan = TelemetryCyan,
            isDark = true
        )
    } else {
        VortexExtendedColors(
            cardBorder = DaylightBorder,
            emerald = Color(0xFF059669),
            emeraldContainer = Color(0xFFD1FAE5),
            amber = Color(0xFFD97706),
            amberContainer = Color(0xFFFEF3C7),
            coral = Color(0xFFDC2626),
            coralContainer = Color(0xFFFEE2E2),
            cyan = Color(0xFF0284C7),
            isDark = false
        )
    }

    CompositionLocalProvider(LocalVortexColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = vortexTypography(language),
            shapes = VortexShapes,
            content = content
        )
    }
}
