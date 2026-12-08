// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Open Search (test 455): manages local offline .zim knowledge modules, curated featured packs,
 * live Kiwix OPDS library browsing, resumable HTTP downloads, and local .zim file imports.
 */
object OpenSearchCatalog {
    private const val UA = "OpenSearch/1.0 (Android; O-Board)"
    private const val OPDS_BASE = "https://library.kiwix.org/catalog/v2/entries"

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

    /** Curated free open-license offline knowledge packs (health, nutrition, first aid, survival, general). */
    val featuredPacks = listOf(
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

    suspend fun searchAllOffline(
        ctx: Context,
        query: String,
        filterFile: File? = null,
        maxTotal: Int = 40,
    ): List<ZimReader.SearchHit> = searchByTopics(
        ctx = ctx,
        originalQuery = query,
        topics = ZimReader.extractSmartTopics(query),
        filterFile = filterFile,
        maxTotal = maxTotal,
    )

    suspend fun searchByTopics(
        ctx: Context,
        originalQuery: String,
        topics: List<String>,
        filterFile: File? = null,
        maxTotal: Int = 40,
    ): List<ZimReader.SearchHit> = withContext(Dispatchers.IO) {
        val dir = modulesDir(ctx)
        val files = if (filterFile != null && filterFile.exists()) {
            listOf(filterFile)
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

    suspend fun deleteModule(file: File): Boolean = withContext(Dispatchers.IO) {
        closeReader(file)
        File(file.path + ".part").delete()
        file.delete()
    }

    suspend fun importLocalZim(ctx: Context, uri: Uri): Result<InstalledModule> = withContext(Dispatchers.IO) {
        runCatching {
            val rawName = queryDisplayName(ctx, uri) ?: "imported_${System.currentTimeMillis()}.zim"
            val safeName = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .let { if (it.endsWith(".zim", true)) it else "$it.zim" }
            val dest = File(modulesDir(ctx), safeName)
            val tmp = File(modulesDir(ctx), "$safeName.part")
            ctx.contentResolver.openInputStream(uri)?.use { ins ->
                FileOutputStream(tmp).use { outs ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        outs.write(buf, 0, n)
                    }
                }
            } ?: error("Couldn't read that file")

            // Verify valid ZIM header before replacing
            val test = ZimReader.open(tmp)
            if (test == null) {
                tmp.delete()
                error("That file isn't a valid .zim offline knowledge module")
            }
            test.close()
            closeReader(dest)
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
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
        runCatching {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val urlStr = "$OPDS_BASE?lang=eng&q=$encoded&count=$count"
            val xml = httpGetText(urlStr)
            parseOpdsEntries(xml)
        }
    }

    /** Resolves the freshest live .zim URL for a featured pack via OPDS, falling back to our verified direct URL. */
    suspend fun resolveFeaturedDownloadUrl(pack: FeaturedPack): String = withContext(Dispatchers.IO) {
        runCatching {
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
    ): Result<InstalledModule> = withContext(Dispatchers.IO) {
        val dir = modulesDir(ctx)
        val safeName = localFileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .let { if (it.endsWith(".zim", true)) it else "$it.zim" }
        val dest = File(dir, safeName)
        val part = File(dir, "$safeName.part")

        runCatching {
            var existing = if (part.exists()) part.length() else 0L
            val conn = openFollowingRedirects(downloadUrl, existing)
            try {
                val code = conn.responseCode
                val resuming = (code == 206 && existing > 0L)
                if (!resuming && code !in 200..299) {
                    error("Server returned HTTP $code")
                }
                if (!resuming) {
                    existing = 0L
                    if (part.exists()) part.delete()
                }
                val contentLen = conn.contentLengthLong
                val totalBytes = if (contentLen > 0) existing + contentLen else -1L
                onProgress(DownloadProgress(packId, title, existing, totalBytes))

                conn.inputStream.use { ins ->
                    FileOutputStream(part, resuming).use { outs ->
                        val buf = ByteArray(65536)
                        var downloaded = existing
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
                        onProgress(DownloadProgress(packId, title, downloaded, totalBytes.coerceAtLeast(downloaded)))
                    }
                }
            } finally {
                conn.disconnect()
            }

            // Validate ZIM archive before finalizing
            val check = ZimReader.open(part)
            if (check == null) {
                part.delete()
                error("Downloaded file was incomplete or not a valid .zim archive")
            }
            check.close()

            closeReader(dest)
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) {
                part.copyTo(dest, overwrite = true)
                part.delete()
            }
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

    private fun openFollowingRedirects(urlStr: String, resumeFrom: Long): HttpURLConnection {
        var current = urlStr
        var redirects = 0
        while (redirects < 6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", UA)
                if (resumeFrom > 0L) setRequestProperty("Range", "bytes=$resumeFrom-")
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

    private fun httpGetText(urlStr: String): String {
        val conn = openFollowingRedirects(urlStr, 0L)
        return try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun parseOpdsEntries(xml: String): List<CatalogPack> {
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
        bytes >= 1_000_000_000L -> "%.2f GB".format(bytes / 1e9)
        bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1e6)
        bytes >= 1_000L -> "${bytes / 1000} KB"
        else -> "$bytes B"
    }

    fun formatCount(n: Int): String = when {
        n >= 1_000_000 -> "%.1fM".format(n / 1e6)
        n >= 1_000 -> "${n / 1000}k"
        else -> "$n"
    }
}
