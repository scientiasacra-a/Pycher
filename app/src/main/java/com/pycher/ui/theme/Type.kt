package com.pycher.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/** Inter with explicit size/color/weight for one-off metrics outside [FhText]'s named roles. The font is named
 *  explicitly because passing a TextStyle REPLACES LocalTextStyle (no merge) — a bare TextStyle in a dialog or
 *  BasicTextField would silently fall back to the system font. ONE definition, shared by every screen (Mint,
 *  Multisend, …) instead of a private copy per file. */
fun sans(size: TextUnit, color: Color, weight: FontWeight = FontWeight.Normal): TextStyle =
    TextStyle(fontFamily = Inter, fontSize = size, color = color, fontWeight = weight)

// Inter on EVERY Material role (not just the few the Feed uses) — any screen that pulls a typography
// style (Login/Accounts/etc. via `style = MaterialTheme.typography.X`) gets the custom font, not the
// system default. Bare Text() inherit Inter via LocalTextStyle in PycherTheme.
// (Metadata rows opt into JetBrains Mono explicitly; see Fonts.kt.)
private val Default = Typography()
val Typography = Default.copy(
    displayLarge = Default.displayLarge.copy(fontFamily = Inter),
    displayMedium = Default.displayMedium.copy(fontFamily = Inter),
    displaySmall = Default.displaySmall.copy(fontFamily = Inter),
    headlineLarge = Default.headlineLarge.copy(fontFamily = Inter),
    headlineMedium = Default.headlineMedium.copy(fontFamily = Inter),
    headlineSmall = Default.headlineSmall.copy(fontFamily = Inter),
    titleLarge = Default.titleLarge.copy(fontFamily = Inter, fontWeight = FontWeight.Bold),
    titleMedium = Default.titleMedium.copy(fontFamily = Inter, fontWeight = FontWeight.SemiBold),
    titleSmall = Default.titleSmall.copy(fontFamily = Inter),
    bodyLarge = Default.bodyLarge.copy(fontFamily = Inter),
    bodyMedium = Default.bodyMedium.copy(fontFamily = Inter),
    bodySmall = Default.bodySmall.copy(fontFamily = Inter),
    labelLarge = Default.labelLarge.copy(fontFamily = Inter),
    labelMedium = Default.labelMedium.copy(fontFamily = Inter),
    labelSmall = Default.labelSmall.copy(fontFamily = Inter),
)

/**
 * Pycher's own text roles — the scale shared by the graphite screens, beyond Material's semantic
 * roles. Each names its font explicitly because passing `style = FhText.X` REPLACES LocalTextStyle
 * (no merge), so Inter / JetBrains Mono would otherwise fall back to the system font. Colors stay at
 * the call site — they are theme- and tier-dependent (see [TextTiers]).
 */
object FhText {
    val ScreenTitle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.ExtraBold, fontSize = 24.sp, lineHeight = 28.sp, letterSpacing = (-0.4).sp)
    val CardHandle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 15.sp, letterSpacing = (-0.1).sp)
    val CardBody = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
    val CardMeta = TextStyle(fontFamily = JetBrainsMono, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.1.sp)
    val RowTitle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    val SectionLabel = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, letterSpacing = 0.8.sp)
}
