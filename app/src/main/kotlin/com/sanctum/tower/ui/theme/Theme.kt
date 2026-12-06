package com.sanctum.tower.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf

private val sanctumLightScheme = lightColorScheme(
    primary = primaryLight,
    onPrimary = onPrimaryLight,
    primaryContainer = primaryContainerLight,
    onPrimaryContainer = onPrimaryContainerLight,
    secondary = secondaryLight,
    onSecondary = onSecondaryLight,
    secondaryContainer = secondaryContainerLight,
    onSecondaryContainer = onSecondaryContainerLight,
    tertiary = tertiaryLight,
    onTertiary = onTertiaryLight,
    tertiaryContainer = tertiaryContainerLight,
    onTertiaryContainer = onTertiaryContainerLight,
    error = errorLight,
    onError = onErrorLight,
    errorContainer = errorContainerLight,
    onErrorContainer = onErrorContainerLight,
    background = backgroundLight,
    onBackground = onBackgroundLight,
    surface = surfaceLight,
    onSurface = onSurfaceLight,
    surfaceVariant = surfaceVariantLight,
    onSurfaceVariant = onSurfaceVariantLight,
    outline = outlineLight,
    outlineVariant = outlineVariantLight,
    scrim = scrimLight,
    inverseSurface = inverseSurfaceLight,
    inverseOnSurface = inverseOnSurfaceLight,
    inversePrimary = inversePrimaryLight,
    surfaceDim = surfaceDimLight,
    surfaceBright = surfaceBrightLight,
    surfaceContainerLowest = surfaceContainerLowestLight,
    surfaceContainerLow = surfaceContainerLowLight,
    surfaceContainer = surfaceContainerLight,
    surfaceContainerHigh = surfaceContainerHighLight,
    surfaceContainerHighest = surfaceContainerHighestLight,
)

private val sanctumNightScheme = darkColorScheme(
    primary = primaryNight,
    onPrimary = onPrimaryNight,
    primaryContainer = primaryContainerNight,
    onPrimaryContainer = onPrimaryContainerNight,
    secondary = secondaryNight,
    onSecondary = onSecondaryNight,
    secondaryContainer = secondaryContainerNight,
    onSecondaryContainer = onSecondaryContainerNight,
    tertiary = tertiaryNight,
    onTertiary = onTertiaryNight,
    tertiaryContainer = tertiaryContainerNight,
    onTertiaryContainer = onTertiaryContainerNight,
    error = errorNight,
    onError = onErrorNight,
    errorContainer = errorContainerNight,
    onErrorContainer = onErrorContainerNight,
    background = backgroundNight,
    onBackground = onBackgroundNight,
    surface = surfaceNight,
    onSurface = onSurfaceNight,
    surfaceVariant = surfaceVariantNight,
    onSurfaceVariant = onSurfaceVariantNight,
    outline = outlineNight,
    outlineVariant = outlineVariantNight,
    scrim = scrimNight,
    inverseSurface = inverseSurfaceNight,
    inverseOnSurface = inverseOnSurfaceNight,
    inversePrimary = inversePrimaryNight,
    surfaceDim = surfaceDimNight,
    surfaceBright = surfaceBrightNight,
    surfaceContainerLowest = surfaceContainerLowestNight,
    surfaceContainerLow = surfaceContainerLowNight,
    surfaceContainer = surfaceContainerNight,
    surfaceContainerHigh = surfaceContainerHighNight,
    surfaceContainerHighest = surfaceContainerHighestNight,
)

val LocalSanctumColors = staticCompositionLocalOf { DarkSanctumColors }

object SanctumTheme {
    val colors: SanctumExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalSanctumColors.current
}

@Composable
fun AppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    @Suppress("UNUSED_PARAMETER") dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) sanctumNightScheme else sanctumLightScheme
    val sanctumColors = if (darkTheme) DarkSanctumColors else LightSanctumColors
    CompositionLocalProvider(LocalSanctumColors provides sanctumColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            content = content
        )
    }
}
