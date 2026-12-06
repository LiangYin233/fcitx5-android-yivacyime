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
    primaryContainer = Color(0xFFABEFC4),
    onPrimaryContainer = Color(0xFF092C1B),
    secondary = Color(0xFF4D6354),
    surface = Color(0xFFF7FBF5),
    onSurface = Color(0xFF191D1A),
    surfaceContainerLow = Color(0xFFEFF5EE),
    surfaceContainerHigh = Color(0xFFE4EBE2),
    surfaceVariant = Color(0xFFDDE5DC),
    onSurfaceVariant = Color(0xFF414943),
    outline = Color(0xFF727A73),
    outlineVariant = Color(0xFFC1CAC0),
)

private val darkColors = darkColorScheme(
    primary = Color(0xFF91D5AA),
    onPrimary = Color(0xFF003821),
    primaryContainer = Color(0xFF145033),
    onPrimaryContainer = Color(0xFFB7F1CC),
    secondary = Color(0xFFB5CCBB),
    surface = Color(0xFF111512),
    onSurface = Color(0xFFE0E5DE),
    surfaceContainerLow = Color(0xFF191E1A),
    surfaceContainerHigh = Color(0xFF282E29),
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
