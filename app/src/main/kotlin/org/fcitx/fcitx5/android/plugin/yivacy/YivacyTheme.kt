package org.fcitx.fcitx5.android.plugin.yivacy

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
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
    primaryContainer = Color(0xFFD0F0DC),
    onPrimaryContainer = Color(0xFF072817),
    secondary = Color(0xFF4D6354),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD9EAE0),
    onSecondaryContainer = Color(0xFF13261B),
    tertiary = Color(0xFF396473),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCCE8F3),
    onTertiaryContainer = Color(0xFF001F29),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFEDF3EF),
    onBackground = Color(0xFF181D1A),
    surface = Color(0xFFEDF3EF),
    onSurface = Color(0xFF181D1A),
    surfaceVariant = Color(0xFFDCE5DD),
    onSurfaceVariant = Color(0xFF434E46),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F8F5),
    surfaceContainer = Color(0xFFEDF3EF),
    surfaceContainerHigh = Color(0xFFE4ECE7),
    surfaceContainerHighest = Color(0xFFDCE5DF),
    outline = Color(0xFF6F7A72),
    outlineVariant = Color(0xFFCFD9D2),
)

private val darkColors = darkColorScheme(
    primary = Color(0xFF8FD4A9),
    onPrimary = Color(0xFF003920),
    primaryContainer = Color(0xFF16422C),
    onPrimaryContainer = Color(0xFFB5F0CB),
    secondary = Color(0xFFB5CBBF),
    onSecondary = Color(0xFF21352A),
    secondaryContainer = Color(0xFF2C4236),
    onSecondaryContainer = Color(0xFFD4EADF),
    tertiary = Color(0xFFA0CEE0),
    onTertiary = Color(0xFF003544),
    tertiaryContainer = Color(0xFF1F4C5B),
    onTertiaryContainer = Color(0xFFBCEAFD),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF131815),
    onBackground = Color(0xFFDEE4DF),
    surface = Color(0xFF131815),
    onSurface = Color(0xFFDEE4DF),
    surfaceVariant = Color(0xFF3F4942),
    onSurfaceVariant = Color(0xFFBEC9C0),
    surfaceContainerLowest = Color(0xFF0D110F),
    surfaceContainerLow = Color(0xFF181D1A),
    surfaceContainer = Color(0xFF1C221E),
    surfaceContainerHigh = Color(0xFF252D28),
    surfaceContainerHighest = Color(0xFF303833),
    outline = Color(0xFF89938B),
    outlineVariant = Color(0xFF3F4942),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun YivacyTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (dark) darkColors else lightColors
    }
    MaterialExpressiveTheme(
        colorScheme = colors,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}
