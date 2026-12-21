// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

internal val PACK_CATEGORY_ORDER = listOf("Health & Medical", "Food & Home", "Off-Grid & Outdoors", "Vehicles & Tech", "General Reference")

// R18-1: mutually exclusive Smart / All / Custom pack-filter selection state.
internal enum class PackFilterSelection { SMART, ALL, CUSTOM }

internal fun resolvePackFilterSelection(useSmartRouting: Boolean, selectedPaths: Set<String>): PackFilterSelection =
    when {
        useSmartRouting -> PackFilterSelection.SMART
        selectedPaths.isEmpty() -> PackFilterSelection.ALL
        else -> PackFilterSelection.CUSTOM
    }

internal fun formatSmartRoutedSummary(routedNames: List<String>, totalInstalled: Int): String {
    if (routedNames.isEmpty()) return "\uD83C\uDFAF Smart"
    if (routedNames.size >= totalInstalled) return "\uD83C\uDFAF Smart: All ${totalInstalled} packs"
    if (routedNames.size <= 2) return "\uD83C\uDFAF Smart: ${routedNames.joinToString(", ")}"
    return "\uD83C\uDFAF Smart: ${routedNames.take(2).joinToString(", ")} +${routedNames.size - 2} more"
}

internal fun packCategoryFor(fileName: String, title: String): String {
    val hay = (fileName + " " + title).lowercase()
    return when {
        listOf("wikimed", "military_medicine", "wikivet", "medical", "medicine", "health", "veterinary", "first aid").any { hay.contains(it) } -> "Health & Medical"
        listOf("cooking", "home_improvement", "woodworking", "food", "recipes", "cook").any { hay.contains(it) } -> "Food & Home"
        listOf("appropedia", "outdoors", "cd3wd", "gardening", "sustainable", "off-grid", "offgrid").any { hay.contains(it) } -> "Off-Grid & Outdoors"
        listOf("mechanics", "chemistry", "vehicles", "tech", "electronics").any { hay.contains(it) } -> "Vehicles & Tech"
        else -> "General Reference"
    }
}

/**
 * R19-1 pure helper for AI answer read-aloud line centring.
 * Given the viewport height (px) and the top/bottom (px) of a text line inside a LazyList item,
 * returns the scrollOffset for LazyListState.animateScrollToItem(index, scrollOffset) that puts
 * the centre of the line dead-centre in the viewport. In Compose a POSITIVE scrollOffset scrolls
 * the item UP past the top edge and a NEGATIVE one pushes it DOWN, so the offset needed is
 * lineCenterY - viewportHeightPx / 2f.
 */
internal fun computeAiLineCenterOffset(viewportHeightPx: Int, lineTopPx: Float, lineBottomPx: Float): Int {
    val lineCenterY = (lineTopPx + lineBottomPx) / 2f
    return (lineCenterY - viewportHeightPx / 2f).toInt()
}

/**
 * R21-2: same centring as [computeAiLineCenterOffset], but the spoken line lives inside a
 * paragraph whose top sits [paragraphTopInCardPx] below the card root. Shifting both line
 * coordinates by the paragraph offset makes paragraph 2+ scroll DOWN to its own position
 * instead of snapping back to paragraph 1.
 */
internal fun computeAiParagraphLineCenterOffset(
    viewportHeightPx: Int,
    paragraphTopInCardPx: Float,
    lineTopPx: Float,
    lineBottomPx: Float,
): Int = computeAiLineCenterOffset(
    viewportHeightPx = viewportHeightPx,
    lineTopPx = paragraphTopInCardPx + lineTopPx,
    lineBottomPx = paragraphTopInCardPx + lineBottomPx,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchTabContent(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    aiMode: OpenSearchAi.AiMode,
    quickReady: Boolean,
    betterReady: Boolean,
    onSelectAiMode: (OpenSearchAi.AiMode) -> Unit,
    aiRunning: Boolean,
    aiStage: String,
    aiStreamText: String,
    aiTopics: List<String>,
    aiResult: OpenSearchAi.AiAnswerResult?,
    aiError: String?,
    onAskLocalAi: () -> Unit,
    onStopLocalAi: () -> Unit,
    onDownloadAiModel: (OpenSearchAi.AiMode) -> Unit,
    onSendAiToOpenRead: (String, String) -> Unit,
    onCopyAiAnswer: (String, String) -> Unit,
    installedModules: List<OpenSearchCatalog.InstalledModule>,
    loadingModules: Boolean,
    listState: LazyListState,
    useSmartRouting: Boolean,
    selectedModulePaths: Set<String>,
    onSelectSmartRouting: () -> Unit,
    onSelectAllModules: () -> Unit,
    onToggleModulePath: (String) -> Unit,
    smartRoutedTitles: List<String>,
    searching: Boolean,
    loadingArticle: Boolean,
    searchHits: List<ZimReader.SearchHit>,
    starterTopics: List<OpenSearchRouter.StarterTopic>,
    onPickStarter: (OpenSearchRouter.StarterTopic) -> Unit,
    recentQueries: List<String>,
    brightKbServerUrl: String,
    brightKbAsking: Boolean,
    brightKbAnswer: BrightKbBridge.BrightKbAnswer?,
    brightKbAskError: String?,
    onAskBrightKb: () -> Unit,
    onSendBrightKbToOpenRead: (BrightKbBridge.BrightKbAnswer) -> Unit,
    onCopyBrightKb: (BrightKbBridge.BrightKbAnswer) -> Unit,
    onOpenHit: (ZimReader.SearchHit) -> Unit,
    onGoToModules: () -> Unit,
    onQuickDownloadFeatured: (OpenSearchCatalog.FeaturedPack) -> Unit,
    onRemoveRecentQueries: (Set<String>) -> Unit = {},
    browseLetter: Char? = null,
    browseHits: List<ZimReader.SearchHit> = emptyList(),
    browseLoading: Boolean = false,
    onSelectLetter: (Char?) -> Unit = {},
    onLoadMoreBrowse: () -> Unit = {},
) {
    var recentExpanded by rememberSaveable { mutableStateOf(true) }
    var selectingRecent by remember { mutableStateOf(false) }
    var selectedRecent by remember { mutableStateOf(setOf<String>()) }
    val topHits = searchHits.filter { it.score >= 450 }.ifEmpty { searchHits.take(6) }
    val moreHits = searchHits.drop(topHits.size)
    var moreExpanded by remember(topHits.size >= 3) { mutableStateOf(topHits.size < 3) }

    val scope = rememberCoroutineScope()
    var packDialogOpen by remember { mutableStateOf(false) }
    val headerItemCount = 3 + (if (installedModules.size > 1) 1 else 0) + (if (useSmartRouting && smartRoutedTitles.isNotEmpty()) 1 else 0)
    val onScrollToAiCard: () -> Unit = { scope.launch { listState.animateScrollToItem(headerItemCount) } }
    val ctx = LocalContext.current
    // R21-2: use the ACTUAL measured LazyColumn height for centring; fall back to screen
    // height only until the first layout pass reports a real size.
    val fallbackViewportPx = with(LocalDensity.current) { LocalConfiguration.current.screenHeightDp.dp.roundToPx() }
    var measuredViewportHeightPx by remember { mutableStateOf(0) }
    val viewportHeightPx = if (measuredViewportHeightPx > 0) measuredViewportHeightPx else fallbackViewportPx

    // R21-2: hoist the read-aloud player up here so SearchTabContent owns its lifecycle;
    // the floating Stop pill stops it, it is stopped whenever the answer body changes,
    // and released when this tab leaves composition.
    val aiPlayer = remember { SearchReadAloudPlayer(ctx) }
    val aiIsSpeaking by aiPlayer.isSpeaking.collectAsState()
    val aiIsPaused by aiPlayer.isPaused.collectAsState()
    val activeAiBody = aiStreamText.ifBlank { aiResult?.answerText.orEmpty() }
    DisposableEffect(activeAiBody) {
        onDispose { aiPlayer.stop() }
    }
    DisposableEffect(Unit) {
        onDispose { aiPlayer.release() }
    }

    // R19-1/R21-2: smoothly centre the active spoken line of the AI answer card in the
    // measured viewport, accounting for the paragraph offset inside the card so paragraph
    // 2+ tracking scrolls DOWN instead of snapping back to paragraph 1.
    val onCenterActiveLine: (Float, Float, Float) -> Unit = { paraTopInCardPx, lineTop, lineBottom ->
        scope.launch {
            listState.animateScrollToItem(headerItemCount, computeAiParagraphLineCenterOffset(viewportHeightPx, paraTopInCardPx, lineTop, lineBottom))
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (loadingArticle) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(3.dp),
                color = CrimsonAccent,
                trackColor = BorderSubtle,
            )
            Spacer(Modifier.height(6.dp))
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().onSizeChanged { measuredViewportHeightPx = it.height },
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "search_bar") {
                // Search Input Bar + explicit Ask / Search action (uses LazyColumn horizontal contentPadding)
                Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        text = if (installedModules.isEmpty()) "Download a pack below, then search…"
                        else if (aiMode == OpenSearchAi.AiMode.INSTANT) "Search offline (e.g. find water in desert…)"
                        else "Ask anything offline (${aiMode.chipLabel})…",
                        color = InkDim,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = CardDark,
                    unfocusedContainerColor = CardDark,
                    focusedBorderColor = CrimsonAccent,
                    unfocusedBorderColor = BorderSubtle,
                    focusedTextColor = InkPrimary,
                    unfocusedTextColor = InkPrimary,
                    cursorColor = CrimsonSoft,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() }),
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        Text(
                            text = "✕",
                            color = InkSecondary,
                            fontSize = 16.sp,
                            modifier = Modifier
                                .clickable { onQueryChange("") }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                },
            )
            if (aiMode != OpenSearchAi.AiMode.INSTANT && query.trim().length >= 2) {
                Button(
                    onClick = { if (aiRunning) onStopLocalAi() else onAskLocalAi() },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (aiRunning) CardElevated else CrimsonAccent,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 15.dp),
                ) {
                    Text(
                        text = if (aiRunning) "Stop" else "✨ Ask",
                        color = Color.White,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
            }

            item(key = "mode_selector") {
                // 3-Way Local Search Mode Selector: Instant | Quick 1.5B | Better 4B
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OpenSearchAi.AiMode.entries.forEach { mode ->
                        val selected = aiMode == mode
                        val ready = when (mode) {
                            OpenSearchAi.AiMode.INSTANT -> true
                            OpenSearchAi.AiMode.QUICK -> quickReady
                            OpenSearchAi.AiMode.BETTER -> betterReady
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(11.dp))
                                .background(if (selected) CrimsonAccent.copy(alpha = 0.22f) else CardDark)
                                .border(
                                    width = 1.dp,
                                    color = if (selected) CrimsonAccent else BorderSubtle,
                                    shape = RoundedCornerShape(11.dp),
                                )
                                .clickable { onSelectAiMode(mode) }
                                .padding(horizontal = 6.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (mode != OpenSearchAi.AiMode.INSTANT) {
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (ready) GreenReady else InkDim),
                                )
                                Spacer(Modifier.width(5.dp))
                            }
                            Text(
                                text = mode.chipLabel,
                                color = if (selected) InkPrimary else InkSecondary,
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            item(key = "mode_explainer") {
                // Battery usage + plain-English explainer for the selected search mode
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(CardDark)
                        .border(1.dp, BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "${aiMode.fullLabel} · ${aiMode.batteryLabel}",
                            color = if (aiMode == OpenSearchAi.AiMode.INSTANT) GreenReady else CrimsonSoft,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = aiMode.modeDescription,
                            color = InkSecondary,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
            if (installedModules.size > 1) {
                // Categorized pack filter dropdown — replaces the sideways 15-pack chip scroll
                item(key = "pack_dropdown") {
                    val dropdownLabel = when {
                        useSmartRouting -> "🎯 Packs: Smart (Auto) ▾"
                        selectedModulePaths.isEmpty() -> "📚 Packs: All (${installedModules.size}) ▾"
                        selectedModulePaths.size == 1 -> "📚 Pack: ${installedModules.firstOrNull { it.file.absolutePath in selectedModulePaths }?.title ?: "1 selected"} ▾"
                        else -> "📚 Packs: ${selectedModulePaths.size} selected ▾"
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(CardDark)
                            .border(1.dp, BorderSubtle, RoundedCornerShape(10.dp))
                            .clickable { packDialogOpen = true }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Text(
                            text = dropdownLabel,
                            color = InkPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (useSmartRouting && smartRoutedTitles.isNotEmpty()) {
                // Compact one-line smart-routing badge
                item(key = "smart_badge") {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(BgDark)
                            .border(1.dp, BorderSubtle, RoundedCornerShape(50))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Text(
                            formatSmartRoutedSummary(smartRoutedTitles, installedModules.size),
                            color = InkDim,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            // Local Qwen AI Smart Search card (when Quick 1.5B or Better 4B is selected)
            if (aiMode != OpenSearchAi.AiMode.INSTANT) {
                val selectedReady = if (aiMode == OpenSearchAi.AiMode.QUICK) quickReady else betterReady
                if (!selectedReady) {
                    item(key = "ai_download_prompt") {
                        val model = OpenSearchAi.modelFor(aiMode)!!
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(CardElevated)
                                .border(1.dp, CrimsonAccent.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                                .padding(14.dp),
                        ) {
                            Text("${aiMode.fullLabel} isn't downloaded yet", color = InkPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Download once (${model.sizeText}, shared with Open Chat & Writing help) to get offline AI answers grounded in your downloaded libraries.",
                                color = InkSecondary,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                            )
                            Spacer(Modifier.height(10.dp))
                            Button(
                                onClick = { onDownloadAiModel(aiMode) },
                                colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Text("Download ${model.label} (${model.sizeText})", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                } else if (aiRunning || aiStreamText.isNotBlank() || aiError != null || query.trim().length >= 2) {
                    item(key = "local_ai_card") {
                        AiOfflineAnswerCard(
                            query = query.trim(),
                            aiMode = aiMode,
                            running = aiRunning,
                            stage = aiStage,
                            streamText = aiStreamText,
                            topics = aiTopics,
                            result = aiResult,
                            error = aiError,
                            player = aiPlayer,
                            onAsk = onAskLocalAi,
                            onStop = onStopLocalAi,
                            onOpenSource = onOpenHit,
                            onSendToOpenRead = onSendAiToOpenRead,
                            onCopy = onCopyAiAnswer,
                            onScrollToAiCard = onScrollToAiCard,
                            onCenterActiveLine = onCenterActiveLine,
                        )
                    }
                }
            }

            // Optional BrightKB LAN query trigger / answer card
            if (brightKbServerUrl.isNotBlank() && query.trim().length >= 2) {
                item(key = "brightkb_box") {
                    BrightKbQueryCard(
                        query = query.trim(),
                        asking = brightKbAsking,
                        answer = brightKbAnswer,
                        error = brightKbAskError,
                        onAsk = onAskBrightKb,
                        onSendToOpenRead = onSendBrightKbToOpenRead,
                        onCopy = onCopyBrightKb,
                    )
                }
            }

            // Empty-state onboarding when no .zim packs are installed yet
            if (!loadingModules && installedModules.isEmpty()) {
                item(key = "empty_onboarding") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(CardDark)
                            .border(1.dp, BorderSubtle, RoundedCornerShape(18.dp))
                            .padding(18.dp),
                    ) {
                        Text(
                            "Your Offline Search Engine",
                            color = InkPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Download compressed knowledge packs once and search hundreds of thousands of articles completely offline — then send any article straight to Open Read to listen with Supertonic 3.",
                            color = InkSecondary,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "Quick-start packs:",
                            color = InkPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(8.dp))
                        OpenSearchCatalog.featuredPacks.take(3).forEach { pack ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 5.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(CardElevated)
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(pack.title, color = InkPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text("${pack.category} · ${pack.sizeLabel} · ${pack.articleHint}", color = InkSecondary, fontSize = 12.sp)
                                }
                                Spacer(Modifier.width(8.dp))
                                Button(
                                    onClick = { onQuickDownloadFeatured(pack) },
                                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text("Get", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onGoToModules,
                            modifier = Modifier.fillMaxWidth(),
                            border = androidx.compose.foundation.BorderStroke(1.dp, BorderSubtle),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("Browse All Packs, Local Import & BrightKB →", color = InkPrimary, fontSize = 13.sp)
                        }
                    }
                }
            } else if (query.isBlank()) {
                // Recent searches
                if (recentQueries.isNotEmpty()) {
                    item(key = "recent_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Recent searches (${recentQueries.size}) ${if (recentExpanded) "▾" else "▴"}",
                                color = InkSecondary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { recentExpanded = !recentExpanded }
                                    .padding(vertical = 4.dp),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (!selectingRecent) {
                                    Text(
                                        text = "Clear",
                                        color = CrimsonSoft,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                recentExpanded = true
                                                selectingRecent = true
                                                selectedRecent = recentQueries.toSet()
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                } else {
                                    Text(
                                        text = if (selectedRecent.size == recentQueries.size) "None" else "All",
                                        color = InkSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                selectedRecent = if (selectedRecent.size == recentQueries.size) {
                                                    emptySet()
                                                } else {
                                                    recentQueries.toSet()
                                                }
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                    Text(
                                        text = "Delete (${selectedRecent.size})",
                                        color = if (selectedRecent.isNotEmpty()) CrimsonSoft else InkDim,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .then(
                                                if (selectedRecent.isNotEmpty()) {
                                                    Modifier.clickable {
                                                        onRemoveRecentQueries(selectedRecent)
                                                        selectedRecent = emptySet()
                                                        selectingRecent = false
                                                    }
                                                } else {
                                                    Modifier
                                                }
                                            )
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                    Text(
                                        text = "Cancel",
                                        color = InkSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                selectingRecent = false
                                                selectedRecent = emptySet()
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                        if (recentExpanded) {
                            Spacer(Modifier.height(6.dp))
                            if (!selectingRecent) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    recentQueries.forEach { rq ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(50))
                                                .background(CardDark)
                                                .border(1.dp, BorderSubtle, RoundedCornerShape(50))
                                                .clickable { onQueryChange(rq) }
                                                .padding(horizontal = 12.dp, vertical = 7.dp),
                                        ) {
                                            Text(rq, color = InkPrimary, fontSize = 13.sp)
                                        }
                                    }
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    recentQueries.forEach { rq ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable {
                                                    selectedRecent = if (rq in selectedRecent) {
                                                        selectedRecent - rq
                                                    } else {
                                                        selectedRecent + rq
                                                    }
                                                }
                                                .padding(vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Checkbox(
                                                checked = rq in selectedRecent,
                                                onCheckedChange = { checked ->
                                                    selectedRecent = if (checked) {
                                                        selectedRecent + rq
                                                    } else {
                                                        selectedRecent - rq
                                                    }
                                                },
                                            )
                                            Text(rq, color = InkPrimary, fontSize = 13.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Real A-Z / Random browse of the installed offline packs (empty-query state)
                if (starterTopics.isNotEmpty()) {
                    item(key = "starter_chips") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            starterTopics.forEach { starter ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(CardDark)
                                        .border(1.dp, BorderSubtle, RoundedCornerShape(50))
                                        .clickable { onPickStarter(starter) }
                                        .padding(horizontal = 11.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        starter.label,
                                        color = InkPrimary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
                item(key = "explore_header") {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Explore your offline library",
                        color = InkSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                item(key = "az_bar") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val randomSelected = browseLetter == null
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (randomSelected) CrimsonAccent else CardDark)
                                .border(1.dp, BorderSubtle, RoundedCornerShape(50))
                                .clickable { onSelectLetter(null) }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        ) {
                            Text(
                                "🎲 Random",
                                color = if (randomSelected) Color.White else InkPrimary,
                                fontSize = 12.sp,
                                maxLines = 1
                            )
                        }
                        ('A'..'Z').forEach { ch ->
                            val letterSelected = browseLetter != null && browseLetter.equals(ch, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(if (letterSelected) CrimsonAccent else CardDark)
                                    .border(1.dp, BorderSubtle, RoundedCornerShape(50))
                                    .clickable { onSelectLetter(ch) }
                                    .padding(horizontal = 9.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    ch.toString(),
                                    color = if (letterSelected) Color.White else InkPrimary,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
                if (browseLoading && browseHits.isEmpty()) {
                    item {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = CrimsonAccent
                        )
                    }
                }
                items(browseHits, key = { "browse_${it.moduleFile.name}_${it.entryIndex}" }) { hit ->
                    SearchHitCard(hit = hit, onClick = { onOpenHit(hit) })
                }
                if (browseHits.isNotEmpty()) {
                    item(key = "browse_load_more") {
                        OutlinedButton(
                            onClick = onLoadMoreBrowse,
                            modifier = Modifier.fillMaxWidth(),
                            border = androidx.compose.foundation.BorderStroke(1.dp, BorderSubtle),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(
                                if (browseLoading) "Loading…" else "Load more →",
                                color = InkPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            } else {
                // Active search results
                if (searching) {
                    item(key = "searching_row") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 18.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = CrimsonAccent, strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("Searching offline modules…", color = InkSecondary, fontSize = 14.sp)
                        }
                    }
                } else if (searchHits.isEmpty()) {
                    item(key = "no_hits") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(CardDark)
                                .border(1.dp, BorderSubtle, RoundedCornerShape(14.dp))
                                .padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("No offline article titles matched \"${query.trim()}\"", color = InkPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Try a shorter topic keyword (e.g. \"Magnesium\", \"Turmeric\", \"CPR\", \"Solar\") or add more packs in the Modules tab.",
                                color = InkSecondary,
                                fontSize = 13.sp,
                            )
                        }
                    }
                } else {
                    item(key = "hit_count") {
                        Text(
                            "${searchHits.size} offline result${if (searchHits.size == 1) "" else "s"}",
                            color = InkSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    item(key = "top_matches_header") {
                        Text(
                            "Top matches (${topHits.size})",
                            color = InkSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    items(topHits, key = { "hit_${it.moduleFile.name}_${it.entryIndex}" }) { hit ->
                        SearchHitCard(hit = hit, onClick = { onOpenHit(hit) })
                    }
                    if (moreHits.isNotEmpty()) {
                        item(key = "more_matches_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(CardDark)
                                    .clickable { moreExpanded = !moreExpanded }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    "More keyword matches (${moreHits.size}) " + if (moreExpanded) "▴" else "▾",
                                    color = InkSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                        if (moreExpanded) {
                            items(moreHits, key = { "hit_${it.moduleFile.name}_${it.entryIndex}" }) { hit ->
                                SearchHitCard(hit = hit, onClick = { onOpenHit(hit) })
                            }
                        }
                    }
                }
            }
        }

        androidx.compose.animation.AnimatedVisibility(
            visible = aiIsSpeaking,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 10.dp, end = 12.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (aiIsPaused) Color(0xFF4285F4) else CrimsonAccent)
                    .border(1.dp, BorderSubtle, RoundedCornerShape(50))
                    .clickable(onClickLabel = if (aiIsPaused) "Resume reading aloud" else "Pause reading aloud") { aiPlayer.togglePause() }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (aiIsPaused) "▶ Play" else "⏸ Pause",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
            }
        }
        }
        if (packDialogOpen) {
            AlertDialog(
                onDismissRequest = { packDialogOpen = false },
                confirmButton = {
                    TextButton(onClick = { packDialogOpen = false }) {
                        Text("Done", color = CrimsonAccent, fontWeight = FontWeight.SemiBold)
                    }
                },
                containerColor = CardElevated,
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val packSel = resolvePackFilterSelection(useSmartRouting, selectedModulePaths)
                            if (packSel == PackFilterSelection.SMART) {
                                Button(
                                    onClick = { onSelectSmartRouting() },
                                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                                    shape = RoundedCornerShape(14.dp),
                                ) {
                                    Text("🎯 Smart (Auto)", color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onSelectSmartRouting() },
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = CardDark,
                                        contentColor = InkSecondary,
                                    ),
                                    border = BorderStroke(1.dp, BorderSubtle),
                                    shape = RoundedCornerShape(14.dp),
                                ) {
                                    Text("🎯 Smart (Auto)", color = InkSecondary)
                                }
                            }
                            if (packSel == PackFilterSelection.ALL) {
                                Button(
                                    onClick = { onSelectAllModules() },
                                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                                    shape = RoundedCornerShape(14.dp),
                                ) {
                                    Text("All (${installedModules.size})", color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onSelectAllModules() },
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = CardDark,
                                        contentColor = InkSecondary,
                                    ),
                                    border = BorderStroke(1.dp, BorderSubtle),
                                    shape = RoundedCornerShape(14.dp),
                                ) {
                                    Text("All (${installedModules.size})", color = InkSecondary)
                                }
                            }
                        }
                        PACK_CATEGORY_ORDER.forEach { category ->
                            val packsInCategory = installedModules.filter { packCategoryFor(it.file.name, it.title) == category }
                            if (packsInCategory.isEmpty()) return@forEach
                            Text(category, color = InkSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                            packsInCategory.forEach { mod ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = mod.file.absolutePath in selectedModulePaths,
                                        onCheckedChange = { onToggleModulePath(mod.file.absolutePath) }
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Column {
                                        Text(mod.title, color = InkPrimary, fontSize = 13.sp)
                                        Text("${mod.articleCount} articles", color = InkDim, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiOfflineAnswerCard(
    query: String,
    aiMode: OpenSearchAi.AiMode,
    running: Boolean,
    stage: String,
    streamText: String,
    topics: List<String>,
    result: OpenSearchAi.AiAnswerResult?,
    error: String?,
    player: SearchReadAloudPlayer,
    onAsk: () -> Unit,
    onStop: () -> Unit,
    onOpenSource: (ZimReader.SearchHit) -> Unit,
    onSendToOpenRead: (String, String) -> Unit,
    onCopy: (String, String) -> Unit,
    onScrollToAiCard: () -> Unit,
    onCenterActiveLine: (Float, Float, Float) -> Unit,
) {
    val activeBody = streamText.ifBlank { result?.answerText.orEmpty() }
    val activeSources = result?.sources.orEmpty()
    val matchesCurrentQuery = result != null && result.query.equals(query, ignoreCase = true) && result.mode == aiMode

    // R21-2: track the card root so each paragraph can record its Y offset inside the card.
    var cardCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardElevated)
            .border(1.dp, CrimsonAccent.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
            .padding(14.dp)
            .onGloballyPositioned { cardCoords = it },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "${aiMode.fullLabel} · Offline AI",
                    color = CrimsonSoft,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
                if (running && stage.isNotBlank()) {
                    Text(stage, color = InkSecondary, fontSize = 11.5.sp)
                }
            }
            if (running) {
                TextButton(onClick = onStop, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                    Text("Stop", color = CrimsonSoft, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
            } else if (!matchesCurrentQuery && query.length >= 2) {
                Button(
                    onClick = onAsk,
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("✨ Generate Answer", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (running) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = CrimsonAccent,
                trackColor = BorderSubtle,
            )
        }

        if (topics.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                topics.forEach { t ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(BgDark)
                            .border(1.dp, BorderSubtle, RoundedCornerShape(50))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Text(t, color = InkSecondary, fontSize = 11.sp)
                    }
                }
            }
        }

        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = CrimsonSoft, fontSize = 12.5.sp)
        }

        if (activeBody.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            val ctx = LocalContext.current
            val cleanSpeechBody = remember(activeBody) { OpenSearchAi.stripMarkdownForSpeech(activeBody) }
            // R21-2: pair each raw paragraph with its speech-cleaned text so display formatting
            // and speech indices stay 1-to-1 aligned (tap-to-jump + paragraph 2+ tracking).
            val paragraphPairs = remember(activeBody) {
                activeBody.replace("\r\n", "\n").replace('\r', '\n')
                    .split(Regex("\n+"))
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .mapNotNull { raw ->
                        val speech = OpenSearchAi.stripMarkdownForSpeech(raw).trim()
                        if (speech.isEmpty()) null else raw to speech
                    }
            }
            val speechParagraphs = remember(paragraphPairs) { paragraphPairs.map { it.second } }
            val isSpeaking by player.isSpeaking.collectAsState()
            val activePara by player.activeParagraphIndex.collectAsState()
            val activeWord by player.activeWordIndex.collectAsState()
            val lastCenteredLine = remember(activeBody) { mutableStateOf<Pair<Int, Int>?>(null) }
            val paraTopInCardPx = remember(activeBody) { mutableStateMapOf<Int, Float>() }
            fun startReadingFrom(startIndex: Int) {
                lastCenteredLine.value = null
                player.start(speechParagraphs, startIndex) {
                    Toast.makeText(ctx, "Download a Supertonic 3 or Kokoro voice in 🔊 settings first", Toast.LENGTH_LONG).show()
                }
            }

            // R21-2: action bar lives at the TOP of the answer section (consistent with ArticleReaderView).
            if (!running) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            if (isSpeaking) {
                                player.stop()
                            } else {
                                onScrollToAiCard()
                                startReadingFrom(0)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = if (isSpeaking) CardDark else CrimsonAccent),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(if (isSpeaking) "⏹ Stop" else "🔊 Read Aloud", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = { onSendToOpenRead(result?.query ?: query, cleanSpeechBody) },
                        border = androidx.compose.foundation.BorderStroke(1.dp, CrimsonAccent.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text("📖 Open Read", color = InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = { onCopy(result?.query ?: query, cleanSpeechBody) },
                        border = androidx.compose.foundation.BorderStroke(1.dp, BorderSubtle),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text("Copy", color = InkPrimary, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            if (running || paragraphPairs.isEmpty()) {
                // Live streaming (or nothing splittable): keep the single formatted block.
                val accentColor = CrimsonSoft
                val formattedAnswer = remember(activeBody, accentColor) {
                    formatAiAnswerAnnotatedString(activeBody, accentColor)
                }
                Text(
                    text = formattedAnswer,
                    color = InkPrimary,
                    fontSize = 14.5.sp,
                    lineHeight = 22.sp,
                )
            } else {
                val hlMode = OpenSearchSpeaker.getHighlightMode(ctx)
                val paraBg = CrimsonAccent.copy(alpha = 0.14f)
                val wordBg = CrimsonAccent.copy(alpha = 0.36f)
                val keepCentered = OpenSearchSpeaker.isKeepCentered(ctx)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    paragraphPairs.forEachIndexed { pIdx, (rawPara, speechPara) ->
                        val wordStartOffset = if (keepCentered && isSpeaking && pIdx == activePara && activeWord >= 0) {
                            Regex("\\S+").findAll(speechPara).toList().getOrNull(activeWord)?.range?.first ?: -1
                        } else {
                            -1
                        }
                        Text(
                            text = if (isSpeaking) {
                                buildHighlightedParagraph(
                                    text = speechPara,
                                    isActiveParagraph = pIdx == activePara,
                                    activeWordIndex = if (pIdx == activePara) activeWord else -1,
                                    mode = hlMode,
                                    highlightBg = paraBg,
                                    wordBg = wordBg,
                                )
                            } else {
                                formatAiAnswerAnnotatedString(rawPara, CrimsonSoft)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { coords ->
                                    val root = cardCoords
                                    if (root != null && root.isAttached && coords.isAttached) {
                                        paraTopInCardPx[pIdx] = root.localPositionOf(coords, Offset.Zero).y
                                    }
                                }
                                .clickable(onClickLabel = "Read from this paragraph") { startReadingFrom(pIdx) },
                            color = InkPrimary,
                            fontSize = 14.5.sp,
                            lineHeight = 22.sp,
                            onTextLayout = { layout ->
                                if (isSpeaking && keepCentered && wordStartOffset >= 0) {
                                    val line = layout.getLineForOffset(wordStartOffset)
                                    val key = pIdx to line
                                    if (lastCenteredLine.value != key) {
                                        lastCenteredLine.value = key
                                        val paraY = paraTopInCardPx[pIdx] ?: 0f
                                        onCenterActiveLine(paraY, layout.getLineTop(line), layout.getLineBottom(line))
                                    }
                                }
                            },
                        )
                    }
                }
            }

            if (activeSources.isNotEmpty() && !running) {
                Spacer(Modifier.height(10.dp))
                Text("Sources from your offline libraries:", color = InkSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    activeSources.forEachIndexed { idx, src ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(CardDark)
                                .border(1.dp, GreenReady.copy(alpha = 0.45f), RoundedCornerShape(50))
                                .clickable { onOpenSource(src) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "[${idx + 1}] ${src.title}",
                                color = InkPrimary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

        }
    }
}

@Composable
private fun BrightKbQueryCard(
    query: String,
    asking: Boolean,
    answer: BrightKbBridge.BrightKbAnswer?,
    error: String?,
    onAsk: () -> Unit,
    onSendToOpenRead: (BrightKbBridge.BrightKbAnswer) -> Unit,
    onCopy: (BrightKbBridge.BrightKbAnswer) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardElevated)
            .border(1.dp, CrimsonAccent.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("⚡ BrightKB Bridge", color = CrimsonSoft, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Button(
                onClick = onAsk,
                enabled = !asking,
                colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(if (asking) "Searching…" else "Ask BrightKB", fontSize = 12.sp)
            }
        }
        if (asking) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = CrimsonAccent, trackColor = BorderSubtle)
        }
        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = CrimsonSoft, fontSize = 12.sp)
        }
        if (answer != null && answer.query.equals(query, ignoreCase = true)) {
            Spacer(Modifier.height(10.dp))
            Text(answer.answerText, color = InkPrimary, fontSize = 14.sp, lineHeight = 21.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onSendToOpenRead(answer) },
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text("📖 Send to Open Read", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { onCopy(answer) },
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderSubtle),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text("Copy", color = InkPrimary, fontSize = 13.sp)
                }
            }
        }
    }
}

private val HEADING_REGEX = Regex("^\\s*#{1,6}\\s+(.*)$")
private val BULLET_REGEX = Regex("^(\\s*)[-*]\\s+(.*)$")
private val INLINE_TOKEN_REGEX = Regex("\\*\\*(.+?)\\*\\*|\\[(\\d{1,2})\\]|`([^`]+)`")

/**
 * R14-1: Renders AI answers cleanly on screen without raw markdown clutter:
 * - `### Heading` -> bold heading text
 * - `- item` / `* item` -> tidy `• item` bullets
 * - `**bold**` -> real Bold span (handles partial unclosed `**` while streaming)
 * - `[1]`..`[9]` -> accent-highlighted citation markers matching the source chips below
 */
internal fun formatAiAnswerAnnotatedString(raw: String, accentColor: Color): AnnotatedString {
    val normalized = raw.replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
    val lines = normalized.lines()
    return buildAnnotatedString {
        lines.forEachIndexed { idx, rawLine ->
            if (idx > 0) append('\n')
            val headingMatch = HEADING_REGEX.matchEntire(rawLine)
            if (headingMatch != null) {
                val headingText = headingMatch.groupValues[1].replace("**", "").trim()
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    append(headingText)
                }
                return@forEachIndexed
            }
            val bulletMatch = BULLET_REGEX.matchEntire(rawLine)
            val lineText = if (bulletMatch != null) {
                val indent = if (bulletMatch.groupValues[1].length >= 2) "  " else ""
                append("$indent• ")
                bulletMatch.groupValues[2]
            } else {
                rawLine
            }
            var cursor = 0
            for (m in INLINE_TOKEN_REGEX.findAll(lineText)) {
                if (m.range.first > cursor) {
                    append(lineText.substring(cursor, m.range.first).replace("**", ""))
                }
                when {
                    m.groups[1] != null -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(m.groupValues[1])
                    }
                    m.groups[2] != null -> withStyle(SpanStyle(color = accentColor, fontWeight = FontWeight.SemiBold)) {
                        append("[${m.groupValues[2]}]")
                    }
                    m.groups[3] != null -> withStyle(SpanStyle(fontWeight = FontWeight.Medium)) {
                        append(m.groupValues[3])
                    }
                }
                cursor = m.range.last + 1
            }
            if (cursor < lineText.length) {
                append(lineText.substring(cursor).replace("**", ""))
            }
        }
    }
}
