// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.torrent

import android.Manifest
import android.app.DownloadManager
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import helium314.keyboard.latin.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Open Torrent — 2-tab BitTorrent Search & Downloader built into Open Hub.
 * Runs in the isolated `:torrent` process so O-Board keyboard stays fast & lightweight.
 */
class OpenTorrentActivity : ComponentActivity() {

    private var initialTab by mutableIntStateOf(0) // 0 = Search, 1 = Downloads

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        TorrentEngine.ensureStarted(this)
        OpenTorrentIconWidget.refreshAll(this)
        handleIncomingIntent(intent)

        setContent {
            OpenTorrentApp(initialTab = initialTab, onTabChanged = { initialTab = it })
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        TorrentEngine.uiInForeground = true
    }

    override fun onPause() {
        TorrentEngine.uiInForeground = false
        super.onPause()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val data: Uri = intent?.data ?: return
        val scheme = data.scheme?.lowercase() ?: return
        when (scheme) {
            "magnet" -> {
                initialTab = 1
                TorrentEngine.addLink(this, data.toString()) { res ->
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            res.getOrElse { it.message ?: "Could not add magnet link" },
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
            "content", "file" -> {
                initialTab = 1
                runCatching {
                    contentResolver.openInputStream(data)?.use {
                        TorrentEngine.readBoundedBytes(it, TorrentEngine.MAX_TORRENT_BYTES)
                    }
                }.getOrNull()?.let { bytes ->
                    TorrentEngine.addTorrentBytes(this, bytes) { res ->
                        runOnUiThread {
                            Toast.makeText(
                                this,
                                res.getOrElse { it.message ?: "Could not read .torrent file" },
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenTorrentApp(initialTab: Int, onTabChanged: (Int) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(TorrentPrefs.load(ctx)) }
    val accent = Color(TorrentPrefs.ACCENT_COLORS[settings.accentIndex.coerceIn(0, TorrentPrefs.ACCENT_COLORS.lastIndex)])
    val bg = Color(0xFF141519)
    val cardBg = Color(0xFF1E2028)
    val dim = Color.White.copy(alpha = 0.62f)

    val torrents by TorrentEngine.torrents.collectAsState()
    val engineStatus by TorrentEngine.status.collectAsState()

    var activeTab by remember(initialTab) { mutableIntStateOf(initialTab) }
    var showSettings by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<TorrentItem?>(null) }

    // Hoisted Search tab state so switching between Search <-> Downloads never resets your search (test 437, Jarrod)
    var searchQuery by remember { mutableStateOf("") }
    var searchCategory by remember { mutableStateOf(SearchCategory.ALL) }
    var searchSort by remember { mutableStateOf(SearchSort.POPULAR) }
    var trendingMode by remember { mutableStateOf(false) }
    var searchResultsByCat by remember { mutableStateOf<Map<SearchCategory, List<TorrentSearchResult>>>(emptyMap()) }
    var searchingCats by remember { mutableStateOf<Set<SearchCategory>>(emptySet()) }
    var searchedCats by remember { mutableStateOf<Set<SearchCategory>>(emptySet()) }
    var lastRunQuery by remember { mutableStateOf("") }

    fun runSearchFor(cat: SearchCategory, force: Boolean = false, trending: Boolean = trendingMode) {
        val q = searchQuery.trim()
        val isTrending = trending || q.isEmpty()
        val effectiveKey = if (isTrending) "__TRENDING__" else q
        val queryChanged = effectiveKey != lastRunQuery
        if (queryChanged || force) {
            lastRunQuery = effectiveKey
            if (queryChanged) {
                searchResultsByCat = emptyMap()
                searchedCats = emptySet()
            }
        } else if (cat in searchedCats || cat in searchingCats) {
            return
        }
        searchingCats = searchingCats + cat
        searchedCats = searchedCats + cat
        val curSort = searchSort
        val curSettings = settings
        scope.launch {
            val found = if (isTrending) {
                TorrentSearchEngine.trending(cat, curSort, curSettings)
            } else {
                TorrentSearchEngine.search(q, cat, curSort, curSettings)
            }
            if (lastRunQuery == effectiveKey && searchSort == curSort) {
                searchResultsByCat = searchResultsByCat + (cat to found)
            }
            searchingCats = searchingCats - cat
        }
    }

    // Request POST_NOTIFICATIONS on Android 13+ so the foreground download progress card is visible
    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val torrentFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openInputStream(uri)?.use {
                        TorrentEngine.readBoundedBytes(it, TorrentEngine.MAX_TORRENT_BYTES)
                    }
                }.getOrNull()
            }
            if (bytes != null) {
                TorrentEngine.addTorrentBytes(ctx, bytes) { res ->
                    scope.launch(Dispatchers.Main) {
                        Toast.makeText(ctx, res.getOrElse { it.message ?: "Invalid .torrent file" }, Toast.LENGTH_SHORT).show()
                        if (res.isSuccess) {
                            activeTab = 1
                            onTabChanged(1)
                        }
                    }
                }
            } else {
                Toast.makeText(ctx, "Could not read file", Toast.LENGTH_SHORT).show()
            }
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = accent,
            background = bg,
            surface = cardBg,
            surfaceVariant = Color(0xFF282B36),
        )
    ) {
        Surface(Modifier.fillMaxSize(), color = bg) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                // ---- TOP HEADER ----
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            painter = painterResource(R.drawable.open_torrent_header_logo),
                            contentDescription = "Open Torrent",
                            modifier = Modifier.height(38.dp),
                            contentScale = ContentScale.FillHeight,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "OPEN ",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 0.7.sp,
                            color = Color(0xFFA6FF00),
                            maxLines = 1,
                        )
                        Text(
                            "TORRENT",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.5.sp,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (engineStatus.totalDownloadBps > 0L || engineStatus.totalUploadBps > 0L) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(accent.copy(alpha = 0.14f))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                "↓ ${TorrentEngine.formatSpeed(engineStatus.totalDownloadBps, settings.speedUnitsMbps)}",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accent,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(cardBg)
                            .clickable { showAddDialog = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("+", fontSize = 22.sp, fontWeight = FontWeight.Medium, color = accent)
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(cardBg)
                            .clickable { showSettings = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("⚙", fontSize = 18.sp, color = Color.White)
                    }
                }
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

                // ---- BODY ----
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (activeTab == 0) {
                        SearchTab(
                            query = searchQuery,
                            onQueryChange = {
                                searchQuery = it
                                if (it.isNotBlank()) trendingMode = false
                            },
                            category = searchCategory,
                            onCategoryChange = { cat ->
                                searchCategory = cat
                                if (trendingMode || searchQuery.isNotBlank()) runSearchFor(cat)
                            },
                            sort = searchSort,
                            onSortChange = { s ->
                                searchSort = s
                                searchResultsByCat = emptyMap()
                                searchedCats = emptySet()
                                if (trendingMode || searchQuery.isNotBlank()) runSearchFor(searchCategory, force = true)
                            },
                            trendingMode = trendingMode,
                            onTrending = {
                                trendingMode = true
                                searchQuery = ""
                                runSearchFor(searchCategory, force = true, trending = true)
                            },
                            resultsByCat = searchResultsByCat,
                            searchingCats = searchingCats,
                            searchedCats = searchedCats,
                            onSearch = {
                                val empty = searchQuery.trim().isEmpty()
                                trendingMode = empty
                                runSearchFor(searchCategory, force = true, trending = empty)
                            },
                            accent = accent,
                            cardBg = cardBg,
                            dim = dim,
                            onDownload = { result ->
                                activeTab = 1
                                onTabChanged(1)
                                Toast.makeText(ctx, "Starting: ${result.title}", Toast.LENGTH_SHORT).show()
                                TorrentEngine.addLink(ctx, result.downloadUrl, result.title) { res ->
                                    scope.launch(Dispatchers.Main) {
                                        if (res.isFailure) {
                                            Toast.makeText(
                                                ctx,
                                                res.exceptionOrNull()?.message ?: "Download failed",
                                                Toast.LENGTH_LONG,
                                            ).show()
                                        }
                                    }
                                }
                            },
                            onOpenSources = { showSettings = true },
                        )
                    } else {
                        DownloadsTab(
                            torrents = torrents,
                            status = engineStatus,
                            settings = settings,
                            accent = accent,
                            cardBg = cardBg,
                            dim = dim,
                            onAddMagnet = { showAddDialog = true },
                            onPickFile = { torrentFilePicker.launch(arrayOf("*/*")) },
                            onRequestDelete = { deleteTarget = it },
                        )
                    }
                }

                // ---- 2-TAB BOTTOM BAR: SEARCH | DOWNLOADS ----
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1A1C22))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BottomTabPill(
                        label = "🔍  Search",
                        selected = activeTab == 0,
                        accent = accent,
                        modifier = Modifier.weight(1f),
                        onClick = { activeTab = 0; onTabChanged(0) },
                    )
                    val dlLabel = if (torrents.isNotEmpty()) {
                        "⬇  Downloads (${torrents.size})"
                    } else {
                        "⬇  Downloads"
                    }
                    BottomTabPill(
                        label = dlLabel,
                        selected = activeTab == 1,
                        accent = accent,
                        modifier = Modifier.weight(1f),
                        onClick = { activeTab = 1; onTabChanged(1) },
                    )
                }
            }

            // ---- ADD MAGNET / .TORRENT DIALOG ----
            if (showAddDialog) {
                var linkText by remember { mutableStateOf("") }
                AlertDialog(
                    onDismissRequest = { showAddDialog = false },
                    title = { Text("Add Download", fontWeight = FontWeight.Bold) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = linkText,
                                onValueChange = { linkText = it },
                                label = { Text("Magnet link or .torrent URL") },
                                placeholder = { Text("magnet:?xt=urn:btih:…") },
                                maxLines = 3,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                                        if (clip.isNotBlank()) linkText = clip.trim()
                                        else Toast.makeText(ctx, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.weight(1f),
                                ) { Text("📋 Paste") }
                                OutlinedButton(
                                    onClick = {
                                        showAddDialog = false
                                        torrentFilePicker.launch(arrayOf("*/*"))
                                    },
                                    modifier = Modifier.weight(1f),
                                ) { Text("📄 .torrent File") }
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                val trimmed = linkText.trim()
                                if (trimmed.isEmpty()) return@Button
                                showAddDialog = false
                                TorrentEngine.addLink(ctx, trimmed) { res ->
                                    scope.launch(Dispatchers.Main) {
                                        Toast.makeText(ctx, res.getOrElse { it.message ?: "Failed to add" }, Toast.LENGTH_SHORT).show()
                                        if (res.isSuccess) {
                                            activeTab = 1
                                            onTabChanged(1)
                                        }
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = accent),
                        ) { Text("Download", color = Color.Black, fontWeight = FontWeight.Bold) }
                    },
                    dismissButton = {
                        TextButton({ showAddDialog = false }) { Text("Cancel") }
                    },
                )
            }

            // ---- DELETE CONFIRMATION DIALOG ----
            deleteTarget?.let { item ->
                var deleteFiles by remember(item.hash) { mutableStateOf(false) }
                AlertDialog(
                    onDismissRequest = { deleteTarget = null },
                    title = { Text("Remove Torrent", fontWeight = FontWeight.Bold) },
                    text = {
                        Column {
                            Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(10.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.clickable { deleteFiles = !deleteFiles },
                            ) {
                                Checkbox(checked = deleteFiles, onCheckedChange = { deleteFiles = it })
                                Text("Also delete downloaded files", fontSize = 14.sp)
                            }
                        }
                    },
                    confirmButton = {
                        TextButton({
                            TorrentEngine.remove(ctx, item.hash, deleteFiles)
                            deleteTarget = null
                        }) { Text("Remove", color = Color(0xFFFF6B6B), fontWeight = FontWeight.Bold) }
                    },
                    dismissButton = {
                        TextButton({ deleteTarget = null }) { Text("Cancel") }
                    },
                )
            }

            // ---- SETTINGS SHEET ----
            if (showSettings) {
                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ModalBottomSheet(
                    onDismissRequest = { showSettings = false },
                    sheetState = sheetState,
                    containerColor = bg,
                ) {
                    SettingsSheetContent(
                        settings = settings,
                        accent = accent,
                        cardBg = cardBg,
                        dim = dim,
                        downloadFolder = TorrentPrefs.downloadDir(ctx).absolutePath,
                        onUpdate = { updated ->
                            settings = updated
                            TorrentEngine.applySettings(ctx, updated)
                        },
                        onClose = { showSettings = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomTabPill(
    label: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) accent.copy(alpha = 0.20f) else Color.Transparent)
            .border(
                width = if (selected) 1.dp else 0.dp,
                color = if (selected) accent.copy(alpha = 0.55f) else Color.Transparent,
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onClick)
            .padding(vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 14.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) accent else Color.White.copy(alpha = 0.72f),
        )
    }
}

// =========================================================================
// TAB 1: SEARCH (preserves state across tab switches + swipeable category pager)
// =========================================================================
@Composable
private fun SearchTab(
    query: String,
    onQueryChange: (String) -> Unit,
    category: SearchCategory,
    onCategoryChange: (SearchCategory) -> Unit,
    sort: SearchSort,
    onSortChange: (SearchSort) -> Unit,
    trendingMode: Boolean,
    onTrending: () -> Unit,
    resultsByCat: Map<SearchCategory, List<TorrentSearchResult>>,
    searchingCats: Set<SearchCategory>,
    searchedCats: Set<SearchCategory>,
    onSearch: () -> Unit,
    accent: Color,
    cardBg: Color,
    dim: Color,
    onDownload: (TorrentSearchResult) -> Unit,
    onOpenSources: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val categories = SearchCategory.entries
    val pagerState = rememberPagerState(
        initialPage = categories.indexOf(category).coerceAtLeast(0),
        pageCount = { categories.size },
    )

    // Sync swipe gestures in HorizontalPager -> active category chip & search
    LaunchedEffect(pagerState.currentPage) {
        val swipedCat = categories[pagerState.currentPage]
        if (swipedCat != category) {
            onCategoryChange(swipedCat)
        }
    }

    fun triggerSearch() {
        keyboard?.hide()
        onSearch()
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Spacer(Modifier.height(10.dp))

        // Search input row
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Search books, audiobooks, music, software…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { triggerSearch() }),
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        Text(
                            "✕",
                            color = dim,
                            modifier = Modifier.clickable { onQueryChange("") }.padding(8.dp),
                        )
                    }
                },
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { triggerSearch() },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = accent),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            ) {
                Text("Go", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        }

        Spacer(Modifier.height(10.dp))

        // Category chips (tap OR swipe left/right below to switch)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            categories.forEachIndexed { idx, cat ->
                val sel = idx == pagerState.currentPage
                Box(
                    Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (sel) accent else cardBg)
                        .clickable {
                            scope.launch { pagerState.animateScrollToPage(idx) }
                            if (cat != category) onCategoryChange(cat)
                        }
                        .padding(horizontal = 13.dp, vertical = 7.dp),
                ) {
                    Text(
                        cat.label,
                        fontSize = 13.sp,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                        color = if (sel) Color.Black else Color.White.copy(alpha = 0.85f),
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Trending + Sort filter row + Custom Sources shortcut
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (trendingMode) accent else accent.copy(alpha = 0.16f))
                    .clickable {
                        keyboard?.hide()
                        onTrending()
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    "🔥 Trending",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (trendingMode) Color.Black else accent,
                )
            }
            for (s in SearchSort.entries) {
                val sel = s == sort
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (sel) accent.copy(alpha = 0.22f) else Color.Transparent)
                        .clickable { onSortChange(s) }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    Text(
                        s.label,
                        fontSize = 12.sp,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                        color = if (sel) accent else dim,
                    )
                }
            }
            Text(
                "+ Sources",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onOpenSources).padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }

        Spacer(Modifier.height(8.dp))

        // Swipeable pager across categories (test 437, Jarrod)
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { pageIdx ->
            val pageCat = categories[pageIdx]
            val pageResults = resultsByCat[pageCat].orEmpty()
            val isSearching = pageCat in searchingCats
            val hasSearched = pageCat in searchedCats

            if (isSearching) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = accent)
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (trendingMode) "Loading trending ${pageCat.label}…" else "Searching ${pageCat.label}…",
                            color = dim,
                            fontSize = 13.sp,
                        )
                    }
                }
            } else if (pageResults.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp),
                    ) {
                        Text(
                            if (!hasSearched) "Search ${pageCat.label}" else "No ${pageCat.label.lowercase()} found",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            if (!hasSearched) {
                                "Tap Trending for the most downloaded ${pageCat.label.lowercase()}, or type a keyword above. Swipe left/right between categories anytime."
                            } else {
                                "Swipe to another category, try another keyword, or add custom Torznab / RSS sources in Settings."
                            },
                            fontSize = 13.sp,
                            color = dim,
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = {
                                keyboard?.hide()
                                onTrending()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = accent),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text("🔥 Browse Trending ${pageCat.label}", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = onOpenSources) {
                            Text("Manage Search Sources", color = accent)
                        }
                    }
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    items(pageResults, key = { "${pageCat.name}:${it.id}" }) { item ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(cardBg)
                                .padding(12.dp),
                        ) {
                            Text(
                                item.title,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (item.creator.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(item.creator, fontSize = 12.sp, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(accent.copy(alpha = 0.16f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text(item.source, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = accent)
                                    }
                                    if (item.sizeBytes > 0L) {
                                        Text(TorrentEngine.formatBytes(item.sizeBytes), fontSize = 11.5.sp, color = dim)
                                    }
                                    if (item.seeders >= 0) {
                                        Text("↑${item.seeders}", fontSize = 11.5.sp, color = Color(0xFF4ADE80), fontWeight = FontWeight.SemiBold)
                                    } else if (item.downloads > 0L) {
                                        Text("⬇${item.downloads}", fontSize = 11.5.sp, color = dim)
                                    }
                                    if (item.dateLabel.isNotBlank()) {
                                        Text(item.dateLabel, fontSize = 11.sp, color = dim)
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Button(
                                    onClick = { onDownload(item) },
                                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text("⬇ Get", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// TAB 2: DOWNLOADS
// =========================================================================
@Composable
private fun DownloadsTab(
    torrents: List<TorrentItem>,
    status: EngineStatus,
    settings: TorrentSettings,
    accent: Color,
    cardBg: Color,
    dim: Color,
    onAddMagnet: () -> Unit,
    onPickFile: () -> Unit,
    onRequestDelete: (TorrentItem) -> Unit,
) {
    val ctx = LocalContext.current
    var filter by remember { mutableIntStateOf(0) } // 0 = All, 1 = Active, 2 = Completed
    val shown = remember(torrents, filter) {
        when (filter) {
            1 -> torrents.filter { !it.isFinished }
            2 -> torrents.filter { it.isFinished }
            else -> torrents
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        // Active guard banner (VPN Only / Wi-Fi Only / Power Saver)
        status.guardPauseReason?.let { reason ->
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFF59E0B).copy(alpha = 0.16f))
                    .border(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                Text("⚠ $reason", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFFCD34D))
            }
        }

        // Filter row + Pause All / Resume All
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("All", "Active", "Done").forEachIndexed { i, label ->
                    val sel = filter == i
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (sel) accent else cardBg)
                            .clickable { filter = i }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            label,
                            fontSize = 12.5.sp,
                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                            color = if (sel) Color.Black else Color.White.copy(alpha = 0.8f),
                        )
                    }
                }
            }
            if (torrents.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "⏸",
                        fontSize = 16.sp,
                        modifier = Modifier.clip(CircleShape).background(cardBg).clickable { TorrentEngine.pauseAll() }.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                    Text(
                        "▶",
                        fontSize = 16.sp,
                        color = accent,
                        modifier = Modifier.clip(CircleShape).background(cardBg).clickable { TorrentEngine.resumeAll() }.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (shown.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    Text("No downloads yet", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Search in the Search tab, paste a magnet link, or open a .torrent file.",
                        fontSize = 13.sp,
                        color = dim,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = onAddMagnet,
                            colors = ButtonDefaults.buttonColors(containerColor = accent),
                        ) { Text("🧲 Magnet Link", color = Color.Black, fontWeight = FontWeight.Bold) }
                        OutlinedButton(onClick = onPickFile) {
                            Text("📄 .torrent File", color = Color.White)
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 14.dp),
            ) {
                items(shown, key = { it.hash }) { item ->
                    TorrentDownloadCard(
                        item = item,
                        settings = settings,
                        accent = accent,
                        cardBg = cardBg,
                        dim = dim,
                        onOpen = { openDownloadedItem(ctx, item) },
                        onSendToOpenRead = { sendToOpenRead(ctx, item) },
                        onDelete = { onRequestDelete(item) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TorrentDownloadCard(
    item: TorrentItem,
    settings: TorrentSettings,
    accent: Color,
    cardBg: Color,
    dim: Color,
    onOpen: () -> Unit,
    onSendToOpenRead: () -> Unit,
    onDelete: () -> Unit,
) {
    val pct = (item.progress * 100f).toInt().coerceIn(0, 100)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cardBg)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (settings.progressStyleCircle) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        progress = { item.progress },
                        modifier = Modifier.fillMaxSize(),
                        color = if (item.isFinished) Color(0xFF4ADE80) else accent,
                        trackColor = Color.White.copy(alpha = 0.12f),
                        strokeWidth = 4.dp,
                    )
                    Text("$pct%", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
                Spacer(Modifier.width(12.dp))
            }

            Column(Modifier.weight(1f)) {
                Text(
                    item.name,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                val dl = TorrentEngine.formatSpeed(item.downloadRateBps, settings.speedUnitsMbps)
                val ul = TorrentEngine.formatSpeed(item.uploadRateBps, settings.speedUnitsMbps)
                val eta = TorrentEngine.formatEta(item.etaSeconds)
                Text(
                    buildString {
                        append(item.stateLabel)
                        if (item.totalWantedBytes > 0L) {
                            append(" · ")
                            append(TorrentEngine.formatBytes(item.totalDoneBytes))
                            append(" / ")
                            append(TorrentEngine.formatBytes(item.totalWantedBytes))
                        }
                    },
                    fontSize = 12.sp,
                    color = dim,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    buildString {
                        append("↓ $dl  ↑ $ul  ·  S:${item.seeds} P:${item.peers}")
                        if (eta.isNotEmpty()) append("  ·  $eta")
                    },
                    fontSize = 11.5.sp,
                    color = if (item.isFinished) Color(0xFF4ADE80) else accent,
                )
                if (item.error.isNotBlank()) {
                    Text(item.error, fontSize = 11.sp, color = Color(0xFFFF6B6B), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        if (!settings.progressStyleCircle) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LinearProgressIndicator(
                    progress = { item.progress },
                    modifier = Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = if (item.isFinished) Color(0xFF4ADE80) else accent,
                    trackColor = Color.White.copy(alpha = 0.12f),
                )
                Text("$pct%", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
        }

        Spacer(Modifier.height(10.dp))
        val isBookDownload = remember(item.savePath, item.name, item.isFinished) {
            item.isFinished && findReadableBookFile(item) != null
        }
        val isAudioDownload = remember(item.savePath, item.name, item.isFinished) {
            item.isFinished && !isBookDownload && findAudiobookPath(item) != null
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!item.isFinished) {
                    SmallChipButton(
                        label = if (item.isPaused) "▶ Resume" else "⏸ Pause",
                        active = false,
                        accent = accent,
                        onClick = { TorrentEngine.togglePause(item.hash) },
                    )
                    SmallChipButton(
                        label = "Seq",
                        active = item.isSequential,
                        accent = accent,
                        onClick = { TorrentEngine.toggleSequential(item.hash) },
                    )
                }
                if (isBookDownload || isAudioDownload) {
                    SmallChipButton(
                        label = if (isAudioDownload) "🎧 Open Read" else "📖 Open Read",
                        active = true,
                        accent = accent,
                        onClick = onSendToOpenRead,
                    )
                }
                if (item.isFinished) {
                    SmallChipButton(
                        label = "📂 Open",
                        active = true,
                        accent = Color(0xFF4ADE80),
                        onClick = onOpen,
                    )
                }
            }
            SmallChipButton(
                label = "🗑",
                active = false,
                accent = Color(0xFFFF6B6B),
                onClick = onDelete,
            )
        }
    }
}

@Composable
private fun SmallChipButton(label: String, active: Boolean, accent: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (active) accent else Color.White.copy(alpha = 0.85f),
        )
    }
}

private val BOOK_EXTENSIONS = setOf("epub", "pdf", "txt", "docx", "md", "html", "htm", "rtf")
private val AUDIOBOOK_EXTENSIONS = setOf("m4b", "mp3", "m4a", "ogg", "opus", "wav", "flac", "aac")

private fun findReadableBookFile(item: TorrentItem): File? {
    val root = File(item.savePath, item.name)
    return when {
        root.isFile && root.extension.lowercase() in BOOK_EXTENSIONS -> root
        root.isDirectory -> root.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in BOOK_EXTENSIONS }
            .sortedBy {
                when (it.extension.lowercase()) {
                    "epub" -> 0
                    "pdf" -> 1
                    "docx" -> 2
                    "txt" -> 3
                    else -> 4
                }
            }
            .firstOrNull()
        else -> null
    }
}

private fun findAudiobookPath(item: TorrentItem): File? {
    val root = File(item.savePath, item.name)
    return when {
        root.isFile && root.extension.lowercase() in AUDIOBOOK_EXTENSIONS -> root
        root.isDirectory && root.walkTopDown().any { it.isFile && it.extension.lowercase() in AUDIOBOOK_EXTENSIONS } -> root
        else -> null
    }
}

private fun sendToOpenRead(ctx: Context, item: TorrentItem) {
    val bookFile = findReadableBookFile(item)
    if (bookFile != null) {
        runCatching {
            ctx.startActivity(
                Intent(ctx, helium314.keyboard.tts.BookReaderActivity::class.java)
                    .putExtra(helium314.keyboard.tts.BookReaderActivity.EXTRA_FILE_PATH, bookFile.absolutePath)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            Toast.makeText(ctx, "Couldn't open in Open Read: ${it.message}", Toast.LENGTH_SHORT).show()
        }
        return
    }
    val audioPath = findAudiobookPath(item)
    if (audioPath != null) {
        runCatching {
            ctx.startActivity(
                Intent(ctx, helium314.keyboard.tts.BookReaderActivity::class.java)
                    .putExtra(helium314.keyboard.tts.BookReaderActivity.EXTRA_AUDIOBOOK_PATH, audioPath.absolutePath)
                    .putExtra(helium314.keyboard.tts.BookReaderActivity.EXTRA_AUDIOBOOK_TITLE, item.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            Toast.makeText(ctx, "Couldn't open audiobook in Open Read: ${it.message}", Toast.LENGTH_SHORT).show()
        }
        return
    }
    Toast.makeText(ctx, "No eBook or audiobook file found in this download", Toast.LENGTH_SHORT).show()
}

private fun guessMime(ext: String): String = when (ext.lowercase()) {
    "pdf" -> "application/pdf"
    "epub" -> "application/epub+zip"
    "txt" -> "text/plain"
    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    "mp3" -> "audio/mpeg"
    "m4a", "m4b" -> "audio/mp4"
    "flac" -> "audio/flac"
    "ogg", "opus" -> "audio/ogg"
    "wav" -> "audio/wav"
    "mp4" -> "video/mp4"
    "mkv" -> "video/x-matroska"
    "webm" -> "video/webm"
    "zip" -> "application/zip"
    "apk" -> "application/vnd.android.package-archive"
    else -> "application/octet-stream"
}

/**
 * Ensures [targetFile] is visible inside public `Download/OpenTorrent/` (via MediaStore.Downloads on Android 10+,
 * zero extra permissions required!) so Samsung My Files & Android Files can navigate straight into that folder
 * without hitting Android 14's `/Android/data/` restriction (test 450, Jarrod).
 */
private fun ensureInPublicDownloads(ctx: Context, targetFile: File): Pair<String, String> {
    val pubDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    val pubDir = File(pubDownloads, "OpenTorrent")
    // Already in public external storage (outside /Android/data/)
    if (!targetFile.absolutePath.contains("/Android/data/")) {
        return (targetFile.parent ?: pubDir.absolutePath) to targetFile.absolutePath
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching {
            val resolver = ctx.contentResolver
            val relPath = "${Environment.DIRECTORY_DOWNLOADS}/OpenTorrent/"
            // Skip duplicate copy if already exported to Download/OpenTorrent/
            val existing = resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                arrayOf(targetFile.name, "Download/OpenTorrent%"),
                null,
            )?.use { c -> c.moveToFirst() } == true
            if (!existing) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, targetFile.name)
                    put(MediaStore.Downloads.MIME_TYPE, guessMime(targetFile.extension))
                    put(MediaStore.Downloads.RELATIVE_PATH, relPath)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    try {
                        resolver.openOutputStream(uri)?.use { out ->
                            targetFile.inputStream().use { inp -> inp.copyTo(out) }
                        }
                        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                    } catch (t: Throwable) {
                        runCatching { resolver.delete(uri, null, null) }
                    }
                }
            }
            return pubDir.absolutePath to File(pubDir, targetFile.name).absolutePath
        }
    }
    return (targetFile.parent ?: pubDir.absolutePath) to targetFile.absolutePath
}

private fun openDownloadedItem(ctx: Context, item: TorrentItem) {
    val root = File(item.savePath, item.name)
    val targetFile = when {
        root.isFile -> root
        root.isDirectory -> root.walkTopDown().filter { it.isFile }.maxByOrNull { it.length() }
        else -> null
    }
    val pubFolderFallback = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        "OpenTorrent",
    ).absolutePath

    // Copy to public Download/OpenTorrent/ off the UI thread if stored in /Android/data/, then launch Files app straight to it!
    Thread {
        val (folderPath, filePath) = if (targetFile != null) {
            ensureInPublicDownloads(ctx, targetFile)
        } else {
            (item.savePath.takeIf { !it.contains("/Android/data/") } ?: pubFolderFallback) to ""
        }

        android.os.Handler(android.os.Looper.getMainLooper()).post {
            // 1. Samsung My Files native deep-link straight to the folder & file (Galaxy S24 / One UI)
            val samsungIntent = Intent("samsung.myfiles.intent.action.LAUNCH_MY_FILES").apply {
                putExtra("samsung.myfiles.intent.extra.START_PATH", folderPath)
                if (filePath.isNotBlank()) {
                    putExtra("samsung.myfiles.intent.extra.SELECT_FILE_PATH", filePath)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { ctx.startActivity(samsungIntent) }.isSuccess) return@post

            // 2. Standard Android Files / DocumentsUI deep-link directly into Download/OpenTorrent
            val extRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
            val relPath = folderPath.removePrefix(extRoot).trim('/').ifBlank { "Download/OpenTorrent" }
            val docUri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$relPath")
            val docsIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { ctx.startActivity(docsIntent) }.isSuccess) return@post

            // 3. System Downloads folder
            val dlIntent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { ctx.startActivity(dlIntent) }.isSuccess) return@post

            // 4. Last resort: open the file directly with fixed `${packageName}.media` FileProvider
            if (targetFile != null) {
                runCatching {
                    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.media", targetFile)
                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, guessMime(targetFile.extension))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(Intent.createChooser(viewIntent, "Open ${targetFile.name}"))
                }.onFailure {
                    Toast.makeText(ctx, "Saved in: $folderPath", Toast.LENGTH_LONG).show()
                }
            } else {
                Toast.makeText(ctx, "Saved in: $folderPath", Toast.LENGTH_LONG).show()
            }
        }
    }.start()
}

// =========================================================================
// SETTINGS SHEET (matches Jarrod's screenshots: Power/Privacy, General, Bandwidth, Sources, Others)
// =========================================================================
@Composable
private fun SettingsSheetContent(
    settings: TorrentSettings,
    accent: Color,
    cardBg: Color,
    dim: Color,
    downloadFolder: String,
    onUpdate: (TorrentSettings) -> Unit,
    onClose: () -> Unit,
) {
    var showAdvanced by remember { mutableStateOf(false) }
    var showAddSource by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Settings", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
            TextButton(onClick = onClose) { Text("Done", color = accent, fontWeight = FontWeight.Bold) }
        }

        // ---- POWER & PRIVACY ----
        SettingsCard("POWER & PRIVACY", cardBg) {
            SettingsToggleRow(
                title = "Power Saver",
                subtitle = "Automatically suspend torrents when battery is low",
                checked = settings.powerSaver,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(powerSaver = it)) },
            )
            SettingsToggleRow(
                title = "Auto Shutdown",
                subtitle = "Save power & data — stop engine when downloads finish in background",
                checked = settings.autoShutdown,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(autoShutdown = it)) },
            )
            SettingsToggleRow(
                title = "Sequential download",
                subtitle = "Download pieces in order by default (also toggleable per torrent)",
                checked = settings.sequentialDefault,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(sequentialDefault = it)) },
            )
            SettingsToggleRow(
                title = "VPN Only",
                subtitle = "Download and upload only if VPN is connected",
                checked = settings.vpnOnly,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(vpnOnly = it)) },
            )
            SettingsToggleRow(
                title = "Hide Identity",
                subtitle = "Anonymous mode — strip client fingerprint & avoid local IP leaks",
                checked = settings.hideIdentity,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(hideIdentity = it)) },
            )
        }

        // ---- GENERAL ----
        SettingsCard("GENERAL", cardBg) {
            // Theme accent dots
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Theme", fontSize = 15.sp, color = Color.White, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TorrentPrefs.ACCENT_COLORS.forEachIndexed { idx, hex ->
                        val c = Color(hex)
                        val sel = idx == settings.accentIndex
                        Box(
                            Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(c)
                                .border(if (sel) 2.5.dp else 0.dp, Color.White, CircleShape)
                                .clickable { onUpdate(settings.copy(accentIndex = idx)) },
                        )
                    }
                }
            }
            // Progressbar Style: Circle | Bar
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Progressbar Style", fontSize = 15.sp, color = Color.White, fontWeight = FontWeight.Medium)
                SegmentedTwoPill(
                    left = "Circle",
                    right = "Bar",
                    leftSelected = settings.progressStyleCircle,
                    accent = accent,
                    onSelectLeft = { onUpdate(settings.copy(progressStyleCircle = true)) },
                    onSelectRight = { onUpdate(settings.copy(progressStyleCircle = false)) },
                )
            }
            // Advanced Features toggle
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { showAdvanced = !showAdvanced }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Advanced Features", fontSize = 15.sp, color = Color.White, fontWeight = FontWeight.Medium)
                Text(if (showAdvanced) "▲" else "▼", color = dim, fontSize = 13.sp)
            }
            if (showAdvanced) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Download folder:", fontSize = 12.sp, color = dim)
                    Text(downloadFolder, fontSize = 11.5.sp, color = accent)
                    SettingsToggleRow(
                        title = "Enable DHT",
                        subtitle = "Decentralized peer discovery (recommended)",
                        checked = settings.dhtEnabled,
                        accent = accent,
                        dim = dim,
                        onCheckedChange = { onUpdate(settings.copy(dhtEnabled = it)) },
                    )
                    var dlLimit by remember(settings.maxDownloadKbps) { mutableStateOf(if (settings.maxDownloadKbps == 0) "" else settings.maxDownloadKbps.toString()) }
                    var ulLimit by remember(settings.maxUploadKbps) { mutableStateOf(if (settings.maxUploadKbps == 0) "" else settings.maxUploadKbps.toString()) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = dlLimit,
                            onValueChange = {
                                dlLimit = it.filter(Char::isDigit)
                                onUpdate(settings.copy(maxDownloadKbps = dlLimit.toIntOrNull() ?: 0))
                            },
                            label = { Text("Max ↓ KB/s") },
                            placeholder = { Text("Unlimited") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = ulLimit,
                            onValueChange = {
                                ulLimit = it.filter(Char::isDigit)
                                onUpdate(settings.copy(maxUploadKbps = ulLimit.toIntOrNull() ?: 0))
                            },
                            label = { Text("Max ↑ KB/s") },
                            placeholder = { Text("Unlimited") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // ---- BANDWIDTH ----
        SettingsCard("BANDWIDTH", cardBg) {
            SettingsToggleRow(
                title = "Wi-Fi only",
                subtitle = "Download and upload only if Wi-Fi is connected",
                checked = settings.wifiOnly,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(wifiOnly = it)) },
            )
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Speed Units", fontSize = 15.sp, color = Color.White, fontWeight = FontWeight.Medium)
                SegmentedTwoPill(
                    left = "Mbps",
                    right = "MB/s",
                    leftSelected = settings.speedUnitsMbps,
                    accent = accent,
                    onSelectLeft = { onUpdate(settings.copy(speedUnitsMbps = true)) },
                    onSelectRight = { onUpdate(settings.copy(speedUnitsMbps = false)) },
                )
            }
        }

        // ---- SEARCH SOURCES (BUILT-IN + CUSTOM TORZNAB / RSS) ----
        SettingsCard("SEARCH SOURCES", cardBg) {
            SettingsToggleRow(
                title = "Internet Archive",
                subtitle = "Public-domain books, audiobooks, music, films & software",
                checked = settings.enableInternetArchive,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(enableInternetArchive = it)) },
            )
            SettingsToggleRow(
                title = "LibriVox",
                subtitle = "Free public-domain audiobooks",
                checked = settings.enableLibriVox,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(enableLibriVox = it)) },
            )
            SettingsToggleRow(
                title = "Project Gutenberg",
                subtitle = "75,000+ free public-domain EPUB & TXT books",
                checked = settings.enableGutenberg,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(enableGutenberg = it)) },
            )
            SettingsToggleRow(
                title = "Standard Ebooks",
                subtitle = "Proofread, cleanly formatted public-domain EPUBs",
                checked = settings.enableStandardEbooks,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(enableStandardEbooks = it)) },
            )
            SettingsToggleRow(
                title = "DOAB Books",
                subtitle = "Directory of Open Access Books — free textbooks & non-fiction",
                checked = settings.enableDoab,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(enableDoab = it)) },
            )
            SettingsToggleRow(
                title = "OpenStax Textbooks",
                subtitle = "Free peer-reviewed college & high-school PDF textbooks",
                checked = settings.enableOpenStax,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(enableOpenStax = it)) },
            )
            SettingsToggleRow(
                title = "arXiv Papers",
                subtitle = "Open-access science, math & computing papers (PDF)",
                checked = settings.enableArxiv,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(enableArxiv = it)) },
            )
            SettingsToggleRow(
                title = "Live Music Archive (etree)",
                subtitle = "Legal live concert recordings via BitTorrent",
                checked = settings.enableLiveMusicArchive,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(enableLiveMusicArchive = it)) },
            )
            SettingsToggleRow(
                title = "FOSS Torrents",
                subtitle = "Open-source apps, games & OS images via BitTorrent",
                checked = settings.enableFossTorrents,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(enableFossTorrents = it)) },
            )
            SettingsToggleRow(
                title = "Academic Torrents",
                subtitle = "Open research datasets & papers",
                checked = settings.enableAcademicTorrents,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(enableAcademicTorrents = it)) },
            )
            SettingsToggleRow(
                title = "LinuxTracker",
                subtitle = "Open-source Linux distributions",
                checked = settings.enableLinuxTracker,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(enableLinuxTracker = it)) },
            )
            if (settings.customSources.isNotEmpty()) {
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 4.dp))
                for (src in settings.customSources) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(src.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(src.url, fontSize = 11.5.sp, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Switch(
                            checked = src.enabled,
                            onCheckedChange = { en ->
                                onUpdate(settings.copy(customSources = settings.customSources.map {
                                    if (it.id == src.id) it.copy(enabled = en) else it
                                }))
                            },
                            colors = SwitchDefaults.colors(checkedTrackColor = accent),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "🗑",
                            fontSize = 16.sp,
                            modifier = Modifier.clickable {
                                onUpdate(settings.copy(customSources = settings.customSources.filterNot { it.id == src.id }))
                            }.padding(6.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = { showAddSource = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("+ Add Custom Torznab / RSS Source", color = accent, fontWeight = FontWeight.SemiBold)
            }
        }

        // ---- OTHERS ----
        SettingsCard("OTHERS", cardBg) {
            SettingsToggleRow(
                title = "Autostart",
                subtitle = "Resume downloads automatically after device restart",
                checked = settings.autostart,
                accent = accent,
                dim = dim,
                onCheckedChange = { onUpdate(settings.copy(autostart = it)) },
            )
        }
    }

    if (showAddSource) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        var apiKey by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddSource = false },
            title = { Text("Add Custom Search Source", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Add a Torznab (Jackett / Prowlarr) endpoint or RSS torrent feed URL.",
                        fontSize = 12.5.sp,
                        color = dim,
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Name") },
                        placeholder = { Text("e.g. My Jackett") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Torznab or RSS URL") },
                        placeholder = { Text("http://192.168.1.10:9117/api/v2.0/...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("API Key (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val n = name.trim()
                        val u = url.trim()
                        if (n.isNotEmpty() && u.isNotEmpty()) {
                            onUpdate(
                                settings.copy(
                                    customSources = settings.customSources + CustomSearchSource(
                                        name = n,
                                        url = u,
                                        apiKey = apiKey.trim(),
                                    )
                                )
                            )
                            showAddSource = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                ) { Text("Add", color = Color.Black, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton({ showAddSource = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun SettingsCard(header: String, cardBg: Color, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(cardBg)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(
            header,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White.copy(alpha = 0.55f),
            letterSpacing = 0.8.sp,
        )
        Spacer(Modifier.height(6.dp))
        content()
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    accent: Color,
    dim: Color,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White)
            Text(subtitle, fontSize = 12.sp, color = dim)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedTrackColor = accent),
        )
    }
}

@Composable
private fun SegmentedTwoPill(
    left: String,
    right: String,
    leftSelected: Boolean,
    accent: Color,
    onSelectLeft: () -> Unit,
    onSelectRight: () -> Unit,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(18.dp)),
    ) {
        Box(
            Modifier
                .background(if (leftSelected) accent.copy(alpha = 0.30f) else Color.Transparent)
                .clickable(onClick = onSelectLeft)
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Text(left, fontSize = 12.5.sp, fontWeight = if (leftSelected) FontWeight.Bold else FontWeight.Normal, color = Color.White)
        }
        Box(
            Modifier
                .background(if (!leftSelected) accent.copy(alpha = 0.30f) else Color.Transparent)
                .clickable(onClick = onSelectRight)
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Text(right, fontSize = 12.5.sp, fontWeight = if (!leftSelected) FontWeight.Bold else FontWeight.Normal, color = Color.White)
        }
    }
}
