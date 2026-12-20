// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Open Search (test 455): manages local offline .zim knowledge modules, curated featured packs,
 * live Kiwix OPDS library browsing, resumable HTTP downloads, and local .zim file imports.
 */
object OpenSearchCatalog {
    private const val UA = "OpenSearch/1.0 (Android; O-Board)"
    private const val OPDS_BASE = "https://library.kiwix.org/catalog/v2/entries"
    internal const val MAX_OPDS_BYTES = 4 * 1024 * 1024

    private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    data class FeaturedPack(
        val id: String,
        val title: String,
        val category: String,
        val summary: String,
        val sizeLabel: String,
        val articleHint: String,
        val opdsQuery: String,
        val preferredFilePrefix: String,
        val fallbackUrl: String,
        val localFileName: String,
    )

    data class CatalogPack(
        val id: String,
        val title: String,
        val summary: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        val articleCount: Int,
        val fileName: String,
    )

    data class InstalledModule(
        val file: File,
        val title: String,
        val description: String,
        val date: String,
        val articleCount: Int,
        val sizeBytes: Long,
    )

    data class DownloadProgress(
        val packId: String,
        val title: String,
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) {
        val fraction: Float get() = if (totalBytes > 0) (bytesDownloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    }

    /** Curated free open-license offline knowledge packs, ordered most-popular first: encyclopedias & dictionaries, Q&A collections, then specialised references. */
    val featuredPacks = listOf(
        FeaturedPack(
            id = "wikipedia_top_mini",
            title = "Best of Wikipedia (Top 700k)",
            category = "Encyclopedia",
            summary = "Over 700,000 of the most important science, history, geography & reference articles offline.",
            sizeLabel = "~283 MB",
            articleHint = "703k articles",
            opdsQuery = "wikipedia_en_top_mini",
            preferredFilePrefix = "wikipedia_en_top_mini",
            fallbackUrl = "https://lb.download.kiwix.org/zim/wikipedia/wikipedia_en_top_mini_2026-09.zim",
            localFileName = "wikipedia_top_mini.zim",
        ),
        FeaturedPack(
            id = "wikimed_mini",
            title = "WikiMed Medical Encyclopedia",
            category = "Health & Medicine",
            summary = "340,000+ offline medical, health, anatomy, disease & treatment articles (compact Mini edition).",
            sizeLabel = "~166 MB",
            articleHint = "340k articles",
            opdsQuery = "wikipedia_en_medicine_mini",
            preferredFilePrefix = "wikipedia_en_medicine_mini",
            fallbackUrl = "https://lb.download.kiwix.org/zim/wikipedia/wikipedia_en_medicine_mini_2026-10.zim",
            localFileName = "wikimed_mini.zim",
        ),
        FeaturedPack(
            id = "wiktionary_simple",
            title = "Wiktionary (Simple English)",
            category = "Dictionary",
            summary = "55,000+ simple-English dictionary definitions, spellings & word meanings offline.",
            sizeLabel = "~30 MB",
            articleHint = "55k words",
            opdsQuery = "wiktionary_en-simple_all",
            preferredFilePrefix = "wiktionary_en-simple_all_nopic",
            fallbackUrl = "https://lb.download.kiwix.org/zim/wiktionary/wiktionary_en-simple_all_nopic_2026-10.zim",
            localFileName = "wiktionary_simple.zim",
        ),
        FeaturedPack(
            id = "cooking_qa",
            title = "Cooking & Food Science Q&A",
            category = "Food & Nutrition",
            summary = "59,000+ practical food prep, preservation, fermentation, baking & ingredient Q&As.",
            sizeLabel = "~227 MB",
            articleHint = "59k Q&As",
            opdsQuery = "cooking.stackexchange.com_en_all",
            preferredFilePrefix = "cooking.stackexchange.com_en_all",
            fallbackUrl = "https://lb.download.kiwix.org/zim/stack_exchange/cooking.stackexchange.com_en_all_2026-10.zim",
            localFileName = "cooking_qa.zim",
        ),
        FeaturedPack(
            id = "home_improvement_qa",
            title = "Home Improvement & DIY Q&A",
            category = "Home & DIY",
            summary = "167,000+ practical home repair, tools, renovation & DIY Q&As offline.",
            sizeLabel = "~1.9 GB",
            articleHint = "167k Q&As",
            opdsQuery = "diy.stackexchange.com_en_all",
            preferredFilePrefix = "diy.stackexchange.com_en_all",
            fallbackUrl = "https://lb.download.kiwix.org/zim/stack_exchange/diy.stackexchange.com_en_all_2026-10.zim",
            localFileName = "home_improvement_qa.zim",
        ),
        FeaturedPack(
            id = "mechanics_qa",
            title = "Motor Vehicle Mechanics Q&A",
            category = "Cars & Trucks",
            summary = "55,000+ vehicle repair, maintenance, diagnostics & motor vehicle Q&As offline.",
            sizeLabel = "~326 MB",
            articleHint = "55k Q&As",
            opdsQuery = "mechanics.stackexchange.com_en_all",
            preferredFilePrefix = "mechanics.stackexchange.com_en_all",
            fallbackUrl = "https://lb.download.kiwix.org/zim/stack_exchange/mechanics.stackexchange.com_en_all_2026-10.zim",
            localFileName = "mechanics_qa.zim",
        ),
        FeaturedPack(
            id = "military_medicine",
            title = "Military Medicine & Emergency Care",
            category = "First Aid & Trauma",
            summary = "Field medicine, emergency trauma care, survival first aid & medical handbooks offline.",
            sizeLabel = "~62 MB",
            articleHint = "Field manuals",
            opdsQuery = "military-medicine",
            preferredFilePrefix = "irp.fas.org_en_military-medicine",
            fallbackUrl = "https://lb.download.kiwix.org/zim/zimit/irp.fas.org_en_military-medicine_2026-10.zim",
            localFileName = "military_medicine.zim",
        ),
        FeaturedPack(
            id = "outdoors_qa",
            title = "The Great Outdoors & Survival Q&A",
            category = "Wilderness & Survival",
            summary = "13,000+ camping, hiking, wilderness survival & outdoor skills Q&As offline.",
            sizeLabel = "~135 MB",
            articleHint = "13k Q&As",
            opdsQuery = "outdoors.stackexchange.com_en_all",
            preferredFilePrefix = "outdoors.stackexchange.com_en_all",
            fallbackUrl = "https://lb.download.kiwix.org/zim/stack_exchange/outdoors.stackexchange.com_en_all_2026-10.zim",
            localFileName = "outdoors_qa.zim",
        ),
        FeaturedPack(
            id = "appropedia",
            title = "Appropedia Off-Grid & Homesteading",
            category = "Off-Grid & Gardening",
            summary = "30,000+ practical guides on solar power, water filtration, gardening, permaculture & DIY.",
            sizeLabel = "~555 MB",
            articleHint = "30k guides",
            opdsQuery = "appropedia_en_all",
            preferredFilePrefix = "appropedia_en_all",
            fallbackUrl = "https://lb.download.kiwix.org/zim/other/appropedia_en_all_maxi_2026-02.zim",
            localFileName = "appropedia.zim",
        ),
        FeaturedPack(
            id = "gardening_qa",
            title = "Gardening & Landscaping Q&A",
            category = "Gardening & Crops",
            summary = "32,000+ gardening, landscaping, plants, soil & crops Q&As offline.",
            sizeLabel = "~890 MB",
            articleHint = "32k Q&As",
            opdsQuery = "gardening.stackexchange.com_en_all",
            preferredFilePrefix = "gardening.stackexchange.com_en_all",
            fallbackUrl = "https://lb.download.kiwix.org/zim/stack_exchange/gardening.stackexchange.com_en_all_2026-10.zim",
            localFileName = "gardening_qa.zim",
        ),
        FeaturedPack(
            id = "cd3wd",
            title = "CD3WD Practical Tech Library",
            category = "Off-Grid Engineering",
            summary = "CD3 Worldwide practical tech library: off-grid power, water, workshops & self-reliance manuals offline.",
            sizeLabel = "~546 MB",
            articleHint = "13k manuals",
            opdsQuery = "cd3wdproject.org_en_all",
            preferredFilePrefix = "cd3wdproject.org_en_all",
            fallbackUrl = "https://lb.download.kiwix.org/zim/zimit/cd3wdproject.org_en_all_2026-11.zim",
            localFileName = "cd3wd.zim",
        ),
        FeaturedPack(
            id = "woodworking_qa",
            title = "Woodworking Q&A",
            category = "Woodworking & Carpentry",
            summary = "8,500+ woodworking, carpentry, joinery & workshop technique Q&As offline.",
            sizeLabel = "~102 MB",
            articleHint = "8.5k Q&As",
            opdsQuery = "woodworking.stackexchange.com_en_all",
            preferredFilePrefix = "woodworking.stackexchange.com_en_all",
            fallbackUrl = "https://lb.download.kiwix.org/zim/stack_exchange/woodworking.stackexchange.com_en_all_2026-10.zim",
            localFileName = "woodworking_qa.zim",
        ),
        FeaturedPack(
            id = "sustainable_living_qa",
            title = "Sustainable Living Q&A",
            category = "Off-Grid & Sustainability",
            summary = "4,700+ sustainable living, off-grid, low-waste & eco-living Q&As offline.",
            sizeLabel = "~26 MB",
            articleHint = "4.7k Q&As",
            opdsQuery = "sustainability.stackexchange.com_en_all",
            preferredFilePrefix = "sustainability.stackexchange.com_en_all",
            fallbackUrl = "https://lb.download.kiwix.org/zim/stack_exchange/sustainability.stackexchange.com_en_all_2026-10.zim",
            localFileName = "sustainable_living_qa.zim",
        ),
        FeaturedPack(
            id = "wikivet",
            title = "WikiVet Animal Health",
            category = "Pets & Livestock",
            summary = "Offline veterinary & animal care reference covering pets, horses, and farm animals.",
            sizeLabel = "~54 MB",
            articleHint = "Vet reference",
            opdsQuery = "wikivet",
            preferredFilePrefix = "wikivet.net_en_all",
            fallbackUrl = "https://lb.download.kiwix.org/zim/other/wikivet.net_en_all_maxi_2026-07a.zim",
            localFileName = "wikivet.zim",
        ),
        FeaturedPack(
            id = "chemistry_mini",
            title = "Chemistry by Wikipedia (Mini)",
            category = "Science & Chemistry",
            summary = "43,000+ offline chemistry articles covering elements, compounds, reactions & lab basics.",
            sizeLabel = "~22 MB",
            articleHint = "43k articles",
            opdsQuery = "wikipedia_en_chemistry_mini",
            preferredFilePrefix = "wikipedia_en_chemistry_mini",
            fallbackUrl = "https://lb.download.kiwix.org/zim/wikipedia/wikipedia_en_chemistry_mini_2026-10.zim",
            localFileName = "chemistry_mini.zim",
        ),
    )

    private val openReaders = ConcurrentHashMap<String, ZimReader>()

    fun modulesDir(ctx: Context): File = File(ctx.filesDir, "knowledge-modules").apply { mkdirs() }

    fun getOrOpenReader(file: File): ZimReader? {
        val key = file.absolutePath
        openReaders[key]?.let { return it }
        val r = ZimReader.open(file) ?: return null
        // Atomic insert: if another thread already opened this file first, close the duplicate
        // reader we just created so its RandomAccessFile descriptor is not leaked, and hand
        // back the existing shared instance.
        val existing = openReaders.putIfAbsent(key, r)
        if (existing != null) {
            runCatching { r.close() }
            return existing
        }
        return r
    }

    fun closeReader(file: File) {
        openReaders.remove(file.absolutePath)?.close()
    }

    fun closeAllReaders() {
        openReaders.values.forEach { runCatching { it.close() } }
        openReaders.clear()
    }

    suspend fun listInstalledModules(ctx: Context): List<InstalledModule> = withContext(Dispatchers.IO) {
        val dir = modulesDir(ctx)
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".zim", ignoreCase = true) && it.length() > 80 }
            .orEmpty()
            .sortedBy { it.name.lowercase() }
        files.mapNotNull { f ->
            val r = getOrOpenReader(f) ?: return@mapNotNull null
            InstalledModule(
                file = f,
                title = r.title,
                description = r.description,
                date = r.date,
                articleCount = r.displayArticleCount,
                sizeBytes = f.length(),
            )
        }
    }

    /** Search all installed packs offline (smart routing / multi-pack selection). */
    suspend fun searchAllOffline(
        ctx: Context,
        query: String,
        filterFiles: Set<File> = emptySet(),
        maxTotal: Int = 40,
    ): List<ZimReader.SearchHit> = searchByTopics(
        ctx = ctx,
        originalQuery = query,
        topics = ZimReader.extractSmartTopics(query),
        filterFiles = filterFiles,
        maxTotal = maxTotal,
    )

    suspend fun searchAllOffline(
        ctx: Context,
        query: String,
        filterFile: File? = null,
        maxTotal: Int = 40,
    ): List<ZimReader.SearchHit> = searchAllOffline(
        ctx = ctx,
        query = query,
        filterFiles = if (filterFile != null) setOf(filterFile) else emptySet(),
        maxTotal = maxTotal,
    )

    suspend fun searchByTopics(
        ctx: Context,
        originalQuery: String,
        topics: List<String>,
        filterFiles: Set<File> = emptySet(),
        maxTotal: Int = 40,
    ): List<ZimReader.SearchHit> = withContext(Dispatchers.IO) {
        val dir = modulesDir(ctx)
        val explicit = filterFiles.filter { it.exists() && it.isFile }
        val files = if (explicit.isNotEmpty()) {
            explicit
        } else {
            dir.listFiles()?.filter { it.isFile && it.name.endsWith(".zim", true) && it.length() > 80 }.orEmpty()
        }
        val hits = ArrayList<ZimReader.SearchHit>()
        val perMod = if (files.size <= 1) maxTotal else (maxTotal / files.size).coerceAtLeast(14)
        for (f in files) {
            currentCoroutineContext().ensureActive()
            val reader = getOrOpenReader(f) ?: continue
            hits += reader.searchByTopics(originalQuery, topics, maxResults = perMod)
        }
        hits.sortedWith(compareByDescending<ZimReader.SearchHit> { it.score }.thenBy { it.title.length })
            .distinctBy { "${it.moduleFile.name}_${it.entryIndex}" }
            .take(maxTotal)
    }

    suspend fun searchByTopics(
        ctx: Context,
        originalQuery: String,
        topics: List<String>,
        filterFile: File? = null,
        maxTotal: Int = 40,
    ): List<ZimReader.SearchHit> = searchByTopics(
        ctx = ctx,
        originalQuery = originalQuery,
        topics = topics,
        filterFiles = if (filterFile != null) setOf(filterFile) else emptySet(),
        maxTotal = maxTotal,
    )

    /**
     * R17-1: Browse installed packs by title letter (A-Z) or randomly (letter == null).
     * Uses the given [filterFiles] when non-empty, otherwise the first 3 installed packs
     * (sorted by file name) so browsing stays fast. When [letter] != null, results are
     * combined distinct hits sorted alphabetically; when null they are interleaved
     * round-robin across packs for variety.
     */
    suspend fun browsePacksByLetter(
        ctx: Context,
        filterFiles: Set<File> = emptySet(),
        letter: Char? = null,
        offset: Int = 0,
        limit: Int = 20,
    ): List<ZimReader.SearchHit> = withContext(Dispatchers.IO) {
        val dir = modulesDir(ctx)
        val explicit = filterFiles.filter { it.exists() && it.isFile }
        val files = if (explicit.isNotEmpty()) {
            explicit
        } else {
            dir.listFiles()?.filter { it.isFile && it.name.endsWith(".zim", true) && it.length() > 80 }
                .orEmpty()
                .sortedBy { it.name.lowercase() }
                .take(3)
        }
        val hits = ArrayList<ZimReader.SearchHit>()
        for (f in files) {
            currentCoroutineContext().ensureActive()
            val reader = getOrOpenReader(f) ?: continue
            hits += reader.browseByLetter(letter, offset, limit)
        }
        val distinct = hits.distinctBy { "${it.moduleFile.name}_${it.entryIndex}" }
        if (letter != null) {
            distinct.sortedBy { it.title.lowercase() }.take(limit)
        } else {
            // Interleave (round-robin) across packs so Random mode shows variety.
            val queues = hits.groupBy { it.moduleFile.name }.values.map { ArrayDeque(it) }
            val out = ArrayList<ZimReader.SearchHit>(limit)
            var qi = 0
            while (out.size < limit && queues.any { it.isNotEmpty() }) {
                val q = queues[qi % queues.size]
                qi++
                if (q.isEmpty()) continue
                val hit = q.removeFirst()
                out += hit
            }
            out
        }
    }

    suspend fun deleteModule(file: File): Boolean = withContext(Dispatchers.IO) {
        closeReader(file)
        File(file.path + ".part").delete()
        File(file.path + ".part.meta").delete()
        File(file.path + ".bak").delete()
        file.delete()
    }

    suspend fun importLocalZim(ctx: Context, uri: Uri): Result<InstalledModule> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val rawName = queryDisplayName(ctx, uri) ?: "imported_${System.currentTimeMillis()}.zim"
            val safeName = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .let { if (it.endsWith(".zim", true)) it else "$it.zim" }
            val dest = File(modulesDir(ctx), safeName)
            // Distinct ".import.tmp" suffix: never collides with the download
            // manager's "$safeName.part" staging files.
            val tmp = File(modulesDir(ctx), "$safeName.import.tmp")
            try {
                ctx.contentResolver.openInputStream(uri)?.use { ins ->
                    FileOutputStream(tmp).use { outs ->
                        val buf = ByteArray(65536)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = ins.read(buf)
                            if (n <= 0) break
                            outs.write(buf, 0, n)
                        }
                    }
                } ?: error("Couldn't read that file")

                // Verify valid ZIM header before replacing
                val test = ZimReader.open(tmp)
                if (test == null) {
                    error("That file isn't a valid .zim offline knowledge module")
                }
                test.close()
                replaceModuleSafely(tmp, dest, null)
            } catch (t: Throwable) {
                // Clean up the temp file on ANY failure (cancel, IO error, bad header)
                // and rethrow so runCatchingCancellable surfaces it. On the rare path
                // where replaceModuleSafely already renamed tmp away, the delete is a
                // harmless no-op.
                runCatching { tmp.delete() }
                throw t
            }
            val reader = getOrOpenReader(dest) ?: error("Couldn't open imported .zim file")
            InstalledModule(
                file = dest,
                title = reader.title,
                description = reader.description,
                date = reader.date,
                articleCount = reader.displayArticleCount,
                sizeBytes = dest.length(),
            )
        }
    }

    /** Live search of the Kiwix OPDS library for any English .zim pack (skips huge video-only archives by default). */
    suspend fun searchKiwixCatalog(query: String, count: Int = 25): Result<List<CatalogPack>> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val urlStr = "$OPDS_BASE?lang=eng&q=$encoded&count=$count"
            val xml = httpGetText(urlStr)
            parseOpdsEntries(xml)
        }
    }

    /** Resolves the freshest live .zim URL for a featured pack via OPDS, falling back to our verified direct URL. */
    suspend fun resolveFeaturedDownloadUrl(pack: FeaturedPack): String = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val hits = searchKiwixCatalog(pack.opdsQuery, count = 10).getOrNull().orEmpty()
            hits.firstOrNull { it.downloadUrl.contains(pack.preferredFilePrefix, ignoreCase = true) }?.downloadUrl
                ?: hits.firstOrNull()?.downloadUrl
                ?: pack.fallbackUrl
        }.getOrDefault(pack.fallbackUrl)
    }

    /** Resumable streaming download of a .zim pack into knowledge-modules/ with live progress updates. */
    suspend fun downloadPack(
        ctx: Context,
        packId: String,
        title: String,
        downloadUrl: String,
        localFileName: String,
        onProgress: (DownloadProgress) -> Unit,
    ): Result<InstalledModule> = downloadPackToDir(
        dir = modulesDir(ctx),
        packId = packId,
        title = title,
        downloadUrl = downloadUrl,
        localFileName = localFileName,
        onProgress = onProgress,
    )

    /**
     * Process-scoped download queue manager. Queued multi-pack downloads survive opening
     * articles, tab switches, or screen rotation because the queue lives on the object graph
     * of the :search process instead of an ephemeral composable scope.
     */
    object DownloadManager {
        data class QueuedPack(
            val packId: String,
            val title: String,
            val localFileName: String,
            val urlResolver: suspend () -> String,
        )

        sealed class DownloadEvent {
            data class Finished(val packId: String, val title: String) : DownloadEvent()
            data class Failed(val packId: String, val title: String, val message: String) : DownloadEvent()
        }

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val _activeDownload = MutableStateFlow<DownloadProgress?>(null)
        val activeDownload = _activeDownload
        private val _queuedPacks = MutableStateFlow<List<QueuedPack>>(emptyList())
        val queuedPacks = _queuedPacks
        private val _lastEvent = MutableStateFlow<DownloadEvent?>(null)
        val lastEvent = _lastEvent

        private var pumpJob: Job? = null
        private var activeJob: Job? = null

        /**
         * R17-1: single-tap cancel fix. [cancelledPackId] is stamped in [cancelActive]
         * BEFORE the job is cancelled so [runItem] can distinguish a user cancel from a
         * real network failure and skip the 1.5 s retry + Failed toast. [activePackId]
         * tracks which queued pack is currently running so cancel can stamp the right id.
         */
        @Volatile private var cancelledPackId: String? = null
        @Volatile private var activePackId: String? = null

        /** Add a pack to the queue (deduped against the active download and the queue). */
        fun enqueue(
            ctx: Context,
            packId: String,
            title: String,
            localFileName: String,
            urlResolver: suspend () -> String,
        ) {
            if (_activeDownload.value?.packId == packId || _queuedPacks.value.any { it.packId == packId }) return
            _queuedPacks.value = _queuedPacks.value + QueuedPack(packId, title, localFileName, urlResolver)
            val appCtx = ctx.applicationContext
            if (pumpJob?.isActive != true) pumpJob = scope.launch { pump(appCtx) }
        }

        private suspend fun pump(ctx: Context) {
            while (true) {
                val item = _queuedPacks.value.firstOrNull() ?: return
                _queuedPacks.value = _queuedPacks.value.filter { it.packId != item.packId }
                activePackId = item.packId
                val job = scope.launch { runItem(ctx, item) }
                activeJob = job
                job.join()
                activeJob = null
                activePackId = null
                cancelledPackId = null
                _activeDownload.value = null
            }
        }

        private suspend fun runItem(ctx: Context, item: QueuedPack) {
            try {
                val url = withTimeout(20_000L) { item.urlResolver() }
                var result = downloadPack(ctx, item.packId, item.title, url, item.localFileName) { p ->
                    _activeDownload.value = p
                }
                if (result.isFailure && result.exceptionOrNull() is IOException) {
                    // R17-1: single-tap cancel fix — if the user cancelled this pack (or the
                    // coroutine is no longer active, which cancels via CancellationException),
                    // do NOT retry after 1.5 s; let the pump advance to the next queued pack.
                    val wasCancelled = cancelledPackId == item.packId ||
                        result.exceptionOrNull() is CancellationException
                    if (wasCancelled || currentCoroutineContext()[Job]?.isActive != true) {
                        cancelledPackId = null
                        return
                    }
                    delay(1_500L)
                    if (cancelledPackId == item.packId || currentCoroutineContext()[Job]?.isActive != true) {
                        cancelledPackId = null
                        return
                    }
                    result = downloadPack(ctx, item.packId, item.title, url, item.localFileName) { p ->
                        _activeDownload.value = p
                    }
                }
                if (result.exceptionOrNull() is CancellationException || cancelledPackId == item.packId) {
                    cancelledPackId = null
                    return
                }
                val ex = result.exceptionOrNull()
                _lastEvent.value = if (ex == null) {
                    DownloadEvent.Finished(item.packId, item.title)
                } else {
                    DownloadEvent.Failed(item.packId, item.title, ex.message ?: "Download failed")
                }
            } catch (t: Throwable) {
                if (currentCoroutineContext()[Job]?.isActive == false) throw t
                if (cancelledPackId == item.packId || t is CancellationException) {
                    // R17-1: single-tap cancel fix — user tapped Cancel; no Failed toast.
                    cancelledPackId = null
                    return
                }
                _lastEvent.value = DownloadEvent.Failed(
                    item.packId, item.title, t.message?.takeIf { it.isNotBlank() } ?: "Download failed",
                )
            }
        }

        /** Cancel only the current pack; the pump then advances to the next queued pack. */
        fun cancelActive() {
            cancelledPackId = activePackId
            activeJob?.cancel()
        }

        fun removeQueued(packId: String) {
            _queuedPacks.value = _queuedPacks.value.filterNot { it.packId == packId }
        }
    }
    internal suspend fun downloadPackToDir(
        dir: File,
        packId: String,
        title: String,
        downloadUrl: String,
        localFileName: String,
        onProgress: (DownloadProgress) -> Unit,
    ): Result<InstalledModule> = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val safeName = localFileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .let { if (it.endsWith(".zim", true)) it else "$it.zim" }
        val dest = File(dir, safeName)
        val part = File(dir, "$safeName.part")
        val partMeta = File(dir, "$safeName.part.meta")

        runCatchingCancellable {
            var existing = 0L
            var savedEtag: String? = null
            if (part.exists() && part.length() > 0L) {
                val metaLines = runCatching { partMeta.readLines(Charsets.UTF_8) }.getOrNull()
                val savedUrl = metaLines?.getOrNull(0)?.trim()
                if (savedUrl == downloadUrl) {
                    existing = part.length()
                    savedEtag = metaLines.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    // URL changed (e.g. newer monthly ZIM) or metadata missing: wipe stale .part
                    // so we never stitch bytes from two different archive versions together.
                    part.delete()
                    partMeta.delete()
                }
            }

            var conn = openFollowingRedirects(downloadUrl, existing, savedEtag)
            // Bail out BEFORE inspecting the response or touching .part/.part.meta if
            // the job was cancelled while redirects were being followed.
            currentCoroutineContext().ensureActive()
            // Immutable capture: the hook must disconnect exactly the connection it was
            // registered for, never a later reassigned `conn`.
            val activeConn = conn
            var cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) runCatching { activeConn.disconnect() }
            }
            try {
                var code = conn.responseCode
                if (code == 416 && existing > 0L) {
                    // Range not satisfiable: stale/oversized .part — reset cleanly and retry once.
                    cancelHook?.dispose()
                    conn.disconnect()
                    part.delete()
                    partMeta.delete()
                    existing = 0L
                    savedEtag = null
                    conn = openFollowingRedirects(downloadUrl, 0L, null)
                    currentCoroutineContext().ensureActive()
                    val retryConn = conn
                    cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                        if (cause is CancellationException) runCatching { retryConn.disconnect() }
                    }
                    code = conn.responseCode
                }

                val resuming = (code == 206 && existing > 0L)
                if (!resuming && code !in 200..299) {
                    error("Server returned HTTP $code")
                }
                if (!resuming) {
                    existing = 0L
                    // A fresh (non-resuming) response invalidates the saved ETag: if this
                    // response carries no ETag of its own, the stale old ETag must NOT be
                    // written back to .part.meta, or a later Range request would be
                    // falsely validated against bytes we no longer have.
                    savedEtag = null
                    if (part.exists()) part.delete()
                }
                val etag = conn.getHeaderField("ETag")?.trim().orEmpty()
                runCatching {
                    val effectiveEtag = etag.ifBlank { savedEtag.orEmpty() }
                    partMeta.writeText("$downloadUrl\n$effectiveEtag\n", Charsets.UTF_8)
                }

                val contentLen = conn.contentLengthLong
                val totalBytes = if (contentLen > 0L) existing + contentLen else -1L
                onProgress(DownloadProgress(packId, title, existing, totalBytes))

                var downloaded = existing
                conn.inputStream.use { ins ->
                    FileOutputStream(part, resuming).use { outs ->
                        val buf = ByteArray(65536)
                        var lastReport = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = ins.read(buf)
                            if (n <= 0) break
                            outs.write(buf, 0, n)
                            downloaded += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport >= 180L) {
                                lastReport = now
                                onProgress(DownloadProgress(packId, title, downloaded, totalBytes))
                            }
                        }
                        outs.flush()
                    }
                }
                currentCoroutineContext().ensureActive()
                if (totalBytes > 0L && downloaded != totalBytes) {
                    // Keep .part + .part.meta intact so the user can resume cleanly.
                    throw IOException(
                        "Download ended early (${formatSize(downloaded)} / ${formatSize(totalBytes)}) — tap Download to resume",
                    )
                }
                onProgress(DownloadProgress(packId, title, downloaded, totalBytes.coerceAtLeast(downloaded)))
            } catch (io: IOException) {
                currentCoroutineContext().ensureActive()
                throw io
            } finally {
                cancelHook?.dispose()
                conn.disconnect()
            }

            // Validate ZIM archive before finalizing
            val check = ZimReader.open(part)
            if (check == null) {
                part.delete()
                partMeta.delete()
                error("Downloaded file was incomplete or not a valid .zim archive")
            }
            check.close()

            replaceModuleSafely(part, dest, partMeta)
            val reader = getOrOpenReader(dest) ?: error("Couldn't open downloaded module")
            InstalledModule(
                file = dest,
                title = reader.title,
                description = reader.description,
                date = reader.date,
                articleCount = reader.displayArticleCount,
                sizeBytes = dest.length(),
            )
        }
    }

    internal fun replaceModuleSafely(part: File, dest: File, partMeta: File?) {
        closeReader(dest)
        val backup = File(dest.path + ".bak")
        if (backup.exists()) backup.delete()
        val backedUp = dest.exists() && dest.renameTo(backup)
        try {
            if (dest.exists() && !dest.delete()) {
                throw IOException("Couldn't replace existing pack ${dest.name}")
            }
            if (!part.renameTo(dest)) {
                part.copyTo(dest, overwrite = true)
                part.delete()
            }
            if (backup.exists()) backup.delete()
            partMeta?.delete()
        } catch (t: Throwable) {
            if (backedUp && backup.exists()) {
                // Delete any partial copy of dest FIRST so the restore never collides
                // with a half-written file (e.g. copyTo failed mid-way), then put the
                // backup back in place.
                if (dest.exists()) dest.delete()
                backup.renameTo(dest)
            }
            throw t
        }
        // dest is installed: close any stale reader that a concurrent search may have
        // re-opened on the old file during the swap, before returning.
        closeReader(dest)
    }

    private suspend fun openFollowingRedirects(urlStr: String, resumeFrom: Long, ifRangeEtag: String? = null): HttpURLConnection {
        var current = urlStr
        var redirects = 0
        while (redirects < 6) {
            // Cancellation check per hop: a long redirect chain on a cancelled job must
            // bail out promptly instead of opening every remaining connection.
            currentCoroutineContext().ensureActive()
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", UA)
                if (resumeFrom > 0L) {
                    setRequestProperty("Range", "bytes=$resumeFrom-")
                    if (!ifRangeEtag.isNullOrBlank()) {
                        setRequestProperty("If-Range", ifRangeEtag)
                    }
                }
            }
            val code = conn.responseCode
            if (code in 301..303 || code == 307 || code == 308) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) error("Redirect without Location")
                current = URL(URL(current), loc).toString()
                redirects++
            } else {
                return conn
            }
        }
        error("Too many redirects")
    }

    private suspend fun httpGetText(urlStr: String): String {
        val conn = openFollowingRedirects(urlStr, 0L)
        return try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.use { readTextBounded(it, MAX_OPDS_BYTES) }
        } finally {
            conn.disconnect()
        }
    }

    internal fun readTextBounded(ins: InputStream, maxBytes: Int): String {
        val baos = ByteArrayOutputStream(minOf(maxBytes, 16384))
        val buf = ByteArray(16384)
        var total = 0
        while (true) {
            val n = ins.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) {
                throw IOException("Response exceeded $maxBytes-byte safety limit")
            }
            baos.write(buf, 0, n)
        }
        return baos.toString(Charsets.UTF_8.name())
    }

    internal fun parseOpdsEntries(xml: String): List<CatalogPack> {
        val out = ArrayList<CatalogPack>()
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xml))

        var inEntry = false
        var id = ""
        var title = ""
        var summary = ""
        var href = ""
        var sizeBytes = 0L
        var articleCount = 0
        var curTag = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    curTag = parser.name.orEmpty()
                    if (curTag == "entry") {
                        inEntry = true
                        id = ""; title = ""; summary = ""; href = ""; sizeBytes = 0L; articleCount = 0
                    } else if (inEntry && curTag == "link") {
                        val rel = parser.getAttributeValue(null, "rel").orEmpty()
                        val type = parser.getAttributeValue(null, "type").orEmpty()
                        if (rel == "http://opds-spec.org/acquisition/open-access" || type.contains("zim")) {
                            var u = parser.getAttributeValue(null, "href").orEmpty()
                            if (u.endsWith(".meta4")) u = u.removeSuffix(".meta4")
                            if (u.endsWith(".zim", ignoreCase = true)) {
                                href = u
                                sizeBytes = parser.getAttributeValue(null, "length")?.toLongOrNull() ?: 0L
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> if (inEntry) {
                    val txt = parser.text.orEmpty()
                    when (curTag) {
                        "id" -> id += txt
                        "title" -> title += txt
                        "summary" -> summary += txt
                        "articleCount" -> articleCount = txt.trim().toIntOrNull() ?: articleCount
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "entry" && inEntry) {
                        inEntry = false
                        if (href.isNotBlank() && title.isNotBlank()) {
                            val fileName = href.substringAfterLast('/').substringBefore('?')
                                .ifBlank { "module_${out.size}.zim" }
                            out += CatalogPack(
                                id = id.trim().ifBlank { fileName },
                                title = title.trim(),
                                summary = summary.trim(),
                                downloadUrl = href,
                                sizeBytes = sizeBytes,
                                articleCount = articleCount,
                                fileName = fileName,
                            )
                        }
                    }
                    curTag = ""
                }
            }
            event = parser.next()
        }
        return out
    }

    private fun queryDisplayName(ctx: Context, uri: Uri): String? =
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()

    fun formatSize(bytes: Long): String = when {
        bytes <= 0L -> "—"
        bytes >= 1_000_000_000L -> String.format(Locale.US, "%.2f GB", bytes / 1e9)
        bytes >= 1_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1e6)
        bytes >= 1_000L -> "${bytes / 1000} KB"
        else -> "$bytes B"
    }

    fun formatCount(n: Int): String = when {
        n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1e6)
        n >= 1_000 -> "${n / 1000}k"
        else -> "$n"
    }
}
