// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import android.app.Activity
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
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
import androidx.core.view.WindowCompat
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import helium314.keyboard.latin.R
import helium314.keyboard.latin.WritingTools
import helium314.keyboard.media.ImageThemes
import helium314.keyboard.tts.BookReaderActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Open Search (test 455, Jarrod): 100% free offline knowledge search app inside O-Board.
 * Runs in its own isolated :search process so reading big .zim knowledge bases never slows typing.
 */
class OpenSearchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        OpenSearchIconWidget.refreshAll(this)
        // R13-2: Open Search follows Open Chat's theme picker (ImageThemes.KEY_SEARCH) live.
        val pageTheme = applyOpenSearchTheme(this)
        window.statusBarColor = pageTheme.bg
        window.navigationBarColor = pageTheme.bg
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = !pageTheme.dark
        insetsController.isAppearanceLightNavigationBars = !pageTheme.dark
        setContent {
            val scheme = if (pageTheme.dark) {
                darkColorScheme(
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
            } else {
                lightColorScheme(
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
            }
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

    // Horizontal pager keeps swipe navigation in sync with the tab pills (two-way).
    val pagerState = rememberPagerState(pageCount = { 2 })
    LaunchedEffect(pagerState.currentPage) { tab = pagerState.currentPage }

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
                list.take(4).flatMap { mod ->
                    OpenSearchCatalog.getOrOpenReader(mod.file)
                        ?.sampleArticles(6)
                        .orEmpty()
                        .filter { ZimReader.isUsefulBrowseTitle(it.title, it.url) }
                        .take(3)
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
                        .clickable { scope.launch { pagerState.animateScrollToPage(1) } }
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
                Spacer(Modifier.width(10.dp))
                // 🎨 theme picker — Open Chat's shared theme system (R13-2)
                Text(
                    text = "🎨",
                    fontSize = 20.sp,
                    modifier = Modifier
                        .semantics { contentDescription = "Themes" }
                        .clickable { (ctx as? Activity)?.let { ImageThemes.pick(it, ImageThemes.KEY_SEARCH) } },
                )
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
                onClick = { scope.launch { pagerState.animateScrollToPage(0) } },
            )
            TabPill(
                label = if (installedModules.isEmpty()) "Modules (Get Packs)" else "Modules (${installedModules.size})",
                selected = tab == 1,
                modifier = Modifier.weight(1f),
                onClick = { scope.launch { pagerState.animateScrollToPage(1) } },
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

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) { page ->
            if (page == 0) {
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
                    onGoToModules = { scope.launch { pagerState.animateScrollToPage(1) } },
                    onRemoveRecentQueries = { toRemove ->
                        BrightKbBridge.removeRecentQueries(ctx, toRemove)
                        recentQueries = BrightKbBridge.getRecentQueries(ctx)
                    },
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
