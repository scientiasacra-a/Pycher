package com.pycher.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.pycher.data.settings.ThemeMode

private val LightColors = lightColorScheme(
    primary = BrandPrimary,
    secondary = BrandSecondary,
    background = BgLight,
    surface = SurfaceLight,
    surfaceVariant = SurfaceVariantLight,
    onSurface = OnSurfaceLight,
    onSurfaceVariant = OnSurfaceVariantLight,
    outline = HairlineLight,
    outlineVariant = HairlineLight,
)

private val DarkColors = darkColorScheme(
    primary = BrandPrimaryDark,
    secondary = BrandSecondaryDark,
    background = BgDark,
    surface = SurfaceDark,
    surfaceVariant = SurfaceVariantDark,
    onSurface = OnSurfaceDark,
    onSurfaceVariant = OnSurfaceVariantDark,
    outline = HairlineDark,
    outlineVariant = HairlineDark,
)

/**
 * The two custom text tiers Material's ColorScheme has no slot for: [bio] (body text, one step below
 * the primary @handle) and [faint] (timestamps + meta icons). Solid per-theme values — NOT an alpha
 * multiply — so each clears its WCAG floor in both themes.
 */
data class TextTiers(val bio: Color, val faint: Color)

private val DarkTiers = TextTiers(bio = BioDark, faint = FaintDark)
private val LightTiers = TextTiers(bio = BioLight, faint = FaintLight)

/** Access via `LocalTextTiers.current` under [PycherTheme]. */
val LocalTextTiers = staticCompositionLocalOf { DarkTiers }

@Composable
fun PycherTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    // OFF by default: Pycher owns its palette; the device wallpaper must not tint it.
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    // Match the system bars to the ACTIVE app theme, not the device uiMode — the user can force a
    // theme that differs from the system, and edge-to-edge would otherwise leave the (transparent)
    // navigation bar with a mismatched light scrim and the wrong icon tint.
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
    ) {
        CompositionLocalProvider(
            // Inter is the app-wide default for every bare Text(); JetBrains Mono is opted into
            // explicitly only on the metadata rows.
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = Inter),
            LocalTextTiers provides if (darkTheme) DarkTiers else LightTiers,
            content = content,
        )
    }
}
