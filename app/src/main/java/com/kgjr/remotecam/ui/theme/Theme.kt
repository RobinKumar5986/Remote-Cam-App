package com.kgjr.remotecam.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val RemoteCamColorScheme = darkColorScheme(
    primary = RcColors.Accent,
    onPrimary = RcColors.OnAccent,
    primaryContainer = RcColors.AccentContainer,
    onPrimaryContainer = RcColors.TextPrimary,
    secondary = RcColors.TextSecondary,
    onSecondary = RcColors.Background,
    background = RcColors.Background,
    onBackground = RcColors.TextPrimary,
    surface = RcColors.Surface,
    onSurface = RcColors.TextPrimary,
    surfaceVariant = RcColors.SurfaceRaised,
    onSurfaceVariant = RcColors.TextSecondary,
    surfaceContainer = RcColors.Surface,
    surfaceContainerHigh = RcColors.SurfaceRaised,
    outline = RcColors.Outline,
    outlineVariant = RcColors.Outline,
    error = RcColors.Danger,
    onError = RcColors.OnDanger,
)

@Composable
fun RemoteCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RemoteCamColorScheme,
        typography = RemoteCamTypography,
        content = content,
    )
}
