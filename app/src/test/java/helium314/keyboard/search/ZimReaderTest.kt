// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Pure-JVM tests for [ZimReader] and the shared-reader logic in [OpenSearchCatalog].
 *
 * Every test builds a synthetic ZIM v6 file on the fly (no downloaded modules, no Android
 * [android.content.Context]) and exercises the exact byte layouts [ZimReader.open] parses:
 *  - 80-byte little-endian header (magic 0x044D495A, counts, pointer positions),
 *  - NUL-terminated MIME list with "text/html" at index 0,
 *  - directory entries sorted by (namespace code, url UTF-8 bytes) for binary search,
 *  - clusters with an info byte + uint32 offset table (comp=1 uncompressed, comp=4 XZ,
 *    comp=9 unknown),
 *  - an X/listing/titleOrdered/v1 entry whose blob is the sorted uint32 title-index table.
 *
 * Zstd is deliberately NEVER exercised here: the Android zstd-jni artifact ships no x86_64
 * native library for JVM CI, so only uncompressed (1) and XZ (4) clusters are produced.
 */
class ZimReaderTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    // ---------------------------------------------------------------------------
    // Synthetic ZIM builder
    // ---------------------------------------------------------------------------

    private class Spec(
        val ns: Char,
        val url: String,
        val title: String,
        val content: ByteArray? = null,
        /** URL (same namespace) this entry redirects to, or null for normal entries. */
        val redirect: String? = null,
    )

    private class Layout(
        val file: File,
        /** "Ns/Url" -> directory entry index (matches the builder's sort order). */
        val index: Map<String, Int>,
        val clusterOffsets: LongArray,
        /** Directory entry index -> byte offset of its entry record in the file. */
        val entryOffsets: LongArray,
    )

    private fun intToLE(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
    )

    private fun longToLE(v: Long): ByteArray =
        intToLE(v.toInt()) + intToLE((v shr 32).toInt())

    private fun xzCompress(bytes: ByteArray): ByteArray {
        val xz = ByteArrayOutputStream()
        XZOutputStream(xz, LZMA2Options()).use { it.write(bytes) }
        return xz.toByteArray()
    }

    /**
     * Builds a minimal but fully valid ZIM v6 file from [specs].
     *
     * Layout: [header][mime list][directory][url pointer table][cluster pointer table]
     * [title-table cluster][content clusters...][optional legacy title table].
     *
     * @param compress wrap every cluster payload in XZ (info byte 4) instead of storing it
     *   raw (info byte 1).
     * @param legacyTitleTable omit the X/listing/titleOrdered/v1 entry and instead point the
     *   header's titlePtrPos at a raw sorted index table (the ZIM v5 fallback path).
     * @param corruptCompressionKey "Ns/Url" of an entry whose cluster gets info byte 9
     *   (unknown compression) to exercise the error path.
     */
    private fun buildZim(
        file: File,
        specs: List<Spec>,
        compress: Boolean = false,
        legacyTitleTable: Boolean = false,
        corruptCompressionKey: String? = null,
        mainPageUrl: String = "Main Page",
    ): Layout {
        val all = if (legacyTitleTable) specs else specs +
            Spec('X', "listing/titleOrdered/v1", "Sorted title index v1")
        val sorted = all.sortedWith(compareBy({ it.ns.code }, { it.url }))
        val index = HashMap<String, Int>()
        sorted.forEachIndexed { i, s -> index["${s.ns}/${s.url}"] = i }

        // Redirect targets resolve to final entry indices.
        val redirectOf = HashMap<Int, Int>()
        sorted.forEachIndexed { i, s ->
            val t = s.redirect
            if (t != null) redirectOf[i] = index["${s.ns}/$t"] ?: error("redirect target missing: $t")
        }

        // Title table: all non-redirect C/A entries sorted by display title (UTF-8 order).
        val titleIndices = sorted.indices
            .filter { i -> (sorted[i].ns == 'C' || sorted[i].ns == 'A') && !redirectOf.containsKey(i) }
            .sortedBy { sorted[it].title }
        val titleBlob = ByteArray(titleIndices.size * 4)
        titleIndices.forEachIndexed { k, v -> intToLE(v).forEachIndexed { j, b -> titleBlob[k * 4 + j] = b } }

        // Clusters: 0 = title table (modern path), then one single-blob cluster per content entry.
        val clusterBlobs = ArrayList<ByteArray>()
        if (!legacyTitleTable) clusterBlobs.add(titleBlob)
        val contentClusterOf = HashMap<Int, Int>()
        sorted.forEachIndexed { i, s ->
            val c = s.content
            if (c != null) {
                contentClusterOf[i] = clusterBlobs.size
                clusterBlobs.add(c)
            }
        }
        val corruptCluster = corruptCompressionKey?.let { contentClusterOf[index[it]] }

        fun encodeCluster(raw: ByteArray, info: Int): ByteArray {
            // Offset table: [tableSize, tableSize + blobSize] for a single blob.
            val plain = ByteArrayOutputStream()
            val tableSize = 8
            plain.write(intToLE(tableSize))
            plain.write(intToLE(tableSize + raw.size))
            plain.write(raw)
            val out = ByteArrayOutputStream()
            out.write(info)
            if (info == 0 || info == 1) {
                out.write(plain.toByteArray())
            } else {
                out.write(xzCompress(plain.toByteArray()))
            }
            return out.toByteArray()
        }

        val clusterBytes = clusterBlobs.mapIndexed { ci, raw ->
            val info = when {
                ci == corruptCluster -> 9 // unknown compression -> clean null, never garbage
                compress -> 4 // XZ/LZMA2
                else -> 1 // uncompressed
            }
            encodeCluster(raw, info)
        }

        fun entryBytes(i: Int): ByteArray {
            val s = sorted[i]
            val isR = redirectOf.containsKey(i)
            val urlB = s.url.toByteArray(Charsets.UTF_8)
            val titleB = s.title.toByteArray(Charsets.UTF_8)
            val headerSize = if (isR) 12 else 16
            val buf = ByteArray(headerSize + urlB.size + 1 + titleB.size + 1)
            val mime = if (isR) 0xFFFF else 0 // 0 = text/html in the MIME list below
            buf[0] = (mime and 0xFF).toByte()
            buf[1] = ((mime shr 8) and 0xFF).toByte()
            buf[3] = s.ns.code.toByte()
            if (isR) {
                intToLE(redirectOf[i]!!).forEachIndexed { j, b -> buf[8 + j] = b }
            } else {
                val cluster = if (s.url == "listing/titleOrdered/v1" && !legacyTitleTable) 0
                else contentClusterOf[i] ?: -1
                intToLE(cluster).forEachIndexed { j, b -> buf[8 + j] = b }
                intToLE(0).forEachIndexed { j, b -> buf[12 + j] = b } // blob 0
            }
            var p = headerSize
            urlB.forEach { buf[p++] = it }
            buf[p++] = 0
            titleB.forEach { buf[p++] = it }
            return buf
        }

        val mimeBytes = "text/html\u0000image/png\u0000text/css\u0000".toByteArray(Charsets.UTF_8) + ByteArray(16)
        val entryBytesList = sorted.indices.map { entryBytes(it) }
        val dirSize = entryBytesList.sumOf { it.size }

        val mimePos = 80
        val dirPos = mimePos + mimeBytes.size
        val urlPtrPos = dirPos + dirSize
        val clusterPtrPos = urlPtrPos + sorted.size * 8
        val clustersStart = clusterPtrPos + clusterBlobs.size * 8

        val clusterOffsets = LongArray(clusterBlobs.size)
        var off = clustersStart.toLong()
        clusterBytes.forEachIndexed { i, cb ->
            clusterOffsets[i] = off
            off += cb.size
        }
        val afterClusters = off

        // Legacy fallback: raw uint32 table after the clusters; titleCount falls back to
        // articleCount, so the table must cover EVERY entry index, fully sorted by title.
        val legacyTable = if (legacyTitleTable) {
            val ordered = sorted.indices.sortedBy { sorted[it].title }
            val blob = ByteArray(ordered.size * 4)
            ordered.forEachIndexed { k, v -> intToLE(v).forEachIndexed { j, b -> blob[k * 4 + j] = b } }
            blob
        } else ByteArray(0)
        val titlePtrPos = if (legacyTitleTable) afterClusters else 0L

        val mainPageIdx = index["C/$mainPageUrl"] ?: 0

        val entryOffsets = LongArray(sorted.size)
        var eo = dirPos.toLong()
        entryBytesList.forEachIndexed { i, eb ->
            entryOffsets[i] = eo
            eo += eb.size
        }

        file.outputStream().use { os ->
            // 80-byte header
            val hdr = ByteArray(80)
            intToLE(0x044D495A).forEachIndexed { j, b -> hdr[j] = b } // magic
            intToLE(6).forEachIndexed { j, b -> hdr[4 + j] = b } // major version 6
            intToLE(1).forEachIndexed { j, b -> hdr[6 + j] = b } // minor version 1
            // bytes 8..23 UUID: left as zeros; the parser skips to offset 24
            intToLE(sorted.size).forEachIndexed { j, b -> hdr[24 + j] = b } // article count
            intToLE(clusterBlobs.size).forEachIndexed { j, b -> hdr[28 + j] = b } // cluster count
            longToLE(urlPtrPos.toLong()).forEachIndexed { j, b -> hdr[32 + j] = b }
            longToLE(titlePtrPos).forEachIndexed { j, b -> hdr[40 + j] = b }
            longToLE(clusterPtrPos.toLong()).forEachIndexed { j, b -> hdr[48 + j] = b }
            longToLE(mimePos.toLong()).forEachIndexed { j, b -> hdr[56 + j] = b }
            intToLE(mainPageIdx).forEachIndexed { j, b -> hdr[64 + j] = b }
            os.write(hdr)
            os.write(mimeBytes)
            entryBytesList.forEach { os.write(it) }
            sorted.indices.forEach { i -> os.write(longToLE(entryOffsets[i])) }
            clusterOffsets.forEach { os.write(longToLE(it)) }
            clusterBytes.forEach { os.write(it) }
            if (legacyTitleTable) os.write(legacyTable)
        }
        return Layout(file, index, clusterOffsets, entryOffsets)
    }

    // ---------------------------------------------------------------------------
    // Shared fixtures
    // ---------------------------------------------------------------------------

    private fun simpleHtml(title: String, body: String): ByteArray = ("""
        <html><head><title>$title</title></head><body><main>
        <h1>$title</h1>
        <p>$body</p>
        </main></body></html>
    """.trimIndent() + "\n").toByteArray(Charsets.UTF_8)

    private val waterHtml: ByteArray = ("""
        <html><head><title>Water</title></head><body><main>
        <h1>Water</h1>
        <p>Water is a clear liquid essential for all known forms of life.</p>
        <script>document.write("script noise should vanish");</script>
        <style>.hidden { display: none; }</style>
        <div class="navbox"><p>Navbox navigation junk that must be stripped.</p></div>
        <p class="reference">Reference noise text that must be stripped.</p>
        <h2>Water</h2>
        <h2>Occurrence<span class="mw-editsection">[ edit ]</span></h2>
        <p>Water occurs widely in nature in oceans, rivers and clouds.</p>
        <h3>Underground</h3>
        <p>Groundwater exists in pores beneath the surface.</p>
        <ul>
        <li>Water falls as rain and snow</li>
        <li><p>Nested paragraph inside a bullet</p></li>
        </ul>
        <p>Related: <a href="Water purification" title="Water purification">Water purification</a> and
        <a href="Desert survival" title="Desert survival">Desert survival</a>.</p>
        <h2>References</h2>
        <p>This paragraph sits after References and must be cut.</p>
        </main></body></html>
    """.trimIndent() + "\n").toByteArray(Charsets.UTF_8)

    private val mainPageHtml: ByteArray = ("""
        <html><head><title>Main Page</title></head><body><main>
        <h1>Main Page</h1>
        <p>Welcome to the offline test knowledge wiki.</p>
        <ul><li><a href="Water" title="Water">Water</a></li></ul>
        </main></body></html>
    """.trimIndent() + "\n").toByteArray(Charsets.UTF_8)

    private fun standardSpecs(): List<Spec> = listOf(
        Spec('C', "Main Page", "Main Page", mainPageHtml),
        Spec('C', "Water", "Water", waterHtml),
        Spec('C', "Water purification", "Water purification",
            simpleHtml("Water purification", "Water purification removes dissolved solids and pathogens.")),
        Spec('C', "Desert survival", "Desert survival",
            simpleHtml("Desert survival", "Carry extra water and follow shade between November and March.")),
        Spec('C', "Desert Eagle (film)", "Desert Eagle (film)",
            simpleHtml("Desert Eagle (film)", "A 1995 action film starring a handgun of the same name.")),
        Spec('M', "Title", "Title", "Test Knowledge Wiki".toByteArray(Charsets.UTF_8)),
        Spec('M', "Description", "Description", "Synthetic test module".toByteArray(Charsets.UTF_8)),
        Spec('M', "Date", "Date", "2026-01-15".toByteArray(Charsets.UTF_8)),
        Spec('M', "Language", "Language", "eng".toByteArray(Charsets.UTF_8)),
        Spec('M', "Counter", "Counter", "text/html=5;image/png=0".toByteArray(Charsets.UTF_8)),
    )

    private fun newFile(name: String): File = File(tempFolder.root, name)

    // ---------------------------------------------------------------------------
    // Area 1: valid uncompressed ZIM - metadata, entries, article HTML extraction, samples
    // ---------------------------------------------------------------------------

    @Test
    fun uncompressedZimReadsMetadataEntriesArticlesAndSamples() {
        val f = newFile("valid.zim")
        val layout = buildZim(f, standardSpecs())
        val reader = ZimReader.open(f)
        assertNotNull("open() must succeed on a valid synthetic ZIM", reader)
        reader!!.use { r ->
            // Metadata from M/* entries
            assertEquals("Test Knowledge Wiki", r.title)
            assertEquals("Synthetic test module", r.description)
            assertEquals("2026-01-15", r.date)
            assertEquals("eng", r.language)
            assertEquals(5, r.displayArticleCount) // parsed from the Counter blob

            // readEntry for every directory entry
            val waterIdx = layout.index["C/Water"]!!
            val water = r.readEntry(waterIdx)
            assertNotNull(water)
            assertEquals('C', water!!.namespace)
            assertEquals("Water", water.url)
            assertEquals("Water", water.title)
            assertFalse(water.isRedirect)
            assertTrue(water.clusterNumber >= 0)
            assertEquals(0, water.blobNumber)
            assertEquals(0, water.mimeType) // index of "text/html"
            for (key in listOf("C/Main Page", "C/Water purification", "M/Title", "X/listing/titleOrdered/v1")) {
                assertNotNull("readEntry($key)", r.readEntry(layout.index[key]!!))
            }
            assertNull(r.readEntry(-1))
            assertNull(r.readEntry(layout.index.size)) // out of range

            // Article extraction: headings, paragraphs, bullets, links, stripping, References stop
            val article = r.readArticle(waterIdx)
            assertNotNull("readArticle must decode the HTML blob", article)
            article!!
            val headings = article.blocks.filterIsInstance<ZimReader.ArticleBlock.Heading>()
            val paragraphs = article.blocks.filterIsInstance<ZimReader.ArticleBlock.Paragraph>().map { it.text }
            val bullets = article.blocks.filterIsInstance<ZimReader.ArticleBlock.Bullet>().map { it.text }

            assertTrue(headings.any { it.level == 2 && it.text == "Occurrence" }) // edit-section stripped
            assertTrue(headings.any { it.level == 3 && it.text == "Underground" })
            assertFalse("heading equal to page title must be skipped", headings.any { it.text == "Water" })
            assertTrue(paragraphs.any { it.contains("essential for all known forms of life") })
            assertTrue(paragraphs.any { it.contains("occurs widely in nature") })
            assertTrue(bullets.any { it == "Water falls as rain and snow" })
            assertTrue("nested <p> inside <li> becomes the bullet text once",
                bullets.count { it == "Nested paragraph inside a bullet" } == 1)
            assertFalse(paragraphs.any { it == "Nested paragraph inside a bullet" })
            // Stripped material must not leak into blocks or reader text
            val allText = article.plainTextForReader
            assertFalse(allText.contains("script noise"))
            assertFalse(allText.contains("display: none"))
            assertFalse(allText.contains("Navbox navigation junk"))
            assertFalse(allText.contains("Reference noise text"))
            assertFalse(allText.contains("must be cut")) // everything after <h2>References</h2>
            // Internal links collected
            val linkLabels = article.links.map { it.label }
            assertTrue(linkLabels.contains("Water purification"))
            assertTrue(linkLabels.contains("Desert survival"))
            assertTrue(article.links.any { it.label == "Water purification" && it.targetUrl == "Water purification" })
            assertEquals(waterIdx, article.entryIndex)
            assertEquals("Water", article.title)
            assertEquals('C', article.namespace)

            // sampleArticles: Main Page first, then sampled readable entries
            val samples = r.sampleArticles(4)
            assertTrue(samples.isNotEmpty())
            assertEquals("Main Page", samples.first().url)
            assertEquals(999, samples.first().score)
            assertTrue(samples.all { it.namespace == 'C' || it.namespace == 'A' })
            assertTrue(samples.all { it.title.length in 2..80 })
        }
    }

    // ---------------------------------------------------------------------------
    // Area 2: XZ-compressed (comp=4) clusters - articles AND compressed metadata/title table
    // ---------------------------------------------------------------------------

    @Test
    fun xzCompressedZimReadsArticlesMetadataAndTitleTable() {
        val f = newFile("xz.zim")
        buildZim(f, standardSpecs(), compress = true)
        val reader = ZimReader.open(f)
        assertNotNull(reader)
        reader!!.use { r ->
            // M/* metadata blobs come from compressed clusters via the static read path
            assertEquals("Test Knowledge Wiki", r.title)
            assertEquals("Synthetic test module", r.description)
            assertEquals("2026-01-15", r.date)

            val waterIdx = r.readEntry(0)!!.let { e ->
                // locate Water robustly via search-free scan of the directory
                generateSequence(0) { it + 1 }.takeWhile { it < 64 }
                    .mapNotNull { r.readEntry(it) }
                    .first { it.url == "Water" && it.namespace == 'C' }.index
            }
            val article = r.readArticle(waterIdx)
            assertNotNull("readArticle must decompress the XZ cluster", article)
            assertTrue(article!!.plainTextForReader.contains("essential for all known forms of life"))

            // The compressed X/listing/titleOrdered/v1 blob is decoded into titleMem at open()
            val hits = r.search("Water")
            assertTrue(hits.isNotEmpty())
            assertEquals("Water", hits.first().title)

            val samples = r.sampleArticles(4)
            assertTrue(samples.isNotEmpty())
            assertEquals("Main Page", samples.first().url)
        }
    }

    // ---------------------------------------------------------------------------
    // Area 2b: legacy ZIM v5 title table (header titlePtrPos fallback) still works
    // ---------------------------------------------------------------------------

    @Test
    fun legacyTitleTableFallbackStillSupportsSearchAndSamples() {
        val f = newFile("legacy.zim")
        val layout = buildZim(f, standardSpecs(), legacyTitleTable = true)
        val reader = ZimReader.open(f)
        assertNotNull(reader)
        reader!!.use { r ->
            assertEquals("Test Knowledge Wiki", r.title)
            val waterIdx = layout.index["C/Water"]!!
            assertNotNull(r.readArticle(waterIdx))
            val samples = r.sampleArticles(4)
            assertTrue(samples.isNotEmpty())
            assertEquals("Main Page", samples.first().url)
            val hits = r.search("Water")
            assertTrue(hits.isNotEmpty())
            assertEquals("Water", hits.first().title)
        }
    }

    // ---------------------------------------------------------------------------
    // Area 3: redirects resolve; cycles return null without looping forever
    // ---------------------------------------------------------------------------

    @Test
    fun redirectsResolveChainsAndCyclesReturnNull() {
        val f = newFile("redirects.zim")
        val layout = buildZim(f, listOf(
            Spec('C', "Main Page", "Main Page", mainPageHtml),
            Spec('C', "Water", "Water", waterHtml),
            Spec('C', "H2O", "H2O", redirect = "Water"),          // 1-hop redirect
            Spec('C', "Dihydrogen monoxide", "Dihydrogen monoxide", redirect = "Water"), // chain hop
            Spec('C', "Alpha", "Alpha", redirect = "Beta"),        // cycle A -> B
            Spec('C', "Beta", "Beta", redirect = "Alpha"),         // cycle B -> A
        ))
        val reader = ZimReader.open(f)
        assertNotNull(reader)
        reader!!.use { r ->
            val waterIdx = layout.index["C/Water"]!!

            // 1-hop redirect resolves to the target article
            val h2o = r.readArticle(layout.index["C/H2O"]!!)
            assertNotNull(h2o)
            assertEquals("Water", h2o!!.url)
            assertTrue(h2o.plainTextForReader.contains("essential for all known forms of life"))

            // Redirect entry itself reports isRedirect and its target index
            val h2oEntry = r.readEntry(layout.index["C/H2O"]!!)
            assertTrue(h2oEntry!!.isRedirect)
            assertEquals(waterIdx, h2oEntry.redirectIndex)

            // Cycle A -> B -> A: after the 6-hop cap the reader must give up cleanly
            val alpha = r.readArticle(layout.index["C/Alpha"]!!)
            assertNull("cycle redirect must resolve to null, not loop", alpha)
            val beta = r.readArticle(layout.index["C/Beta"]!!)
            assertNull(beta)

            // Chain Dihydrogen monoxide -> Water resolves in 2 hops... (it points straight at
            // Water above); the cap logic is exercised by Alpha/Beta.
            val chain = r.readArticle(layout.index["C/Dihydrogen monoxide"]!!)
            assertNotNull(chain)
            assertEquals("Water", chain!!.url)
        }
    }

    // ---------------------------------------------------------------------------
    // Area 4: readArticleByHref - relative paths, fragments, %20, external/missing -> null
    // ---------------------------------------------------------------------------

    @Test
    fun readArticleByHrefResolvesRelativeFragmentsAndPercentEncoding() {
        val f = newFile("hrefs.zim")
        buildZim(f, listOf(
            Spec('C', "Main Page", "Main Page", mainPageHtml),
            Spec('C', "Water", "Water", waterHtml),
            Spec('C', "Sub/Target", "Sub target", simpleHtml("Sub target", "The relative href target article.")),
            Spec('C', "Sub/Other", "Sub other", simpleHtml("Sub other", "Another article in the sub folder.")),
            Spec('C', "Sub/Long Name", "Long name", simpleHtml("Long name", "A page whose url contains a space.")),
        ))
        val reader = ZimReader.open(f)
        assertNotNull(reader)
        reader!!.use { r ->
            // ../Sub/Target from a namespace-root url
            val t1 = r.readArticleByHref("Water", 'C', "../Sub/Target")
            assertNotNull("../Sub/Target must resolve to Sub/Target", t1)
            assertEquals("Sub/Target", t1!!.url)

            // fragment stripped, resolved against the current sub folder
            val t2 = r.readArticleByHref("Sub/Other", 'C', "Target#water-section")
            assertNotNull("Target#frag must resolve to Sub/Target", t2)
            assertEquals("Sub/Target", t2!!.url)

            // %20 decodes to a space, then the space->underscore candidate wins
            val t3 = r.readArticleByHref("Sub/Other", 'C', "Long%20Name")
            assertNotNull("Long%20Name must resolve to Sub/Long Name", t3)
            assertEquals("Sub/Long Name", t3!!.url)

            // External and mail targets are rejected outright
            assertNull(r.readArticleByHref("Water", 'C', "https://example.com/Water"))
            assertNull(r.readArticleByHref("Water", 'C', "http://example.com/Water"))
            assertNull(r.readArticleByHref("Water", 'C', "mailto:someone@example.com"))
            // Missing target
            assertNull(r.readArticleByHref("Water", 'C', "NoSuchPageAnywhere"))
            // Empty fragment-only href
            assertNull(r.readArticleByHref("Water", 'C', "#section-only"))
        }
    }

    // ---------------------------------------------------------------------------
    // Area 5: keyword/topic extraction, search ranking, pop-culture demotion
    // ---------------------------------------------------------------------------

    @Test
    fun extractKeywordsAndSmartTopicsHandleNaturalQuestions() {
        assertEquals(
            listOf("water", "lost", "desert"),
            ZimReader.extractKeywords("how to find water if I'm lost in the desert"),
        )
        val topics = ZimReader.extractSmartTopics("how to find water if I'm lost in the desert")
        assertTrue(topics.contains("Desert survival"))
        assertTrue(topics.contains("Solar still"))
        assertTrue(topics.size <= 12)
        assertTrue(ZimReader.extractSmartTopics("").isEmpty())
        // Short factual queries get no domain expansions
        assertTrue(ZimReader.extractSmartTopics("Vitamin D").size <= 2)
    }

    @Test
    fun searchRanksExactMatchAbovePrefixAndDemotesPopCultureOnQuestions() {
        val f = newFile("search.zim")
        buildZim(f, standardSpecs())
        val reader = ZimReader.open(f)
        assertNotNull(reader)
        reader!!.use { r ->
            // Exact title match must beat prefix matches of the same query
            val hits = r.search("water")
            assertTrue(hits.isNotEmpty())
            assertEquals("Water", hits.first().title)
            assertTrue(hits.size >= 2)
            assertEquals("Water purification", hits[1].title)
            assertTrue(hits.first().score > hits[1].score)
            assertEquals("Water", hits.first().title)

            // Natural-language question: exact smart-topic title wins and "(film)" noise is demoted
            val q = r.search("how to find water if I'm lost in the desert")
            assertTrue(q.isNotEmpty())
            assertEquals("Desert survival", q.first().title)
            assertFalse("pop-culture title must be demoted out of question results",
                q.any { it.title.contains("(film)") })

            // Explicit topics override ranking: the topic article now wins over the plain title
            val topical = r.searchByTopics("water", listOf("Water purification"))
            assertTrue(topical.isNotEmpty())
            assertEquals("Water purification", topical.first().title)

            // Empty query -> no results
            assertTrue(r.search("").isEmpty())
        }
    }

    @Test
    fun extractSmartTopicsHandlesWildWaterAndPracticalDomains() {
        val wild = ZimReader.extractSmartTopics("how to find water in the wild")
        assertTrue("wild-water questions must expand to practical survival topics, got: $wild", wild.contains("Wilderness survival"))
        assertTrue("wild-water questions must expand to water purification, got: $wild", wild.contains("Water purification"))
        assertTrue("wild-water questions must expand to solar still, got: $wild", wild.contains("Solar still"))
        assertTrue("take(12) cap must hold, got: $wild", wild.size <= 12)

        val burn = ZimReader.extractSmartTopics("how to treat a minor burn")
        assertTrue("burn questions must surface first-aid topics, got: $burn", burn.contains("Burn") || burn.contains("First aid"))
        assertTrue("burn questions must surface the targeted Burns subtopic, got: $burn", burn.contains("Burns"))
        assertFalse("burn questions must NOT add unrelated Choking/CPR subtopics, got: $burn",
            burn.contains("Choking") || burn.contains("CPR"))

        val garden = ZimReader.extractSmartTopics("how to start a vegetable garden compost")
        assertTrue("gardening questions must surface Compost, got: $garden", garden.contains("Compost"))
        assertTrue("gardening questions must surface Vegetable gardening, got: $garden", garden.contains("Vegetable gardening"))
        assertFalse("gardening questions must NOT trigger food-preservation or off-grid rules, got: $garden",
            garden.contains("Food preservation") || garden.contains("Canning") || garden.contains("Off-grid"))

        val preserve = ZimReader.extractSmartTopics("how to preserve meat by drying")
        assertTrue("food-preservation questions must surface Food preservation, got: $preserve",
            preserve.contains("Food preservation"))

        // Gate 4 regressions: short factual lookups (kw.size>=2 but NOT natural questions)
        // must NOT trigger the broad domain-expansion rules.
        val solar = ZimReader.extractSmartTopics("Solar system")
        assertFalse("short factual 'Solar system' must not expand to vegetable gardening, got: $solar",
            solar.contains("Vegetable gardening"))
        val coldWar = ZimReader.extractSmartTopics("Cold war")
        assertFalse("short factual 'Cold war' must not expand to hypothermia, got: $coldWar",
            coldWar.contains("Hypothermia"))
        val b12 = ZimReader.extractSmartTopics("Vitamin B12")
        assertFalse("short factual 'Vitamin B12' must not expand to sleep, got: $b12",
            b12.contains("Sleep"))

        // Short factual queries still get no domain expansions
        assertTrue(ZimReader.extractSmartTopics("Vitamin D").size <= 2)
    }

    @Test
    fun naturalQuestionRanksCloselyRelatedArticlesAboveDisambiguationAndFilm() {
        val f = newFile("wildwater.zim")
        buildZim(f, listOf(
            Spec('C', "Wilderness survival", "Wilderness survival",
                simpleHtml("Wilderness survival", "Find, collect and purify water in wilderness and bush settings.")),
            Spec('C', "Water purification", "Water purification",
                simpleHtml("Water purification", "Purify questionable water by boiling, filtering or solar disinfection.")),
            Spec('C', "Water (disambiguation)", "Water (disambiguation)",
                simpleHtml("Water (disambiguation)", "Water may refer to the chemical compound or several other topics.")),
            Spec('C', "Wild (film)", "Wild (film)",
                simpleHtml("Wild (film)", "A 2014 biographical drama film about a long-distance hiking trail.")),
            Spec('C', "Water", "Water",
                simpleHtml("Water", "Water is an inorganic chemical compound H2O.")),
            Spec('M', "Title", "Title", "Test Knowledge Wiki".toByteArray(Charsets.UTF_8)),
            Spec('M', "Description", "Description", "Synthetic test module".toByteArray(Charsets.UTF_8)),
            Spec('M', "Date", "Date", "2026-01-15".toByteArray(Charsets.UTF_8)),
            Spec('M', "Language", "Language", "eng".toByteArray(Charsets.UTF_8)),
            Spec('M', "Counter", "Counter", "text/html=5".toByteArray(Charsets.UTF_8)),
        ))
        val reader = ZimReader.open(f)
        assertNotNull(reader)
        reader!!.use { r ->
            val hits = r.search("how to find water in the wild")
            assertTrue("natural water-in-the-wild question must return results", hits.isNotEmpty())
            val titles = hits.map { it.title }
            val wsIdx = titles.indexOf("Wilderness survival")
            val wpIdx = titles.indexOf("Water purification")
            assertTrue("Wilderness survival must be found, got: $titles", wsIdx >= 0)
            assertTrue("Water purification must be found, got: $titles", wpIdx >= 0)
            // Gate 4 regression: the generic single-word "Water" article must NOT out-rank the
            // practical multi-word articles (it shares "water" with both query and topics, but
            // distinct-word counting denies it the natural-question bonus).
            val waterIdx = titles.indexOf("Water")
            assertTrue("generic Water article must be found, got: $titles", waterIdx >= 0)
            assertTrue("generic Water must rank below both practical articles, got: $titles",
                waterIdx > wsIdx && waterIdx > wpIdx)
            // Disambiguation/film noise must rank below both practical articles (or be filtered out)
            val disIdx = titles.indexOf("Water (disambiguation)")
            val filmIdx = titles.indexOf("Wild (film)")
            if (disIdx >= 0) {
                assertTrue("Water (disambiguation) must rank below practical articles, got: $titles",
                    disIdx > wsIdx && disIdx > wpIdx)
            }
            if (filmIdx >= 0) {
                assertTrue("Wild (film) must rank below practical articles, got: $titles",
                    filmIdx > wsIdx && filmIdx > wpIdx)
            }
        }
    }

    // ---------------------------------------------------------------------------
    // Area 6: long directory entries (>512-byte initial read window) parse intact
    // ---------------------------------------------------------------------------

    @Test
    fun longDirectoryEntriesParseFullyBeyondThe512ByteWindow() {
        val longUrl = "Sub/" + "u".repeat(650)
        val longTitle = "T".repeat(650)
        val f = newFile("longentry.zim")
        val layout = buildZim(f, listOf(
            Spec('C', "Main Page", "Main Page", mainPageHtml),
            Spec('C', longUrl, longTitle, simpleHtml(longTitle, "A page with a very long url and title.")),
        ))
        val reader = ZimReader.open(f)
        assertNotNull(reader)
        reader!!.use { r ->
            val e = r.readEntry(layout.index["C/$longUrl"]!!)
            assertNotNull(e)
            assertEquals(longUrl, e!!.url)       // full 656-char url past the 512-byte window
            assertEquals(longTitle, e.title)     // full 650-char title too
            val article = r.readArticle(e.index)
            assertNotNull(article)
            assertTrue(article!!.plainTextForReader.startsWith(longTitle))
        }
    }

    // ---------------------------------------------------------------------------
    // Area 7: post-close() safety - every entry point returns null/empty, never throws
    // ---------------------------------------------------------------------------

    @Test
    fun postCloseCallsReturnNullAndEmptyWithoutThrowing() {
        val f = newFile("closed.zim")
        buildZim(f, standardSpecs())
        val reader = ZimReader.open(f)
        assertNotNull(reader)
        reader!!.close()
        // Second close is also safe
        reader.close()

        assertNull(reader.readEntry(0))
        assertNull(reader.readArticle(0))
        assertNull(reader.readArticleByHref("Water", 'C', "Water"))
        assertTrue(reader.search("water").isEmpty())
        assertTrue(reader.searchByTopics("water", listOf("Water")).isEmpty())
        assertTrue(reader.sampleArticles(4).isEmpty())
    }

    // ---------------------------------------------------------------------------
    // Area 8: corrupt / truncated / out-of-bounds inputs degrade to null cleanly
    // ---------------------------------------------------------------------------

    @Test
    fun invalidMagicShortFileAndMissingFileReturnNullFromOpen() {
        // Bad magic
        val bad = newFile("badmagic.zim")
        bad.outputStream().use { it.write(ByteArray(200)) } // all zeros -> magic mismatch
        assertNull(ZimReader.open(bad))

        // File shorter than the 80-byte header
        val tiny = newFile("tiny.zim")
        tiny.outputStream().use { it.write(ByteArray(79)) }
        assertNull(ZimReader.open(tiny))

        // Missing file
        assertNull(ZimReader.open(File(tempFolder.root, "does-not-exist.zim")))

        // Directory but no file semantics
        assertNull(ZimReader.open(tempFolder.newFolder("adir")))
    }

    @Test
    fun truncatedClusterMakesReadArticleReturnNull() {
        val f = newFile("trunc.zim")
        val layout = buildZim(f, listOf(
            Spec('C', "Main Page", "Main Page", mainPageHtml),
            Spec('C', "Water", "Water", waterHtml),
            Spec('M', "Title", "Title", "Trunc Test".toByteArray(Charsets.UTF_8)),
        ))
        // Cut the file 5 bytes into the LAST content cluster (the M/Title cluster): the title
        // table and earlier clusters stay intact, so open() still succeeds while the truncated
        // cluster can no longer be decoded.
        val lastClusterOff = layout.clusterOffsets[layout.clusterOffsets.size - 1]
        val truncated = newFile("trunc-cut.zim")
        RandomAccessFile(f, "r").use { input ->
            truncated.outputStream().use { output ->
                val keep = (lastClusterOff + 5).coerceAtMost(input.length())
                val buf = ByteArray(8192)
                var remaining = keep
                while (remaining > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    remaining -= n
                }
            }
        }
        val reader = ZimReader.open(truncated)
        assertNotNull("open() must survive a truncated tail cluster", reader)
        reader!!.use { r ->
            // The truncated cluster's article decodes to null instead of throwing or garbage
            val titleIdx = generateSequence(0) { it + 1 }.takeWhile { it < 32 }
                .mapNotNull { r.readEntry(it) }
                .firstOrNull { it.url == "Title" && it.namespace == 'M' }?.index
            if (titleIdx != null) {
                assertNull(r.readArticle(titleIdx))
            }
            // Entries before the truncation point still read fine
            val waterIdx = generateSequence(0) { it + 1 }.takeWhile { it < 32 }
                .mapNotNull { r.readEntry(it) }
                .first { it.url == "Water" && it.namespace == 'C' }.index
            assertNotNull(r.readArticle(waterIdx))
        }
    }

    @Test
    fun outOfBoundsBlobNumberAndUnknownCompressionReturnNull() {
        // blobNumber 99 on a single-blob cluster
        val oob = newFile("oob.zim")
        val oobLayout = buildZim(oob, listOf(
            Spec('C', "Main Page", "Main Page", mainPageHtml),
            Spec('C', "Water", "Water", waterHtml),
        ))
        // Patch the Water directory entry's blob field (offset 12 within the entry) to 99.
        RandomAccessFile(oob, "rw").use { raf ->
            raf.seek(oobLayout.entryOffsets[oobLayout.index["C/Water"]!!] + 12)
            raf.write(intToLE(99))
        }
        val reader = ZimReader.open(oob)
        assertNotNull(reader)
        reader!!.use { r ->
            val waterIdx = generateSequence(0) { it + 1 }.takeWhile { it < 16 }
                .mapNotNull { r.readEntry(it) }
                .first { it.url == "Water" }.index
            assertEquals(99, r.readEntry(waterIdx)!!.blobNumber)
            assertNull("blob 99 on a 1-blob cluster must be null", r.readArticle(waterIdx))
        }

        // comp=9 unknown compression -> clean null, never garbage bytes
        val comp9 = newFile("comp9.zim")
        val layout9 = buildZim(comp9, listOf(
            Spec('C', "Main Page", "Main Page", mainPageHtml),
            Spec('C', "Water", "Water", waterHtml),
        ), corruptCompressionKey = "C/Water")
        val reader9 = ZimReader.open(comp9)
        assertNotNull("open() must tolerate one broken content cluster", reader9)
        reader9!!.use { r ->
            val waterIdx = layout9.index["C/Water"]!!
            assertNull("comp=9 cluster must decode to null", r.readArticle(waterIdx))
            // A neighbouring intact cluster still works
            assertNotNull(r.readArticle(layout9.index["C/Main Page"]!!))
        }
    }

    // ---------------------------------------------------------------------------
    // Area 9: OpenSearchCatalog.getOrOpenReader reuses one instance; closeReader cleans up
    // ---------------------------------------------------------------------------

    @Test
    fun catalogGetOrOpenReaderReturnsSameInstanceAndCloseReaderReleasesIt() {
        val f = newFile("catalog.zim")
        buildZim(f, standardSpecs())

        // Repeated sequential calls hand back the exact same instance
        val first = OpenSearchCatalog.getOrOpenReader(f)
        assertNotNull(first)
        val second = OpenSearchCatalog.getOrOpenReader(f)
        assertSame("getOrOpenReader must reuse the cached reader", first, second)

        // Concurrent callers on a cold cache must converge on one instance (exercising putIfAbsent)
        OpenSearchCatalog.closeReader(f)
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val winner: ZimReader
        try {
            val start = CountDownLatch(1)
            val results = java.util.concurrent.Callable {
                start.await()
                OpenSearchCatalog.getOrOpenReader(f)
            }
            val futures = List(threads) { pool.submit(results) }
            start.countDown()
            val instances = futures.map { it.get(10, TimeUnit.SECONDS) }
            assertNotNull(instances.first())
            winner = instances.first()!!
            assertTrue(instances.all { it === winner })
            assertEquals(1, instances.distinctBy { System.identityHashCode(it) }.size)
        } finally {
            pool.shutdownNow()
        }

        // closeReader removes the mapping; the closed reader is inert, a new one opens cleanly
        OpenSearchCatalog.closeReader(f)
        assertNull("reader must be inert after closeReader", winner.readEntry(0))
        val third = OpenSearchCatalog.getOrOpenReader(f)
        assertNotNull(third)
        assertNotSame("after closeReader a fresh reader must be created", winner, third)
        assertNotNull(third!!.readEntry(0))
        OpenSearchCatalog.closeReader(f)
        OpenSearchCatalog.closeReader(f) // idempotent
        OpenSearchCatalog.closeAllReaders()
    }
}