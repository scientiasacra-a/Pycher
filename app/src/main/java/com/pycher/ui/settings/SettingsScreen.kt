package com.pycher.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pycher.R
import com.pycher.data.settings.ThemeMode
import com.pycher.di.AppViewModelProvider
import com.pycher.ui.components.GraphiteAlertDialog
import com.pycher.ui.components.HubCard
import com.pycher.ui.components.HubDivider
import com.pycher.ui.components.HubRow
import com.pycher.ui.theme.BgDark
import com.pycher.ui.theme.BgLight
import com.pycher.ui.theme.BrandPrimary
import com.pycher.ui.theme.BrandPrimaryDark
import com.pycher.ui.theme.FhText
import com.pycher.ui.theme.OnSurfaceVariantDark
import com.pycher.ui.theme.OnSurfaceVariantLight
import com.pycher.ui.theme.SurfaceVariantDark
import com.pycher.ui.theme.SurfaceVariantLight

/**
 * The "More" screen — a modern hub: the Pycher mark on top, then grouped rounded cards. Each row is a soft
 * TINTED icon chip + a plain-language description of what's behind it + a chevron (so it clearly navigates).
 * Appearance (theme) is right here; the API keys live behind Settings ([AppSettingsScreen]); version + updates
 * live in About.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onNavigateToSettings: () -> Unit,
    onNavigateToAbout: () -> Unit,
    onNavigateToCategories: () -> Unit = {},
    onNavigateToStatistics: () -> Unit = {},
    viewModel: SettingsViewModel = viewModel(factory = AppViewModelProvider.Factory),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val scheme = MaterialTheme.colorScheme
    var showThemeDialog by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = scheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .statusBarsPadding()
                .verticalScroll(rememberScrollState()),
        ) {
            // Brand header — the monochrome mark only.
            Column(
                Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_launcher_foreground),
                    contentDescription = "Pycher",
                    colorFilter = ColorFilter.tint(scheme.onSurface),
                    modifier = Modifier.size(76.dp),
                )
            }

            // Library card — Categories + Statistics (above Appearance).
            HubCard {
                HubRow(
                    icon = Icons.AutoMirrored.Outlined.Label,
                    title = "Categories", subtitle = "Group wallets for quick mint select",
                ) { onNavigateToCategories() }
                HubDivider()
                HubRow(
                    icon = Icons.Outlined.QueryStats,
                    title = "Statistics", subtitle = "Your mint & send activity",
                ) { onNavigateToStatistics() }
            }

            Spacer(Modifier.height(14.dp))

            // Preferences card — the things you set up.
            HubCard {
                HubRow(
                    icon = Icons.Outlined.Palette,
                    title = "Appearance", subtitle = "How the app looks · ${themeLabel(settings.themeMode)}",
                ) { showThemeDialog = true }
                HubDivider()
                HubRow(
                    icon = Icons.Outlined.Key,
                    title = "Settings", subtitle = "Add API keys to mint faster",
                ) { onNavigateToSettings() }
            }

            Spacer(Modifier.height(14.dp))

            // Info card.
            HubCard {
                HubRow(
                    icon = Icons.Outlined.Info,
                    title = "About", subtitle = "App version, updates & licenses",
                ) { onNavigateToAbout() }
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showThemeDialog) {
        ThemeDialog(
            current = settings.themeMode,
            onSelect = { viewModel.setThemeMode(it) },
            onDismiss = { showThemeDialog = false },
        )
    }
}

internal fun themeLabel(mode: ThemeMode): String = mode.name.lowercase().replaceFirstChar { it.uppercase() }

/** Theme picker — modern PREVIEW cards: a mini mockup of the app in each theme (System = half/half), tap to apply
 *  instantly (the app behind the dialog restyles live — that's the real preview). */
@Composable
private fun ThemeDialog(current: ThemeMode, onSelect: (ThemeMode) -> Unit, onDismiss: () -> Unit) {
    GraphiteAlertDialog(title = "Appearance", confirmLabel = "Done", onConfirm = onDismiss, onDismiss = onDismiss) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            ThemeMode.entries.forEach { mode ->
                ThemePreviewCard(mode, selected = current == mode) { onSelect(mode) }
            }
        }
    }
}

/** One theme option: a mini phone mockup drawn in that theme's real colours, a check badge when selected. */
@Composable
private fun ThemePreviewCard(mode: ThemeMode, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            Canvas(
                Modifier
                    .size(64.dp, 112.dp)
                    .clip(shape)
                    .border(if (selected) 2.dp else 1.dp, if (selected) scheme.primary else scheme.outline, shape),
            ) {
                when (mode) {
                    ThemeMode.LIGHT -> miniApp(light = true)
                    ThemeMode.DARK -> miniApp(light = false)
                    // System = follows the phone: shown as half light / half dark.
                    ThemeMode.SYSTEM -> {
                        clipRect(right = size.width / 2f) { miniApp(light = true) }
                        clipRect(left = size.width / 2f) { miniApp(light = false) }
                    }
                }
            }
            if (selected) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(4.dp).size(17.dp).clip(CircleShape).background(scheme.primary),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Outlined.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp)) }
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            themeLabel(mode), style = FhText.CardMeta,
            color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

/** Draw a tiny Pycher screen in one theme's REAL palette: title line, two list cards (avatar dot + text lines),
 *  an accent action button, and a bottom nav — enough to instantly read as "the app, in that theme". */
private fun DrawScope.miniApp(light: Boolean) {
    val bg = if (light) BgLight else BgDark
    val card = if (light) SurfaceVariantLight else SurfaceVariantDark
    val line = if (light) OnSurfaceVariantLight else OnSurfaceVariantDark
    val accent = if (light) BrandPrimary else BrandPrimaryDark
    val w = size.width
    val h = size.height
    drawRect(bg)
    drawRoundRect(line.copy(alpha = 0.65f), Offset(w * 0.14f, h * 0.075f), Size(w * 0.44f, h * 0.030f), CornerRadius(h * 0.015f))
    listOf(0.17f, 0.45f).forEach { y ->
        drawRoundRect(card, Offset(w * 0.10f, h * y), Size(w * 0.80f, h * 0.20f), CornerRadius(w * 0.10f))
        drawCircle(accent.copy(alpha = 0.75f), radius = w * 0.055f, center = Offset(w * 0.225f, h * (y + 0.10f)))
        drawRoundRect(line, Offset(w * 0.34f, h * (y + 0.055f)), Size(w * 0.42f, h * 0.028f), CornerRadius(h * 0.014f))
        drawRoundRect(line.copy(alpha = 0.5f), Offset(w * 0.34f, h * (y + 0.115f)), Size(w * 0.30f, h * 0.028f), CornerRadius(h * 0.014f))
    }
    drawRoundRect(accent, Offset(w * 0.10f, h * 0.72f), Size(w * 0.80f, h * 0.10f), CornerRadius(h * 0.05f))
    drawCircle(line, w * 0.030f, Offset(w * 0.35f, h * 0.915f))
    drawCircle(line.copy(alpha = 0.5f), w * 0.030f, Offset(w * 0.65f, h * 0.915f))
}
