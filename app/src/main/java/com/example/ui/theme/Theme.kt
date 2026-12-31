package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val LightColors = lightColorScheme(
    primary = StudioCoralPrimary,
    onPrimary = StudioCoralOnPrimary,
    primaryContainer = StudioCoralContainer,
    onPrimaryContainer = StudioCoralOnContainer,
    secondary = StudioSteelSecondary,
    onSecondary = StudioSteelOnSecondary,
    secondaryContainer = StudioSteelContainer,
    onSecondaryContainer = StudioSteelOnContainer,
    tertiary = StudioSageTertiary,
    onTertiary = StudioSageOnTertiary,
    tertiaryContainer = StudioSageContainer,
    onTertiaryContainer = StudioSageOnContainer,
    background = StudioPaperBg,
    onBackground = StudioInk,
    surface = StudioSurface,
    onSurface = StudioInk,
    surfaceVariant = StudioSurfaceVar,
    onSurfaceVariant = StudioInkMuted,
    surfaceContainerLowest = StudioSurface,
    surfaceContainerLow = StudioPaperBg,
    surfaceContainer = StudioSurfaceVar,
    surfaceContainerHigh = StudioSurfaceHighest,
    surfaceContainerHighest = StudioSurfaceHighest,
    outline = StudioOutline,
    outlineVariant = StudioOutlineVar,
    error = StudioError,
    errorContainer = StudioErrorContainer,
)

private val DarkColors = darkColorScheme(
    primary = StudioCoralPrimaryDark,
    onPrimary = StudioCoralOnPrimaryDark,
    primaryContainer = StudioCoralContainerDark,
    onPrimaryContainer = StudioCoralOnContainerDark,
    secondary = StudioSteelSecondaryDark,
    onSecondary = StudioSteelOnSecondaryDark,
    secondaryContainer = StudioSteelContainerDark,
    onSecondaryContainer = StudioSteelOnContainerDark,
    tertiary = StudioSageTertiaryDark,
    onTertiary = StudioSageOnTertiaryDark,
    tertiaryContainer = StudioSageContainerDark,
    onTertiaryContainer = StudioSageOnContainerDark,
    background = StudioGraphiteBg,
    onBackground = StudioInkDark,
    surface = StudioGraphiteSurface,
    onSurface = StudioInkDark,
    surfaceVariant = StudioGraphiteSurfaceVar,
    onSurfaceVariant = StudioInkMutedDark,
    surfaceContainerLowest = StudioGraphiteBg,
    surfaceContainerLow = StudioGraphiteSurface,
    surfaceContainer = StudioGraphiteSurfaceVar,
    surfaceContainerHigh = StudioGraphiteSurfaceHighest,
    surfaceContainerHighest = StudioGraphiteSurfaceHighest,
    outline = StudioOutlineDark,
    outlineVariant = StudioOutlineVarDark,
    error = StudioErrorDark,
    errorContainer = StudioErrorContainerDark,
)

val FolioShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun FolioPdfTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColors else LightColors
    MaterialTheme(
        colorScheme = colorScheme,
        typography = FolioTypography,
        shapes = FolioShapes,
        content = content,
    )
}
