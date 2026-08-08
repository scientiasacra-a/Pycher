package com.pycher.ui.components

import android.app.Activity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pycher.ui.theme.FhText

/**
 * The graphite surface card: rounded, filled with `surfaceVariant`, 1dp hairline border. Shared by
 * the Feed / Targets / Settings cards so the surface stays identical and is tunable in one place.
 * One [shape] is used for both the clip and the border. Caller supplies its own content (Row/Column).
 * Pass [onClick] for a tappable card — the click is wired AFTER the clip so its ripple stays inside the
 * rounded corners, and before the padding so the whole surface is the touch target.
 */
@Composable
fun Modifier.graphiteCard(
    shape: Shape = RoundedCornerShape(16.dp),
    padding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
): Modifier {
    val scheme = MaterialTheme.colorScheme
    return this
        .clip(shape)
        .background(scheme.surfaceVariant)
        .border(1.dp, scheme.outline, shape)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(padding)
}

/**
 * The graphite screen top bar: the big ExtraBold [title] over the app background, with optional
 * [navigationIcon] (e.g. a back arrow on a detail screen) and [actions]. The Scaffold still owns
 * `containerColor` + `contentWindowInsets` per screen (those are Scaffold params, not the bar's).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PycherTopBar(
    title: String,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    TopAppBar(
        title = { Text(title, style = FhText.ScreenTitle, color = scheme.onSurface) },
        navigationIcon = navigationIcon,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = scheme.background),
        actions = actions,
    )
}

/** The text inset of a [HubRow] = 14dp row padding + 38dp icon chip + 14dp spacer. A [HubDivider] indents to here so
 *  the separator lines up under the row's TEXT (not its chip). Defined ONCE beside the row whose layout it mirrors. */
private val HubRowTextInset = 14.dp + 38.dp + 14.dp // = 66.dp

/** A rounded grouped-list card for a hub screen (More / About / Settings): the shared page gutter + graphite surface.
 *  Fill it with [HubRow]s separated by [HubDivider] — replaces the hand-repeated card wrapper at every call site. */
@Composable
fun HubCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().graphiteCard(padding = PaddingValues(vertical = 4.dp)), content = content)
}

/** The separator between two [HubRow]s in a [HubCard], indented to align under the row text. */
@Composable
fun HubDivider() {
    HorizontalDivider(Modifier.padding(start = HubRowTextInset), color = MaterialTheme.colorScheme.outline)
}

/** Turns on FLAG_SECURE (blocks screenshots + screen recording) while [active] is true — the ONE canonical gate for
 *  on-screen secret reveals (seed phrase / private keys), shared by the Wallet reveal and the Settings key export so
 *  the anti-capture invariant can't drift between them. Clears the flag when [active] goes false or the caller leaves. */
@Composable
fun SecureWhileRevealed(active: Boolean) {
    val view = LocalView.current
    DisposableEffect(active) {
        val window = (view.context as? Activity)?.window
        if (active) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

/**
 * A graphite AlertDialog with the shared chrome baked in: the surfaceVariant container, the SemiBold title, and
 * styled confirm / dismiss text buttons — so every simple dialog stops re-specifying those tokens by hand. Pass
 * [dismissLabel] = null for a single-button (Done / Close) dialog. [content] is the body slot. NOTE: money/secret
 * confirms (send, key reveal) keep their own [OneShotConfirmButton] flow and don't use this.
 */
@Composable
fun GraphiteAlertDialog(
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String? = null,
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = scheme.surfaceVariant,
        title = { Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface) },
        text = content,
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel, color = scheme.onSurface, fontWeight = FontWeight.SemiBold) } },
        dismissButton = dismissLabel?.let { label -> { TextButton(onClick = onDismiss) { Text(label, color = scheme.onSurfaceVariant) } } },
    )
}

/** The modern hub row (More · About): a monochrome icon chip + title + plain-language subtitle + a trailing
 *  [trailingIcon] that says what the tap DOES — a chevron for in-app navigation (default), open-in-new for the
 *  browser, copy for the clipboard; null for none. Lives here so every hub screen shares one identical row. */
@Composable
fun HubRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    trailingIcon: ImageVector? = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(scheme.onSurface.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = null, tint = scheme.onSurface, modifier = Modifier.size(20.dp)) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = FhText.RowTitle, color = scheme.onSurface)
            if (subtitle != null) {
                Spacer(Modifier.height(1.dp))
                Text(subtitle, style = FhText.CardMeta, color = scheme.onSurfaceVariant)
            }
        }
        if (trailingIcon != null) {
            Spacer(Modifier.width(10.dp))
            Icon(trailingIcon, contentDescription = null, tint = scheme.onSurfaceVariant.copy(alpha = 0.55f), modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * Graphite OutlinedTextField colors — a neutral hairline that brightens on focus, no Material indigo.
 * Shared by the add-target and add-account dialogs.
 */
@Composable
fun graphiteFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    cursorColor = MaterialTheme.colorScheme.onSurface,
    focusedTextColor = MaterialTheme.colorScheme.onSurface,
    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
    focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

