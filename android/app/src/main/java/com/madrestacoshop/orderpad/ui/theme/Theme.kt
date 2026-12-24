package com.madrestacoshop.orderpad.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.madrestacoshop.orderpad.R

/** The website's warm, light tokens. There is no dark theme by design. */
object Brand {
    val Page = Color(0xFFFFF8F5)
    val Card = Color.White
    val Sunken = Color(0xFFF2EFE8)
    val Ink = Color(0xFF211A10)
    val Brown = Color(0xFF4A3A24)
    val BrownSelected = Color(0xFF7A6241)
    val BrownMuted = Color(0xFF6F5B3E)
    val BrownLine = Color(0xFFB9A489)
    val BrownTint = Color(0xFFEDE6DC)
    val Gold = Color(0xFFBB9D4C)
    val GoldDark = Color(0xFF8F7638)
    val GoldTint = Color(0xFFF5EDD7)
    val Tan = Color(0xFFDCD6CB)
    val Exception = Color(0xFF8C3B2A)
    val ExceptionTint = Color(0xFFF4E2DC)
    val Success = Color(0xFF4B6C3F)

    /** The ready light, bright enough to stand out on brown. */
    val ReadyLight = Color(0xFF6FDB5A)
}

private val colors = lightColorScheme(
    primary = Brand.BrownSelected,
    onPrimary = Brand.Page,
    primaryContainer = Brand.BrownTint,
    onPrimaryContainer = Brand.Brown,
    inversePrimary = Color(0xFFD9C08B),
    secondary = Brand.GoldDark,
    onSecondary = Color.White,
    secondaryContainer = Brand.GoldTint,
    onSecondaryContainer = Brand.Brown,
    tertiary = Brand.Gold,
    onTertiary = Brand.Ink,
    tertiaryContainer = Brand.GoldTint,
    onTertiaryContainer = Brand.Brown,
    background = Brand.Page,
    onBackground = Brand.Brown,
    surface = Brand.Page,
    onSurface = Brand.Brown,
    surfaceVariant = Brand.Sunken,
    onSurfaceVariant = Brand.BrownMuted,
    surfaceTint = Brand.BrownSelected,
    inverseSurface = Brand.Brown,
    inverseOnSurface = Brand.Page,
    error = Brand.Exception,
    onError = Color.White,
    errorContainer = Brand.ExceptionTint,
    onErrorContainer = Color(0xFF5C251A),
    outline = Brand.BrownLine,
    outlineVariant = Brand.Tan,
    scrim = Color.Black,
    surfaceBright = Brand.Page,
    surfaceDim = Brand.Tan,
    surfaceContainerLowest = Brand.Card,
    surfaceContainerLow = Brand.Card,
    surfaceContainer = Brand.Card,
    surfaceContainerHigh = Brand.Card,
    surfaceContainerHighest = Brand.Sunken,
)

val Jost = FontFamily(
    Font(R.font.jost_400, FontWeight.Normal),
    Font(R.font.jost_500, FontWeight.Medium),
    Font(R.font.jost_600, FontWeight.SemiBold),
    Font(R.font.jost_700, FontWeight.Bold),
)

private fun typography(): Typography {
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.copy(fontFamily = Jost),
        displayMedium = base.displayMedium.copy(fontFamily = Jost),
        displaySmall = base.displaySmall.copy(fontFamily = Jost),
        headlineLarge = base.headlineLarge.copy(fontFamily = Jost, fontWeight = FontWeight.SemiBold),
        headlineMedium = base.headlineMedium.copy(fontFamily = Jost, fontWeight = FontWeight.SemiBold),
        headlineSmall = base.headlineSmall.copy(fontFamily = Jost, fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.copy(fontFamily = Jost, fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontFamily = Jost, fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.copy(fontFamily = Jost, fontWeight = FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.copy(fontFamily = Jost),
        bodyMedium = base.bodyMedium.copy(fontFamily = Jost),
        bodySmall = base.bodySmall.copy(fontFamily = Jost),
        labelLarge = base.labelLarge.copy(fontFamily = Jost, fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.copy(fontFamily = Jost),
        labelSmall = base.labelSmall.copy(fontFamily = Jost),
    )
}

@Composable
fun OrderPadTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = colors,
        typography = typography(),
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp),
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(14.dp),
            large = RoundedCornerShape(18.dp),
            extraLarge = RoundedCornerShape(24.dp),
        ),
        content = content,
    )
}
