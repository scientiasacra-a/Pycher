package com.pycher.ui.wallet

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp

/**
 * A soft, ABSTRACT, per-wallet avatar: a pastel gradient orb with a few gently glowing blobs, generated
 * deterministically from the wallet [address] (in the app's own palette). Every wallet gets its own look, the SAME
 * look every time it's shown — no two the same, no face, just calm generative colour. One canonical avatar for the
 * whole app (header, switcher, mint picker).
 */
@Composable
fun WalletAvatar(address: String, diameter: Dp, modifier: Modifier = Modifier) {
    val spec = remember(address) { avatarSpec(address) }
    Canvas(modifier.size(diameter).clip(CircleShape)) {
        val w = size.minDimension
        // Soft base gradient (hue from the address), then a few radial-glow blobs that fade to transparent — the
        // overlaps give each wallet a distinct, dreamy abstract shape.
        drawRect(Brush.linearGradient(listOf(spec.bg0, spec.bg1), start = Offset(0f, 0f), end = Offset(w, w)))
        spec.blobs.forEach { b ->
            val center = Offset(b.x * w, b.y * w)
            val radius = b.r * w
            drawCircle(Brush.radialGradient(listOf(b.color.copy(alpha = 0.82f), Color.Transparent), center, radius), radius, center)
        }
    }
}

private class Blob(val color: Color, val x: Float, val y: Float, val r: Float)
private class AvatarSpec(val bg0: Color, val bg1: Color, val blobs: List<Blob>)

/** Deterministic abstract palette + blob layout from [address] via an FNV-seeded LCG (String hashing is spec-defined,
 *  so a wallet always renders identically). Soft pastels — low-ish saturation, gentle value — for the app's style. */
private fun avatarSpec(address: String): AvatarSpec {
    var seed = -0x7ee3623b // 0x811c9dc5, FNV-1a offset basis
    for (c in address.lowercase()) seed = (seed xor c.code) * 0x01000193
    fun next(): Float { seed = seed * 1664525 + 1013904223; return ((seed ushr 8) and 0xFFFF) / 65535f }

    val h0 = next() * 360f
    val bg0 = Color.hsv(h0, 0.40f, 0.70f)
    val bg1 = Color.hsv((h0 + 34f) % 360f, 0.52f, 0.54f)
    val blobs = List(3) { i ->
        Blob(
            color = Color.hsv((h0 + 60f + i * 80f + next() * 50f) % 360f, 0.58f, 0.96f),
            x = 0.24f + next() * 0.52f,
            y = 0.24f + next() * 0.52f,
            r = 0.30f + next() * 0.32f,
        )
    }
    return AvatarSpec(bg0, bg1, blobs)
}
