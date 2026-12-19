// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import helium314.keyboard.latin.WriterClient
import helium314.keyboard.latin.WritingTools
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

    // Wrap the entire Reader body in key(...) so the lazy list state and read-aloud player are
    // freshly created for every article (or Related Topic tap). This guarantees the reader always
    // starts at pixel 0 and that playback is torn down when navigating away.
    key(article.moduleFile, article.entryIndex, article.url) {
        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val player = remember { SearchReadAloudPlayer(ctx) }

        // Release the read-aloud player (and stop speech) when the article changes or Back is hit.
        DisposableEffect(Unit) { onDispose { player.release() } }

        val isSpeaking by player.isSpeaking.collectAsState()
        val activeParagraphIndex by player.activeParagraphIndex.collectAsState()
        val activeWordIndex by player.activeWordIndex.collectAsState()

        val viewportHeightPx = with(LocalDensity.current) { LocalConfiguration.current.screenHeightDp.dp.roundToPx() }

        // Body blocks actually shown (translated or original). Computed before the LaunchedEffects
        // and the Column so the keep-centered scroll effect, the Read-Aloud handler, and the
        // paragraph->item mapping all operate on the same list.
        val bodyBlocks = if (showTranslated && !translatedText.isNullOrBlank()) {
            translatedText!!.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                .map { ZimReader.ArticleBlock.Paragraph(it) }
        } else {
            article.blocks
        }
        // Paragraphs handed to the read-aloud player, in display order.
        val paragraphsToRead = bodyBlocks.filterIsInstance<ZimReader.ArticleBlock.Paragraph>().map { it.text }

        // Map paragraph ordinal -> LazyColumn item index. Item 0 is the title header, so a body
        // block at blockIndex b renders at item index (b + 1). Also record each block's ordinal.
        val paraItemIndexByOrdinal = HashMap<Int, Int>()
        val blockParagraphOrdinal = arrayOfNulls<Int>(bodyBlocks.size)
        var paragraphOrdinal = 0
        bodyBlocks.forEachIndexed { blockIndex, block ->
            if (block is ZimReader.ArticleBlock.Paragraph) {
                blockParagraphOrdinal[blockIndex] = paragraphOrdinal
                paraItemIndexByOrdinal[paragraphOrdinal] = blockIndex + 1
                paragraphOrdinal++
            }
        }

        fun startReadAloud() {
            player.start(paragraphsToRead) {
                Toast.makeText(ctx, "Download a voice in Search to read aloud", Toast.LENGTH_LONG).show()
            }
        }

        // Always start at the top when a new article (or Related Topic) is opened.
        LaunchedEffect(article.moduleFile, article.entryIndex, article.url) { listState.scrollToItem(0) }
        // Jump back to the top whenever the Original/translation view is toggled.
        LaunchedEffect(showTranslated) { listState.scrollToItem(0) }

        // While reading aloud with "Keep centered", follow the active paragraph to the middle.
        LaunchedEffect(activeParagraphIndex) {
            if (isSpeaking && activeParagraphIndex >= 0 && OpenSearchSpeaker.isKeepCentered(ctx)) {
                val itemIndex = paraItemIndexByOrdinal[activeParagraphIndex]
                if (itemIndex != null) {
                    listState.animateScrollToItem(index = itemIndex, scrollOffset = -(viewportHeightPx / 3))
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
            // Sticky Reader Top Bar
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
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(CardElevated)
                            .clickable(onClick = onBack)
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    )
                    if (canGoBackInHistory) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Search",
                            color = InkSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onCloseAll)
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Copy",
                        color = InkSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(CardElevated)
                            .clickable(onClick = onCopy)
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                    )
                    // Compact read-aloud voice / highlight settings icon.
                    Text(
                        text = "🔊",
                        fontSize = 16.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                val activity = ctx.unwrapActivity()
                                if (activity != null) OpenSearchSpeaker.showSettingsSheet(activity)
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                    Text(
                        text = if (translating) "🌐…" else if (showTranslated) "Original" else "🌐",
                        color = InkSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(CardElevated)
                            .clickable(onClickLabel = "Translate article to English") {
                                when {
                                    translating -> Unit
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
                                            scope.launch {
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
                    Button(
                        onClick = onSendToOpenRead,
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text("📖 Open Read", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (loadingNext || translating) {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp), color = CrimsonAccent, trackColor = BorderSubtle)
            } else {
                HorizontalDivider(color = BorderSubtle)
            }

            // Compact read-aloud control bar right under the header.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CardElevated)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Button(
                    onClick = {
                        if (isSpeaking) {
                            player.stop()
                        } else {
                            startReadAloud()
                            scope.launch { listState.animateScrollToItem(0) }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = if (isSpeaking) CrimsonAccent else Color(0xFF4285F4)),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text(if (isSpeaking) "⏹ Stop" else "▶ Read", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                if (translating) {
                    Text(
                        text = "🌐 Translating article to English offline…",
                        color = CrimsonSoft,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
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

            // Scrollable Article Body
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "title_hdr") {
                    Text(article.moduleName, color = CrimsonSoft, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = article.title,
                        color = InkPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 30.sp,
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
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = block.text,
                                color = if (block.level <= 2) CrimsonSoft else InkPrimary,
                                fontSize = if (block.level <= 2) 18.sp else 16.sp,
                                fontWeight = FontWeight.Bold,
                                lineHeight = 24.sp,
                            )
                        }
                        is ZimReader.ArticleBlock.Paragraph -> {
                            val ordinal = blockParagraphOrdinal[blockIndex]
                            val isActive = isSpeaking && ordinal == activeParagraphIndex
                            Text(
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
                            )
                        }
                        is ZimReader.ArticleBlock.Bullet -> {
                            Row(modifier = Modifier.fillMaxWidth().padding(start = 6.dp)) {
                                Text("• ", color = CrimsonSoft, fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    text = block.text,
                                    color = InkPrimary.copy(alpha = 0.92f),
                                    fontSize = 15.sp,
                                    lineHeight = 23.sp,
                                    modifier = Modifier.weight(1f),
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
