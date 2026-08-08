package com.pycher.ui.theme

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.pycher.R

// Both files are VARIABLE fonts (one .ttf per family); each weight is a FontVariation on the wght
// axis. Variable fonts are supported on API 26+ (our minSdk), so no per-weight static files needed.

@OptIn(ExperimentalTextApi::class)
private fun variableFont(resId: Int, weight: Int) = Font(
    resId = resId,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

/** Inter — every piece of UI text (title, handle, bio, labels, chips, nav). */
val Inter = FontFamily(
    variableFont(R.font.inter, 400),
    variableFont(R.font.inter, 500),
    variableFont(R.font.inter, 600),
    variableFont(R.font.inter, 700),
    variableFont(R.font.inter, 800),
)

/** JetBrains Mono — only the metadata rows (followers / location / joined / watcher), for a
 *  monitoring-tool / data readout feel. */
val JetBrainsMono = FontFamily(
    variableFont(R.font.jetbrains_mono, 400),
    variableFont(R.font.jetbrains_mono, 500),
)
