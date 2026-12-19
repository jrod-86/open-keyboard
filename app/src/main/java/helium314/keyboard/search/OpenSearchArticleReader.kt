// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import helium314.keyboard.latin.WriterClient
import helium314.keyboard.latin.WritingTools
import kotlinx.coroutines.launch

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
    val listState = rememberLazyListState()

    // Per-article translation state; remember(...) keys reset it on every article change.
    var translating by remember(article.moduleFile, article.entryIndex, article.url) { mutableStateOf(false) }
    var translatedText by remember(article.moduleFile, article.entryIndex, article.url) { mutableStateOf<String?>(null) }
    var showTranslated by remember(article.moduleFile, article.entryIndex, article.url) { mutableStateOf(false) }

    // Always start at the top when a new article (or Related Topic) is opened.
    LaunchedEffect(article.moduleFile, article.entryIndex, article.url) { listState.scrollToItem(0) }
    // Jump back to the top whenever the Original/translation view is toggled.
    LaunchedEffect(showTranslated) { listState.scrollToItem(0) }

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
                Text(
                    text = if (translating) "…" else if (showTranslated) "Original" else "🌐",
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
                                        scope.launch {
                                            translating = true
                                            try {
                                                val raw = WriterClient.ask(
                                                    ctx = ctx,
                                                    system = "You are a clear offline translator. Translate the following article cleanly into natural English. Preserve paragraph breaks and bullet points. Output ONLY the English translation, with no notes.",
                                                    prompt = article.plainTextForReader.take(3600),
                                                    maxTokens = 900,
                                                    modelId = modelId,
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
        if (loadingNext) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp), color = CrimsonAccent, trackColor = BorderSubtle)
        } else {
            HorizontalDivider(color = BorderSubtle)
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

            val bodyBlocks = if (showTranslated && !translatedText.isNullOrBlank()) {
                translatedText!!.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                    .map { ZimReader.ArticleBlock.Paragraph(it) }
            } else {
                article.blocks
            }
            items(bodyBlocks) { block ->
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
                        Text(
                            text = block.text,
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
