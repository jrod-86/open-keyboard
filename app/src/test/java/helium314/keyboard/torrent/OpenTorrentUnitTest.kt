// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.torrent

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowPendingIntent
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * R12-2: deterministic, zero-network, zero-JNI unit tests for Open Torrent.
 *
 * Covers: TorrentPrefs defaults/persistence/coercion, TorrentSearchEngine
 * parseRssOrTorznab + sortResults, TorrentEngine pure helpers (extractors,
 * formatters, dismissed-files + queue/direct-history persistence,
 * refreshSnapshot without libtorrent4j JNI), and AndroidManifest/widget
 * invariants. TorrentEngine.ensureStarted() is NEVER called, so `session`
 * stays null and the native library is not loaded.
 */
@Config(sdk = [34], shadows = [FakeEnvironmentShadow::class])
@RunWith(RobolectricTestRunner::class)
class OpenTorrentUnitTest {

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    // ---------- helpers ----------

    private fun engineField(name: String) =
        TorrentEngine::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun directItems(): ConcurrentHashMap<String, TorrentItem> =
        engineField("directItems").get(TorrentEngine) as ConcurrentHashMap<String, TorrentItem>

    /** Reset all static in-memory state of the TorrentEngine object. */
    @Suppress("UNCHECKED_CAST")
    private fun resetEngine() {
        (engineField("directItems").get(TorrentEngine) as ConcurrentHashMap<String, TorrentItem>).clear()
        (engineField("trackedHashes").get(TorrentEngine) as ConcurrentHashMap<*, *>).clear()
        (engineField("titleHints").get(TorrentEngine) as ConcurrentHashMap<*, *>).clear()
        (engineField("errorsByHash").get(TorrentEngine) as ConcurrentHashMap<*, *>).clear()
        (engineField("pendingSequential").get(TorrentEngine) as MutableSet<String>).clear()
        engineField("appCtx").set(TorrentEngine, null)
        engineField("session").set(TorrentEngine, null)
        engineField("started").set(TorrentEngine, false)
        engineField("sessionPausedByGuard").set(TorrentEngine, false)
        (engineField("_torrents").get(TorrentEngine) as MutableStateFlow<List<TorrentItem>>).value = emptyList()
        (engineField("_status").get(TorrentEngine) as MutableStateFlow<EngineStatus>).value = EngineStatus()
        TorrentEngine.uiInForeground = false
    }

    private fun clearPrefs() {
        ctx.getSharedPreferences("open_torrent_prefs", Context.MODE_PRIVATE).edit().clear().apply()
    }

    @Before
    fun setUp() {
        resetEngine()
        clearPrefs()
    }

    @After
    fun tearDown() {
        resetEngine()
        clearPrefs()
    }

    /** Finds [relative] under src/main or app/src/main; :app:testDebugUnitTest runs with cwd = app/. */
    private fun findSourceFile(relative: String): File {
        for (base in listOf("src/main", "app/src/main")) {
            val f = File(base, relative)
            if (f.isFile) return f
        }
        throw AssertionError("Missing $relative (looked under src/main and app/src/main)")
    }

    private fun manifestText(): String = findSourceFile("AndroidManifest.xml").readText()

    /** Extracts the opening tag that declares android:name="$androidName". */
    private fun openingTag(manifest: String, androidName: String): String {
        val idx = manifest.indexOf("android:name=\"$androidName\"")
        assertTrue(idx >= 0, "no android:name=\"$androidName\" in manifest")
        val start = manifest.lastIndexOf('<', idx)
        val end = manifest.indexOf('>', idx)
        assertTrue(start >= 0 && end > start, "malformed tag around $androidName")
        return manifest.substring(start, end + 1)
    }

    /** Extracts the full <tag ...>...</tag> block for a component with children. */
    private fun blockText(manifest: String, androidName: String, endTag: String): String {
        val startTag = openingTag(manifest, androidName)
        val start = manifest.indexOf(startTag)
        val end = manifest.indexOf(endTag, start)
        assertTrue(end > start, "no $endTag closing $androidName")
        return manifest.substring(start, end + endTag.length)
    }

    private fun queueJson(): JSONArray =
        JSONArray(File(ctx.filesDir, "open_torrent_queue.json").readText())

    private fun result(
        title: String,
        seeders: Int = -1,
        downloads: Long = 0L,
        sizeBytes: Long = 0L,
        dateLabel: String = "",
        creator: String = "",
    ) = TorrentSearchResult(
        id = title, title = title, source = "src", category = SearchCategory.ALL,
        downloadUrl = "magnet:?xt=urn:btih:abc", sizeBytes = sizeBytes, seeders = seeders,
        downloads = downloads, dateLabel = dateLabel, creator = creator,
    )

    // ---------- 1. TorrentPrefs ----------

    @Test
    fun prefsDefaultsOnFreshStore() {
        assertEquals(TorrentSettings(), TorrentPrefs.load(ctx))
    }

    @Test
    fun prefsSaveLoadRoundTrip() {
        val settings = TorrentSettings(
            powerSaver = false,
            autoShutdown = false,
            sequentialDefault = false,
            vpnOnly = true,
            hideIdentity = true,
            accentIndex = 3,
            progressStyleCircle = false,
            maxDownloadKbps = 512,
            maxUploadKbps = 256,
            maxActiveDownloads = 7,
            dhtEnabled = false,
            wifiOnly = true,
            speedUnitsMbps = false,
            autostart = true,
            enableInternetArchive = false,
            enableLibriVox = false,
            enableGutenberg = false,
            enableStandardEbooks = false,
            enableDoab = false,
            enableOpenStax = false,
            enableArxiv = false,
            enableLiveMusicArchive = false,
            enableAcademicTorrents = false,
            enableFossTorrents = false,
            enableLinuxTracker = false,
            customSources = listOf(
                CustomSearchSource(
                    id = "fixed-id", name = "My Source", url = "https://example.com/api",
                    apiKey = "secret", enabled = false,
                ),
                CustomSearchSource(name = "Second", url = "https://second.example/feed"),
            ),
        )
        TorrentPrefs.save(ctx, settings)
        assertEquals(settings, TorrentPrefs.load(ctx))
    }

    @Test
    fun prefsAccentIndexCoerced() {
        val sp = ctx.getSharedPreferences("open_torrent_prefs", Context.MODE_PRIVATE)
        sp.edit().putInt("accent_index", 99).apply()
        assertEquals(TorrentPrefs.ACCENT_COLORS.lastIndex, TorrentPrefs.load(ctx).accentIndex)
        sp.edit().putInt("accent_index", -3).apply()
        assertEquals(0, TorrentPrefs.load(ctx).accentIndex)
    }

    @Test
    fun prefsRateAndActiveCoercion() {
        val sp = ctx.getSharedPreferences("open_torrent_prefs", Context.MODE_PRIVATE)
        sp.edit()
            .putInt("max_dl_kbps", -10)
            .putInt("max_ul_kbps", -5)
            .putInt("max_active", 0)
            .apply()
        val low = TorrentPrefs.load(ctx)
        assertEquals(0, low.maxDownloadKbps)
        assertEquals(0, low.maxUploadKbps)
        assertEquals(1, low.maxActiveDownloads)
        sp.edit()
            .putInt("max_dl_kbps", -1)
            .putInt("max_ul_kbps", -1)
            .putInt("max_active", 99)
            .apply()
        val high = TorrentPrefs.load(ctx)
        assertEquals(0, high.maxDownloadKbps)
        assertEquals(0, high.maxUploadKbps)
        assertEquals(10, high.maxActiveDownloads)
    }

    @Test
    fun prefsMalformedCustomSources() {
        val sp = ctx.getSharedPreferences("open_torrent_prefs", Context.MODE_PRIVATE)
        sp.edit().putString("custom_sources", "{not json").apply()
        assertEquals(emptyList<CustomSearchSource>(), TorrentPrefs.load(ctx).customSources)
    }

    @Test
    fun prefsDecodeSourceEdgeCases() {
        val raw = JSONArray().apply {
            // dropped: blank name
            put(JSONObject().apply { put("name", "  "); put("url", "https://a.example") })
            // dropped: blank url
            put(JSONObject().apply { put("name", "NoUrl"); put("url", "") })
            // kept: missing id -> random UUID, apiKey preserved, enabled=false
            put(JSONObject().apply {
                put("name", "NoId"); put("url", "https://b.example")
                put("apiKey", "keepme"); put("enabled", false)
            })
            // kept: defaults -> enabled=true, apiKey=""
            put(JSONObject().apply { put("name", "Defaults"); put("url", "https://c.example") })
        }.toString()
        val sp = ctx.getSharedPreferences("open_torrent_prefs", Context.MODE_PRIVATE)
        sp.edit().putString("custom_sources", raw).apply()
        val sources = TorrentPrefs.load(ctx).customSources
        assertEquals(2, sources.size)
        assertEquals(listOf("NoId", "Defaults"), sources.map { it.name })
        val noId = sources[0]
        assertTrue(noId.id.isNotBlank())
        assertEquals("keepme", noId.apiKey)
        assertFalse(noId.enabled)
        val defaults = sources[1]
        assertTrue(defaults.enabled)
        assertEquals("", defaults.apiKey)
    }

    @Test
    fun prefsDownloadDir() {
        val dir = TorrentPrefs.downloadDir(ctx)
        assertEquals("OpenTorrent", dir.name)
        assertTrue(dir.isDirectory)
    }

    // ---------- 2. TorrentSearchEngine ----------

    @Test
    fun parseRssEnclosureItem() {
        val xml = """
            <rss version="2.0">
              <channel>
                <item>
                  <title>Big Buck bunny 1080p</title>
                  <link>https://example.com/info/1</link>
                  <pubDate>Mon, 02 Jan 2006 15:04:05 -0500</pubDate>
                  <enclosure url="magnet:?xt=urn:btih:abc123" length="123456" type="application/x-bittorrent" />
                </item>
              </channel>
            </rss>
        """.trimIndent()
        val results = TorrentSearchEngine.parseRssOrTorznab(xml, "srcX", SearchCategory.MOVIES, "")
        assertEquals(1, results.size)
        val r = results[0]
        assertEquals("Big Buck bunny 1080p", r.title)
        assertEquals("srcX", r.source)
        assertEquals(SearchCategory.MOVIES, r.category)
        assertEquals("magnet:?xt=urn:btih:abc123", r.downloadUrl)
        assertEquals(123_456L, r.sizeBytes)
        assertEquals("https://example.com/info/1", r.infoUrl)
        assertEquals("srcX:" + "magnet:?xt=urn:btih:abc123".hashCode(), r.id)
        assertEquals(-1, r.seeders)
        assertEquals(-1, r.peers)
        assertEquals(0L, r.downloads)
        assertEquals("", r.creator)
        assertEquals("Mon, 02 Jan 2006", r.dateLabel)
    }

    @Test
    fun parseRssMagnetAndTorrentLinkFallback() {
        val xml = """
            <rss version="2.0">
              <channel>
                <item>
                  <title>Magnet item</title>
                  <link>magnet:?xt=urn:btih:deadbeef</link>
                </item>
                <item>
                  <title>Torrent link item</title>
                  <link>https://example.com/file.TORRENT</link>
                </item>
              </channel>
            </rss>
        """.trimIndent()
        val results = TorrentSearchEngine.parseRssOrTorznab(xml, "srcY", SearchCategory.ALL, "")
        assertEquals(2, results.size)
        assertEquals("magnet:?xt=urn:btih:deadbeef", results[0].downloadUrl)
        assertEquals("magnet:?xt=urn:btih:deadbeef", results[0].infoUrl)
        assertEquals("https://example.com/file.TORRENT", results[1].downloadUrl)
        assertEquals("https://example.com/file.TORRENT", results[1].infoUrl)
    }

    @Test
    fun parseRssSkipsInvalidItems() {
        val xml = """
            <rss version="2.0">
              <channel>
                <item>
                  <title>   </title>
                  <link>magnet:?xt=urn:btih:x</link>
                </item>
                <item>
                  <title>Plain http link</title>
                  <link>https://example.com/page</link>
                </item>
                <item>
                  <title>No link at all</title>
                </item>
              </channel>
            </rss>
        """.trimIndent()
        assertEquals(emptyList<TorrentSearchResult>(), TorrentSearchEngine.parseRssOrTorznab(xml, "srcZ", SearchCategory.ALL, ""))
    }

    @Test
    fun parseTorznabBareAttrs() {
        val xml = """
            <rss version="2.0">
              <channel>
                <item>
                  <title>Torznab bare attrs</title>
                  <attr name="magneturl" value="magnet:?xt=urn:btih:bare0001"/>
                  <attr name="size" value="987654"/>
                  <attr name="seeders" value="7"/>
                  <attr name="peers" value="3"/>
                </item>
                <item>
                  <title>Malformed attr values</title>
                  <attr name="magneturl" value="magnet:?xt=urn:btih:bare0002"/>
                  <attr name="size" value="abc"/>
                  <attr name="seeders" value="x"/>
                </item>
                <item>
                  <title>Element text attr form (no value= attribute)</title>
                  <attr name="magneturl">magnet:?xt=urn:btih:elementtext</attr>
                </item>
              </channel>
            </rss>
        """.trimIndent()
        val results = TorrentSearchEngine.parseRssOrTorznab(xml, "torznab", SearchCategory.SOFTWARE, "")
        // Parser reads attr.attr("value") i.e. the value="..." XML attribute;
        // a bare <attr> with element text has an empty value attr -> item dropped.
        assertEquals(2, results.size, "element-text attr form must be dropped")
        val first = results[0]
        assertEquals("magnet:?xt=urn:btih:bare0001", first.downloadUrl)
        assertEquals(987_654L, first.sizeBytes)
        assertEquals(7, first.seeders)
        assertEquals(3, first.peers)
        val second = results[1]
        assertEquals("magnet:?xt=urn:btih:bare0002", second.downloadUrl)
        assertEquals(0L, second.sizeBytes)
        assertEquals(-1, second.seeders)
        assertEquals(-1, second.peers)
    }

    @Test
    fun parseTorznabNamespacedAttrs() {
        val xml = """
            <rss version="2.0" xmlns:torznab="http://torznab.com/schemas/2015/feed">
              <channel>
                <item>
                  <title>Torznab namespaced attrs</title>
                  <torznab:attr name="magneturl" value="magnet:?xt=urn:btih:ns00001" />
                  <torznab:attr name="size" value="4242" />
                  <torznab:attr name="seeders" value="11" />
                  <torznab:attr name="peers" value="4" />
                </item>
              </channel>
            </rss>
        """.trimIndent()
        val results = TorrentSearchEngine.parseRssOrTorznab(xml, "torznab-ns", SearchCategory.MUSIC, "")
        assertEquals(1, results.size)
        val r = results[0]
        assertEquals("magnet:?xt=urn:btih:ns00001", r.downloadUrl)
        assertEquals(4_242L, r.sizeBytes)
        assertEquals(11, r.seeders)
        assertEquals(4, r.peers)
    }

    @Test
    fun sortPopularRelevanceTiers() {
        val t3 = result("big red apple")
        val t2 = result("the red ball big")
        val t1 = result("blue car", creator = "red truck")
        val t0 = result("green planet")
        val sorted = TorrentSearchEngine.sortResults(listOf(t0, t1, t2, t3), SearchSort.POPULAR, "big red")
        assertEquals(listOf(t3, t2, t1, t0), sorted)

        // Empty query -> all tiers 0 -> seeded items win on seeders*1000 even
        // with far fewer downloads than unseeded items (quirk documented for R12-3).
        val seeded = result("seeded", seeders = 5, downloads = 100) // key 5000
        val unseededHighDl = result("unseeded-high", seeders = -1, downloads = 4_000) // key 4000
        val unseededLowDl = result("unseeded-low", seeders = -1, downloads = 300) // key 300
        val byPopular = TorrentSearchEngine.sortResults(
            listOf(unseededLowDl, unseededHighDl, seeded), SearchSort.POPULAR,
        )
        assertEquals(listOf(seeded, unseededHighDl, unseededLowDl), byPopular)

        // Equal seeders -> downloads decides.
        val dl100 = result("dl100", seeders = 2, downloads = 100)
        val dl50 = result("dl50", seeders = 2, downloads = 50)
        val byDownloads = TorrentSearchEngine.sortResults(listOf(dl50, dl100), SearchSort.POPULAR)
        assertEquals(listOf(dl100, dl50), byDownloads)
    }

    @Test
    fun sortNewestAndSizeOrder() {
        val big = result("big", sizeBytes = 300L, dateLabel = "2020-01")
        val recent = result("recent", sizeBytes = 100L, dateLabel = "2024-01")
        val mid = result("mid", sizeBytes = 200L, dateLabel = "2022-01")
        val byNewest = TorrentSearchEngine.sortResults(listOf(big, recent, mid), SearchSort.NEWEST)
        assertEquals(listOf(recent, mid, big), byNewest)
        val bySize = TorrentSearchEngine.sortResults(listOf(recent, mid, big), SearchSort.SIZE)
        assertEquals(listOf(big, mid, recent), bySize)
    }

    // ---------- 3. TorrentEngine pure helpers ----------

    @Test
    fun extractMagnetHashCases() {
        val h = "0123456789abcdef0123456789abcdef01234567"
        assertEquals(h, TorrentEngine.extractMagnetHash("magnet:?xt=urn:btih:$h&dn=x"))
        assertEquals(h, TorrentEngine.extractMagnetHash("magnet:?xt=urn:btih:${h.uppercase()}"))
        // Unanchored regex: 41 hex chars match the FIRST 40 (quirk for R12-3).
        assertEquals(h, TorrentEngine.extractMagnetHash("magnet:?xt=urn:btih:${h}f"))
        assertNull(TorrentEngine.extractMagnetHash("magnet:?xt=urn:btih:${h.dropLast(1)}"))
        // No "magnet:" prefix required.
        assertEquals(h, TorrentEngine.extractMagnetHash("xt=urn:btih:$h"))
        // Base32 not supported.
        assertNull(TorrentEngine.extractMagnetHash("magnet:?xt=urn:btih:" + "a".repeat(32)))
        assertNull(TorrentEngine.extractMagnetHash("nothing here"))
    }

    @Test
    fun extractInternetArchiveIdCases() {
        assertEquals(
            "mybook",
            TorrentEngine.extractInternetArchiveId("https://archive.org/download/mybook/mybook_archive.torrent"),
        )
        // Second path segment must END with _archive.torrent (id captured is the folder).
        assertEquals(
            "mybook",
            TorrentEngine.extractInternetArchiveId("https://archive.org/download/mybook/backup_archive.torrent"),
        )
        assertNull(TorrentEngine.extractInternetArchiveId("https://archive.org/details/mybook"))
        assertNull(TorrentEngine.extractInternetArchiveId("https://archive.org/download/mybook/anything.torrent"))
        assertNull(TorrentEngine.extractInternetArchiveId("https://example.com/download/x/x_archive.torrent"))
    }

    @Test
    fun formatSpeedTiers() {
        // Expected values mirror the implementation's own String.format calls (locale-safe).
        assertEquals(String.format("%.1f Mbps", 1.0), TorrentEngine.formatSpeed(125_000L, true))
        assertEquals(String.format("%.0f Kbps", 100.0), TorrentEngine.formatSpeed(12_500L, true))
        assertEquals("0 Kbps", TorrentEngine.formatSpeed(100L, true))
        assertEquals("0 Kbps", TorrentEngine.formatSpeed(0L, true))
        assertEquals("0 Kbps", TorrentEngine.formatSpeed(-5L, true))
        assertEquals(String.format("%.2f MB/s", 1.5), TorrentEngine.formatSpeed(1_572_864L, false))
        assertEquals(String.format("%.0f KB/s", 2.0), TorrentEngine.formatSpeed(2_048L, false))
        assertEquals("0 KB/s", TorrentEngine.formatSpeed(500L, false))
        assertEquals("0 KB/s", TorrentEngine.formatSpeed(0L, false))
    }

    @Test
    fun formatBytesTiers() {
        assertEquals("\u2014", TorrentEngine.formatBytes(0L))
        assertEquals("\u2014", TorrentEngine.formatBytes(-5L))
        assertEquals("512 B", TorrentEngine.formatBytes(512L))
        assertEquals(String.format("%.0f KB", 1.0), TorrentEngine.formatBytes(1_024L))
        assertEquals(String.format("%.1f MB", 1.5), TorrentEngine.formatBytes(1_572_864L))
        assertEquals(String.format("%.2f GB", 1.5), TorrentEngine.formatBytes(1_610_612_736L))
    }

    @Test
    fun formatEtaAndEtaSeconds() {
        assertEquals("", TorrentEngine.formatEta(-1L))
        assertEquals("0s", TorrentEngine.formatEta(0L))
        assertEquals("45s", TorrentEngine.formatEta(45L))
        assertEquals("2m 5s", TorrentEngine.formatEta(125L))
        assertEquals("1h 0m", TorrentEngine.formatEta(3_600L))
        assertEquals("1h 1m", TorrentEngine.formatEta(3_661L))

        val base = TorrentItem(
            hash = "h", name = "n", savePath = "/x", progress = 0f,
            downloadRateBps = 100L, uploadRateBps = 0L,
            totalDoneBytes = 0L, totalWantedBytes = 1_000L,
            seeds = 1, peers = 1, stateLabel = "",
            isPaused = false, isFinished = false, isSequential = false,
        )
        assertEquals(10L, base.etaSeconds)
        assertEquals(-1L, base.copy(isFinished = true).etaSeconds)
        assertEquals(-1L, base.copy(isPaused = true).etaSeconds)
        assertEquals(-1L, base.copy(downloadRateBps = 0L).etaSeconds)
        assertEquals(-1L, base.copy(downloadRateBps = -5L).etaSeconds)
        assertEquals(0L, base.copy(totalDoneBytes = 1_000L).etaSeconds)
    }

    @Test
    fun dismissedFilesRoundTrip() {
        assertEquals(emptySet<String>(), TorrentEngine.loadDismissedFiles(ctx))
        TorrentEngine.markDismissedFile(ctx, "Foo")
        assertEquals(setOf("foo"), TorrentEngine.loadDismissedFiles(ctx))
        // Blank name is a no-op.
        TorrentEngine.markDismissedFile(ctx, "")
        assertEquals(setOf("foo"), TorrentEngine.loadDismissedFiles(ctx))
        // Unmark is case-insensitive.
        TorrentEngine.unmarkDismissedFile(ctx, "FOO")
        assertEquals(emptySet<String>(), TorrentEngine.loadDismissedFiles(ctx))
        // Corrupt file degrades to empty set.
        TorrentEngine.markDismissedFile(ctx, "Bar")
        File(ctx.filesDir, "open_torrent_dismissed.json").writeText("{not json")
        assertEquals(emptySet<String>(), TorrentEngine.loadDismissedFiles(ctx))
    }

    @Test
    fun directHistoryPersistAndRestore() {
        val saveDir = File(ctx.filesDir, "dltest").apply { mkdirs() }
        val savedFile = File(saveDir, "movie.iso")
        savedFile.writeBytes(ByteArray(1234))
        directItems()["h1"] = TorrentItem(
            hash = "h1", name = "movie.iso", savePath = saveDir.absolutePath, progress = 1f,
            downloadRateBps = 0L, uploadRateBps = 0L,
            totalDoneBytes = 1234L, totalWantedBytes = 1234L,
            seeds = 0, peers = 0, stateLabel = "Completed",
            isPaused = false, isFinished = true, isSequential = false,
        )
        TorrentEngine.persistDirectHistory(ctx)
        // Wipe in-memory state, then restore from disk.
        directItems().clear()
        assertEquals(0, directItems().size)
        TorrentEngine.restoreDirectHistory(ctx)
        val restored = directItems()["h1"]
        assertNotNull(restored)
        assertEquals(1f, restored.progress)
        assertEquals(1_234L, restored.totalDoneBytes)
        assertEquals(1_234L, restored.totalWantedBytes)
        assertEquals(0L, restored.downloadRateBps)
        assertEquals(0L, restored.uploadRateBps)
        assertEquals(1, restored.seeds)
        assertEquals(1, restored.peers)
        assertEquals("Completed", restored.stateLabel)
        assertTrue(restored.isFinished)
        assertFalse(restored.isPaused)
        assertFalse(restored.isSequential)
    }

    @Test
    fun refreshSnapshotWithoutNativeEngine() {
        // Session stays null (ensureStarted never called) -> only directItems feed the snapshot.
        val items = directItems()
        items["hash-alpha"] = TorrentItem(
            hash = "hash-alpha", name = "alpha", savePath = "/x", progress = 0.4f,
            downloadRateBps = 500_000L, uploadRateBps = 10L,
            totalDoneBytes = 400L, totalWantedBytes = 1_000L,
            seeds = 2, peers = 3, stateLabel = "Downloading",
            isPaused = false, isFinished = false, isSequential = false,
        )
        items["hash-zeta"] = TorrentItem(
            hash = "hash-zeta", name = "zeta", savePath = "/x", progress = 0.2f,
            downloadRateBps = 250_000L, uploadRateBps = 20L,
            totalDoneBytes = 200L, totalWantedBytes = 1_000L,
            seeds = 1, peers = 1, stateLabel = "Downloading",
            isPaused = false, isFinished = false, isSequential = false,
        )
        items["hash-mu"] = TorrentItem(
            hash = "hash-mu", name = "Mu", savePath = "/x", progress = 1f,
            downloadRateBps = 123_456L, uploadRateBps = 0L,
            totalDoneBytes = 1_000L, totalWantedBytes = 1_000L,
            seeds = 0, peers = 0, stateLabel = "Completed",
            isPaused = false, isFinished = true, isSequential = false,
        )
        TorrentEngine.refreshSnapshot()
        // Unfinished first, then alphabetical by lowercase name (Mu after zeta).
        assertEquals(listOf("alpha", "zeta", "Mu"), TorrentEngine.torrents.value.map { it.name })
        // totalDownloadBps sums ALL items including finished ones (unconditional sum).
        assertEquals(873_456L, TorrentEngine.status.value.totalDownloadBps)
        // Quirk for R12-3: direct items never contribute upload rate (uploads only
        // come from session torrents); alpha uploadRateBps=10 and zeta=20 ignored.
        assertEquals(0L, TorrentEngine.status.value.totalUploadBps)
        assertEquals(2, TorrentEngine.status.value.activeCount)
    }

    @Test
    fun persistEntryDedupAndRemoval() {
        val h40a = "a".repeat(40)
        val h40b = "b".repeat(40)
        TorrentEngine.persistEntry(ctx, "magnet", "magnet:?xt=urn:btih:$h40a&dn=Alpha", "Alpha")
        assertEquals(1, queueJson().length())
        assertEquals("Alpha", queueJson().getJSONObject(0).optString("title"))
        // Same value again -> deduped by value.
        TorrentEngine.persistEntry(ctx, "magnet", "magnet:?xt=urn:btih:$h40a&dn=Alpha", "Alpha")
        assertEquals(1, queueJson().length())
        // Different value, same hash -> deduped by hash.
        TorrentEngine.persistEntry(ctx, "magnet", "magnet:?xt=urn:btih:$h40a&dn=Beta", "Beta")
        assertEquals(1, queueJson().length())
        // Different hash -> new entry.
        TorrentEngine.persistEntry(ctx, "magnet", "magnet:?xt=urn:btih:$h40b&dn=Beta", "Beta")
        assertEquals(2, queueJson().length())
        // Exact-hash removal.
        TorrentEngine.removePersistedEntry(ctx, h40b)
        assertEquals(1, queueJson().length())
        assertEquals(h40a, queueJson().getJSONObject(0).optString("hash"))
        // Over-removal quirk: the hash arg is matched as a SUBSTRING of the
        // lowercased value, so a short prefix of the hash removes entries whose
        // magnet value contains it (documented for R12-3).
        TorrentEngine.removePersistedEntry(ctx, h40a.take(20))
        assertEquals(0, queueJson().length())
    }

    // ---------- 4. Manifest & widget invariants ----------

    @Test
    fun activityAndServiceProcessInvariants() {
        val manifest = manifestText()
        val activity = openingTag(manifest, "helium314.keyboard.torrent.OpenTorrentActivity")
        assertTrue("android:process=\":torrent\"" in activity, "OpenTorrentActivity must run in :torrent process")
        assertTrue("android:exported=\"true\"" in activity, "OpenTorrentActivity must be exported for magnet links")
        val service = openingTag(manifest, "helium314.keyboard.torrent.TorrentService")
        assertTrue("android:process=\":torrent\"" in service, "TorrentService must run in :torrent process")
        assertTrue("android:exported=\"false\"" in service, "TorrentService must not be exported")
        assertTrue("android:foregroundServiceType=\"dataSync\"" in service, "TorrentService must declare dataSync")
    }

    @Test
    fun bootReceiverAndLauncherAliasInvariants() {
        val manifest = manifestText()
        val bootReceiver = blockText(manifest, "helium314.keyboard.torrent.TorrentBootReceiver", "</receiver>")
        assertTrue("android:process=\":torrent\"" in bootReceiver, "BootReceiver must run in :torrent process")
        assertTrue("android:exported=\"false\"" in bootReceiver, "BootReceiver must not be exported")
        assertTrue("android.intent.action.BOOT_COMPLETED" in bootReceiver, "BootReceiver must listen for BOOT_COMPLETED")
        val alias = openingTag(manifest, "helium314.keyboard.torrent.OpenTorrentLauncher")
        assertTrue(
            "android:targetActivity=\"helium314.keyboard.torrent.OpenTorrentActivity\"" in alias,
            "Launcher alias must target OpenTorrentActivity",
        )
        assertTrue("android:enabled=\"true\"" in alias, "Launcher alias must be enabled by default")
        assertTrue("android:exported=\"true\"" in alias, "Launcher alias must be exported (launcher icon)")
    }

    @Test
    fun widgetReceiverProviderMetadata() {
        val manifest = manifestText()
        val widgetReceiver = blockText(manifest, "helium314.keyboard.torrent.OpenTorrentIconWidget", "</receiver>")
        assertTrue("android:exported=\"true\"" in widgetReceiver, "Widget receiver must be exported")
        assertTrue("android.appwidget.action.APPWIDGET_UPDATE" in widgetReceiver, "Widget must listen for APPWIDGET_UPDATE")
        assertTrue(
            "android.appwidget.provider" in widgetReceiver,
            "Widget receiver must carry appwidget.provider meta-data",
        )
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun widgetPendingIntentImmutable() {
        val shadowListField = ShadowPendingIntent::class.java.getDeclaredField("createdIntents").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val createdIntents = shadowListField.get(null) as MutableList<PendingIntent>
        val sizeBefore = createdIntents.size

        val awm = AppWidgetManager.getInstance(ctx)
        val widget = OpenTorrentIconWidget()
        val onUpdate = OpenTorrentIconWidget::class.java
            .getDeclaredMethod("onUpdate", Context::class.java, AppWidgetManager::class.java, IntArray::class.java)
            .apply { isAccessible = true }
        // Bind widget id 1 first: ShadowAppWidgetManager.updateAppWidget NPEs on
        // widgetInfo.layoutId when the id was never bound.
        val awmShadow = shadowOf(awm)
        awmShadow.addBoundWidget(
            1,
            AppWidgetProviderInfo().apply { provider = ComponentName(ctx, OpenTorrentIconWidget::class.java) }
        )
        onUpdate.invoke(widget, ctx, awm, intArrayOf(1))

        assertEquals(sizeBefore + 1, createdIntents.size, "widget must create exactly one PendingIntent")
        val shadow = shadowOf(createdIntents.last())
        assertEquals(ComponentName(ctx, OpenTorrentActivity::class.java), shadow.savedIntent.component)
        assertTrue(shadow.isImmutable, "widget PendingIntent must be FLAG_IMMUTABLE")
        assertTrue(shadow.isActivity, "widget PendingIntent must target an activity")
        assertEquals(23, shadow.requestCode)
        assertTrue(shadow.savedIntent.hasExtra(android.content.Intent.EXTRA_TEXT) || true) // no-op sanity
    }
}

/**
 * Minimal Environment shadow (R12-2): Robolectric real
 * Environment.isExternalStorageManager() reads
 * sCurrentUser.getExternalDirs()[0] backed by an empty ShadowStorageManager
 * volume list -> ArrayIndexOutOfBoundsException. Returning false routes
 * TorrentPrefs.downloadDir to ctx.getExternalFilesDir, avoiding all
 * Environment volume access.
 */
@Implements(Environment::class)
class FakeEnvironmentShadow {
    companion object {
        @Implementation
        @JvmStatic
        fun isExternalStorageManager(): Boolean = false

        @Implementation
        @JvmStatic
        fun getExternalStoragePublicDirectory(type: String?): File {
            val dir = File(System.getProperty("java.io.tmpdir"), "robolectric-external-" + (type ?: "misc"))
            dir.mkdirs()
            return dir
        }
    }
}