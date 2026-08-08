package com.pycher.ui.theme

import androidx.compose.ui.graphics.Color

// Brand (indigo). Demoted to structure / interactive only — never "mood".
val BrandPrimary = Color(0xFF3B5BFF)       // light
val BrandPrimaryDark = Color(0xFF6E8BFF)   // dark — brighter than before for tape legibility
val BrandSecondary = Color(0xFF00A3C4)
val BrandSecondaryDark = Color(0xFF6FD7EC)

// --- Dark "graphite" ramp (neutral, per the reference design) ---------------
val BgDark = Color(0xFF1A1B1E)               // graphite backdrop — matches the Mint screen
val SurfaceDark = Color(0xFF1A1B1E)
val SurfaceVariantDark = Color(0xFF24262B)   // cards — matches the Mint screen's fields
val HairlineDark = Color(0xFF2E3036)
val OnSurfaceDark = Color(0xFFF2F2F2)        // primary text / @handle (15.2:1 on cards) — AAA
val OnSurfaceVariantDark = Color(0xFF9A9A9A) // secondary / metadata (6.06:1) — AA
val BioDark = Color(0xFFC7C7C7)              // body / bio: one tier below the handle (10.1:1)
val FaintDark = Color(0xFF858585)            // timestamp + meta icons (4.62:1 SOLID, not a 0.6 multiply)

// --- Light "clean ops dashboard" ramp ---------------------------------------
val BgLight = Color(0xFFF7F8FB)
val SurfaceLight = Color(0xFFFFFFFF)
val SurfaceVariantLight = Color(0xFFF0F2F7)
val HairlineLight = Color(0xFFE3E7EF)
val OnSurfaceLight = Color(0xFF12151C)        // primary text / @handle (18.3:1) — AAA
val OnSurfaceVariantLight = Color(0xFF5C6473) // secondary / metadata (5.96:1) — AA
val BioLight = Color(0xFF3A4150)              // body / bio (10.2:1)
val FaintLight = Color(0xFF6E7585)            // timestamp + meta icons (4.62:1 SOLID; the old 0.6 multiply was 2.56:1 = FAIL)

// --- Shared semantic accent -------------------------------------------------
val WarnAmber = Color(0xFFE0A33B)            // warnings: irreversible/secret-reveal actions, expired auth (both themes)
val PosGreen = Color(0xFF35C66B)             // gains: positive price/balance change (both themes)
val NegRed = Color(0xFFF0616D)               // losses: negative price change (both themes)

// Soft pastel accents for the Categories/Statistics tints — a gentle family, readable on dark & light.
val AccentViolet = Color(0xFFB79CFF)
val AccentAmber = Color(0xFFE2B25E)
val AccentBlue = Color(0xFF7FB5FF)
val AccentGreen = Color(0xFF8BD5A0)
val AccentPink = Color(0xFFF2A9C4)
val AccentRed = Color(0xFFF08A8A)
