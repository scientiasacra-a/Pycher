package com.pycher.ui.categories

import androidx.compose.foundation.Canvas
import com.pycher.ui.components.displayName
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pycher.data.wallet.WalletGroup
import com.pycher.data.wallet.WalletInfo
import com.pycher.di.AppViewModelProvider
import com.pycher.ui.components.GraphiteAlertDialog
import com.pycher.ui.components.PycherTopBar
import com.pycher.ui.components.graphiteCard
import com.pycher.ui.components.graphiteFieldColors
import com.pycher.ui.theme.FhText
import com.pycher.ui.theme.NegRed
import com.pycher.ui.wallet.WalletAvatar

/**
 * Categories — named wallet groups. Assign wallets here; the Mint form's wallet picker then offers each
 * group as a one-tap selection, so a drop can fire from "Burners" or "Mains" without ticking wallets one by one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesScreen(onClose: () -> Unit, viewModel: CategoriesViewModel = viewModel(factory = AppViewModelProvider.Factory)) {
    val scheme = MaterialTheme.colorScheme
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(
        containerColor = scheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            PycherTopBar(
                "Categories",
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = scheme.onSurface) } },
                actions = { IconButton(onClick = { showAdd = true }) { Icon(Icons.Outlined.Add, "New category", tint = scheme.onSurface) } },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            Text(
                if (ui.groups.isEmpty()) "Group your wallets — a group becomes a one-tap selection in the Mint form. Tap + to create one."
                else "Tap a category to choose its wallets. On the Mint form, tapping a category selects the whole group.",
                style = FhText.CardMeta, color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(ui.groups, key = { it.name }) { group ->
                    GroupCard(
                        group = group,
                        wallets = ui.wallets,
                        onToggle = { viewModel.toggleMember(group.name, it) },
                        onDelete = { deleting = group.name },
                    )
                }
            }
        }
    }

    if (showAdd) {
        var name by rememberSaveable { mutableStateOf("") }
        val trimmed = name.trim()
        val duplicate = ui.groups.any { it.name.equals(trimmed, ignoreCase = true) }
        GraphiteAlertDialog(
            title = "New category",
            confirmLabel = "Create",
            // Create only dismisses when the name is usable — a blank/duplicate tap would otherwise close the
            // dialog while the store silently no-ops, looking like a random failure.
            onConfirm = { if (trimmed.isNotEmpty() && !duplicate) { viewModel.addGroup(trimmed); name = ""; showAdd = false } },
            onDismiss = { name = ""; showAdd = false },
            dismissLabel = "Cancel",
        ) {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    colors = graphiteFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (duplicate) {
                    Spacer(Modifier.height(6.dp))
                    Text("A category with this name already exists.", style = FhText.CardMeta, color = NegRed)
                }
            }
        }
    }

    deleting?.let { name ->
        GraphiteAlertDialog(
            title = "Delete \"$name\"?",
            confirmLabel = "Delete",
            onConfirm = { viewModel.removeGroup(name); deleting = null },
            onDismiss = { deleting = null },
            dismissLabel = "Cancel",
        ) {
            Text("Only the label is removed — the wallets themselves are untouched.", style = FhText.CardBody, color = scheme.onSurfaceVariant)
        }
    }
}

/** One category: a header row (icon chip + name + member count + delete) that expands into the wallet
 *  checklist — tap a wallet to add/remove it from the group. */
@Composable
private fun GroupCard(
    group: WalletGroup,
    wallets: List<WalletInfo>,
    onToggle: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var expanded by rememberSaveable(group.name) { mutableStateOf(false) }
    val memberCount = wallets.count { it.address in group.members }

    Column(Modifier.fillMaxWidth().graphiteCard(padding = PaddingValues(vertical = 4.dp))) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(scheme.onSurface.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.AutoMirrored.Outlined.Label, contentDescription = null, tint = scheme.onSurface, modifier = Modifier.size(20.dp)) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(group.name, style = FhText.RowTitle, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(
                    if (memberCount == 0) "No wallets yet — tap to add" else "$memberCount wallet${if (memberCount == 1) "" else "s"}",
                    style = FhText.CardMeta, color = scheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDelete) { Icon(Icons.Outlined.DeleteOutline, "Delete ${group.name}", tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp)) }
        }
        if (expanded) {
            HorizontalDivider(color = scheme.outline)
            if (wallets.isEmpty()) {
                Text(
                    "No wallets in the app yet.",
                    style = FhText.CardMeta, color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            } else {
                wallets.forEach { w ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onToggle(w.address) }.padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MemberCheck(w.address in group.members)
                        Spacer(Modifier.width(12.dp))
                        WalletAvatar(w.address, 22.dp)
                        Spacer(Modifier.width(9.dp))
                        Text(
                            w.displayName,
                            style = FhText.CardBody, color = scheme.onSurface,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** Monochrome checkbox for the member list — filled white square + dark check when on, hairline square when off. */
@Composable
private fun MemberCheck(checked: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(5.dp)
    Box(
        Modifier.size(18.dp).clip(shape).background(if (checked) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Canvas(Modifier.size(11.dp)) {
            val p = Path().apply {
                moveTo(size.width * 0.16f, size.height * 0.54f)
                lineTo(size.width * 0.40f, size.height * 0.78f)
                lineTo(size.width * 0.84f, size.height * 0.24f)
            }
            drawPath(p, scheme.surface, style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.cornerPathEffect(1.5f)))
        }
    }
}
