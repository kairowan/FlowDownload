package com.kairowan.flowdownload.sample.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.kairowan.flowdownload.download.model.DownloadStatus

object FlowColors {
    val Emerald = Color(0xFF006D5B)
    val EmeraldBright = Color(0xFF10B981)
    val TealSoft = Color(0xFFD6F5EC)
    val CyanAccent = Color(0xFF0EA5E9)
    val Amber = Color(0xFFD97706)
    val Indigo = Color(0xFF4F46E5)
    val Crimson = Color(0xFFDC2626)
    val Slate = Color(0xFF64748B)
}

private val LightScheme = lightColorScheme(
    primary = Color(0xFF006B58),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC5F4E6),
    onPrimaryContainer = Color(0xFF002119),
    secondary = Color(0xFF1E5F74),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD2ECF5),
    onSecondaryContainer = Color(0xFF062530),
    tertiary = Color(0xFF4F46E5),
    background = Color(0xFFF3F7F6),
    onBackground = Color(0xFF111C19),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF111C19),
    surfaceVariant = Color(0xFFE5EFEC),
    onSurfaceVariant = Color(0xFF3E524D),
    outline = Color(0xFFBDD0CB),
    error = Color(0xFFBA1A1A),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF4FD8B9),
    onPrimary = Color(0xFF00382C),
    primaryContainer = Color(0xFF005142),
    onPrimaryContainer = Color(0xFFC5F4E6),
    secondary = Color(0xFF8CD0E6),
    onSecondary = Color(0xFF003544),
    secondaryContainer = Color(0xFF0D4D61),
    onSecondaryContainer = Color(0xFFD2ECF5),
    tertiary = Color(0xFFA5B4FC),
    background = Color(0xFF0D1412),
    onBackground = Color(0xFFE3ECE9),
    surface = Color(0xFF141E1C),
    onSurface = Color(0xFFE3ECE9),
    surfaceVariant = Color(0xFF1F2D2A),
    onSurfaceVariant = Color(0xFFAABDB8),
    outline = Color(0xFF364944),
    error = Color(0xFFFFB4AB),
)

fun statusAccentColor(status: DownloadStatus): Color = when (status) {
    DownloadStatus.Queued -> FlowColors.Slate
    DownloadStatus.Starting -> FlowColors.CyanAccent
    is DownloadStatus.Running -> FlowColors.EmeraldBright
    is DownloadStatus.RetryWaiting -> FlowColors.Indigo
    DownloadStatus.Paused -> FlowColors.Amber
    DownloadStatus.Success -> FlowColors.Emerald
    DownloadStatus.Cancelled -> FlowColors.Slate
    is DownloadStatus.Failed -> FlowColors.Crimson
}

@Composable
fun FlowDownloadTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        content = content,
    )
}
