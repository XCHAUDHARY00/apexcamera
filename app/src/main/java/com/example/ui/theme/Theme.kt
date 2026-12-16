package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val ApexOledColorScheme = darkColorScheme(
    primary = AmberPro,
    onPrimary = OledBlack,
    secondary = AmberWarm,
    onSecondary = OledBlack,
    tertiary = FocusCyan,
    background = OledBlack,
    onBackground = IvoryPrimary,
    surface = StudioSurface,
    onSurface = IvoryPrimary,
    surfaceVariant = StudioSurfaceElevated,
    onSurfaceVariant = TitaniumSecondary,
    outline = StudioHairline,
    error = RecordCrimson
)

@Composable
fun ApexCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ApexOledColorScheme,
        typography = Typography,
        content = content
    )
}
