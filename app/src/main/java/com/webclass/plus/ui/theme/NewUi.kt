package com.webclass.plus.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Whether the opt-in Material 3 redesign is active for this composition. */
val LocalNewUiEnabled = staticCompositionLocalOf { false }

/**
 * A deliberately varied shape scale. Navigation may use a pill, while reading
 * surfaces and controls retain distinct, recognisable silhouettes.
 */
val NewUiShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(40.dp)
)

fun newUiTypography(base: Typography): Typography = base.copy(
    headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold)
)

/**
 * Preserve the user's chosen palette while making the surface hierarchy the
 * primary source of separation. This keeps custom/dynamic themes functional.
 */
fun newUiColorScheme(base: ColorScheme): ColorScheme = base.copy(
    background = base.surfaceContainerLowest,
    surfaceVariant = base.surfaceContainerHigh,
    outlineVariant = base.outlineVariant.copy(alpha = 0.72f)
)
