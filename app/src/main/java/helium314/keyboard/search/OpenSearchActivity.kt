// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import helium314.keyboard.latin.R
import helium314.keyboard.latin.WritingTools
import helium314.keyboard.tts.BookReaderActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val BgDark = Color(0xFF12161F)
private val CardDark = Color(0xFF1A202E)
private val CardElevated = Color(0xFF21293B)
private val BorderSubtle = Color(0xFF2C364C)
private val CrimsonAccent = Color(0xFFD62839)
private val CrimsonSoft = Color(0xFFEF4758)
private val InkPrimary = Color(0xFFF1F4F9)
private val InkSecondary = Color(0xFF9AA5B8)
private val InkDim = Color(0xFF6B778D)
private val GreenReady = Color(0xFF34D399)

/**
 * Open Search (test 455, Jarrod): 100% free offline knowledge search app inside O-Board.
 * Runs in its own isolated :search process so reading big .zim knowledge bases never slows typing.
 */
class OpenSearchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        OpenSearchIconWidget.refreshAll(this)
        setContent {
            val scheme = darkColorScheme(
                primary = CrimsonAccent,
                secondary = CrimsonSoft,
                background = BgDark,
                surface = CardDark,
                surfaceVariant = CardElevated,
                onPrimary = Color.White,
                onBackground = InkPrimary,
                onSurface = InkPrimary,
                onSurfaceVariant = InkSecondary,
            )
            MaterialTheme(colorScheme = scheme) {
                Surface(Modifier.fillMaxSize(), color = BgDark) {
                    OpenSearchScreen()
                }
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) OpenSearchCatalog.closeAllReaders()
        super.onDestroy()
    }
}

internal fun sanitizeReaderFileName(title: String): String =
    title.trim()
        .replace(Regex("[\\\\/:*?\"<>|\\r\\n]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim(' ', '.')
        .take(72)
        .trim(' ', '.')
        .ifBlank { "Open Search Article" }

private suspend fun sendToOpenRead(ctx: Context, title: String, bodyText: String) {
    val cleanTitle = sanitizeReaderFileName(title)
    val cleanBody = bodyText.trim()
    if (cleanBody.isBlank()) {
        Toast.makeText(ctx, "Nothing to read in this article", Toast.LENGTH_SHORT).show()
        return
    }
    try {
        val outFile = withContext(Dispatchers.IO) {
            val dir = File(ctx.cacheDir, "open_search_reader").apply { mkdirs() }
            File(dir, "$cleanTitle.txt").apply { writeText(cleanBody, Charsets.UTF_8) }
        }
        val intent = Intent(ctx, BookReaderActivity::class.java)
            .putExtra(BookReaderActivity.EXTRA_FILE_PATH, outFile.absolutePath)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        ctx.startActivity(intent)
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Toast.makeText(ctx, "Couldn't open Open Read: ${t.message}", Toast.LENGTH_LONG).show()
    }
}

private fun copyToClipboard(ctx: Context, label: String, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(ctx, "Copied to clipboard", Toast.LENGTH_SHORT).show()
}

private data class QueuedDownload(
    val packId: String,
    val title: String,
    val urlResolver: suspend () -> String,
    val localFileName: String,
)

@Composable
private fun OpenSearchScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    // 0 = Search, 1 = Modules
    var tab by remember { mutableIntStateOf(0) }

    // Installed offline .zim modules
    var installedModules by remember { mutableStateOf<List<OpenSearchCatalog.InstalledModule>>(emptyList()) }
    var loadingModules by remember { mutableStateOf(true) }

    // Search state
    var query by remember { mutableStateOf("") }
    var selectedModulePath by remember { mutableStateOf<String?>(null) } // null = all
    var searching by remember { mutableStateOf(false) }
    var searchHits by remember { mutableStateOf<List<ZimReader.SearchHit>>(emptyList()) }
    var sampleHits by remember { mutableStateOf<List<ZimReader.SearchHit>>(emptyList()) }
    var recentQueries by remember { mutableStateOf(BrightKbBridge.getRecentQueries(ctx)) }

    // Local Qwen AI Smart Search state (test 457: Quick 1.5B & Better 4B via shared WriterService)
    var aiMode by remember { mutableStateOf(OpenSearchAi.getMode(ctx)) }
    var quickReady by remember { mutableStateOf(OpenSearchAi.isModelReady(ctx, OpenSearchAi.AiMode.QUICK)) }
    var betterReady by remember { mutableStateOf(OpenSearchAi.isModelReady(ctx, OpenSearchAi.AiMode.BETTER)) }
    var aiRunning by remember { mutableStateOf(false) }
    var aiStage by remember { mutableStateOf("") }
    var aiStreamText by remember { mutableStateOf("") }
    var aiTopics by remember { mutableStateOf<List<String>>(emptyList()) }
    var aiResult by remember { mutableStateOf<OpenSearchAi.AiAnswerResult?>(null) }
    var aiError by remember { mutableStateOf<String?>(null) }
    var aiJob by remember { mutableStateOf<Job?>(null) }
    var aiToken by remember { mutableIntStateOf(0) }

    // Article reader stack (supports internal offline wiki links + Back navigation!)
    val articleStack = remember { mutableStateListOf<ZimReader.ArticleContent>() }
    var loadingArticle by remember { mutableStateOf(false) }
    var articleLoadJob by remember { mutableStateOf<Job?>(null) }
    var articleLoadToken by remember { mutableIntStateOf(0) }

    // Download manager state (active download + sequential queue so other packs stay bright & clickable!)
    var activeDownload by remember { mutableStateOf<OpenSearchCatalog.DownloadProgress?>(null) }
    var importingZim by remember { mutableStateOf(false) }
    val downloadQueue = remember { mutableStateListOf<QueuedDownload>() }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var downloadToken by remember { mutableIntStateOf(0) }
    var pendingDelete by remember { mutableStateOf<OpenSearchCatalog.InstalledModule?>(null) }

    // Live Kiwix catalog search state
    var catalogQuery by remember { mutableStateOf("") }
    var catalogSearching by remember { mutableStateOf(false) }
    var catalogResults by remember { mutableStateOf<List<OpenSearchCatalog.CatalogPack>>(emptyList()) }
    var catalogError by remember { mutableStateOf<String?>(null) }

    // BrightKB Live Tracker + LAN Bridge state
    var brightKbFeed by remember { mutableStateOf<BrightKbBridge.BrightKbFeed?>(null) }
    var brightKbLoadingFeed by remember { mutableStateOf(false) }
    var brightKbFeedError by remember { mutableStateOf<String?>(null) }
    var brightKbServerUrl by remember { mutableStateOf(BrightKbBridge.getServerUrl(ctx)) }
    var brightKbStatus by remember { mutableStateOf<String?>(null) }
    var brightKbAnswer by remember { mutableStateOf<BrightKbBridge.BrightKbAnswer?>(null) }
    var brightKbAsking by remember { mutableStateOf(false) }
    var brightKbAskError by remember { mutableStateOf<String?>(null) }
    var brightKbJob by remember { mutableStateOf<Job?>(null) }
    var brightKbToken by remember { mutableIntStateOf(0) }

    // Refresh Qwen model readiness immediately when returning from model download
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                quickReady = OpenSearchAi.isModelReady(ctx, OpenSearchAi.AiMode.QUICK)
                betterReady = OpenSearchAi.isModelReady(ctx, OpenSearchAi.AiMode.BETTER)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun refreshInstalled() {
        scope.launch {
            loadingModules = true
            val list = OpenSearchCatalog.listInstalledModules(ctx)
            installedModules = list
            if (selectedModulePath != null && list.none { it.file.absolutePath == selectedModulePath }) {
                selectedModulePath = null
            }
            // Build sample starting articles from installed packs
            sampleHits = withContext(Dispatchers.IO) {
                list.take(3).flatMap { mod ->
                    OpenSearchCatalog.getOrOpenReader(mod.file)?.sampleArticles(4).orEmpty()
                }.take(10)
            }
            loadingModules = false
        }
    }

    LaunchedEffect(Unit) {
        refreshInstalled()
    }

    // Auto-load BrightKB live catalog when visiting Modules tab the first time
    LaunchedEffect(tab) {
        if (tab == 1 && brightKbFeed == null && !brightKbLoadingFeed) {
            brightKbLoadingFeed = true
            brightKbFeedError = null
            try {
                BrightKbBridge.fetchLiveCatalog()
                    .onSuccess { brightKbFeed = it }
                    .onFailure { brightKbFeedError = it.message ?: "Offline — connect to check BrightKB updates" }
            } finally {
                // Cancellation-safe: leaving the tab mid-fetch must never freeze the flag true.
                brightKbLoadingFeed = false
            }
        }
    }

    // Live debounced offline search
    LaunchedEffect(query, selectedModulePath, installedModules) {
        val q = query.trim()
        if (q.isEmpty()) {
            searchHits = emptyList()
            searching = false
            return@LaunchedEffect
        }
        if (installedModules.isEmpty()) {
            searchHits = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(180L)
        val filterFile = selectedModulePath?.let { File(it) }
        searchHits = OpenSearchCatalog.searchAllOffline(ctx, q, filterFile = filterFile, maxTotal = 45)
        searching = false
    }

    fun runNextQueuedDownload() {
        if (downloadJob?.isActive == true || downloadQueue.isEmpty()) return
        val next = downloadQueue.removeAt(0)
        val myToken = ++downloadToken
        // Set activeDownload SYNCHRONOUSLY (before the coroutine starts) so a rapid
        // double-tap on the same pack sees activeDownload?.packId == packId immediately
        // in startDownload and cannot enqueue a duplicate.
        activeDownload = OpenSearchCatalog.DownloadProgress(next.packId, next.title, 0L, -1L)
        downloadJob = scope.launch {
            try {
                val resolvedUrl = next.urlResolver()
                val res = OpenSearchCatalog.downloadPack(
                    ctx = ctx,
                    packId = next.packId,
                    title = next.title,
                    downloadUrl = resolvedUrl,
                    localFileName = next.localFileName,
                    onProgress = { prog ->
                        scope.launch {
                            if (downloadToken == myToken) activeDownload = prog
                        }
                    },
                )
                if (downloadToken == myToken) {
                    res.onSuccess { mod ->
                        Toast.makeText(ctx, "Installed ${mod.title} (${OpenSearchCatalog.formatCount(mod.articleCount)} articles)", Toast.LENGTH_LONG).show()
                        refreshInstalled()
                    }.onFailure { err ->
                        Toast.makeText(ctx, "Download failed: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                if (downloadToken == myToken) {
                    activeDownload = null
                    downloadJob = null
                    if (downloadQueue.isNotEmpty()) {
                        runNextQueuedDownload()
                    }
                }
            }
        }
    }

    fun startDownload(packId: String, title: String, urlResolver: suspend () -> String, localFileName: String) {
        if (activeDownload?.packId == packId || downloadQueue.any { it.packId == packId }) return
        val item = QueuedDownload(packId, title, urlResolver, localFileName)
        if (downloadJob?.isActive == true) {
            downloadQueue.add(item)
            Toast.makeText(ctx, "Queued $title (#${downloadQueue.size})", Toast.LENGTH_SHORT).show()
        } else {
            downloadQueue.add(item)
            runNextQueuedDownload()
        }
    }

    fun cancelActiveDownload() {
        // Bump token BEFORE cancelling so the cancelled job's finally block and any
        // in-flight progress callbacks become no-ops and cannot wipe the next queued job.
        downloadToken++
        downloadJob?.cancel()
        downloadJob = null
        activeDownload = null
        Toast.makeText(ctx, "Download cancelled", Toast.LENGTH_SHORT).show()
        if (downloadQueue.isNotEmpty()) {
            runNextQueuedDownload()
        }
    }

    fun removeQueuedDownload(packId: String) {
        downloadQueue.removeAll { it.packId == packId }
    }

    fun openArticleFromHit(hit: ZimReader.SearchHit) {
        keyboard?.hide()
        if (query.trim().length >= 2) {
            BrightKbBridge.addRecentQuery(ctx, query.trim())
            recentQueries = BrightKbBridge.getRecentQueries(ctx)
        }
        val myToken = ++articleLoadToken
        articleLoadJob?.cancel()
        articleLoadJob = scope.launch {
            loadingArticle = true
            try {
                val content = withContext(Dispatchers.IO) {
                    OpenSearchCatalog.getOrOpenReader(hit.moduleFile)?.readArticle(hit.entryIndex)
                }
                if (articleLoadToken == myToken) {
                    if (content != null) {
                        articleStack.add(content)
                    } else {
                        Toast.makeText(ctx, "Couldn't open that article", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                if (articleLoadToken == myToken) loadingArticle = false
            }
        }
    }

    fun openInternalLink(current: ZimReader.ArticleContent, link: ZimReader.ArticleLink) {
        val myToken = ++articleLoadToken
        articleLoadJob?.cancel()
        articleLoadJob = scope.launch {
            loadingArticle = true
            try {
                val next = withContext(Dispatchers.IO) {
                    OpenSearchCatalog.getOrOpenReader(current.moduleFile)
                        ?.readArticleByHref(current.url, current.namespace, link.targetUrl)
                }
                if (articleLoadToken == myToken) {
                    if (next != null) {
                        articleStack.add(next)
                    } else {
                        Toast.makeText(ctx, "Linked article isn't included in this compact pack", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                if (articleLoadToken == myToken) loadingArticle = false
            }
        }
    }

    fun runLocalAiSearch(targetMode: OpenSearchAi.AiMode = aiMode, prompt: String = query) {
        val cleanQ = prompt.trim()
        if (cleanQ.length < 2 || targetMode == OpenSearchAi.AiMode.INSTANT) return
        quickReady = OpenSearchAi.isModelReady(ctx, OpenSearchAi.AiMode.QUICK)
        betterReady = OpenSearchAi.isModelReady(ctx, OpenSearchAi.AiMode.BETTER)
        keyboard?.hide()
        BrightKbBridge.addRecentQuery(ctx, cleanQ)
        recentQueries = BrightKbBridge.getRecentQueries(ctx)
        val myToken = ++aiToken
        aiJob?.cancel()
        aiJob = scope.launch {
            aiRunning = true
            aiStage = "Starting ${targetMode.chipLabel}…"
            aiStreamText = ""
            aiTopics = emptyList()
            aiResult = null
            aiError = null
            try {
                val filterFile = selectedModulePath?.let { File(it) }
                val res = OpenSearchAi.runSmartSearch(
                    ctx = ctx,
                    mode = targetMode,
                    question = cleanQ,
                    filterFile = filterFile,
                    onStage = { stage ->
                        scope.launch { if (aiToken == myToken) aiStage = stage }
                    },
                    onTopicsReady = { topics, expandedHits ->
                        scope.launch {
                            if (aiToken == myToken) {
                                aiTopics = topics
                                if (expandedHits.isNotEmpty()) searchHits = expandedHits
                            }
                        }
                    },
                    onStreamText = { partial ->
                        scope.launch { if (aiToken == myToken) aiStreamText = partial }
                    },
                )
                if (aiToken == myToken) {
                    res.onSuccess { ans ->
                        aiResult = ans
                        aiStreamText = ans.answerText
                        if (ans.expandedHits.isNotEmpty()) searchHits = ans.expandedHits
                    }.onFailure { err ->
                        aiError = err.message ?: "Local AI search failed"
                    }
                }
            } finally {
                if (aiToken == myToken) {
                    aiRunning = false
                    aiStage = ""
                }
            }
        }
    }

    fun stopLocalAiSearch() {
        aiToken++
        aiJob?.cancel()
        aiJob = null
        aiRunning = false
        aiStage = ""
    }

    fun askBrightKb(prompt: String) {
        val url = brightKbServerUrl.trim()
        val q = prompt.trim()
        if (url.isBlank() || q.isBlank()) return
        keyboard?.hide()
        BrightKbBridge.addRecentQuery(ctx, q)
        recentQueries = BrightKbBridge.getRecentQueries(ctx)
        val myToken = ++brightKbToken
        brightKbJob?.cancel()
        brightKbJob = scope.launch {
            brightKbAsking = true
            brightKbAskError = null
            try {
                val res = BrightKbBridge.queryServer(url, q)
                if (brightKbToken == myToken) {
                    res.onSuccess { brightKbAnswer = it }
                        .onFailure { brightKbAskError = it.message ?: "Couldn't reach BrightKB server" }
                }
            } finally {
                if (brightKbToken == myToken) brightKbAsking = false
            }
        }
    }

    // Local .zim file picker (kept separate from activeDownload so imports never clobber downloads)
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            importingZim = true
            try {
                val res = OpenSearchCatalog.importLocalZim(ctx, uri)
                res.onSuccess { mod ->
                    Toast.makeText(ctx, "Imported ${mod.title}", Toast.LENGTH_LONG).show()
                    refreshInstalled()
                }.onFailure { err ->
                    Toast.makeText(ctx, err.message ?: "Couldn't import .zim file", Toast.LENGTH_LONG).show()
                }
            } finally {
                importingZim = false
            }
        }
    }

    // Back button closes article reader stack first before exiting app
    BackHandler(enabled = articleStack.isNotEmpty()) {
        articleStack.removeAt(articleStack.lastIndex)
    }

    val currentArticle = articleStack.lastOrNull()
    if (currentArticle != null) {
        ArticleReaderView(
            article = currentArticle,
            loadingNext = loadingArticle,
            canGoBackInHistory = articleStack.size > 1,
            onBack = { articleStack.removeAt(articleStack.lastIndex) },
            onCloseAll = { articleStack.clear() },
            onSendToOpenRead = {
                scope.launch { sendToOpenRead(ctx, currentArticle.title, currentArticle.plainTextForReader) }
            },
            onCopy = { copyToClipboard(ctx, currentArticle.title, currentArticle.plainTextForReader) },
            onOpenLink = { link -> openInternalLink(currentArticle, link) },
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Top Header: Jarrod's transparent borderless OPEN SEARCH logo on top-left (NO box around it!)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Image(
                painter = painterResource(R.drawable.open_search_header_logo),
                contentDescription = "Open Search",
                contentScale = ContentScale.Fit,
                modifier = Modifier.height(30.dp),
            )
            // Compact offline status badge
            val badgeText = when {
                installedModules.isNotEmpty() -> "${installedModules.size} offline"
                brightKbServerUrl.isNotBlank() -> "BrightKB LAN"
                else -> "Offline ready"
            }
            val badgeColor = if (installedModules.isNotEmpty()) GreenReady else InkSecondary
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(CardDark)
                    .border(1.dp, BorderSubtle, RoundedCornerShape(50))
                    .clickable { tab = 1 }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(badgeColor),
                )
                Spacer(Modifier.width(6.dp))
                Text(badgeText, color = InkPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }

        // Clean 2-tab pill switcher: Search | Modules
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(CardDark)
                .border(1.dp, BorderSubtle, RoundedCornerShape(14.dp))
                .padding(4.dp),
        ) {
            TabPill(
                label = "Search",
                selected = tab == 0,
                modifier = Modifier.weight(1f),
                onClick = { tab = 0 },
            )
            TabPill(
                label = if (installedModules.isEmpty()) "Modules (Get Packs)" else "Modules (${installedModules.size})",
                selected = tab == 1,
                modifier = Modifier.weight(1f),
                onClick = { tab = 1 },
            )
        }

        // Global download progress bar (visible on either tab!)
        activeDownload?.let { prog ->
            DownloadBanner(
                progress = prog,
                queuedCount = downloadQueue.size,
                onCancel = { cancelActiveDownload() },
            )
        }
        if (importingZim) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(CardElevated)
                    .border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), color = CrimsonAccent, strokeWidth = 2.dp)
                Text("Importing local .zim file…", color = InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }

        Spacer(Modifier.height(10.dp))

        if (tab == 0) {
            SearchTabContent(
                query = query,
                onQueryChange = {
                    query = it
                    if (it.isBlank()) {
                        stopLocalAiSearch()
                        aiResult = null
                        aiStreamText = ""
                        aiTopics = emptyList()
                        aiError = null
                        brightKbAnswer = null
                        brightKbAskError = null
                        // Also cancel any in-flight BrightKB request so a late answer
                        // cannot land after the query was cleared.
                        brightKbToken++
                        brightKbJob?.cancel()
                        brightKbJob = null
                        brightKbAsking = false
                    }
                },
                onSubmitSearch = {
                    keyboard?.hide()
                    if (query.trim().length >= 2) {
                        BrightKbBridge.addRecentQuery(ctx, query.trim())
                        recentQueries = BrightKbBridge.getRecentQueries(ctx)
                        if (aiMode != OpenSearchAi.AiMode.INSTANT) {
                            runLocalAiSearch(aiMode, query)
                        }
                        if (brightKbServerUrl.isNotBlank()) {
                            askBrightKb(query)
                        }
                    }
                },
                aiMode = aiMode,
                quickReady = quickReady,
                betterReady = betterReady,
                onSelectAiMode = { mode ->
                    aiMode = mode
                    OpenSearchAi.setMode(ctx, mode)
                    quickReady = OpenSearchAi.isModelReady(ctx, OpenSearchAi.AiMode.QUICK)
                    betterReady = OpenSearchAi.isModelReady(ctx, OpenSearchAi.AiMode.BETTER)
                    if (mode == OpenSearchAi.AiMode.INSTANT) {
                        stopLocalAiSearch()
                        aiResult = null
                        aiStreamText = ""
                        aiError = null
                    } else if (query.trim().length >= 2 && OpenSearchAi.isModelReady(ctx, mode)) {
                        runLocalAiSearch(mode, query)
                    }
                },
                aiRunning = aiRunning,
                aiStage = aiStage,
                aiStreamText = aiStreamText,
                aiTopics = aiTopics,
                aiResult = aiResult,
                aiError = aiError,
                onAskLocalAi = { runLocalAiSearch(aiMode, query) },
                onStopLocalAi = { stopLocalAiSearch() },
                onDownloadAiModel = { mode ->
                    OpenSearchAi.modelFor(mode)?.let { m ->
                        WritingTools.startDownload(ctx, m)
                    }
                },
                onSendAiToOpenRead = { qTitle, answerBody ->
                    scope.launch { sendToOpenRead(ctx, qTitle, "$qTitle\n\n$answerBody") }
                },
                onCopyAiAnswer = { qTitle, answerBody -> copyToClipboard(ctx, qTitle, answerBody) },
                installedModules = installedModules,
                loadingModules = loadingModules,
                selectedModulePath = selectedModulePath,
                onSelectModule = { selectedModulePath = it },
                searching = searching,
                loadingArticle = loadingArticle,
                searchHits = searchHits,
                sampleHits = sampleHits,
                recentQueries = recentQueries,
                brightKbServerUrl = brightKbServerUrl,
                brightKbAsking = brightKbAsking,
                brightKbAnswer = brightKbAnswer,
                brightKbAskError = brightKbAskError,
                onAskBrightKb = { askBrightKb(query) },
                onSendBrightKbToOpenRead = { ans ->
                    scope.launch { sendToOpenRead(ctx, ans.query, "${ans.query}\n\n${ans.answerText}") }
                },
                onCopyBrightKb = { ans -> copyToClipboard(ctx, ans.query, ans.answerText) },
                onOpenHit = { openArticleFromHit(it) },
                onGoToModules = { tab = 1 },
                onQuickDownloadFeatured = { pack ->
                    startDownload(
                        packId = pack.id,
                        title = pack.title,
                        urlResolver = { OpenSearchCatalog.resolveFeaturedDownloadUrl(pack) },
                        localFileName = pack.localFileName,
                    )
                },
            )
        } else {
            ModulesTabContent(
                installedModules = installedModules,
                activeDownload = activeDownload,
                queuedPackIds = downloadQueue.map { it.packId },
                onCancelActiveDownload = { cancelActiveDownload() },
                onRemoveQueued = { removeQueuedDownload(it) },
                onDeleteModule = { pendingDelete = it },
                onImportLocalZim = { importLauncher.launch(arrayOf("*/*")) },
                onDownloadFeatured = { pack ->
                    startDownload(
                        packId = pack.id,
                        title = pack.title,
                        urlResolver = { OpenSearchCatalog.resolveFeaturedDownloadUrl(pack) },
                        localFileName = pack.localFileName,
                    )
                },
                catalogQuery = catalogQuery,
                onCatalogQueryChange = { catalogQuery = it },
                catalogSearching = catalogSearching,
                catalogResults = catalogResults,
                catalogError = catalogError,
                onSearchCatalog = {
                    val q = catalogQuery.trim()
                    if (q.isNotBlank()) {
                        keyboard?.hide()
                        scope.launch {
                            catalogSearching = true
                            catalogError = null
                            try {
                                OpenSearchCatalog.searchKiwixCatalog(q)
                                    .onSuccess { catalogResults = it }
                                    .onFailure { catalogError = it.message ?: "Couldn't reach Kiwix library" }
                            } finally {
                                // Cancellation-safe: a cancelled search must never freeze the spinner.
                                catalogSearching = false
                            }
                        }
                    }
                },
                onDownloadCatalogPack = { pack ->
                    startDownload(
                        packId = pack.id,
                        title = pack.title,
                        urlResolver = { pack.downloadUrl },
                        localFileName = pack.fileName,
                    )
                },
                brightKbFeed = brightKbFeed,
                brightKbLoadingFeed = brightKbLoadingFeed,
                brightKbFeedError = brightKbFeedError,
                onRefreshBrightKbFeed = {
                    scope.launch {
                        brightKbLoadingFeed = true
                        brightKbFeedError = null
                        try {
                            BrightKbBridge.fetchLiveCatalog()
                                .onSuccess { brightKbFeed = it }
                                .onFailure { brightKbFeedError = it.message ?: "Offline" }
                        } finally {
                            // Cancellation-safe: a cancelled refresh must never freeze the flag true.
                            brightKbLoadingFeed = false
                        }
                    }
                },
                brightKbServerUrl = brightKbServerUrl,
                onBrightKbServerUrlChange = { brightKbServerUrl = it },
                brightKbStatus = brightKbStatus,
                onSaveAndTestBrightKb = {
                    val clean = brightKbServerUrl.trim()
                    BrightKbBridge.setServerUrl(ctx, clean)
                    if (clean.isBlank()) {
                        brightKbStatus = "BrightKB LAN bridge cleared"
                    } else {
                        scope.launch {
                            brightKbStatus = "Testing connection…"
                            BrightKbBridge.testConnection(clean)
                                .onSuccess { brightKbStatus = it }
                                .onFailure { brightKbStatus = "Couldn't connect: ${it.message}" }
                        }
                    }
                },
            )
        }
    }

    pendingDelete?.let { mod ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = CardDark,
            title = { Text("Delete offline pack?", color = InkPrimary, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "Remove \"${mod.title}\" (${OpenSearchCatalog.formatSize(mod.sizeBytes)}) from your phone? You can always re-download it later.",
                    color = InkSecondary,
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                    onClick = {
                        val target = mod
                        pendingDelete = null
                        scope.launch {
                            OpenSearchCatalog.deleteModule(target.file)
                            refreshInstalled()
                            Toast.makeText(ctx, "Deleted ${target.title}", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel", color = InkSecondary) }
            },
        )
    }
}

@Composable
private fun TabPill(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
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
private fun DownloadBanner(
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchTabContent(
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
    selectedModulePath: String?,
    onSelectModule: (String?) -> Unit,
    searching: Boolean,
    loadingArticle: Boolean,
    searchHits: List<ZimReader.SearchHit>,
    sampleHits: List<ZimReader.SearchHit>,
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
) {
    Column(Modifier.fillMaxSize()) {
        // Search Input Bar + explicit Ask / Search action
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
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

        // 3-Way Local Search Mode Selector: ⚡ Instant | ✨ Quick 1.5B | 🧠 Better 4B
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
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

        // Module filter pills (when multiple offline modules are installed)
        if (installedModules.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChipPill(
                    label = "All (${installedModules.size})",
                    selected = selectedModulePath == null,
                    onClick = { onSelectModule(null) },
                )
                installedModules.forEach { mod ->
                    FilterChipPill(
                        label = mod.title,
                        selected = selectedModulePath == mod.file.absolutePath,
                        onClick = { onSelectModule(mod.file.absolutePath) },
                    )
                }
            }
        }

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

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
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
                            onAsk = onAskLocalAi,
                            onStop = onStopLocalAi,
                            onOpenSource = onOpenHit,
                            onSendToOpenRead = onSendAiToOpenRead,
                            onCopy = onCopyAiAnswer,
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
                        Text("Recent searches", color = InkSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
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
                    }
                }

                // Sample articles from installed packs
                if (sampleHits.isNotEmpty()) {
                    item(key = "explore_header") {
                        Spacer(Modifier.height(4.dp))
                        Text("Explore your offline library", color = InkSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    items(sampleHits, key = { "sample_${it.moduleFile.name}_${it.entryIndex}" }) { hit ->
                        SearchHitCard(hit = hit, onClick = { onOpenHit(hit) })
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
                    items(searchHits, key = { "${it.moduleFile.name}_${it.entryIndex}" }) { hit ->
                        SearchHitCard(hit = hit, onClick = { onOpenHit(hit) })
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterChipPill(label: String, selected: Boolean, onClick: () -> Unit) {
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
private fun SearchHitCard(hit: ZimReader.SearchHit, onClick: () -> Unit) {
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
    onAsk: () -> Unit,
    onStop: () -> Unit,
    onOpenSource: (ZimReader.SearchHit) -> Unit,
    onSendToOpenRead: (String, String) -> Unit,
    onCopy: (String, String) -> Unit,
) {
    val activeBody = streamText.ifBlank { result?.answerText.orEmpty() }
    val activeSources = result?.sources.orEmpty()
    val matchesCurrentQuery = result != null && result.query.equals(query, ignoreCase = true) && result.mode == aiMode

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardElevated)
            .border(1.dp, CrimsonAccent.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
            .padding(14.dp),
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
            Text(
                text = activeBody,
                color = InkPrimary,
                fontSize = 14.5.sp,
                lineHeight = 22.sp,
            )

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

            if (!running) {
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onSendToOpenRead(result?.query ?: query, activeBody) },
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonAccent),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text("📖 Send to Open Read", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = { onCopy(result?.query ?: query, activeBody) },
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArticleReaderView(
    article: ZimReader.ArticleContent,
    loadingNext: Boolean,
    canGoBackInHistory: Boolean,
    onBack: () -> Unit,
    onCloseAll: () -> Unit,
    onSendToOpenRead: () -> Unit,
    onCopy: () -> Unit,
    onOpenLink: (ZimReader.ArticleLink) -> Unit,
) {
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
            }

            items(article.blocks) { block ->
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

@Composable
private fun ModulesTabContent(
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
