// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.media

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** A pack offered in the sticker store. Every pack in the catalog is under a licence that allows sharing. */
data class StorePack(
    val id: String, val name: String, val author: String, val license: String, val credit: String,
    val count: Int, val featured: Boolean, val iconUrl: String, val zipUrl: String, val sizeKb: Int,
    val altUrl: String? = null, // folder of GIF copies, fetched one at a time when an app needs a GIF
    val tier: String = "free", // "free" or "pro"
    val whatsappUrl: String? = null, // WhatsApp-spec animated WebP ZIP (512x512, <=500 KB each)
    val extraZipUrls: List<String> = emptyList(),
    val extraWhatsappUrls: List<String> = emptyList(),
    val freeCount: Int = count,
    val proCount: Int = 0,
    val isMergedPro: Boolean = false,
) {
    val isPro: Boolean get() = tier.equals("pro", ignoreCase = true)
    val hasProBonus: Boolean get() = proCount > 0
}

/** The catalog lives on the repo's `stickers` branch, so packs can be added without a new app version. */
object StickerStore {
    private const val BASE = "https://raw.githubusercontent.com/jrod-86/open-keyboard/stickers/"

    fun catalog(): List<StorePack> {
        val json = JSONObject(String(Klipy.download(BASE + "catalog.json")))
        val packs = json.getJSONArray("packs")
        return (0 until packs.length()).map { i ->
            val p = packs.getJSONObject(i)
            StorePack(
                p.getString("id"), p.getString("name"), p.optString("author"), p.optString("license"),
                p.optString("credit"), p.optInt("count"), p.optBoolean("featured"),
                BASE + p.getString("icon"), BASE + p.getString("zip"), p.optInt("size") / 1024,
                p.optString("alt").takeIf { it.isNotEmpty() }?.let { BASE + it },
                p.optString("tier", "free").ifBlank { "free" },
                p.optString("whatsapp").takeIf { it.isNotEmpty() }?.let { BASE + it },
            )
        }
    }

    /**
     * Always combines any `<id>` (50 Free) + `<id>-pro` (50 Pro) pair into ONE single character row:
     * - On Free: shows `50 Free · +50 Pro` and lets the user get the 50 Free right away.
     * - On Pro: seamlessly upgrades that same row into a unified 100-sticker pack (`50 Free + 50 Pro`).
     */
    fun displayPacks(packs: List<StorePack>, isProUnlocked: Boolean): List<StorePack> {
        val proByBaseId = packs
            .filter { it.isPro && it.id.endsWith("-pro") }
            .associateBy { it.id.removeSuffix("-pro") }
        val consumedProIds = mutableSetOf<String>()
        val result = mutableListOf<StorePack>()
        for (p in packs) {
            if (p.id in consumedProIds) continue
            val proMate = if (!p.isPro) proByBaseId[p.id] else null
            if (proMate != null) {
                consumedProIds.add(proMate.id)
                if (isProUnlocked) {
                    result.add(
                        p.copy(
                            id = "${p.id}-full",
                            count = p.count + proMate.count,
                            tier = "pro",
                            credit = proMate.credit.ifBlank { p.credit },
                            sizeKb = p.sizeKb + proMate.sizeKb,
                            extraZipUrls = listOf(proMate.zipUrl),
                            extraWhatsappUrls = listOfNotNull(proMate.whatsappUrl),
                            freeCount = p.count,
                            proCount = proMate.count,
                            isMergedPro = true,
                        )
                    )
                } else {
                    result.add(
                        p.copy(
                            tier = "free",
                            credit = proMate.credit.ifBlank { p.credit },
                            freeCount = p.count,
                            proCount = proMate.count,
                            isMergedPro = false,
                        )
                    )
                }
            } else {
                result.add(p)
            }
        }
        return result
    }

    fun install(ctx: Context, pack: StorePack): Int {
        val urls = listOf(pack.zipUrl) + pack.extraZipUrls
        val streams = urls.map { Klipy.download(it).inputStream() }
        return StickerPacks.importZips(ctx, pack.name, streams, pack.id, pack.altUrl)
    }
}

class StickerStoreActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Theme { StoreScreen(onBack = { finish() }) } }
    }
}

private val iconCache = mutableMapOf<String, Bitmap>()

@Composable
private fun RemoteIcon(url: String) {
    val bmp by produceState(iconCache[url], url) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching { Klipy.download(url).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
        }?.also { iconCache[url] = it }
    }
    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.size(56.dp)) }
    }
}

@Composable
private fun LocalIcon(file: File?) {
    val bmp by produceState<Bitmap?>(null, file) {
        value = withContext(Dispatchers.IO) {
            file?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath, BitmapFactory.Options().apply { inSampleSize = 2 }) }.getOrNull() }
        }
    }
    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.size(56.dp)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StoreScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var catalog by remember { mutableStateOf<List<StorePack>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var installed by remember { mutableStateOf(StickerPacks.installedStoreIds(ctx)) }
    var local by remember { mutableStateOf(StickerPacks.packs(ctx)) }
    var search by remember { mutableStateOf("") }
    var proPromptPack by remember { mutableStateOf<StorePack?>(null) }
    var waPromptPack by remember { mutableStateOf<StorePack?>(null) }
    var waBusy by remember { mutableStateOf(false) }
    val busy = remember { mutableStateMapOf<String, Boolean>() }
    val hasWhatsApp = remember { WhatsAppStickerBridge.isWhatsAppInstalled(ctx) }
    val waLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val err = result.data?.getStringExtra("validation_error")
        statusMsg = when {
            !err.isNullOrBlank() -> "WhatsApp rejected pack: $err"
            result.resultCode == Activity.RESULT_OK -> "Added sticker pack to WhatsApp!"
            else -> statusMsg
        }
    }

    val billing = remember { StickerProBilling(ctx) { msg -> statusMsg = msg } }
    DisposableEffect(billing) {
        billing.start()
        onDispose { billing.end() }
    }
    val isProUnlocked by billing.isProUnlocked.collectAsState()
    val yearlyPrice by billing.yearlyPrice.collectAsState()
    val monthlyPrice by billing.monthlyPrice.collectAsState()

    fun refreshLocal() { installed = StickerPacks.installedStoreIds(ctx); local = StickerPacks.packs(ctx) }

    LaunchedEffect(Unit) {
        val result = withContext(Dispatchers.IO) { runCatching { StickerStore.catalog() } }
        result.onSuccess { catalog = it }.onFailure {
            Log.e("StickerStore", "catalog failed", it)
            error = "Couldn't load the sticker store. Check your internet connection."
        }
    }

    if (waPromptPack != null) {
        val target = waPromptPack!!
        val chunks = WhatsAppStickerBridge.chunkCount(target.count)
        AlertDialog(
            onDismissRequest = { if (!waBusy) waPromptPack = null },
            title = { Text("Add ${target.name} to WhatsApp") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (chunks > 1)
                            "Split evenly into $chunks parts of ${WhatsAppStickerProvider.MAX_PER_PACK} stickers for WhatsApp (max 30 per pack). Tap each part to add all ${target.count}:"
                        else
                            "Tap below to add ${target.name} directly into WhatsApp."
                    )
                    if (waBusy) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp))
                            Text("Preparing WhatsApp sticker pack…", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        for (idx in 0 until chunks) {
                            val startNum = idx * WhatsAppStickerProvider.MAX_PER_PACK + 1
                            val endNum = minOf((idx + 1) * WhatsAppStickerProvider.MAX_PER_PACK, target.count)
                            FilledTonalButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    waBusy = true
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            runCatching { WhatsAppStickerBridge.stageChunk(ctx, target, idx) }
                                        }
                                        waBusy = false
                                        res.onSuccess { (waId, waName) ->
                                            runCatching {
                                                waLauncher.launch(WhatsAppStickerBridge.buildEnablePackIntent(waId, waName))
                                            }.onFailure {
                                                statusMsg = "Couldn't open WhatsApp. Make sure WhatsApp is installed."
                                            }
                                        }.onFailure {
                                            Log.e("StickerStore", "WhatsApp export failed", it)
                                            statusMsg = "Couldn't prepare WhatsApp pack: ${it.message}"
                                        }
                                    }
                                },
                            ) {
                                Text(if (chunks > 1) "Add Part ${idx + 1} (stickers $startNum–$endNum)" else "Add to WhatsApp")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !waBusy, onClick = { waPromptPack = null }) { Text("Done") }
            },
        )
    }

    if (proPromptPack != null) {
        val target = proPromptPack!!
        val yPrice = yearlyPrice ?: "$14.99"
        val mPrice = monthlyPrice ?: "$2.99"
        AlertDialog(
            onDismissRequest = { proPromptPack = null },
            title = { Text("Open Hub Pro") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Unlock ${target.name} and every Pro animated sticker pack — Cheeky Couples, Overeating, Holidays & Top Meme Gags — plus all future Pro drops.")
                    Text("First 500 stickers + 50% of every new pack are always free. Cancel anytime.", style = MaterialTheme.typography.bodySmall)
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            proPromptPack = null
                            if (activity != null) billing.launchSubscription(activity, yearly = true)
                        },
                    ) {
                        Text("Start 28-day free trial · $yPrice/yr (Save 58%)")
                    }
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            proPromptPack = null
                            if (activity != null) billing.launchSubscription(activity, yearly = false)
                        },
                    ) {
                        Text("Monthly · $mPrice/mo")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    proPromptPack = null
                    billing.restorePurchases()
                }) { Text("Restore") }
            },
            dismissButton = {
                if (BuildConfig.DEBUG) {
                    TextButton(onClick = {
                        billing.setDebugProUnlocked(true)
                        proPromptPack = null
                        statusMsg = "Debug Pro unlocked — tap Get or WA to test Pro packs!"
                    }) { Text("Test Unlock") }
                }
            },
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Sticker store") },
                actions = {
                    if (isProUnlocked) {
                        Text(
                            "PRO ✓",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 16.dp),
                        )
                    } else {
                        TextButton(onClick = { billing.restorePurchases() }) { Text("Restore") }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            statusMsg?.let { msg ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { statusMsg = null }) { Text("OK") }
                }
            }
            TabRow(selectedTabIndex = tab) {
                listOf("Featured", "All", "Your stickers").forEachIndexed { i, title ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(title) })
                }
            }
            if (tab == 2) {
                LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                ctx.startActivity(Intent(ctx, GifSetupActivity::class.java))
                            }) { Text("Make your own pack") }
                        }
                    }
                    if (local.isEmpty()) item {
                        Text("No sticker packs yet. Download one from Featured or All, or make your own.", Modifier.padding(16.dp))
                    }
                    items(local, key = { it.absolutePath }) { pack ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            LocalIcon(StickerPacks.stickers(pack).firstOrNull())
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(pack.name, style = MaterialTheme.typography.titleMedium)
                                Text("${StickerPacks.stickers(pack).size} stickers", style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { StickerPacks.delete(pack); refreshLocal() }) { Text("Remove") }
                        }
                        HorizontalDivider()
                    }
                }
                return@Column
            }
            val list = catalog
            when {
                error != null -> Text(error!!, Modifier.padding(16.dp))
                list == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                else -> {
                    val displayList = remember(list, isProUnlocked) { StickerStore.displayPacks(list, isProUnlocked) }
                    val shown = if (tab == 0) displayList.filter { it.featured }
                        else displayList.filter { search.isBlank() || it.name.contains(search, true) || it.author.contains(search, true) }
                    LazyColumn(Modifier.fillMaxSize()) {
                        if (tab == 1) item {
                            OutlinedTextField(
                                value = search, onValueChange = { search = it }, singleLine = true,
                                label = { Text("Search for sticker packs") },
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                            )
                        }
                        items(shown, key = { it.id }) { pack ->
                            val locked = pack.isPro && !isProUnlocked
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RemoteIcon(pack.iconUrl)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            pack.name,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        val pillText = when {
                                            pack.isMergedPro -> "PRO ✓"
                                            pack.hasProBonus -> "50 FREE + PRO"
                                            pack.isPro -> "PRO"
                                            else -> null
                                        }
                                        if (pillText != null) {
                                            val isProStyle = pack.isPro || pack.isMergedPro
                                            Text(
                                                pillText,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false,
                                                color = if (isProStyle) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(if (isProStyle) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer)
                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    val subLine = when {
                                        pack.isMergedPro -> "${pack.count} stickers (${pack.freeCount} Free + ${pack.proCount} Pro)"
                                        pack.hasProBonus -> "${pack.freeCount} Free · +${pack.proCount} with Pro"
                                        else -> "${pack.count} stickers · ${"%.1f".format(pack.sizeKb / 1024.0)} MB"
                                    }
                                    Text(
                                        subLine,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (!locked && pack.whatsappUrl != null && hasWhatsApp) {
                                        TextButton(onClick = { waPromptPack = pack }) { Text("WA") }
                                    }
                                    when {
                                        pack.id in installed -> Text("✓", style = MaterialTheme.typography.titleLarge)
                                        busy[pack.id] == true -> CircularProgressIndicator(Modifier.size(28.dp))
                                        locked -> FilledTonalButton(onClick = { proPromptPack = pack }) { Text("Unlock") }
                                        else -> OutlinedButton(onClick = {
                                            busy[pack.id] = true
                                            scope.launch {
                                                val added = withContext(Dispatchers.IO) { runCatching { StickerStore.install(ctx, pack) }.getOrDefault(0) }
                                                busy[pack.id] = false
                                                if (added == 0) error = "Couldn't download ${pack.name}. Check your internet connection."
                                                refreshLocal()
                                            }
                                        }) { Text("Get") }
                                    }
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}
