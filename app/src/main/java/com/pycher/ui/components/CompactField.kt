package com.pycher.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pycher.ui.theme.sans

/** A compact, rounded single-line input (graphite fill + hairline) — the minimalist alternative to a bulky
 *  Material OutlinedTextField, so dense forms read calm and their rows line up. [alignEnd]/[numeric] suit amount
 *  fields; [trailing] hosts a small control inside the field (e.g. a MAX chip). */
@Composable
fun CompactField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    numeric: Boolean = false,
    alignEnd: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = sans(14.sp, scheme.onSurface).copy(textAlign = if (alignEnd) TextAlign.End else TextAlign.Start),
        cursorBrush = SolidColor(scheme.onSurface),
        keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
        modifier = modifier.clip(RoundedCornerShape(12.dp)).background(scheme.surfaceVariant).border(1.dp, scheme.outline, RoundedCornerShape(12.dp)).padding(horizontal = 13.dp, vertical = 12.dp),
        decorationBox = { inner ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, style = sans(13.sp, scheme.onSurfaceVariant), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
                trailing?.let { Spacer(Modifier.width(8.dp)); it() }
            }
        },
    )
}
