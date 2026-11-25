package org.bindx.client.ui.sample

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val SampleDarkColors = darkColorScheme(
    primary = Color(0xFF10B981),
    onPrimary = Color(0xFF042218),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF082032),
    background = Color(0xFF0D0F13),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF151921),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1E2430),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF2D3646),
    error = Color(0xFFEF4444),
    onError = Color.White,
)

/** Minimal dark Material 3 theme shared by the BindX sample spoke apps. */
@Composable
fun SampleTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SampleDarkColors,
        content = content,
    )
}
