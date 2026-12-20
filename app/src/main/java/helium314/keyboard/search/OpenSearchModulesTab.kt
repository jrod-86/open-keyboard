// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ModulesTabContent(
    // R20-1: hoisted list state so the Activity can track Modules-tab scroll position
    // (full-screen scrolling collapses the top chrome like the Search tab does).
    listState: LazyListState = rememberLazyListState(),
    installedModules: List<OpenSearchCatalog.InstalledModule>,
    activeDownload: OpenSearchCatalog.DownloadProgress?,
    queuedPackIds: List<String>,
    onCancelActiveDownload: () -> Unit,
    onRemoveQueued: (String) -> Unit,
    onDeleteModule: (OpenSearchCatalog.InstalledModule) -> Unit,
    onImportLocalZim: () -> Unit,
    onDownloadFeatured: (OpenSearchCatalog.FeaturedPack) -> Unit,
    catalogQuery: String,
    onCatalogQueryChange: (String) -> Unit,
    catalogSearching: Boolean,
    catalogResults: List<OpenSearchCatalog.CatalogPack>,
    catalogError: String?,
    onSearchCatalog: () -> Unit,
    onDownloadCatalogPack: (OpenSearchCatalog.CatalogPack) -> Unit,
    brightKbFeed: BrightKbBridge.BrightKbFeed?,
    brightKbLoadingFeed: Boolean,
    brightKbFeedError: String?,
    onRefreshBrightKbFeed: () -> Unit,
    brightKbServerUrl: String,
    onBrightKbServerUrlChange: (String) -> Unit,
    brightKbStatus: String?,
    onSaveAndTestBrightKb: () -> Unit,
) {
    val installedNames = remember(installedModules) { installedModules.map { it.file.name.lowercase() }.toSet() }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Installed Offline Modules
        item(key = "sec_installed") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "INSTALLED OFFLINE (${installedModules.size})",
                    color = InkSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = onImportLocalZim) {
                    Text("+ Import .zim file", color = CrimsonSoft, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (installedModules.isEmpty()) {
            item(key = "none_installed") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(CardDark)
                        .border(1.dp, BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                ) {
                    Text(
                        "No offline packs downloaded yet. Pick one of the curated packs below or import any .zim file from your phone.",
                        color = InkSecondary,
                        fontSize = 13.sp,
                    )
                }
            }
        } else {
            items(installedModules, key = { "inst_${it.file.absolutePath}" }) { mod ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(CardDark)
                        .border(1.dp, GreenReady.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(mod.title, color = InkPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        val meta = buildString {
                            append(OpenSearchCatalog.formatCount(mod.articleCount)).append(" articles · ")
                            append(OpenSearchCatalog.formatSize(mod.sizeBytes))
                            if (mod.date.isNotBlank()) append(" · ").append(mod.date)
                        }
                        Text(meta, color = GreenReady, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        if (mod.description.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(mod.description, color = InkSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = { onDeleteModule(mod) }) {
                        Text("Remove", color = CrimsonSoft, fontSize = 13.sp)
                    }
                }
            }
        }

        // 2. Curated Featured Offline Packs
        item(key = "sec_featured") {
            Spacer(Modifier.height(4.dp))
            Text("FEATURED OFFLINE PACKS (FREE · OFFLINE)", color = InkSecondary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }

        items(OpenSearchCatalog.featuredPacks, key = { "feat_${it.id}" }) { pack ->
            val isInstalled = pack.localFileName.lowercase() in installedNames
            val isDownloading = activeDownload?.packId == pack.id
            val queuePos = queuedPackIds.indexOf(pack.id)
            val cardBorder = when {
                isDownloading -> CrimsonAccent.copy(alpha = 0.75f)
                queuePos >= 0 -> CrimsonSoft.copy(alpha = 0.45f)
                else -> BorderSubtle
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isDownloading) CardElevated else CardDark)
                    .border(1.dp, cardBorder, RoundedCornerShape(14.dp))
                    .padding(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(pack.category.uppercase(), color = CrimsonSoft, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text("${pack.sizeLabel} · ${pack.articleHint}", color = InkSecondary, fontSize = 12.sp)
                }
                Spacer(Modifier.height(4.dp))
                Text(pack.title, color = InkPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(pack.summary, color = InkSecondary, fontSize = 13.sp, lineHeight = 18.sp)
                Spacer(Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    when {
                        isInstalled -> {
                            Text("✓ Installed offline", color = GreenReady, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        isDownloading -> {
                            val pct = if ((activeDownload?.totalBytes ?: 0L) > 0L) {
                                "${((activeDownload?.fraction ?: 0f) * 100).toInt()}%"
                            } else "…"
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(CrimsonAccent.copy(alpha = 0.18f))
                                        .border(1.dp, CrimsonAccent.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(13.dp),
                                        color = CrimsonSoft,
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(Modifier.width(7.dp))
                                    Text("Downloading $pct", color = InkPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                }
                                TextButton(
                                    onClick = onCancelActiveDownload,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text("Cancel", color = CrimsonSoft, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        queuePos >= 0 -> {
                            OutlinedButton(
                                onClick = { onRemoveQueued(pack.id) },
                                border = androidx.compose.foundation.BorderStroke(1.dp, CrimsonSoft.copy(alpha = 0.6f)),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                            ) {
                                Text("Queued #${queuePos + 1} · Tap to cancel", color = CrimsonSoft, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        else -> {
                            Button(
                                onClick = { onDownloadFeatured(pack) },
                                colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Text("Download Pack", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        // 3. Live Search All Kiwix Libraries
        item(key = "sec_kiwix_search") {
            Spacer(Modifier.height(4.dp))
            Text("BROWSE ALL KIWIX LIBRARIES (ONLINE)", color = InkSecondary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = catalogQuery,
                    onValueChange = onCatalogQueryChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Search packs (gardening, herbal, bible, diy…)", color = InkDim, fontSize = 13.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = CardDark,
                        unfocusedContainerColor = CardDark,
                        focusedBorderColor = CrimsonAccent,
                        unfocusedBorderColor = BorderSubtle,
                        focusedTextColor = InkPrimary,
                        unfocusedTextColor = InkPrimary,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearchCatalog() }),
                )
                Button(
                    onClick = onSearchCatalog,
                    enabled = !catalogSearching && catalogQuery.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                ) {
                    Text(if (catalogSearching) "…" else "Find", fontWeight = FontWeight.SemiBold)
                }
            }
            catalogError?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, color = CrimsonSoft, fontSize = 12.sp)
            }
        }

        items(catalogResults, key = { "cat_${it.id}_${it.fileName}" }) { pack ->
            val isInstalled = pack.fileName.lowercase() in installedNames
            val isDownloading = activeDownload?.packId == pack.id
            val queuePos = queuedPackIds.indexOf(pack.id)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(CardElevated)
                    .border(1.dp, if (isDownloading) CrimsonAccent.copy(alpha = 0.75f) else BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(pack.title, color = InkPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    val meta = buildString {
                        append(OpenSearchCatalog.formatSize(pack.sizeBytes))
                        if (pack.articleCount > 0) append(" · ").append(OpenSearchCatalog.formatCount(pack.articleCount)).append(" articles")
                    }
                    Text(meta, color = CrimsonSoft, fontSize = 12.sp)
                    if (pack.summary.isNotBlank()) {
                        Text(pack.summary, color = InkSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.width(8.dp))
                when {
                    isInstalled -> {
                        Text("✓", color = GreenReady, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                    isDownloading -> {
                        val pct = if ((activeDownload?.totalBytes ?: 0L) > 0L) {
                            "${((activeDownload?.fraction ?: 0f) * 100).toInt()}%"
                        } else "…"
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(CrimsonAccent.copy(alpha = 0.2f))
                                .border(1.dp, CrimsonAccent.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                                .clickable { onCancelActiveDownload() }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(Modifier.size(12.dp), color = CrimsonSoft, strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(pct, color = InkPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    queuePos >= 0 -> {
                        OutlinedButton(
                            onClick = { onRemoveQueued(pack.id) },
                            border = androidx.compose.foundation.BorderStroke(1.dp, CrimsonSoft.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text("#${queuePos + 1}", color = CrimsonSoft, fontSize = 12.sp)
                        }
                    }
                    else -> {
                        Button(
                            onClick = { onDownloadCatalogPack(pack) },
                            colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("Get", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // 4. BrightKB Live Tracker + LAN/PC Bridge
        item(key = "sec_brightkb") {
            Spacer(Modifier.height(6.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(CardDark)
                    .border(1.dp, CrimsonAccent.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                    .padding(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("⚡ BrightKB Tracker & Bridge", color = InkPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    TextButton(onClick = onRefreshBrightKbFeed, enabled = !brightKbLoadingFeed) {
                        Text(if (brightKbLoadingFeed) "Checking…" else "Refresh", color = CrimsonSoft, fontSize = 12.sp)
                    }
                }
                Text(
                    "Tracks Mike Adams's live BrightKB releases (brightkb.com) and connects to a BrightKB server on your PC or Raspberry Pi over Wi-Fi so answers open straight into Open Read.",
                    color = InkSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                )
                Spacer(Modifier.height(10.dp))

                if (brightKbFeed != null) {
                    if (brightKbFeed.engineVersion.isNotBlank()) {
                        Text("Latest BrightKB engine: v${brightKbFeed.engineVersion}", color = GreenReady, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                    }
                    brightKbFeed.modules.forEach { m ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(CardElevated)
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(m.name, color = InkPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                val sub = listOfNotNull(
                                    m.version.takeIf { it.isNotBlank() }?.let { "v$it" },
                                    m.sizeLabel.takeIf { it.isNotBlank() },
                                ).joinToString(" · ")
                                if (sub.isNotBlank()) Text(sub, color = CrimsonSoft, fontSize = 11.5.sp)
                                if (m.description.isNotBlank()) {
                                    Text(m.description, color = InkSecondary, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                } else if (brightKbFeedError != null) {
                    Text(brightKbFeedError, color = InkDim, fontSize = 12.sp)
                }

                Spacer(Modifier.height(12.dp))
                Text("Optional BrightKB PC / Pi Server URL", color = InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = brightKbServerUrl,
                    onValueChange = onBrightKbServerUrlChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("http://192.168.1.50:27495", color = InkDim, fontSize = 13.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = BgDark,
                        unfocusedContainerColor = BgDark,
                        focusedBorderColor = CrimsonAccent,
                        unfocusedBorderColor = BorderSubtle,
                        focusedTextColor = InkPrimary,
                        unfocusedTextColor = InkPrimary,
                    ),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onSaveAndTestBrightKb,
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text("Save & Test", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    brightKbStatus?.let {
                        Text(it, color = InkSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}
