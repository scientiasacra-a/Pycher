package com.pycher.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.absoluteValue

// Formatters are immutable + thread-safe; build them ONCE (not per call) — these run on the feed-scroll hot path.
private val MONTH_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d")
private val MONTH_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy")

/** Short relative time label, e.g. "just now", "5m", "3h", "2d", or an absolute date when older. */
fun relativeTime(epochSec: Long, nowSec: Long = System.currentTimeMillis() / 1000L): String {
    val diff = (nowSec - epochSec).coerceAtLeast(0)
    return when {
        diff < 60 -> "just now"
        diff < 3600 -> "${diff / 60}m"
        diff < 86_400 -> "${diff / 3600}h"
        diff < 604_800 -> "${diff / 86_400}d"
        else -> Instant.ofEpochSecond(epochSec)
            .atZone(ZoneId.systemDefault())
            .format(MONTH_DAY)
    }
}

/** Epoch-SECONDS -> "MMM yyyy", e.g. "Jun 2026". */
fun monthYear(epochSec: Long): String =
    Instant.ofEpochSecond(epochSec)
        .atZone(ZoneId.systemDefault())
        .format(MONTH_YEAR)

/** Compact count: 340 -> "340", 1200 -> "1.2K", 41000 -> "41K", 1_400_000 -> "1.4M". */
fun compactCount(n: Long): String = when {
    n >= 1_000_000 -> trimZero(n / 1_000_000.0) + "M"
    n >= 1_000 -> trimZero(n / 1_000.0) + "K"
    else -> n.toString()
}

private fun trimZero(v: Double): String {
    val s = String.format(java.util.Locale.US, "%.1f", v)
    return if (s.endsWith(".0")) s.dropLast(2) else s
}

private val AvatarPalette = listOf(
    Color(0xFF3B5BFF), Color(0xFF00A3C4), Color(0xFFE0567A),
    Color(0xFF7A5BD9), Color(0xFF2BA84A), Color(0xFFE08D2B), Color(0xFFD94F4F),
)

fun avatarColor(seed: String): Color =
    AvatarPalette[seed.hashCode().absoluteValue % AvatarPalette.size]

@Composable
fun Avatar(name: String, handle: String, avatarUrl: String? = null, size: Int = 44) {
    val initial = name.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "?"
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(avatarColor(handle)),
    ) {
        // The letter sits underneath as a placeholder/error fallback; the photo (once loaded) covers
        // it. While loading or on failure the AsyncImage is transparent, so the letter shows through.
        Text(
            text = initial,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = (size / 2.2).sp,
        )
        if (!avatarUrl.isNullOrBlank()) {
            AsyncImage(
                model = hiResAvatar(avatarUrl),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

/** X serves tiny `_normal` (48px) avatars; swap to the 400x400 variant for a crisp circle. */
private fun hiResAvatar(url: String): String = url.replace("_normal.", "_400x400.")

@Composable
fun EmptyState(icon: ImageVector, title: String, subtitle: String) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
