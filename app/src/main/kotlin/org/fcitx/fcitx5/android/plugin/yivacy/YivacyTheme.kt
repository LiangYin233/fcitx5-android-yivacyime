package org.fcitx.fcitx5.android.plugin.yivacy

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val lightColors = lightColorScheme(
    primary = Color(0xFF256845),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8F5E3),
    onPrimaryContainer = Color(0xFF092C1B),
    secondary = Color(0xFF4D6354),
    secondaryContainer = Color(0xFFE1EFE5),
    onSecondaryContainer = Color(0xFF20382A),
    background = Color(0xFFF7FAF8),
    surface = Color(0xFFF7FAF8),
    surfaceContainer = Color(0xFFEDF3EF),
    onSurface = Color(0xFF191D1A),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFEDF3EF),
    surfaceVariant = Color(0xFFDDE5DC),
    onSurfaceVariant = Color(0xFF526158),
    outline = Color(0xFF727A73),
    outlineVariant = Color(0xFFDCE5DE),
)

private val darkColors = darkColorScheme(
    primary = Color(0xFF91D5AA),
    onPrimary = Color(0xFF003821),
    primaryContainer = Color(0xFF183D2B),
    onPrimaryContainer = Color(0xFFB7F1CC),
    secondary = Color(0xFFB9C8BE),
    secondaryContainer = Color(0xFF293F33),
    onSecondaryContainer = Color(0xFFDAEDE0),
    background = Color(0xFF101412),
    surface = Color(0xFF101412),
    surfaceContainer = Color(0xFF232B26),
    onSurface = Color(0xFFE0E5DE),
    surfaceContainerLow = Color(0xFF191E1B),
    surfaceContainerHigh = Color(0xFF232B26),
    surfaceVariant = Color(0xFF414943),
    onSurfaceVariant = Color(0xFFC1CAC0),
    outline = Color(0xFF8B948B),
    outlineVariant = Color(0xFF414943),
)

@Composable
internal fun YivacyTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (dark) darkColors else lightColors
    }
    MaterialTheme(colorScheme = colors, content = content)
}
