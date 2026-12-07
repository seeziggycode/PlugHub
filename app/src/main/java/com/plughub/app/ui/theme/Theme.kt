package com.plughub.app.ui.theme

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

private val Light = lightColorScheme(
    primary = Color(0xFF1F5FA8), secondary = Color(0xFF52606D), tertiary = Color(0xFF7B5800),
)
private val Dark = darkColorScheme(
    primary = Color(0xFFA6C8FF), secondary = Color(0xFFBAC8D6), tertiary = Color(0xFFF2BF48),
)

/** Status colours. Always paired with an icon and text, never used alone. */
object StatusColors {
    val online = Color(0xFF2E7D32)
    val offline = Color(0xFF757575)
    val attention = Color(0xFFB26A00)
}

@Composable
fun PlugHubTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        darkTheme -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
