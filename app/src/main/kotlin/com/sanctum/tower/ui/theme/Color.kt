package com.sanctum.tower.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

// Blue Archive Light palette tokens
val primaryLight = Color(0xFF0288D1)
val onPrimaryLight = Color(0xFFFFFFFF)
val primaryContainerLight = Color(0xFFCBEFFF)
val onPrimaryContainerLight = Color(0xFF062B47)
val secondaryLight = Color(0xFF5CC8FF)
val onSecondaryLight = Color(0xFF032238)
val secondaryContainerLight = Color(0xFFCFEFFF)
val onSecondaryContainerLight = Color(0xFF042C47)
val tertiaryLight = Color(0xFF3B6FD4)
val onTertiaryLight = Color(0xFFFFFFFF)
val tertiaryContainerLight = Color(0xFFDCE7FF)
val onTertiaryContainerLight = Color(0xFF0B1A3A)
val errorLight = Color(0xFFC62828)
val onErrorLight = Color(0xFFFFFFFF)
val errorContainerLight = Color(0xFFFFDAD6)
val onErrorContainerLight = Color(0xFF410002)
val backgroundLight = Color(0xFFEFECE5)
val onBackgroundLight = Color(0xFF0D1E33)
val surfaceLight = Color(0xFFF2EFE8)
val onSurfaceLight = Color(0xFF0D1E33)
val surfaceVariantLight = Color(0xFFE3E1DB)
val onSurfaceVariantLight = Color(0xFF46617D)
val outlineLight = Color(0xFF7996B2)
val outlineVariantLight = Color(0xFFB5D6ED)
val scrimLight = Color(0xFF000000)
val inverseSurfaceLight = Color(0xFF12203B)
val inverseOnSurfaceLight = Color(0xFFEEF5FF)
val inversePrimaryLight = Color(0xFF5CC8FF)
val surfaceDimLight = Color(0xFFE0DBCF)
val surfaceBrightLight = Color(0xFFF7F4ED)
val surfaceContainerLowestLight = Color(0xFFF5F2EB)
val surfaceContainerLowLight = Color(0xFFF2EFE8)
val surfaceContainerLight = Color(0xFFECE8DF)
val surfaceContainerHighLight = Color(0xFFE5E0D5)
val surfaceContainerHighestLight = Color(0xFFDDD7CA)

// Blue Archive Night palette & no-blur translucent solid glass tokens
val sanctumNightBg = Color(0xFF0A1120)
val sanctumGlassPanel = Color(0xE612203B)
val sanctumGlassPanelElevated = Color(0xF0111E36)
val sanctumGlassDialog = Color(0xF2111E36)
val sanctumGlassBorder = Color(0x526ED0FF)
val sanctumGlassBorderStrong = Color(0x807AD7FF)
val sanctumHaloCyan = Color(0xFF5CC8FF)

val primaryNight = Color(0xFF5CC8FF)
val onPrimaryNight = Color(0xFF031D30)
val primaryContainerNight = Color(0xFF163B5C)
val onPrimaryContainerNight = Color(0xFFCBEFFF)
val secondaryNight = Color(0xFF8CD6FF)
val onSecondaryNight = Color(0xFF062033)
val secondaryContainerNight = Color(0xFF1B3552)
val onSecondaryContainerNight = Color(0xFFD6EEFF)
val tertiaryNight = Color(0xFF9AB8FF)
val onTertiaryNight = Color(0xFF0B1A3A)
val tertiaryContainerNight = Color(0xFF1E3059)
val onTertiaryContainerNight = Color(0xFFDCE7FF)
val errorNight = Color(0xFFFF7B89)
val onErrorNight = Color(0xFF3B0610)
val errorContainerNight = Color(0xFF4D1622)
val onErrorContainerNight = Color(0xFFFFD8DC)
val backgroundNight = Color(0xFF0A1120)
val onBackgroundNight = Color(0xFFEEF5FF)
val surfaceNight = Color(0xFF0D1629)
val onSurfaceNight = Color(0xFFEEF5FF)
val surfaceVariantNight = Color(0xFF1A2B4A)
val onSurfaceVariantNight = Color(0xFF9CB4D4)
val outlineNight = Color(0xFF4F6F99)
val outlineVariantNight = Color(0xFF2A4166)
val scrimNight = Color(0xFF000000)
val inverseSurfaceNight = Color(0xFFDCE8FA)
val inverseOnSurfaceNight = Color(0xFF0D1629)
val inversePrimaryNight = Color(0xFF1E6091)
val surfaceDimNight = Color(0xFF080E1A)
val surfaceBrightNight = Color(0xFF1B2D4D)
val surfaceContainerLowestNight = Color(0xFF080E1A)
val surfaceContainerLowNight = Color(0xFF0F1A30)
val surfaceContainerNight = Color(0xFF12203B)
val surfaceContainerHighNight = Color(0xFF162747)
val surfaceContainerHighestNight = Color(0xFF1D3259)

@Immutable
data class SanctumExtendedColors(
    val isDark: Boolean,
    val background: Color,
    val glassPanel: Color,
    val glassPanelElevated: Color,
    val glassDialog: Color,
    val glassBorder: Color,
    val glassBorderStrong: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val chipBg: Color,
    val tabBarBg: Color,
    val success: Color,
    val warning: Color,
    val warningAmber: Color,
    val danger: Color,
    val dangerBg: Color,
    val dangerText: Color,
    val neutralDot: Color,
    val disabledTrack: Color,
    val scrim: Color,
    val subtleHighlightText: Color
)

val LightSanctumColors = SanctumExtendedColors(
    isDark = false,
    background = backgroundLight,
    glassPanel = Color(0xE6F5F2EC),
    glassPanelElevated = Color(0xF2F7F4EE),
    glassDialog = Color(0xFAF6F3EC),
    glassBorder = Color(0x595CC8FF),
    glassBorderStrong = Color(0x995CC8FF),
    accent = primaryLight,
    accentSoft = Color(0xFF5CC8FF),
    onAccent = Color.White,
    chipBg = Color(0x185CC8FF),
    tabBarBg = Color(0xEBF4F1EA),
    success = Color(0xFF0F9D58),
    warning = Color(0xFFB26A00),
    warningAmber = Color(0xFFC77700),
    danger = Color(0xFFC62828),
    dangerBg = Color(0x1FC62828),
    dangerText = Color(0xFFB71C1C),
    neutralDot = Color(0xFF7A93AD),
    disabledTrack = Color(0x337996B2),
    scrim = Color(0x660D1E33),
    subtleHighlightText = Color(0xFF0B4F7A)
)

val DarkSanctumColors = SanctumExtendedColors(
    isDark = true,
    background = sanctumNightBg,
    glassPanel = sanctumGlassPanel,
    glassPanelElevated = sanctumGlassPanelElevated,
    glassDialog = sanctumGlassDialog,
    glassBorder = sanctumGlassBorder,
    glassBorderStrong = sanctumGlassBorderStrong,
    accent = sanctumHaloCyan,
    accentSoft = secondaryNight,
    onAccent = onPrimaryNight,
    chipBg = Color(0x18FFFFFF),
    tabBarBg = Color(0x3312203B),
    success = Color(0xFF69F0AE),
    warning = Color(0xFFFFD54F),
    warningAmber = Color(0xFFFFB300),
    danger = Color(0xFFFF6B6B),
    dangerBg = Color(0x33FF5252),
    dangerText = Color(0xFFFF8A80),
    neutralDot = Color(0xFF6E8098),
    disabledTrack = Color(0x3312203B),
    scrim = Color(0x99040914),
    subtleHighlightText = Color(0xFFD6EEFF)
)

// Backward-compatible color tokens
val colorSanctumHalo = sanctumHaloCyan
val colorSanctumNight = sanctumNightBg
val colorGlassPanel = sanctumGlassPanel
val colorGlassPanelElevated = sanctumGlassPanelElevated
val colorTextSecondary = onSurfaceVariantNight
