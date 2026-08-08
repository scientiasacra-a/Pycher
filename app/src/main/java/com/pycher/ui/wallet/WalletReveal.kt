package com.pycher.ui.wallet

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pycher.ui.components.graphiteCard
import com.pycher.ui.theme.FhText
import com.pycher.ui.theme.JetBrainsMono
import com.pycher.ui.theme.WarnAmber

/**
 * Shared reveal screen for the two most sensitive values (seed phrase, private key): amber warning
 * header, the secret in a graphite card, a Copy button, and a confirm button. Any future hardening
 * (clear-clipboard, tap-to-reveal, masking) lands here once, for both.
 */
@Composable
private fun SecretReveal(
    title: String,
    warning: String,
    copyValue: String,
    confirmLabel: String,
    onDone: () -> Unit,
    secret: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Warning, null, tint = WarnAmber, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(title, style = FhText.RowTitle, color = scheme.onSurface)
        }
        Text(warning, style = FhText.CardBody, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
        Column(Modifier.fillMaxWidth().graphiteCard(), content = secret)
        Spacer(Modifier.height(12.dp))
        CopyButton(value = copyValue, label = "Copy", modifier = Modifier.fillMaxWidth(), sensitive = true)
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = onDone,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = scheme.surfaceVariant, contentColor = scheme.onSurface),
        ) { Text(confirmLabel) }
    }
}

@Composable
internal fun BackupReveal(mnemonic: String, onDone: () -> Unit) = SecretReveal(
    title = "Back up your secret phrase",
    warning = "Write these 12 words down on paper, in order, and keep them somewhere safe. Anyone who has them controls your funds — and Pycher CANNOT recover them if you lose them. Never share them or store them online.",
    copyValue = mnemonic.trim(),
    confirmLabel = "I've written it down",
    onDone = onDone,
) {
    mnemonic.trim().split(" ").forEachIndexed { i, word ->
        Text(
            "${(i + 1).toString().padStart(2)}.  $word",
            fontFamily = JetBrainsMono,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(vertical = 3.dp),
        )
    }
}

@Composable
internal fun PrivateKeyReveal(privateKey: String, onDone: () -> Unit) = SecretReveal(
    title = "Private key",
    warning = "Raw private key for your active wallet. Anyone who has it can take its funds — never share it or store it online. Your seed phrase remains the recommended backup.",
    copyValue = privateKey,
    confirmLabel = "Done",
    onDone = onDone,
) {
    Text(privateKey, fontFamily = JetBrainsMono, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
}

