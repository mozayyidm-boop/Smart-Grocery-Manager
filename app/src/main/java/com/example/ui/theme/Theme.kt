package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.example.domain.model.AppThemeMode

private val LightColorScheme = lightColorScheme(
    primary = EmeraldPrimary,
    onPrimary = EmeraldOnPrimary,
    primaryContainer = EmeraldPrimaryContainer,
    onPrimaryContainer = EmeraldOnPrimaryContainer,
    secondary = NavySecondary,
    onSecondary = NavyOnSecondary,
    secondaryContainer = NavySecondaryContainer,
    onSecondaryContainer = NavyOnSecondaryContainer,
    tertiary = GoldTertiary,
    onTertiary = GoldOnTertiary,
    tertiaryContainer = GoldTertiaryContainer,
    onTertiaryContainer = GoldOnTertiaryContainer,
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = ErrorRed,
    onError = OnErrorWhite,
    errorContainer = ErrorContainerLight,
    onErrorContainer = OnErrorContainerLight
)

private val DarkColorScheme = darkColorScheme(
    primary = DarkEmeraldPrimary,
    onPrimary = DarkEmeraldOnPrimary,
    primaryContainer = DarkEmeraldPrimaryContainer,
    onPrimaryContainer = DarkEmeraldOnPrimaryContainer,
    secondary = DarkNavySecondary,
    onSecondary = DarkNavyOnSecondary,
    secondaryContainer = DarkNavySecondaryContainer,
    onSecondaryContainer = DarkNavyOnSecondaryContainer,
    tertiary = DarkGoldTertiary,
    onTertiary = DarkGoldOnTertiary,
    tertiaryContainer = DarkGoldTertiaryContainer,
    onTertiaryContainer = DarkGoldOnTertiaryContainer,
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = DarkErrorRed,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer
)

val AppShapes = Shapes(
    small = RoundedCornerShape(ErpRadii.sm),
    medium = RoundedCornerShape(ErpRadii.md),
    large = RoundedCornerShape(ErpRadii.lg),
    extraLarge = RoundedCornerShape(ErpRadii.xl)
)

@Immutable
data class ErpSemanticColors(
    val success: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val info: Color,
    val infoContainer: Color,
    val onInfoContainer: Color,
    val tableHeaderBg: Color,
    val tableHeaderText: Color,
    val tableRowAltBg: Color,
    val bannerSurface: Color,
    val bannerScrimStart: Color,
    val bannerScrimEnd: Color,
    val onBannerText: Color,
    val goldAccent: Color,
    val onGoldAccent: Color,
    val brandIconSurface: Color
)

private val LightSemanticColors = ErpSemanticColors(
    success = Color(0xFF146C43),
    successContainer = Color(0xFFE1F3EA),
    onSuccessContainer = Color(0xFF0A3622),
    warning = Color(0xFFB26A00),
    warningContainer = Color(0xFFFEF3D6),
    onWarningContainer = Color(0xFF4D2E00),
    info = Color(0xFF1D4E78),
    infoContainer = Color(0xFFE3EEF7),
    onInfoContainer = Color(0xFF0C2B45),
    tableHeaderBg = Color(0xFFEDF2EF),
    tableHeaderText = Color(0xFF123B27),
    tableRowAltBg = Color(0xFFF8FAF9),
    bannerSurface = Color(0xFF0E4D30),
    bannerScrimStart = Color(0xEB0A3D25),
    bannerScrimEnd = Color(0xF20D2D21),
    onBannerText = Color(0xFFFFFFFF),
    goldAccent = Color(0xFFE0B243),
    onGoldAccent = Color(0xFF1F1600),
    brandIconSurface = Color(0xFF0D4E36)
)

private val DarkSemanticColors = ErpSemanticColors(
    success = Color(0xFF47C88B),
    successContainer = Color(0xFF0E3D27),
    onSuccessContainer = Color(0xFFC8F5DF),
    warning = Color(0xFFEBB952),
    warningContainer = Color(0xFF453007),
    onWarningContainer = Color(0xFFFFE8B8),
    info = Color(0xFF7CB9E8),
    infoContainer = Color(0xFF123149),
    onInfoContainer = Color(0xFFD6ECFC),
    tableHeaderBg = Color(0xFF1B2924),
    tableHeaderText = Color(0xFFC2E5D4),
    tableRowAltBg = Color(0xFF192420),
    bannerSurface = Color(0xFF0F3825),
    bannerScrimStart = Color(0xEC092819),
    bannerScrimEnd = Color(0xF50B1D17),
    onBannerText = Color(0xFFF4F8F6),
    goldAccent = Color(0xFFEBB952),
    onGoldAccent = Color(0xFF1F1600),
    brandIconSurface = Color(0xFF0D4E36)
)

val LocalErpColors = staticCompositionLocalOf { LightSemanticColors }

object ErpTheme {
    val semanticColors: ErpSemanticColors
        @Composable get() = LocalErpColors.current
}

@Composable
fun SmartGroceryTheme(
    themeMode: AppThemeMode = AppThemeMode.LIGHT,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }

    val colorScheme = if (isDark) DarkColorScheme else LightColorScheme
    val semanticColors = if (isDark) DarkSemanticColors else LightSemanticColors

    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Rtl,
        LocalErpColors provides semanticColors
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content
        )
    }
}

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    SmartGroceryTheme(
        themeMode = if (darkTheme) AppThemeMode.DARK else AppThemeMode.LIGHT,
        content = content
    )
}
