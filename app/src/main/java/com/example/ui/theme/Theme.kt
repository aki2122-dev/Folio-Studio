package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColorScheme = lightColorScheme(
    primary = TerracottaPrimary,
    onPrimary = Color.White,
    primaryContainer = TerracottaContainer,
    onPrimaryContainer = OnTerracottaContainer,
    secondary = ArchivalOliveSecondary,
    onSecondary = Color.White,
    secondaryContainer = ArchivalOliveContainer,
    onSecondaryContainer = EspressoInk,
    tertiary = BrassOchreTertiary,
    onTertiary = Color.White,
    tertiaryContainer = BrassOchreContainer,
    onTertiaryContainer = EspressoInk,
    background = ParchmentBackground,
    onBackground = EspressoInk,
    surface = CrispIvoryCard,
    onSurface = EspressoInk,
    surfaceVariant = SoftLinenSurface,
    onSurfaceVariant = MutedSepia,
    surfaceContainerLowest = CrispIvoryCard,
    surfaceContainerLow = SoftLinenSurface,
    surfaceContainer = WarmSandContainer,
    surfaceContainerHigh = WarmSandContainer,
    outline = WarmOutline,
    outlineVariant = SubtleOutlineVariant,
    error = DiagnosticErrorLight
)

private val DarkColorScheme = darkColorScheme(
    primary = EmberTerracottaPrimary,
    onPrimary = Color(0xFF2B0A00),
    primaryContainer = EmberTerracottaContainer,
    onPrimaryContainer = OnEmberContainer,
    secondary = SageMistSecondary,
    onSecondary = Color(0xFF12231B),
    secondaryContainer = SageMistContainer,
    onSecondaryContainer = WarmPaperText,
    tertiary = GildedAmberTertiary,
    onTertiary = Color(0xFF2D1E00),
    tertiaryContainer = GildedAmberContainer,
    onTertiaryContainer = WarmPaperText,
    background = CharcoalInkBackground,
    onBackground = WarmPaperText,
    surface = WarmObsidianSurface,
    onSurface = WarmPaperText,
    surfaceVariant = ElevatedSlateContainer,
    onSurfaceVariant = MutedStoneText,
    surfaceContainerLowest = DeepEditorGutter,
    surfaceContainerLow = WarmObsidianSurface,
    surfaceContainer = ElevatedSlateContainer,
    surfaceContainerHigh = Color(0xFF332D28),
    outline = DarkStudioOutline,
    outlineVariant = DarkStudioOutlineVariant,
    error = DiagnosticErrorDark
)

val FolioShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun FolioStudioTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = FolioShapes,
        content = content
    )
}
