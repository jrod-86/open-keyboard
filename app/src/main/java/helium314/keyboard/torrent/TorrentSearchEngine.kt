// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.torrent

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

enum class SearchCategory(val label: String, val torznabCat: String) {
    ALL("All", ""),
    BOOKS("Books", "7000"),
    AUDIOBOOKS("Audiobooks", "3030"),
    MUSIC("Music", "3000"),
    MOVIES("Movies", "2000"),
    SOFTWARE("Software", "4000"),
}

enum class SearchSort(val label: String) {
    POPULAR("Popular"),
    NEWEST("Newest"),
    SIZE("Size"),
}

data class TorrentSearchResult(
    val id: String,
    val title: String,
    val source: String,
    val category: SearchCategory,
    val downloadUrl: String, // magnet:?... or https://.../*.torrent
    val infoUrl: String = "",
    val sizeBytes: Long = 0L,
    val seeders: Int = -1,
    val peers: Int = -1,
    val downloads: Long = 0L,
    val dateLabel: String = "",
    val creator: String = "",
)

/**
 * Parallel search across legitimate open/public-domain torrent catalogs
 * (Internet Archive, LibriVox, Academic Torrents, LinuxTracker) plus any
 * user-configured Torznab / RSS endpoints.
 */
object TorrentSearchEngine {
    private const val TAG = "TorrentSearch"
    private const val MAX_FEED_BYTES = 10L * 1024 * 1024
    private const val UA = "OpenTorrent/1.0 (Android; OpenKeyboard)"

    suspend fun search(
        query: String,
        category: SearchCategory,
        sort: SearchSort,
        settings: TorrentSettings,
    ): List<TorrentSearchResult> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()

        val jobs = coroutineScope {
            val tasks = mutableListOf(
                async {
                    if (settings.enableInternetArchive) withTimeoutOrNull(6500L) { runCatching { searchInternetArchive(q, category, sort) }.getOrDefault(emptyList()) }.orEmpty()
                    else emptyList()
                },
                async {
                    if (settings.enableInternetArchive && (category == SearchCategory.ALL || category == SearchCategory.BOOKS)) {
                        withTimeoutOrNull(6500L) { runCatching { searchOpenLibrary(q) }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableLibriVox && (category == SearchCategory.ALL || category == SearchCategory.AUDIOBOOKS || category == SearchCategory.BOOKS)) {
                        withTimeoutOrNull(6500L) { runCatching { searchLibriVox(q) }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableGutenberg && (category == SearchCategory.ALL || category == SearchCategory.BOOKS)) {
                        withTimeoutOrNull(6500L) { runCatching { searchGutenberg(q) }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableStandardEbooks && (category == SearchCategory.ALL || category == SearchCategory.BOOKS)) {
                        withTimeoutOrNull(6500L) { runCatching { searchStandardEbooks(q) }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableDoab && (category == SearchCategory.ALL || category == SearchCategory.BOOKS)) {
                        withTimeoutOrNull(6500L) { runCatching { searchDoab(q) }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableOpenStax && (category == SearchCategory.ALL || category == SearchCategory.BOOKS)) {
                        withTimeoutOrNull(6500L) { runCatching { searchOpenStax(q) }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableArxiv && (category == SearchCategory.ALL || category == SearchCategory.BOOKS)) {
                        withTimeoutOrNull(6500L) { runCatching { searchArxiv(q) }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableLiveMusicArchive && (category == SearchCategory.ALL || category == SearchCategory.MUSIC)) {
                        withTimeoutOrNull(6500L) { runCatching { searchLiveMusicArchive(q) }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableAcademicTorrents && (category == SearchCategory.ALL || category == SearchCategory.BOOKS || category == SearchCategory.SOFTWARE)) {
                        withTimeoutOrNull(6500L) { runCatching { searchAcademicTorrents(q) }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableFossTorrents && (category == SearchCategory.ALL || category == SearchCategory.SOFTWARE)) {
                        withTimeoutOrNull(6500L) { runCatching { searchFossTorrents(q) }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableLinuxTracker && (category == SearchCategory.ALL || category == SearchCategory.SOFTWARE)) {
                        withTimeoutOrNull(6500L) { runCatching { searchLinuxTracker(q) }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
            )
            for (src in settings.customSources.filter { it.enabled }) {
                tasks += async {
                    withTimeoutOrNull(6500L) { runCatching { searchCustomTorznabOrRss(src, q, category) }.getOrDefault(emptyList()) }.orEmpty()
                }
            }
            tasks.awaitAll().flatten()
        }

        val deduped = jobs.distinctBy { it.downloadUrl.lowercase() }
        sortResults(deduped, sort, q)
    }

    /**
     * Browse what's currently trending / most downloaded for the selected category (test 443, Jarrod).
     */
    suspend fun trending(
        category: SearchCategory,
        sort: SearchSort,
        settings: TorrentSettings,
    ): List<TorrentSearchResult> = withContext(Dispatchers.IO) {
        val jobs = coroutineScope {
            val tasks = mutableListOf(
                async {
                    if (settings.enableInternetArchive) withTimeoutOrNull(6500L) { runCatching { trendingInternetArchive(category, sort) }.getOrDefault(emptyList()) }.orEmpty()
                    else emptyList()
                },
                async {
                    if (settings.enableGutenberg && (category == SearchCategory.ALL || category == SearchCategory.BOOKS)) {
                        withTimeoutOrNull(6500L) { runCatching { trendingGutenberg() }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableStandardEbooks && (category == SearchCategory.ALL || category == SearchCategory.BOOKS)) {
                        withTimeoutOrNull(6500L) { runCatching { trendingStandardEbooks() }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableLiveMusicArchive && (category == SearchCategory.ALL || category == SearchCategory.MUSIC)) {
                        withTimeoutOrNull(6500L) { runCatching { trendingLiveMusicArchive() }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableFossTorrents && (category == SearchCategory.ALL || category == SearchCategory.SOFTWARE)) {
                        withTimeoutOrNull(6500L) { runCatching { trendingFossTorrents() }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
                async {
                    if (settings.enableLinuxTracker && (category == SearchCategory.ALL || category == SearchCategory.SOFTWARE)) {
                        withTimeoutOrNull(6500L) { runCatching { trendingLinuxTracker() }.getOrDefault(emptyList()) }.orEmpty()
                    } else emptyList()
                },
            )
            for (src in settings.customSources.filter { it.enabled }) {
                val u = src.url.trim()
                if ("{query}" !in u && "t=search" !in u && "/api" !in u && "torznab" !in u.lowercase()) {
                    tasks += async {
                        withTimeoutOrNull(6500L) {
                            runCatching {
                                val xml = httpGet(u) ?: return@runCatching emptyList()
                                parseRssOrTorznab(xml, src.name, category, "").take(15)
                            }.getOrDefault(emptyList())
                        }.orEmpty()
                    }
                }
            }
            tasks.awaitAll().flatten()
        }

        val deduped = jobs.distinctBy { it.downloadUrl.lowercase() }
        sortResults(deduped, sort)
    }

    internal fun sortResults(
        list: List<TorrentSearchResult>,
        sort: SearchSort,
        query: String = "",
    ): List<TorrentSearchResult> {
        val qLower = query.trim().lowercase()
        val qWords = qLower.split(Regex("\\s+")).filter { it.length >= 3 }
        fun relevanceTier(r: TorrentSearchResult): Int {
            if (qLower.isEmpty()) return 0
            val title = r.title.lowercase()
            if (qLower in title) return 3
            if (qWords.isNotEmpty() && qWords.all { it in title }) return 2
            val combined = "$title ${r.creator.lowercase()}"
            if (qWords.any { it in combined }) return 1
            return 0
        }
        return when (sort) {
            SearchSort.POPULAR -> list.sortedWith(
                compareByDescending<TorrentSearchResult> { relevanceTier(it) }
                    .thenByDescending { if (it.seeders >= 0) it.seeders.toLong() * 1000L else it.downloads }
                    .thenByDescending { it.downloads }
            )
            SearchSort.NEWEST -> list.sortedByDescending { it.dateLabel }
            SearchSort.SIZE -> list.sortedByDescending { it.sizeBytes }
        }
    }

    private fun trendingInternetArchive(
        category: SearchCategory,
        sort: SearchSort,
    ): List<TorrentSearchResult> {
        val mediaClause = when (category) {
            SearchCategory.ALL -> "(mediatype:(texts OR audio OR movies OR software))"
            SearchCategory.BOOKS -> "mediatype:texts"
            SearchCategory.AUDIOBOOKS -> "(collection:librivoxaudio OR (mediatype:audio AND (audiobook OR librivox)))"
            SearchCategory.MUSIC -> "(mediatype:audio AND NOT collection:librivoxaudio)"
            SearchCategory.MOVIES -> "mediatype:movies"
            SearchCategory.SOFTWARE -> "mediatype:software"
        }
        val fullQuery = "$mediaClause AND format:\"Archive BitTorrent\""
        val sortParam = when (sort) {
            SearchSort.POPULAR -> "week+desc"
            SearchSort.NEWEST -> "publicdate+desc"
            SearchSort.SIZE -> "item_size+desc"
        }
        val encQ = URLEncoder.encode(fullQuery, "UTF-8")
        val url = "https://archive.org/advancedsearch.php?q=$encQ" +
            "&fl[]=identifier&fl[]=title&fl[]=mediatype&fl[]=creator&fl[]=downloads&fl[]=item_size&fl[]=publicdate" +
            "&sort[]=$sortParam&rows=30&page=1&output=json"
        val body = httpGet(url) ?: return emptyList()
        val docs = JSONObject(body).optJSONObject("response")?.optJSONArray("docs") ?: return emptyList()
        val out = ArrayList<TorrentSearchResult>(docs.length())
        for (i in 0 until docs.length()) {
            val d = docs.optJSONObject(i) ?: continue
            val id = d.optString("identifier").trim()
            val title = d.optString("title").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            val mt = d.optString("mediatype").lowercase()
            val cat = when {
                category == SearchCategory.AUDIOBOOKS -> SearchCategory.AUDIOBOOKS
                mt == "texts" -> SearchCategory.BOOKS
                mt == "audio" -> SearchCategory.MUSIC
                mt == "movies" -> SearchCategory.MOVIES
                mt == "software" -> SearchCategory.SOFTWARE
                else -> SearchCategory.ALL
            }
            val creator = when (val c = d.opt("creator")) {
                is String -> c
                is org.json.JSONArray -> (0 until c.length()).mapNotNull { c.optString(it).takeIf { s -> s.isNotBlank() } }.take(2).joinToString(", ")
                else -> ""
            }
            out += TorrentSearchResult(
                id = "ia:$id",
                title = title,
                source = "Internet Archive",
                category = cat,
                downloadUrl = "https://archive.org/download/$id/${id}_archive.torrent",
                infoUrl = "https://archive.org/details/$id",
                sizeBytes = d.optLong("item_size", 0L),
                downloads = d.optLong("downloads", 0L),
                dateLabel = d.optString("publicdate").take(10),
                creator = creator,
            )
        }
        return out
    }

    private fun trendingGutenberg(): List<TorrentSearchResult> {
        val body = httpGet("https://gutendex.com/books/?sort=popular") ?: return emptyList()
        val results = JSONObject(body).optJSONArray("results") ?: return emptyList()
        val out = ArrayList<TorrentSearchResult>(results.length())
        for (i in 0 until minOf(results.length(), 20)) {
            val b = results.optJSONObject(i) ?: continue
            val id = b.optInt("id", 0)
            val title = b.optString("title").trim()
            val formats = b.optJSONObject("formats") ?: continue
            val dl = formats.optString("application/epub+zip").takeIf { it.isNotBlank() }
                ?: formats.optString("text/plain; charset=utf-8").takeIf { it.isNotBlank() }
                ?: formats.optString("text/plain").takeIf { it.isNotBlank() }
                ?: continue
            if (title.isEmpty()) continue
            val authors = b.optJSONArray("authors")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    arr.optJSONObject(idx)?.optString("name")?.trim()?.takeIf { it.isNotEmpty() }
                }.take(2).joinToString(", ")
            }.orEmpty()
            out += TorrentSearchResult(
                id = "pg:$id",
                title = title,
                source = "Project Gutenberg",
                category = SearchCategory.BOOKS,
                downloadUrl = dl,
                infoUrl = "https://www.gutenberg.org/ebooks/$id",
                downloads = b.optLong("download_count", 0L),
                creator = authors,
            )
        }
        return out
    }

    private fun trendingStandardEbooks(): List<TorrentSearchResult> {
        val html = httpGet("https://standardebooks.org/ebooks?sort=newest") ?: return emptyList()
        val doc = Jsoup.parse(html, "https://standardebooks.org")
        val items = doc.select("ol.ebooks-list > li, li[typeof=schema:Book]")
        val out = ArrayList<TorrentSearchResult>()
        for (li in items.take(12)) {
            val titleEl = li.selectFirst("p a[property=schema:url], a[href^=/ebooks/]") ?: continue
            val href = titleEl.attr("href").trim().trimEnd('/')
            val title = li.selectFirst("[property=schema:name]")?.text()?.trim()
                ?: titleEl.text().trim()
            if (href.isEmpty() || title.isEmpty() || !href.startsWith("/ebooks/")) continue
            val author = li.selectFirst("p.author, [property=schema:author]")?.text()?.trim().orEmpty()
            val slug = href.removePrefix("/ebooks/").replace("/", "_")
            out += TorrentSearchResult(
                id = "se:$href",
                title = title,
                source = "Standard Ebooks",
                category = SearchCategory.BOOKS,
                downloadUrl = "https://standardebooks.org$href/downloads/$slug.epub?source=download",
                infoUrl = "https://standardebooks.org$href",
                creator = author,
            )
        }
        return out
    }

    private fun trendingLiveMusicArchive(): List<TorrentSearchResult> {
        val encQ = URLEncoder.encode("collection:etree AND format:\"Archive BitTorrent\"", "UTF-8")
        val url = "https://archive.org/advancedsearch.php?q=$encQ" +
            "&fl[]=identifier&fl[]=title&fl[]=creator&fl[]=downloads&fl[]=item_size&fl[]=publicdate" +
            "&sort[]=week+desc&rows=15&page=1&output=json"
        val body = httpGet(url) ?: return emptyList()
        val docs = JSONObject(body).optJSONObject("response")?.optJSONArray("docs") ?: return emptyList()
        val out = ArrayList<TorrentSearchResult>(docs.length())
        for (i in 0 until docs.length()) {
            val d = docs.optJSONObject(i) ?: continue
            val id = d.optString("identifier").trim()
            val title = d.optString("title").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            val creator = when (val c = d.opt("creator")) {
                is String -> c
                is org.json.JSONArray -> (0 until c.length()).mapNotNull { c.optString(it).takeIf { s -> s.isNotBlank() } }.take(2).joinToString(", ")
                else -> ""
            }
            out += TorrentSearchResult(
                id = "etree:$id",
                title = title,
                source = "Live Music (etree)",
                category = SearchCategory.MUSIC,
                downloadUrl = "https://archive.org/download/$id/${id}_archive.torrent",
                infoUrl = "https://archive.org/details/$id",
                sizeBytes = d.optLong("item_size", 0L),
                downloads = d.optLong("downloads", 0L),
                dateLabel = d.optString("publicdate").take(10),
                creator = creator,
            )
        }
        return out
    }

    private fun trendingFossTorrents(): List<TorrentSearchResult> {
        val all = fossCache ?: run {
            val xml = httpGet("https://fosstorrents.com/feed/torrents.xml") ?: return emptyList()
            val parsed = parseRssOrTorznab(xml, "FOSS Torrents", SearchCategory.SOFTWARE, "")
            fossCache = parsed
            parsed
        }
        return all.take(15)
    }

    private fun trendingLinuxTracker(): List<TorrentSearchResult> {
        val xml = httpGet("https://linuxtracker.org/rss.php") ?: return emptyList()
        return parseRssOrTorznab(xml, "LinuxTracker", SearchCategory.SOFTWARE, "").take(15)
    }

    // ---- 1. Internet Archive (official public-domain & open-license catalog) ----
    private fun searchInternetArchive(
        query: String,
        category: SearchCategory,
        sort: SearchSort,
    ): List<TorrentSearchResult> {
        val mediaClause = when (category) {
            SearchCategory.ALL -> "(mediatype:(texts OR audio OR movies OR software))"
            SearchCategory.BOOKS -> "mediatype:texts"
            SearchCategory.AUDIOBOOKS -> "(collection:librivoxaudio OR (mediatype:audio AND (audiobook OR librivox)))"
            SearchCategory.MUSIC -> "(mediatype:audio AND NOT collection:librivoxaudio)"
            SearchCategory.MOVIES -> "mediatype:movies"
            SearchCategory.SOFTWARE -> "mediatype:software"
        }
        val escaped = query.replace("\"", "")
        val sortParam = when (sort) {
            SearchSort.POPULAR -> "downloads+desc"
            SearchSort.NEWEST -> "publicdate+desc"
            SearchSort.SIZE -> "item_size+desc"
        }
        // Title/creator match first so exact titles (e.g. "Book of Genesis") surface right at the top
        val titleQuery = "(title:($escaped) OR creator:($escaped)) AND $mediaClause AND format:\"Archive BitTorrent\""
        val primary = queryInternetArchiveRaw(titleQuery, category, sortParam, 30)
        if (primary.size >= 5) return primary
        // Fallback to full-text search if title/creator returned few results
        val fallbackQuery = "($escaped) AND $mediaClause AND format:\"Archive BitTorrent\""
        return (primary + queryInternetArchiveRaw(fallbackQuery, category, sortParam, 25))
            .distinctBy { it.downloadUrl.lowercase() }
    }

    private fun queryInternetArchiveRaw(
        fullQuery: String,
        category: SearchCategory,
        sortParam: String,
        rows: Int,
    ): List<TorrentSearchResult> {
        val encQ = URLEncoder.encode(fullQuery, "UTF-8")
        val url = "https://archive.org/advancedsearch.php?q=$encQ" +
            "&fl[]=identifier&fl[]=title&fl[]=mediatype&fl[]=creator&fl[]=downloads&fl[]=item_size&fl[]=publicdate" +
            "&sort[]=$sortParam&rows=$rows&page=1&output=json"
        val body = httpGet(url) ?: return emptyList()
        val docs = JSONObject(body).optJSONObject("response")?.optJSONArray("docs") ?: return emptyList()
        val out = ArrayList<TorrentSearchResult>(docs.length())
        for (i in 0 until docs.length()) {
            val d = docs.optJSONObject(i) ?: continue
            val id = d.optString("identifier").trim()
            val title = d.optString("title").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            val mt = d.optString("mediatype").lowercase()
            val cat = when {
                category == SearchCategory.AUDIOBOOKS -> SearchCategory.AUDIOBOOKS
                mt == "texts" -> SearchCategory.BOOKS
                mt == "audio" -> SearchCategory.MUSIC
                mt == "movies" -> SearchCategory.MOVIES
                mt == "software" -> SearchCategory.SOFTWARE
                else -> SearchCategory.ALL
            }
            val creator = when (val c = d.opt("creator")) {
                is String -> c
                is org.json.JSONArray -> (0 until c.length()).mapNotNull { c.optString(it).takeIf { s -> s.isNotBlank() } }.take(2).joinToString(", ")
                else -> ""
            }
            val date = d.optString("publicdate").take(10)
            out += TorrentSearchResult(
                id = "ia:$id",
                title = title,
                source = "Internet Archive",
                category = cat,
                downloadUrl = "https://archive.org/download/$id/${id}_archive.torrent",
                infoUrl = "https://archive.org/details/$id",
                sizeBytes = d.optLong("item_size", 0L),
                downloads = d.optLong("downloads", 0L),
                dateLabel = date,
                creator = creator,
            )
        }
        return out
    }

    // ---- 1b. Open Library (free readable/downloadable public-domain eBooks backed by Archive.org) ----
    private fun searchOpenLibrary(query: String): List<TorrentSearchResult> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val body = httpGet("https://openlibrary.org/search.json?q=$enc&has_fulltext=true&limit=15&fields=key,title,author_name,first_publish_year,ia,public_scan_b")
            ?: return emptyList()
        val docs = JSONObject(body).optJSONArray("docs") ?: return emptyList()
        val out = ArrayList<TorrentSearchResult>(docs.length())
        for (i in 0 until docs.length()) {
            val d = docs.optJSONObject(i) ?: continue
            if (!d.optBoolean("public_scan_b", false)) continue
            val title = d.optString("title").trim()
            val iaArr = d.optJSONArray("ia") ?: continue
            val iaId = (0 until iaArr.length()).mapNotNull { iaArr.optString(it).trim().takeIf { s -> s.isNotEmpty() } }.firstOrNull()
                ?: continue
            if (title.isEmpty()) continue
            val authors = d.optJSONArray("author_name")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf { s -> s.isNotEmpty() } }.take(2).joinToString(", ")
            }.orEmpty()
            val year = d.optInt("first_publish_year", 0).let { if (it > 0) it.toString() else "" }
            out += TorrentSearchResult(
                id = "ol:$iaId",
                title = title,
                source = "Open Library",
                category = SearchCategory.BOOKS,
                downloadUrl = "https://archive.org/download/$iaId/${iaId}_archive.torrent",
                infoUrl = "https://openlibrary.org${d.optString("key")}",
                dateLabel = year,
                creator = authors,
            )
        }
        return out
    }

    // ---- 2. LibriVox (free public-domain audiobooks — full title/author search via Archive.org mirror) ----
    private fun searchLibriVox(query: String): List<TorrentSearchResult> {
        val escaped = query.replace("\"", "")
        val fullQuery = "(title:($escaped) OR creator:($escaped)) AND collection:librivoxaudio AND format:\"Archive BitTorrent\""
        val encQ = URLEncoder.encode(fullQuery, "UTF-8")
        val url = "https://archive.org/advancedsearch.php?q=$encQ" +
            "&fl[]=identifier&fl[]=title&fl[]=creator&fl[]=downloads&fl[]=item_size&fl[]=publicdate" +
            "&sort[]=downloads+desc&rows=15&page=1&output=json"
        val body = httpGet(url) ?: return emptyList()
        val docs = JSONObject(body).optJSONObject("response")?.optJSONArray("docs") ?: return emptyList()
        val out = ArrayList<TorrentSearchResult>(docs.length())
        for (i in 0 until docs.length()) {
            val d = docs.optJSONObject(i) ?: continue
            val id = d.optString("identifier").trim()
            val title = d.optString("title").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            val creator = when (val c = d.opt("creator")) {
                is String -> c
                is org.json.JSONArray -> (0 until c.length()).mapNotNull { c.optString(it).takeIf { s -> s.isNotBlank() } }.take(2).joinToString(", ")
                else -> ""
            }
            out += TorrentSearchResult(
                id = "lv:$id",
                title = title,
                source = "LibriVox",
                category = SearchCategory.AUDIOBOOKS,
                downloadUrl = "https://archive.org/download/$id/${id}_archive.torrent",
                infoUrl = "https://archive.org/details/$id",
                sizeBytes = d.optLong("item_size", 0L),
                downloads = d.optLong("downloads", 0L),
                dateLabel = d.optString("publicdate").take(10),
                creator = creator,
            )
        }
        return out
    }

    // ---- 3. Project Gutenberg (75,000+ free public-domain eBooks via Gutendex) ----
    private fun searchGutenberg(query: String): List<TorrentSearchResult> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val body = httpGet("https://gutendex.com/books/?search=$enc") ?: return emptyList()
        val results = JSONObject(body).optJSONArray("results") ?: return emptyList()
        val out = ArrayList<TorrentSearchResult>(results.length())
        for (i in 0 until minOf(results.length(), 20)) {
            val b = results.optJSONObject(i) ?: continue
            val id = b.optInt("id", 0)
            val title = b.optString("title").trim()
            val formats = b.optJSONObject("formats") ?: continue
            val dl = formats.optString("application/epub+zip").takeIf { it.isNotBlank() }
                ?: formats.optString("text/plain; charset=utf-8").takeIf { it.isNotBlank() }
                ?: formats.optString("text/plain").takeIf { it.isNotBlank() }
                ?: continue
            if (title.isEmpty()) continue
            val authors = b.optJSONArray("authors")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    arr.optJSONObject(idx)?.optString("name")?.trim()?.takeIf { it.isNotEmpty() }
                }.take(2).joinToString(", ")
            }.orEmpty()
            out += TorrentSearchResult(
                id = "pg:$id",
                title = title,
                source = "Project Gutenberg",
                category = SearchCategory.BOOKS,
                downloadUrl = dl,
                infoUrl = "https://www.gutenberg.org/ebooks/$id",
                downloads = b.optLong("download_count", 0L),
                creator = authors,
            )
        }
        return out
    }

    // ---- 4. Standard Ebooks (proofread, beautifully formatted public-domain EPUBs) ----
    private fun searchStandardEbooks(query: String): List<TorrentSearchResult> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val html = httpGet("https://standardebooks.org/ebooks?query=$enc") ?: return emptyList()
        val doc = Jsoup.parse(html, "https://standardebooks.org")
        val items = doc.select("ol.ebooks-list > li, li[typeof=schema:Book]")
        val out = ArrayList<TorrentSearchResult>()
        for (li in items.take(15)) {
            val titleEl = li.selectFirst("p a[property=schema:url], a[href^=/ebooks/]") ?: continue
            val href = titleEl.attr("href").trim().trimEnd('/')
            val title = li.selectFirst("[property=schema:name]")?.text()?.trim()
                ?: titleEl.text().trim()
            if (href.isEmpty() || title.isEmpty() || !href.startsWith("/ebooks/")) continue
            val author = li.selectFirst("p.author, [property=schema:author]")?.text()?.trim().orEmpty()
            val slug = href.removePrefix("/ebooks/").replace("/", "_")
            val epubUrl = "https://standardebooks.org$href/downloads/$slug.epub?source=download"
            out += TorrentSearchResult(
                id = "se:$href",
                title = title,
                source = "Standard Ebooks",
                category = SearchCategory.BOOKS,
                downloadUrl = epubUrl,
                infoUrl = "https://standardebooks.org$href",
                creator = author,
            )
        }
        return out
    }

    // ---- 5. DOAB (Directory of Open Access Books — free open-license textbooks & non-fiction) ----
    private fun searchDoab(query: String): List<TorrentSearchResult> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val body = httpGet("https://directory.doabooks.org/rest/search?query=$enc&expand=metadata,bitstreams&limit=15")
            ?: return emptyList()
        val arr = org.json.JSONArray(body)
        val out = ArrayList<TorrentSearchResult>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val handle = item.optString("handle").trim()
            val name = item.optString("name").trim()
            if (name.isEmpty()) continue
            var dl = ""
            var size = 0L
            val bitstreams = item.optJSONArray("bitstreams")
            if (bitstreams != null) {
                for (j in 0 until bitstreams.length()) {
                    val bs = bitstreams.optJSONObject(j) ?: continue
                    val mime = bs.optString("mimeType").lowercase()
                    val link = bs.optString("retrieveLink").trim()
                    if (link.isNotEmpty() && ("pdf" in mime || "epub" in mime)) {
                        dl = if (link.startsWith("http")) link else "https://directory.doabooks.org$link"
                        size = bs.optLong("sizeBytes", 0L)
                        break
                    }
                }
            }
            var creator = ""
            var date = ""
            val meta = item.optJSONArray("metadata")
            if (meta != null) {
                for (j in 0 until meta.length()) {
                    val m = meta.optJSONObject(j) ?: continue
                    val key = m.optString("key")
                    val value = m.optString("value").trim()
                    if (key == "dc.contributor.author" && creator.isEmpty()) creator = value
                    if (key == "dc.date.issued" && date.isEmpty()) date = value.take(10)
                    if (dl.isEmpty() && key == "oapen.relation.isbn" && value.isNotEmpty()) Unit
                }
            }
            if (dl.isEmpty()) continue
            out += TorrentSearchResult(
                id = "doab:${handle.ifBlank { name.hashCode().toString() }}",
                title = name,
                source = "DOAB Books",
                category = SearchCategory.BOOKS,
                downloadUrl = dl,
                infoUrl = if (handle.isNotEmpty()) "https://directory.doabooks.org/handle/$handle" else "",
                sizeBytes = size,
                dateLabel = date,
                creator = creator,
            )
        }
        return out
    }

    // ---- 6. OpenStax (free peer-reviewed open-license textbooks, PDF) ----
    @Volatile private var openStaxCache: List<TorrentSearchResult>? = null

    private fun searchOpenStax(query: String): List<TorrentSearchResult> {
        val all = openStaxCache ?: run {
            val body = httpGet("https://openstax.org/apps/cms/api/v2/pages/?type=books.Book&fields=title,slug,high_resolution_pdf_url&limit=150")
                ?: return emptyList()
            val items = JSONObject(body).optJSONArray("items") ?: return emptyList()
            val parsed = ArrayList<TorrentSearchResult>(items.length())
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                val title = it.optString("title").trim()
                val pdf = it.optString("high_resolution_pdf_url").trim()
                val meta = it.optJSONObject("meta")
                if (title.isEmpty() || pdf.isEmpty()) continue
                parsed += TorrentSearchResult(
                    id = "openstax:${it.optInt("id")}",
                    title = title,
                    source = "OpenStax",
                    category = SearchCategory.BOOKS,
                    downloadUrl = pdf,
                    infoUrl = meta?.optString("html_url").orEmpty(),
                    dateLabel = meta?.optString("first_published_at").orEmpty().take(10),
                    creator = "OpenStax Textbook",
                )
            }
            openStaxCache = parsed
            parsed
        }
        val words = query.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        return all.filter { r -> words.all { it in r.title.lowercase() } }.take(15)
    }

    // ---- 7. arXiv (free open-access science, math & CS papers, direct PDF) ----
    private fun searchArxiv(query: String): List<TorrentSearchResult> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val xml = httpGet("https://export.arxiv.org/api/query?search_query=all:$enc&start=0&max_results=12")
            ?: return emptyList()
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val entries = doc.select("entry")
        val out = ArrayList<TorrentSearchResult>(entries.size)
        for (e in entries) {
            val id = e.selectFirst("id")?.text()?.trim().orEmpty()
            val title = e.selectFirst("title")?.text()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            if (id.isEmpty() || title.isEmpty()) continue
            val pdfUrl = e.select("link[title=pdf]").firstOrNull()?.attr("href")?.trim()
                ?: id.replace("/abs/", "/pdf/") + ".pdf"
            val authors = e.select("author > name").map { it.text().trim() }.filter { it.isNotEmpty() }.take(2).joinToString(", ")
            val published = e.selectFirst("published")?.text()?.trim().orEmpty().take(10)
            out += TorrentSearchResult(
                id = "arxiv:$id",
                title = title,
                source = "arXiv",
                category = SearchCategory.BOOKS,
                downloadUrl = pdfUrl,
                infoUrl = id,
                dateLabel = published,
                creator = authors,
            )
        }
        return out
    }

    // ---- 8. Live Music Archive (etree.org legal live concert BitTorrents) ----
    private fun searchLiveMusicArchive(query: String): List<TorrentSearchResult> {
        val escaped = query.replace("\"", "")
        val fullQuery = "($escaped) AND collection:etree AND format:\"Archive BitTorrent\""
        val encQ = URLEncoder.encode(fullQuery, "UTF-8")
        val url = "https://archive.org/advancedsearch.php?q=$encQ" +
            "&fl[]=identifier&fl[]=title&fl[]=creator&fl[]=downloads&fl[]=item_size&fl[]=publicdate" +
            "&sort[]=downloads+desc&rows=15&page=1&output=json"
        val body = httpGet(url) ?: return emptyList()
        val docs = JSONObject(body).optJSONObject("response")?.optJSONArray("docs") ?: return emptyList()
        val out = ArrayList<TorrentSearchResult>(docs.length())
        for (i in 0 until docs.length()) {
            val d = docs.optJSONObject(i) ?: continue
            val id = d.optString("identifier").trim()
            val title = d.optString("title").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            val creator = when (val c = d.opt("creator")) {
                is String -> c
                is org.json.JSONArray -> (0 until c.length()).mapNotNull { c.optString(it).takeIf { s -> s.isNotBlank() } }.take(2).joinToString(", ")
                else -> ""
            }
            out += TorrentSearchResult(
                id = "etree:$id",
                title = title,
                source = "Live Music (etree)",
                category = SearchCategory.MUSIC,
                downloadUrl = "https://archive.org/download/$id/${id}_archive.torrent",
                infoUrl = "https://archive.org/details/$id",
                sizeBytes = d.optLong("item_size", 0L),
                downloads = d.optLong("downloads", 0L),
                dateLabel = d.optString("publicdate").take(10),
                creator = creator,
            )
        }
        return out
    }

    // ---- 9. FOSS Torrents (open-source software & Linux distributions via .torrent) ----
    @Volatile private var fossCache: List<TorrentSearchResult>? = null

    private fun searchFossTorrents(query: String): List<TorrentSearchResult> {
        val all = fossCache ?: run {
            val xml = httpGet("https://fosstorrents.com/feed/torrents.xml") ?: return emptyList()
            val parsed = parseRssOrTorznab(xml, "FOSS Torrents", SearchCategory.SOFTWARE, query)
            fossCache = parsed
            parsed
        }
        val words = query.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        return all.filter { r -> words.all { it in r.title.lowercase() } }.take(20)
    }

    // ---- 10. Academic Torrents (open datasets & research papers) ----
    private fun searchAcademicTorrents(query: String): List<TorrentSearchResult> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val url = "https://academictorrents.com/database.php?search=$enc"
        val xml = httpGet("https://academictorrents.com/browse.php?search=$enc&rss=1")
            ?: return emptyList()
        return parseRssOrTorznab(xml, "Academic Torrents", SearchCategory.BOOKS, query)
    }

    // ---- 4. LinuxTracker (open-source Linux ISOs) ----
    private fun searchLinuxTracker(query: String): List<TorrentSearchResult> {
        val xml = httpGet("https://linuxtracker.org/rss.php") ?: return emptyList()
        val words = query.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        return parseRssOrTorznab(xml, "LinuxTracker", SearchCategory.SOFTWARE, query).filter { r ->
            val hay = r.title.lowercase()
            words.all { it in hay }
        }
    }

    // ---- 5. Custom Torznab (Jackett / Prowlarr) or generic RSS endpoint ----
    private fun searchCustomTorznabOrRss(
        src: CustomSearchSource,
        query: String,
        category: SearchCategory,
    ): List<TorrentSearchResult> {
        val encQ = URLEncoder.encode(query, "UTF-8")
        val rawUrl = src.url.trim()
        if (!TorrentPrefs.isAllowedCustomSourceUrl(rawUrl)) return emptyList()
        val reqUrl = when {
            "{query}" in rawUrl -> rawUrl.replace("{query}", encQ)
            "t=search" in rawUrl || "/api" in rawUrl || "torznab" in rawUrl.lowercase() -> {
                val sep = if ('?' in rawUrl) '&' else '?'
                buildString {
                    append(rawUrl)
                    if ("t=" !in rawUrl) append("${sep}t=search")
                    if (src.apiKey.isNotBlank() && "apikey=" !in rawUrl.lowercase()) {
                        append("&apikey=").append(URLEncoder.encode(src.apiKey.trim(), "UTF-8"))
                    }
                    if (category.torznabCat.isNotEmpty() && "cat=" !in rawUrl) {
                        append("&cat=").append(category.torznabCat)
                    }
                    append("&q=").append(encQ)
                }
            }
            else -> rawUrl // plain RSS feed URL — filter locally by query
        }
        val xml = httpGet(reqUrl) ?: return emptyList()
        val parsed = parseRssOrTorznab(xml, src.name, category, query)
        return if (reqUrl == rawUrl) {
            val words = query.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
            parsed.filter { r -> words.all { it in r.title.lowercase() } }
        } else parsed
    }

    internal fun parseRssOrTorznab(
        xml: String,
        sourceName: String,
        fallbackCategory: SearchCategory,
        @Suppress("UNUSED_PARAMETER") query: String,
    ): List<TorrentSearchResult> {
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val items = doc.select("item")
        val out = ArrayList<TorrentSearchResult>(items.size)
        for (item in items) {
            val title = item.selectFirst("title")?.text()?.trim().orEmpty()
            if (title.isEmpty()) continue
            var dl = ""
            var size = item.selectFirst("size")?.text()?.toLongOrNull() ?: 0L
            var seeders = -1
            var peers = -1

            // Torznab attributes (<torznab:attr name="..." value="..."/>)
            for (attr in item.select("torznab|attr, attr")) {
                val n = attr.attr("name").lowercase()
                val v = attr.attr("value").trim()
                when (n) {
                    "magneturl" -> if (v.startsWith("magnet:")) dl = v
                    "size" -> v.toLongOrNull()?.let { if (it > 0) size = it }
                    "seeders" -> v.toIntOrNull()?.let { seeders = it }
                    "peers" -> v.toIntOrNull()?.let { peers = it }
                }
            }
            val enc = item.selectFirst("enclosure")
            if (dl.isEmpty() && enc != null) {
                val u = enc.attr("url").trim()
                if (u.isNotEmpty()) dl = u
                if (size <= 0L) size = enc.attr("length").toLongOrNull() ?: 0L
            }
            val link = item.selectFirst("link")?.text()?.trim().orEmpty()
            if (dl.isEmpty() && (link.startsWith("magnet:") || link.endsWith(".torrent", true))) {
                dl = link
            }
            if (dl.isEmpty()) continue

            val pubDate = item.selectFirst("pubDate")?.text()?.trim().orEmpty().take(16)
            out += TorrentSearchResult(
                id = "$sourceName:${dl.hashCode()}",
                title = title,
                source = sourceName,
                category = fallbackCategory,
                downloadUrl = dl,
                infoUrl = link,
                sizeBytes = size,
                seeders = seeders,
                peers = peers,
                dateLabel = pubDate,
            )
        }
        return out
    }

    private fun httpGet(urlStr: String): String? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 6000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "application/json, application/xml, text/xml, */*")
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return null
            }
            String(conn.inputStream.use { TorrentEngine.readBoundedBytes(it, MAX_FEED_BYTES) }, Charsets.UTF_8)
                .also { conn.disconnect() }
        } catch (t: Throwable) {
            Log.w(TAG, "Search fetch failed (${TorrentEngine.sanitizeUrlForLog(urlStr)}): ${t.message}")
            null
        }
    }
}
