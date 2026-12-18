// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import helium314.keyboard.media.ImageTheme
import helium314.keyboard.media.ImageThemes

// Theme-backed palette for all Open Search screens (R13-2). The static names (BgDark, CardDark, ...)
// are now getters over a mutableStateOf palette so every existing screen compiles unchanged AND
// recomposes live when OpenSearchActivity.applyOpenSearchTheme() swaps in the selected ImageTheme.
internal data class OpenSearchPalette(
    val bg: Color,
    val card: Color,
    val cardElevated: Color,
    val border: Color,
    val accent: Color,
    val accentSoft: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val inkDim: Color,
    val greenReady: Color,
)

internal val openSearchPaletteState = mutableStateOf(defaultOpenSearchPalette())

internal val BgDark: Color get() = openSearchPaletteState.value.bg
internal val CardDark: Color get() = openSearchPaletteState.value.card
internal val CardElevated: Color get() = openSearchPaletteState.value.cardElevated
internal val BorderSubtle: Color get() = openSearchPaletteState.value.border
internal val CrimsonAccent: Color get() = openSearchPaletteState.value.accent
internal val CrimsonSoft: Color get() = openSearchPaletteState.value.accentSoft
internal val InkPrimary: Color get() = openSearchPaletteState.value.inkPrimary
internal val InkSecondary: Color get() = openSearchPaletteState.value.inkSecondary
internal val InkDim: Color get() = openSearchPaletteState.value.inkDim
internal val GreenReady: Color get() = openSearchPaletteState.value.greenReady

/** Original Open Search dark crimson palette — the default before any theme is applied. */
internal fun defaultOpenSearchPalette(): OpenSearchPalette = OpenSearchPalette(
    bg = Color(0xFF12161F),
    card = Color(0xFF1A202E),
    cardElevated = Color(0xFF21293B),
    border = Color(0xFF2C364C),
    accent = Color(0xFFD62839),
    accentSoft = Color(0xFFEF4758),
    inkPrimary = Color(0xFFF1F4F9),
    inkSecondary = Color(0xFF9AA5B8),
    inkDim = Color(0xFF6B778D),
    greenReady = Color(0xFF34D399),
)

/**
 * Map an ImageTheme (Open Chat's shared theme system) onto the Open Search palette.
 * [isDefaultCrimson] keeps Open Search's signature crimson accent only if a resolved theme
 * somehow carries no accent colors; ImageThemes.current() already resolves "Phone default"
 * through phoneDefault(night), so Open Search matches Open Chat in light AND dark mode.
 */
internal fun openSearchPaletteFrom(theme: ImageTheme, isDefaultCrimson: Boolean): OpenSearchPalette {
    val bg = Color(theme.bg)
    val card = Color(theme.card)
    val cardElevated = if (theme.dark) lerp(card, Color.White, 0.06f) else lerp(card, Color.Black, 0.04f)
    val accent = if (isDefaultCrimson) Color(0xFFD62839) else Color(theme.a1)
    val accentSoft = if (isDefaultCrimson) Color(0xFFEF4758) else Color(theme.a2)
    val inkPrimary = Color(theme.text)
    val inkSecondary = Color(theme.text).copy(alpha = if (theme.dark) 0.72f else 0.70f)
    val inkDim = Color(theme.text).copy(alpha = if (theme.dark) 0.48f else 0.50f)
    val greenReady = if (theme.dark) Color(0xFF34D399) else Color(0xFF059669)
    return OpenSearchPalette(
        bg = bg,
        card = card,
        cardElevated = cardElevated,
        border = Color(theme.line),
        accent = accent,
        accentSoft = accentSoft,
        inkPrimary = inkPrimary,
        inkSecondary = inkSecondary,
        inkDim = inkDim,
        greenReady = greenReady,
    )
}

/** Apply the user's Open Search theme (Open Chat's picker) and return it for status/nav bar tinting. */
internal fun applyOpenSearchTheme(ctx: Context): ImageTheme {
    val theme = ImageThemes.current(ctx, ImageThemes.night(ctx), ImageThemes.KEY_SEARCH)
    openSearchPaletteState.value = openSearchPaletteFrom(theme, theme.a1 == 0)
    return theme
}

@Composable
internal fun TabPill(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) CrimsonAccent else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else InkSecondary,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun DownloadBanner(
    progress: OpenSearchCatalog.DownloadProgress,
    queuedCount: Int,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(CardElevated)
            .border(1.dp, CrimsonAccent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Downloading ${progress.title}",
                    color = InkPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val baseSub = if (progress.totalBytes > 0) {
                    "${OpenSearchCatalog.formatSize(progress.bytesDownloaded)} / ${OpenSearchCatalog.formatSize(progress.totalBytes)} (${(progress.fraction * 100).toInt()}%)"
                } else {
                    if (progress.bytesDownloaded > 0) OpenSearchCatalog.formatSize(progress.bytesDownloaded) else "Connecting…"
                }
                val sub = if (queuedCount > 0) "$baseSub · +$queuedCount queued" else baseSub
                Text(sub, color = InkSecondary, fontSize = 12.sp)
            }
            TextButton(onClick = onCancel) {
                Text("Cancel", color = CrimsonSoft, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(6.dp))
        if (progress.totalBytes > 0) {
            LinearProgressIndicator(
                progress = { progress.fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = CrimsonAccent,
                trackColor = BorderSubtle,
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = CrimsonAccent,
                trackColor = BorderSubtle,
            )
        }
    }
}

@Composable
internal fun FilterChipPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) CrimsonAccent else CardDark)
            .border(1.dp, if (selected) CrimsonAccent else BorderSubtle, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else InkSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
internal fun SearchHitCard(hit: ZimReader.SearchHit, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(CardDark)
            .border(1.dp, BorderSubtle, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = hit.moduleName,
                color = CrimsonSoft,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text("OFFLINE", color = GreenReady, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = hit.title,
            color = InkPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
