// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import helium314.keyboard.latin.WriterClient
import helium314.keyboard.latin.WritingTools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Build the offline translation prompt. Input is capped at 3,600 characters so the
 * request stays within the offline model's context budget. Qwen3 4B (Better) is asked to
 * skip its reasoning block with the " /no_think" suffix so tokens are never wasted inside
 * <think> tags; Quick 1.5B does not need it.
 */
internal fun buildTranslatePrompt(text: String, isBetter4B: Boolean): String {
    val capped = text.take(3600)
    return if (isBetter4B) capped + " /no_think" else capped
}

/**
 * R21-1: spoken texts for Headings, Paragraphs and Bullets, in display order. Whitespace is
 * trimmed and blank blocks are dropped, so the result matches SearchReadAloudPlayer's filtered
 * list exactly (strict 1-to-1 with the reader's ordinal mapping).
 */
internal fun extractSpokenBlockTexts(
    blocks: List<ZimReader.ArticleBlock>,
    title: String = "",
): List<String> = buildList {
    val cleanTitle = title.trim()
    if (cleanTitle.isNotEmpty()) add(cleanTitle)
    blocks.forEach { block ->
        val text = when (block) {
            is ZimReader.ArticleBlock.Heading -> block.text
            is ZimReader.ArticleBlock.Paragraph -> block.text
            is ZimReader.ArticleBlock.Bullet -> block.text
        }.trim()
        if (text.isNotEmpty()) add(text)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArticleReaderView(
    article: ZimReader.ArticleContent,
    loadingNext: Boolean,
    canGoBackInHistory: Boolean,
    onBack: () -> Unit,
    onCloseAll: () -> Unit,
    onSendToOpenRead: () -> Unit,
    onCopy: () -> Unit,
    onOpenLink: (ZimReader.ArticleLink) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    // Per-article translation state; remember(...) keys reset it on every article change.
    var translating by remember(article.moduleFile, article.entryIndex, article.url) { mutableStateOf(false) }
    var translatedText by remember(article.moduleFile, article.entryIndex, article.url) { mutableStateOf<String?>(null) }
    var showTranslated by remember(article.moduleFile, article.entryIndex, article.url) { mutableStateOf(false) }
    var streamingPreview by remember(article.moduleFile, article.entryIndex, article.url) { mutableStateOf<String?>(null) }
    // The in-flight offline translation job, so an explicit Stop can cancel it cleanly.
    var translateJob by remember(article.moduleFile, article.entryIndex, article.url) { mutableStateOf<Job?>(null) }

    // Wrap the entire Reader body in key(...) so the lazy list state and read-aloud player are
    // freshly created for every article (or Related Topic tap). This guarantees the reader always
    // starts at pixel 0 and that playback is torn down when navigating away.
    key(article.moduleFile, article.entryIndex, article.url) {
        val listState = rememberLazyListState()
        // R19-2 / Test 486: collapse the 2-row header once scrolled down, with hysteresis
        // (collapse > 260 px or item > 0, re-expand only when back at item 0 <= 16 px) so
        // Read Aloud's viewport-height expansion on header collapse never bounces the bar
        // open-and-shut around the top of the article.
        var hideReaderBar by remember { mutableStateOf(false) }
        LaunchedEffect(listState) {
            snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                .collect { (idx, off) ->
                    hideReaderBar = when {
                        idx > 0 || off > 260 -> true
                        idx == 0 && off <= 16 -> false
                        else -> hideReaderBar
                    }
                }
        }
        val scope = rememberCoroutineScope()
        val player = remember { SearchReadAloudPlayer(ctx) }

        // Release the read-aloud player (and stop speech) and cancel any in-flight offline
        // translation when the article changes or Back is hit.
        DisposableEffect(Unit) { onDispose { player.release(); translateJob?.cancel() } }

        val isSpeaking by player.isSpeaking.collectAsState()
        val isPaused by player.isPaused.collectAsState()
        val activeParagraphIndex by player.activeParagraphIndex.collectAsState()
        val activeWordIndex by player.activeWordIndex.collectAsState()

        // R21-1: true dead-center tracking uses the actual measured LazyColumn height; the
        // full-screen estimate is only a fallback until the first onSizeChanged measurement.
        val fallbackViewportPx = with(LocalDensity.current) { LocalConfiguration.current.screenHeightDp.dp.roundToPx() }
        var measuredViewportHeightPx by remember { mutableStateOf(0) }
        val viewportHeightPx = if (measuredViewportHeightPx > 0) measuredViewportHeightPx else fallbackViewportPx
        // R19-2: remembers the last (paragraphOrdinal, lineIndex) we centered so the line-by-line
        // center glide only animates when the spoken line actually changes.
        val lastCenteredKey = remember { mutableStateOf<Pair<Int, Int>?>(null) }

        // Body blocks actually shown (translated or original). Computed before the LaunchedEffects
        // and the Column so the keep-centered scroll effect, the Read-Aloud handler, and the
        // paragraph->item mapping all operate on the same list.
        val bodyBlocks = if (showTranslated && !translatedText.isNullOrBlank()) {
            translatedText!!.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                .map { ZimReader.ArticleBlock.Paragraph(it) }
        } else {
            article.blocks
        }
        // Spoken texts handed to the read-aloud player: article title (ordinal 0 when non-blank)
        // followed by Headings, Paragraphs and Bullets in display order, matching the ordinal
        // mapping below 1-to-1.
        val hasSpokenTitle = article.title.trim().isNotEmpty()
        val paragraphsToRead = extractSpokenBlockTexts(bodyBlocks, article.title)

        // Map spoken-block ordinal -> LazyColumn item index. Item 0 is the title header, so a body
        // block at blockIndex b renders at item index (b + 1). Also record each spoken block's
        // ordinal; it matches extractSpokenBlockTexts() exactly (1-to-1).
        val paraItemIndexByOrdinal = HashMap<Int, Int>()
        val blockParagraphOrdinal = arrayOfNulls<Int>(bodyBlocks.size)
        var paragraphOrdinal = 0
        if (hasSpokenTitle) {
            paraItemIndexByOrdinal[0] = 0
            paragraphOrdinal = 1
        }
        bodyBlocks.forEachIndexed { blockIndex, block ->
            if (extractSpokenBlockTexts(listOf(block)).isNotEmpty()) {
                blockParagraphOrdinal[blockIndex] = paragraphOrdinal
                paraItemIndexByOrdinal[paragraphOrdinal] = blockIndex + 1
                paragraphOrdinal++
            }
        }

        // R20-2: single read-aloud entry shared by the top button and paragraph taps.
        fun startReadingFrom(startIndex: Int) {
            lastCenteredKey.value = null
            player.start(paragraphsToRead, startIndex) {
                Toast.makeText(ctx, "Download a voice in Search to read aloud", Toast.LENGTH_LONG).show()
            }
        }

        // R21-1: shared line-center glide for Headings, Paragraphs and Bullets. activeWordIndex
        // is a WORD index (same mapping as buildHighlightedParagraph); find the spoken word's
        // laid-out line and smoothly glide it to the vertical center of the viewport.
        fun handleBlockTextLayout(ordinal: Int?, text: String, isActive: Boolean, layout: TextLayoutResult) {
            if (isActive && ordinal != null && OpenSearchSpeaker.isKeepCentered(ctx)) {
                val words = Regex("\\S+").findAll(text).toList()
                if (words.isNotEmpty() && activeWordIndex >= 0) {
                    val charOffset = words[activeWordIndex.coerceIn(0, words.size - 1)].range.first
                    val line = layout.getLineForOffset(charOffset.coerceIn(0, text.length))
                    val top = layout.getLineTop(line)
                    val bottom = layout.getLineBottom(line)
                    val itemIndex = paraItemIndexByOrdinal[ordinal]
                    if (itemIndex != null && lastCenteredKey.value != (ordinal to line)) {
                        lastCenteredKey.value = ordinal to line
                        scope.launch {
                            listState.animateScrollToItem(
                                index = itemIndex,
                                scrollOffset = OpenSearchSpeaker.computeReaderLineCenterOffset(viewportHeightPx, top, bottom),
                            )
                        }
                    }
                }
            }
        }

        // Cancel the in-flight offline translation and reset the translation UI cleanly.
        fun cancelTranslation() {
            translateJob?.cancel()
            translateJob = null
            translating = false
            streamingPreview = null
        }

        // Always start at the top when a new article (or Related Topic) is opened.
        LaunchedEffect(article.moduleFile, article.entryIndex, article.url) { listState.scrollToItem(0) }
        // Jump back to the top whenever the Original/translation view is toggled.
        LaunchedEffect(showTranslated) { listState.scrollToItem(0) }

        // While reading aloud with "Keep centered", only jump to the active block here if it is
        // currently off-screen; when already visible, handleBlockTextLayout is the single smooth
        // line-center scroll driver (eliminates competing scroll animations).
        LaunchedEffect(activeParagraphIndex) {
            if (isSpeaking && activeParagraphIndex >= 0 && OpenSearchSpeaker.isKeepCentered(ctx)) {
                val itemIndex = paraItemIndexByOrdinal[activeParagraphIndex]
                if (itemIndex != null && listState.layoutInfo.visibleItemsInfo.none { it.index == itemIndex }) {
                    listState.animateScrollToItem(index = itemIndex, scrollOffset = -(viewportHeightPx / 2))
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(BgDark)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Tidy 2-row compact header so nothing ever wraps letter-by-letter on any phone width.
            // R21-1: BOTH Row 1 (title/Back/Copy/Close) and Row 2 (Read/Stop + Translate)
            // collapse while scrolling for 100% full-screen reading; while reading aloud, a
            // floating Stop pill stays reachable in the top-right corner.
            AnimatedVisibility(visible = !hideReaderBar) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Row 1: Back (plus a compact Close icon when history is browsable) on the left;
                // voice settings, Copy and Open Read on the right. Every label is single-line.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CardDark)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Text(
                            text = "← Back",
                            color = InkPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(CardElevated)
                                .clickable(onClick = onBack)
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                        if (canGoBackInHistory) {
                            Spacer(Modifier.width(6.dp))
                            // Compact single-character close icon (replaces the squished "Search" text).
                            Text(
                                text = "✕",
                                color = InkSecondary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(onClickLabel = "Close search") { onCloseAll() }
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        // Compact read-aloud voice / highlight settings icon.
                        Text(
                            text = "🔊",
                            fontSize = 16.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    val activity = ctx.unwrapActivity()
                                    if (activity != null) OpenSearchSpeaker.showSettingsSheet(activity)
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                        Text(
                            text = "Copy",
                            color = InkSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(CardElevated)
                                .clickable(onClick = onCopy)
                                .padding(horizontal = 11.dp, vertical = 7.dp),
                        )
                        Button(
                            onClick = onSendToOpenRead,
                            colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = "📖 Open Read",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                if (loadingNext || translating) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp), color = CrimsonAccent, trackColor = BorderSubtle)
                } else {
                    HorizontalDivider(color = BorderSubtle)
                }
                // Row 2: compact action bar - Read Aloud / Stop plus Translate / Stop Translating /
                // Original. The translate pill doubles as an explicit Stop while translating.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CardElevated)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            if (isSpeaking) {
                                player.stop()
                            } else {
                                startReadingFrom(0)
                                scope.launch { listState.animateScrollToItem(0) }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = if (isSpeaking) CrimsonAccent else Color(0xFF4285F4)),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = if (isSpeaking) "⏹ Stop" else "▶ Read",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Text(
                        text = when {
                            translating -> "⏹ Stop Translating"
                            showTranslated -> "Original"
                            else -> "🌐 Translate"
                        },
                        color = InkSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(CardDark)
                            .clickable(onClickLabel = "Translate article to English") {
                                when {
                                    translating -> cancelTranslation()
                                    translatedText != null -> showTranslated = !showTranslated
                                    else -> {
                                        val modelId = when {
                                            OpenSearchAi.isModelReady(ctx, OpenSearchAi.AiMode.BETTER) -> WritingTools.BETTER.id
                                            OpenSearchAi.isModelReady(ctx, OpenSearchAi.AiMode.QUICK) -> WritingTools.QUICK.id
                                            else -> null
                                        }
                                        if (modelId == null) {
                                            Toast.makeText(ctx, "Download Quick 1.5B or Better 4B in Search to translate offline", Toast.LENGTH_LONG).show()
                                        } else {
                                            val isBetter4B = modelId == WritingTools.BETTER.id
                                            translateJob = scope.launch {
                                                translating = true
                                                streamingPreview = null
                                                try {
                                                    val raw = WriterClient.ask(
                                                        ctx = ctx,
                                                        system = "You are a clear offline translator. Translate the following article cleanly into natural English. Preserve paragraph breaks and bullet points. Output ONLY the English translation, with no notes.",
                                                        prompt = buildTranslatePrompt(article.plainTextForReader, isBetter4B),
                                                        maxTokens = 900,
                                                        modelId = modelId,
                                                        onPiece = { sofar -> streamingPreview = sofar },
                                                    )
                                                    val trimmed = raw?.let { OpenSearchAi.stripThinking(OpenSearchAi.stripMarkdownForSpeech(it)).trim() }
                                                    val clean = if (trimmed.isNullOrEmpty()) null else trimmed
                                                    translatedText = clean
                                                    showTranslated = clean != null
                                                    if (clean == null) {
                                                        Toast.makeText(ctx, "Could not translate this article offline", Toast.LENGTH_SHORT).show()
                                                    }
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (_: Throwable) {
                                                    Toast.makeText(ctx, "Offline translation failed — try again", Toast.LENGTH_SHORT).show()
                                                } finally {
                                                    translating = false
                                                    streamingPreview = null
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                    )
                }
            } // end Column (R21-1: Row 1 + Row 2 both inside AnimatedVisibility)
            } // end AnimatedVisibility (R21-1: BOTH top bars collapse on scroll - full-screen reading)
                // Banner shown while the offline translation runs; Stop lives on the translate pill.
                if (translating) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(CardDark)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "🌐 Translating article to English offline…",
                            color = CrimsonSoft,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

            // Live streaming preview while the offline translation is in progress.
            if (translating && !streamingPreview.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CardElevated)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = streamingPreview!!,
                        color = InkSecondary,
                        fontSize = 12.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Scrollable Article Body (inside a Box so the floating Stop pill can overlay it)
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().onSizeChanged { measuredViewportHeightPx = it.height },
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "title_hdr") {
                    val titleOrdinal = if (hasSpokenTitle) 0 else null
                    val titleActive = isSpeaking && titleOrdinal != null && activeParagraphIndex == titleOrdinal
                    Text(article.moduleName, color = CrimsonSoft, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Read from article title") { titleOrdinal?.let { startReadingFrom(it) } },
                        text = buildHighlightedParagraph(
                            text = article.title,
                            isActiveParagraph = titleActive,
                            activeWordIndex = activeWordIndex,
                            mode = OpenSearchSpeaker.getHighlightMode(ctx),
                            highlightBg = CrimsonSoft.copy(alpha = 0.25f),
                            wordBg = CrimsonAccent.copy(alpha = 0.45f),
                        ),
                        color = InkPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 30.sp,
                        onTextLayout = { layout -> handleBlockTextLayout(titleOrdinal, article.title, titleActive, layout) },
                    )
                    Spacer(Modifier.height(6.dp))
                    HorizontalDivider(color = BorderSubtle)
                    if (showTranslated && !translatedText.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "🌐 Translated to English (offline AI) · Tap Original to switch back",
                            color = CrimsonSoft,
                            fontSize = 12.sp,
                        )
                    }
                }

                itemsIndexed(bodyBlocks) { blockIndex, block ->
                    when (block) {
                        is ZimReader.ArticleBlock.Heading -> {
                            val ordinal = blockParagraphOrdinal[blockIndex]
                            val isActive = isSpeaking && ordinal == activeParagraphIndex
                            Spacer(Modifier.height(4.dp))
                            Text(
                                modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Read from this heading") { ordinal?.let { startReadingFrom(it) } },
                                text = buildHighlightedParagraph(text = block.text, isActiveParagraph = isActive, activeWordIndex = activeWordIndex, mode = OpenSearchSpeaker.getHighlightMode(ctx), highlightBg = CrimsonSoft.copy(alpha = 0.25f), wordBg = CrimsonAccent.copy(alpha = 0.45f)),
                                color = if (block.level <= 2) CrimsonSoft else InkPrimary,
                                fontSize = if (block.level <= 2) 18.sp else 16.sp,
                                fontWeight = FontWeight.Bold,
                                lineHeight = 24.sp,
                                onTextLayout = { layout -> handleBlockTextLayout(ordinal, block.text, isActive, layout) },
                            )
                        }
                        is ZimReader.ArticleBlock.Paragraph -> {
                            val ordinal = blockParagraphOrdinal[blockIndex]
                            val isActive = isSpeaking && ordinal == activeParagraphIndex
                            Text(
                                modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Read from this paragraph") { ordinal?.let { startReadingFrom(it) } },
                                text = buildHighlightedParagraph(
                                    text = block.text,
                                    isActiveParagraph = isActive,
                                    activeWordIndex = activeWordIndex,
                                    mode = OpenSearchSpeaker.getHighlightMode(ctx),
                                    highlightBg = CrimsonSoft.copy(alpha = 0.25f),
                                    wordBg = CrimsonAccent.copy(alpha = 0.45f),
                                ),
                                color = InkPrimary.copy(alpha = 0.94f),
                                fontSize = 15.5.sp,
                                lineHeight = 24.sp,
                                onTextLayout = { layout -> handleBlockTextLayout(ordinal, block.text, isActive, layout) },
                            )
                        }
                        is ZimReader.ArticleBlock.Bullet -> {
                            val ordinal = blockParagraphOrdinal[blockIndex]
                            val isActive = isSpeaking && ordinal == activeParagraphIndex
                            Row(modifier = Modifier.fillMaxWidth().padding(start = 6.dp)) {
                                Text("• ", color = CrimsonSoft, fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    text = buildHighlightedParagraph(text = block.text, isActiveParagraph = isActive, activeWordIndex = activeWordIndex, mode = OpenSearchSpeaker.getHighlightMode(ctx), highlightBg = CrimsonSoft.copy(alpha = 0.25f), wordBg = CrimsonAccent.copy(alpha = 0.45f)),
                                    color = InkPrimary.copy(alpha = 0.92f),
                                    fontSize = 15.sp,
                                    lineHeight = 23.sp,
                                    modifier = Modifier.weight(1f).clickable(onClickLabel = "Read from this bullet") { ordinal?.let { startReadingFrom(it) } },
                                    onTextLayout = { layout -> handleBlockTextLayout(ordinal, block.text, isActive, layout) },
                                )
                            }
                        }
                    }
                }

                // Clickable internal offline links (related topics)
                if (article.links.isNotEmpty()) {
                    item(key = "related_links") {
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(color = BorderSubtle)
                        Spacer(Modifier.height(12.dp))
                        Text("Related offline topics", color = InkSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            article.links.forEach { link ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(CardElevated)
                                        .border(1.dp, BorderSubtle, RoundedCornerShape(50))
                                        .clickable { onOpenLink(link) }
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                ) {
                                    Text(link.label, color = InkPrimary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }

                // Prominent bottom Send to Open Read CTA
                item(key = "bottom_open_read") {
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = onSendToOpenRead,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(vertical = 14.dp),
                    ) {
                        Text("📖 Send Article to Open Read (Listen Offline)", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = isSpeaking,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 12.dp),
            ) {
                Text(
                    text = if (isPaused) "▶ Play" else "⏸ Pause",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (isPaused) Color(0xFF4285F4) else CrimsonAccent)
                        .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(50))
                        .clickable(onClickLabel = if (isPaused) "Resume reading aloud" else "Pause reading aloud") { player.togglePause() }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
            } // end Box (R21-1)
        }
    }
}

/** Unwrap the current context to its hosting Activity (needed for the bottom-sheet dialogs). */
private fun Context.unwrapActivity(): Activity? {
    var c: Context? = this
    while (c != null) {
        if (c is Activity) return c
        c = (c as? ContextWrapper)?.baseContext
    }
    return null
}
