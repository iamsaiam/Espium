package com.aroet.espium.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = EspiumPalette.BrandPrimary,
    onPrimary = Color.White,
    primaryContainer = EspiumPalette.LightSelection,
    onPrimaryContainer = EspiumPalette.LightText,
    secondary = EspiumPalette.CyanDark,
    onSecondary = Color.White,
    secondaryContainer = EspiumPalette.LightCyanContainer,
    onSecondaryContainer = EspiumPalette.LightCyanOnContainer,
    tertiary = EspiumPalette.PrivateIndigo,
    onTertiary = Color.White,
    tertiaryContainer = EspiumPalette.LightPrivateContainer,
    onTertiaryContainer = EspiumPalette.LightPrivateOnContainer,
    background = EspiumPalette.IceWhite,
    onBackground = EspiumPalette.LightText,
    surface = EspiumPalette.LightSurface,
    onSurface = EspiumPalette.LightText,
    surfaceVariant = EspiumPalette.LightContainer,
    onSurfaceVariant = EspiumPalette.LightSecondaryText,
    outline = EspiumPalette.LightOutline,
    outlineVariant = EspiumPalette.LightOutlineVariant,
    error = EspiumPalette.LightError,
    surfaceTint = EspiumPalette.BrandPrimary,
)
private val Dark = darkColorScheme(
    primary = EspiumPalette.DarkPrimary,
    onPrimary = Color(0xFF2B140B),
    primaryContainer = EspiumPalette.DarkSelection,
    onPrimaryContainer = EspiumPalette.DarkText,
    secondary = EspiumPalette.DarkCyan,
    onSecondary = Color(0xFF062B34),
    secondaryContainer = EspiumPalette.DarkCyanContainer,
    onSecondaryContainer = EspiumPalette.DarkCyanOnContainer,
    tertiary = EspiumPalette.DarkPrivateIndigo,
    onTertiary = EspiumPalette.DarkPrivateOn,
    tertiaryContainer = EspiumPalette.DarkPrivateContainer,
    onTertiaryContainer = EspiumPalette.DarkPrivateOnContainer,
    background = EspiumPalette.DarkBackground,
    onBackground = EspiumPalette.DarkText,
    surface = EspiumPalette.DarkSurface,
    onSurface = EspiumPalette.DarkText,
    surfaceVariant = EspiumPalette.DarkContainer,
    onSurfaceVariant = EspiumPalette.DarkSecondaryText,
    outline = EspiumPalette.DarkOutline,
    outlineVariant = EspiumPalette.DarkOutlineVariant,
    error = EspiumPalette.DarkError,
    surfaceTint = EspiumPalette.DarkPrimary,
)

private val EspiumShapes = Shapes(
    small = RoundedCornerShape(EspiumCorners.button),
    medium = RoundedCornerShape(EspiumCorners.card),
    large = RoundedCornerShape(EspiumCorners.sheet),
)

@Composable
fun EspiumTheme(
    themeMode: String = "system",
    dynamicColors: Boolean = true,
    appFontStyle: String = "default",
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    val colorScheme = if (dynamicColors && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (darkTheme) Dark else Light

    val selectedFontFamily = if (appFontStyle.equals("claude", true) || appFontStyle.equals("serif", true)) {
        androidx.compose.ui.text.font.FontFamily.Serif
    } else {
        Figtree
    }
    val typography = androidx.compose.runtime.remember(selectedFontFamily) {
        createTypography(selectedFontFamily)
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = typography,
        shapes = EspiumShapes,
        content = content,
    )
}
