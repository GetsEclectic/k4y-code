package com.k4y.code.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * The app's own chrome is a menu, a banner and an error card - that is all Compose draws here.
 * Everything else on screen is the page. So the theme stays deliberately plain: no dynamic
 * color, because the accent that matters is the per-account one and letting the wallpaper move
 * it would defeat the point of having two visually distinct accounts.
 */
private val LightScheme = lightColorScheme(
    primary = Color(0xFFD97757),
    surface = Color(0xFFFFFFFF),
    background = Color(0xFFFFFFFF),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFD97757),
    surface = Color(0xFF1F1E1D),
    background = Color(0xFF1F1E1D),
)

@Composable
fun K4yCodeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        content = content,
    )
}
