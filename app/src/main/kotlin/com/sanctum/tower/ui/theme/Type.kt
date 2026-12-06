package com.sanctum.tower.ui.theme

import android.os.Build
import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.sanctum.tower.R

@OptIn(ExperimentalTextApi::class)
val PixelifySansFontFamily: FontFamily = FontFamily(
    Font(resId = R.font.pixelify_sans, weight = FontWeight.Normal),
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Font(
            resId = R.font.pixelify_sans,
            weight = FontWeight.Medium,
            variationSettings = FontVariation.Settings(FontVariation.weight(550))
        )
    } else {
        Font(resId = R.font.pixelify_sans, weight = FontWeight.Medium)
    },
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Font(
            resId = R.font.pixelify_sans,
            weight = FontWeight.SemiBold,
            variationSettings = FontVariation.Settings(FontVariation.weight(650))
        )
    } else {
        Font(resId = R.font.pixelify_sans, weight = FontWeight.SemiBold)
    },
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Font(
            resId = R.font.pixelify_sans,
            weight = FontWeight.Bold,
            variationSettings = FontVariation.Settings(FontVariation.weight(700))
        )
    } else {
        Font(resId = R.font.pixelify_sans, weight = FontWeight.Bold)
    }
)

val DotGothic16FontFamily: FontFamily = FontFamily(
    Font(resId = R.font.dotgothic16_regular, weight = FontWeight.Normal)
)

private val BaseTypography = Typography()

val AppTypography = Typography(
    displayLarge = BaseTypography.displayLarge.copy(
        fontFamily = PixelifySansFontFamily,
        fontWeight = FontWeight.SemiBold
    ),
    displayMedium = BaseTypography.displayMedium.copy(
        fontFamily = PixelifySansFontFamily,
        fontWeight = FontWeight.SemiBold
    ),
    displaySmall = BaseTypography.displaySmall.copy(
        fontFamily = PixelifySansFontFamily,
        fontWeight = FontWeight.SemiBold
    ),
    headlineLarge = BaseTypography.headlineLarge.copy(
        fontFamily = PixelifySansFontFamily,
        fontWeight = FontWeight.SemiBold
    ),
    headlineMedium = BaseTypography.headlineMedium.copy(
        fontFamily = PixelifySansFontFamily,
        fontWeight = FontWeight.SemiBold
    ),
    headlineSmall = BaseTypography.headlineSmall.copy(
        fontFamily = PixelifySansFontFamily,
        fontWeight = FontWeight.SemiBold
    ),
    titleLarge = BaseTypography.titleLarge.copy(
        fontFamily = PixelifySansFontFamily,
        fontWeight = FontWeight.SemiBold
    ),
    titleMedium = BaseTypography.titleMedium.copy(
        fontFamily = PixelifySansFontFamily,
        fontWeight = FontWeight.SemiBold
    ),
    titleSmall = BaseTypography.titleSmall.copy(
        fontFamily = PixelifySansFontFamily,
        fontWeight = FontWeight.Normal
    ),
    bodyLarge = BaseTypography.bodyLarge.copy(
        fontFamily = DotGothic16FontFamily
    ),
    bodyMedium = BaseTypography.bodyMedium.copy(
        fontFamily = DotGothic16FontFamily
    ),
    bodySmall = BaseTypography.bodySmall.copy(
        fontFamily = DotGothic16FontFamily
    ),
    labelLarge = BaseTypography.labelLarge.copy(
        fontFamily = PixelifySansFontFamily,
        fontWeight = FontWeight.Normal
    ),
    labelMedium = BaseTypography.labelMedium.copy(
        fontFamily = PixelifySansFontFamily,
        fontWeight = FontWeight.Normal
    ),
    labelSmall = BaseTypography.labelSmall.copy(
        fontFamily = PixelifySansFontFamily,
        fontWeight = FontWeight.Normal
    )
)
