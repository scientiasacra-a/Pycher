package com.pycher.ui.stats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pycher.di.AppViewModelProvider
import com.pycher.ui.components.PycherTopBar
import com.pycher.ui.components.graphiteCard
import com.pycher.ui.theme.AccentAmber
import com.pycher.ui.theme.AccentBlue
import com.pycher.ui.theme.AccentGreen
import com.pycher.ui.theme.AccentViolet
import com.pycher.ui.theme.FhText
import com.pycher.ui.theme.JetBrainsMono
import com.pycher.ui.theme.NegRed
import com.pycher.ui.theme.WarnAmber

/** Statistics — REAL numbers derived from the saved Activity (mints + sends). Read-only. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatisticsScreen(
    onClose: () -> Unit,
    viewModel: StatisticsViewModel = viewModel(factory = AppViewModelProvider.Factory),
) {
    val s by viewModel.stats.collectAsStateWithLifecycle()
    val scheme = MaterialTheme.colorScheme

    Scaffold(
        containerColor = scheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            PycherTopBar(
                "Statistics",
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = scheme.onSurface) } },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp)) {
            if (s.isEmpty) {
                Text(
                    "No activity yet. Mint or send something and your stats will show up here.",
                    style = FhText.CardBody, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 24.dp, start = 8.dp, end = 8.dp),
                )
                return@Column
            }
            // Headline tiles.
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("NFTs minted", s.nftsMinted.toString(), AccentViolet, Modifier.weight(1f))
                StatTile("Success rate", s.successRatePct?.let { "$it%" } ?: "—", AccentGreen, Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("ETH sent", s.ethSent, AccentBlue, Modifier.weight(1f))
                StatTile("Fastest mint", s.fastestMintMs?.let { "${it} ms" } ?: "—", AccentAmber, Modifier.weight(1f))
            }
            Spacer(Modifier.height(16.dp))

            // Breakdown card.
            Column(Modifier.fillMaxWidth().graphiteCard(padding = PaddingValues(vertical = 6.dp))) {
                StatLine("Total mints", s.totalMints.toString(), scheme.onSurface)
                StatLine("Total sends", s.totalSends.toString(), scheme.onSurface)
                StatLine("Succeeded", s.successes.toString(), AccentGreen)
                StatLine("Failed", s.failures.toString(), if (s.failures > 0) NegRed else scheme.onSurfaceVariant)
                StatLine("Pending", s.pending.toString(), if (s.pending > 0) WarnAmber else scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().graphiteCard(padding = PaddingValues(14.dp))) {
        Text(label.uppercase(), style = FhText.CardMeta, color = scheme.onSurfaceVariant.copy(alpha = 0.8f), fontSize = 10.sp, letterSpacing = 0.5.sp)
        Spacer(Modifier.height(6.dp))
        Text(value, fontFamily = JetBrainsMono, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = accent)
    }
}

@Composable
private fun StatLine(label: String, value: String, valueColor: Color) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(label, style = FhText.CardBody, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, fontFamily = JetBrainsMono, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = valueColor)
    }
}
