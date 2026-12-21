// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import helium314.keyboard.media.ImageThemes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Behavioral & failure-mode unit tests for Open Search Slice #2 hardening:
 * - OpenSearchCatalog resumable download, URL-mismatch reset, HTTP 416 auto-recovery,
 *   incomplete-stream rejection, safe atomic replace, OPDS XML parsing, bounded reads,
 *   CancellationException propagation, and Locale.US formatting.
 * - OpenSearchAi 1-based citation alignment (skipping blank excerpts), parseTopics, stripThinking.
 * - BrightKbBridge JSON feed parsing, URL normalization, loopback LAN query/error/size-cap tests.
 * - sanitizeReaderFileName filename edge cases.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenSearchHardeningTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        OpenSearchCatalog.closeAllReaders()
    }

    // ---------------------------------------------------------------------------
    // Minimal valid uncompressed ZIM builder (returns raw bytes for HTTP serving)
    // ---------------------------------------------------------------------------

    private fun intToLE(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
    )

    private fun longToLE(v: Long): ByteArray =
        intToLE(v.toInt()) + intToLE((v shr 32).toInt())

    private fun buildMinimalValidZimBytes(titleText: String = "Test Pack"): ByteArray {
        val html = "<html><head><title>Home</title></head><body><h1>Home</h1><p>Hello offline world.</p></body></html>"
            .toByteArray(Charsets.UTF_8)
        val metaTitle = titleText.toByteArray(Charsets.UTF_8)
        val counter = "text/html=1".toByteArray(Charsets.UTF_8)

        data class EntrySpec(val ns: Char, val url: String, val title: String, val blob: ByteArray)
        val specs = listOf(
            EntrySpec('C', "Home", "Home", html),
            EntrySpec('M', "Counter", "Counter", counter),
            EntrySpec('M', "Title", "Title", metaTitle),
        ).sortedWith(compareBy({ it.ns.code }, { it.url }))

        fun encodeUncompressedCluster(payload: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(1) // uncompressed
            out.write(intToLE(8))
            out.write(intToLE(8 + payload.size))
            out.write(payload)
            return out.toByteArray()
        }

        val clusters = specs.map { encodeUncompressedCluster(it.blob) }
        val entries = specs.mapIndexed { idx, s ->
            val urlB = s.url.toByteArray(Charsets.UTF_8)
            val titleB = s.title.toByteArray(Charsets.UTF_8)
            val buf = ByteArray(16 + urlB.size + 1 + titleB.size + 1)
            buf[3] = s.ns.code.toByte()
            intToLE(idx).forEachIndexed { j, b -> buf[8 + j] = b } // cluster = idx, blob = 0
            var p = 16
            urlB.forEach { buf[p++] = it }
            buf[p++] = 0
            titleB.forEach { buf[p++] = it }
            buf
        }

        val mimeBytes = "text/html\u0000\u0000".toByteArray(Charsets.UTF_8)
        val mimePos = 80
        val dirPos = mimePos + mimeBytes.size
        val dirSize = entries.sumOf { it.size }
        val urlPtrPos = dirPos + dirSize
        val clusterPtrPos = urlPtrPos + specs.size * 8
        val clustersStart = clusterPtrPos + clusters.size * 8

        val entryOffsets = LongArray(entries.size)
        var eo = dirPos.toLong()
        entries.forEachIndexed { i, b -> entryOffsets[i] = eo; eo += b.size }

        val clusterOffsets = LongArray(clusters.size)
        var co = clustersStart.toLong()
        clusters.forEachIndexed { i, b -> clusterOffsets[i] = co; co += b.size }

        val out = ByteArrayOutputStream()
        val hdr = ByteArray(80)
        intToLE(0x044D495A).forEachIndexed { j, b -> hdr[j] = b }
        intToLE(6).forEachIndexed { j, b -> hdr[4 + j] = b }
        intToLE(1).forEachIndexed { j, b -> hdr[6 + j] = b }
        intToLE(specs.size).forEachIndexed { j, b -> hdr[24 + j] = b }
        intToLE(clusters.size).forEachIndexed { j, b -> hdr[28 + j] = b }
        longToLE(urlPtrPos.toLong()).forEachIndexed { j, b -> hdr[32 + j] = b }
        longToLE(0L).forEachIndexed { j, b -> hdr[40 + j] = b }
        longToLE(clusterPtrPos.toLong()).forEachIndexed { j, b -> hdr[48 + j] = b }
        longToLE(mimePos.toLong()).forEachIndexed { j, b -> hdr[56 + j] = b }
        intToLE(0).forEachIndexed { j, b -> hdr[64 + j] = b }
        out.write(hdr)
        out.write(mimeBytes)
        entries.forEach { out.write(it) }
        entryOffsets.forEach { out.write(longToLE(it)) }
        clusterOffsets.forEach { out.write(longToLE(it)) }
        clusters.forEach { out.write(it) }
        return out.toByteArray()
    }

    private inline fun withLoopbackServer(
        setup: (HttpServer) -> Unit,
        block: (baseUrl: String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        setup(server)
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    // ---------------------------------------------------------------------------
    // OpenSearchCatalog.downloadPackToDir tests
    // ---------------------------------------------------------------------------

    @Test
    fun downloadPackResumesCleanlyWithMatchingUrlAndIfRange() = runBlocking {
        val zimBytes = buildMinimalValidZimBytes("Resumed Pack")
        val split = zimBytes.size / 2
        val seenRange = AtomicReference<String?>()
        val seenIfRange = AtomicReference<String?>()
        val dir = tempFolder.newFolder("resume")

        withLoopbackServer(
            setup = { server ->
                server.createContext("/pack.zim") { ex ->
                    val range = ex.requestHeaders.getFirst("Range")
                    seenRange.set(range)
                    seenIfRange.set(ex.requestHeaders.getFirst("If-Range"))
                    val slice = zimBytes.copyOfRange(split, zimBytes.size)
                    ex.responseHeaders.add("ETag", "\"etag-v1\"")
                    ex.sendResponseHeaders(206, slice.size.toLong())
                    ex.responseBody.use { it.write(slice) }
                }
            },
        ) { baseUrl ->
            val url = "$baseUrl/pack.zim"
            File(dir, "pack.zim.part").writeBytes(zimBytes.copyOfRange(0, split))
            File(dir, "pack.zim.part.meta").writeText("$url\n\"etag-v1\"\n", Charsets.UTF_8)

            val res = OpenSearchCatalog.downloadPackToDir(dir, "p1", "Resumed Pack", url, "pack.zim") {}
            assertTrue("Expected success, got: ${res.exceptionOrNull()}", res.isSuccess)
            assertEquals("Resumed Pack", res.getOrThrow().title)
            assertEquals("\"etag-v1\"", seenIfRange.get())
            assertEquals("bytes=$split-", seenRange.get())
            assertFalse(File(dir, "pack.zim.part").exists())
            assertFalse(File(dir, "pack.zim.part.meta").exists())
            assertTrue(File(dir, "pack.zim").exists())
        }
    }

    @Test
    fun downloadPackWipesStalePartWhenResolvedUrlChanges() = runBlocking {
        val zimBytes = buildMinimalValidZimBytes("Fresh Monthly Pack")
        val seenRange = AtomicReference<String?>()
        val dir = tempFolder.newFolder("url-change")

        withLoopbackServer(
            setup = { server ->
                server.createContext("/pack_2026-12.zim") { ex ->
                    seenRange.set(ex.requestHeaders.getFirst("Range"))
                    ex.sendResponseHeaders(200, zimBytes.size.toLong())
                    ex.responseBody.use { it.write(zimBytes) }
                }
            },
        ) { baseUrl ->
            // Pre-seed garbage .part from an older monthly URL
            File(dir, "pack.zim.part").writeBytes(ByteArray(128) { 0x55 })
            File(dir, "pack.zim.part.meta").writeText("$baseUrl/pack_2026-10.zim\n\"old\"\n", Charsets.UTF_8)

            val res = OpenSearchCatalog.downloadPackToDir(
                dir, "p2", "Fresh Pack", "$baseUrl/pack_2026-12.zim", "pack.zim",
            ) {}
            assertTrue("Expected clean fresh download, got: ${res.exceptionOrNull()}", res.isSuccess)
            assertEquals(null, seenRange.get())
            assertEquals("Fresh Monthly Pack", res.getOrThrow().title)
        }
    }

    @Test
    fun downloadPackRecoversFromHttp416RangeNotSatisfiable() = runBlocking {
        val zimBytes = buildMinimalValidZimBytes("Recovered 416 Pack")
        val attempts = AtomicInteger(0)
        val secondRange = AtomicReference<String?>()
        val dir = tempFolder.newFolder("http416")

        withLoopbackServer(
            setup = { server ->
                server.createContext("/pack.zim") { ex ->
                    val call = attempts.incrementAndGet()
                    val range = ex.requestHeaders.getFirst("Range")
                    if (call == 1 && range != null) {
                        ex.sendResponseHeaders(416, -1)
                        ex.close()
                    } else {
                        secondRange.set(range)
                        ex.sendResponseHeaders(200, zimBytes.size.toLong())
                        ex.responseBody.use { it.write(zimBytes) }
                    }
                }
            },
        ) { baseUrl ->
            val url = "$baseUrl/pack.zim"
            // Oversized stale .part matching URL triggers 416 on attempt 1
            File(dir, "pack.zim.part").writeBytes(ByteArray(zimBytes.size + 500) { 0x11 })
            File(dir, "pack.zim.part.meta").writeText("$url\n\n", Charsets.UTF_8)

            val res = OpenSearchCatalog.downloadPackToDir(dir, "p416", "416 Pack", url, "pack.zim") {}
            assertTrue("Expected 416 auto-recovery, got: ${res.exceptionOrNull()}", res.isSuccess)
            assertEquals(2, attempts.get())
            assertEquals(null, secondRange.get())
            assertEquals("Recovered 416 Pack", res.getOrThrow().title)
        }
    }

    @Test
    fun downloadPackRejectsTruncatedStreamAndPreservesPartForResume() = runBlocking {
        val zimBytes = buildMinimalValidZimBytes("Complete Pack")
        val cutAt = zimBytes.size / 2
        val attempts = AtomicInteger(0)
        val secondRange = AtomicReference<String?>()
        val dir = tempFolder.newFolder("truncated-stream")

        withLoopbackServer(
            setup = { server ->
                server.createContext("/pack.zim") { ex ->
                    val call = attempts.incrementAndGet()
                    if (call == 1) {
                        // Advertise full Content-Length, then drop connection early after cutAt bytes
                        ex.sendResponseHeaders(200, zimBytes.size.toLong())
                        ex.responseBody.write(zimBytes, 0, cutAt)
                        ex.responseBody.flush()
                        ex.close()
                    } else {
                        secondRange.set(ex.requestHeaders.getFirst("Range"))
                        val rem = zimBytes.copyOfRange(cutAt, zimBytes.size)
                        ex.sendResponseHeaders(206, rem.size.toLong())
                        ex.responseBody.use { it.write(rem) }
                    }
                }
            },
        ) { baseUrl ->
            val url = "$baseUrl/pack.zim"
            val firstAttempt = OpenSearchCatalog.downloadPackToDir(dir, "pt", "Trunc Pack", url, "pack.zim") {}
            assertTrue("Truncated stream must fail", firstAttempt.isFailure)
            assertFalse("Incomplete .zim must NOT be installed", File(dir, "pack.zim").exists())
            assertTrue(".part must stay on disk for resume", File(dir, "pack.zim.part").exists())
            assertEquals(cutAt.toLong(), File(dir, "pack.zim.part").length())

            // Second attempt resumes cleanly and succeeds
            val secondAttempt = OpenSearchCatalog.downloadPackToDir(dir, "pt", "Trunc Pack", url, "pack.zim") {}
            assertEquals("bytes=$cutAt-", secondRange.get())
            assertTrue("Resume after early EOF should succeed: ${secondAttempt.exceptionOrNull()}", secondAttempt.isSuccess)
            assertEquals("Complete Pack", secondAttempt.getOrThrow().title)
        }
    }

    @Test
    fun downloadPackReplacesExistingValidModuleAndCleansUpBackup() = runBlocking {
        val dir = tempFolder.newFolder("replace-existing")
        val dest = File(dir, "pack.zim")
        dest.writeBytes(buildMinimalValidZimBytes("Old Pack"))

        withLoopbackServer(
            setup = { server ->
                server.createContext("/pack.zim") { ex ->
                    val body = buildMinimalValidZimBytes("Updated Pack")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
            },
        ) { baseUrl ->
            val res = OpenSearchCatalog.downloadPackToDir(dir, "p-replace", "Replace Pack", "$baseUrl/pack.zim", "pack.zim") {}
            assertTrue("Expected clean replace, got: ${res.exceptionOrNull()}", res.isSuccess)
            assertEquals("Updated Pack", res.getOrThrow().title)
            assertFalse(File(dir, "pack.zim.part").exists())
            assertFalse(File(dir, "pack.zim.part.meta").exists())
            assertFalse(File(dir, "pack.zim.bak").exists())
            ZimReader.open(dest).use { reader ->
                assertNotNull(reader)
                assertEquals("Updated Pack", reader!!.title)
            }
        }
    }

    @Test
    fun replaceModuleSafelyRestoresBackupOnFailure() {
        val dest = File(tempFolder.newFolder("rollback"), "pack.zim")
        dest.writeBytes(buildMinimalValidZimBytes("Intact Original"))

        val missingPart = File(dest.parentFile, "missing-part.tmp")
        try {
            OpenSearchCatalog.replaceModuleSafely(missingPart, dest, null)
            fail("replaceModuleSafely must throw when the source .part is missing")
        } catch (_: Exception) {
            // expected: renameTo/copyTo both fail on the missing part
        }

        assertTrue("Destination should still exist after the failed swap", dest.exists())
        ZimReader.open(dest).use { reader ->
            assertNotNull(reader)
            assertEquals("Intact Original", reader!!.title)
        }
        assertFalse(File(dest.path + ".bak").exists())
    }

    @Test
    fun downloadPackCorruptReplacementPreservesExistingWorkingModule() = runBlocking {
        val goodBytes = buildMinimalValidZimBytes("Original Working Pack")
        val dir = tempFolder.newFolder("preserve-existing")
        val existingFile = File(dir, "pack.zim").apply { writeBytes(goodBytes) }

        withLoopbackServer(
            setup = { server ->
                server.createContext("/bad.zim") { ex ->
                    val garbage = "NOT A ZIM ARCHIVE AT ALL".toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, garbage.size.toLong())
                    ex.responseBody.use { it.write(garbage) }
                }
            },
        ) { baseUrl ->
            val res = OpenSearchCatalog.downloadPackToDir(
                dir, "bad", "Bad Pack", "$baseUrl/bad.zim", "pack.zim",
            ) {}
            assertTrue(res.isFailure)
            assertTrue("Existing working .zim must remain intact", existingFile.exists())
            ZimReader.open(existingFile).use { reader ->
                assertNotNull(reader)
                assertEquals("Original Working Pack", reader!!.title)
            }
        }
    }

    @Test
    fun downloadPackPropagatesCancellationException() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val dir = tempFolder.newFolder("cancel-test")

        withLoopbackServer(
            setup = { server ->
                server.createContext("/slow.zim") { ex ->
                    ex.sendResponseHeaders(200, 1024 * 1024L)
                    ex.responseBody.write(ByteArray(4096))
                    ex.responseBody.flush()
                    started.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    runCatching { ex.close() }
                }
            },
        ) { baseUrl ->
            var caughtCancellation = false
            val job = launch(Dispatchers.Default) {
                try {
                    OpenSearchCatalog.downloadPackToDir(
                        dir, "slow", "Slow Pack", "$baseUrl/slow.zim", "slow.zim",
                    ) {}
                    fail("downloadPackToDir must throw CancellationException rather than returning Result")
                } catch (ce: CancellationException) {
                    caughtCancellation = true
                    throw ce
                }
            }
            assertTrue("Server handler did not start in time", started.await(5, TimeUnit.SECONDS))
            job.cancel()
            release.countDown()
            job.join()
            assertTrue("CancellationException must propagate cleanly", caughtCancellation)
        }
    }

    // ---------------------------------------------------------------------------
    // OPDS parsing, bounded reads, and Locale.US formatting
    // ---------------------------------------------------------------------------

    @Test
    fun parseOpdsEntriesExtractsValidZimLinksAndStripsMeta4() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <id>urn:uuid:1111</id>
                <title>WikiMed Mini</title>
                <summary>Compact medical reference.</summary>
                <articleCount>340000</articleCount>
                <link rel="http://opds-spec.org/acquisition/open-access"
                      type="application/octet-stream"
                      href="https://download.kiwix.org/zim/wikipedia_en_medicine_mini_2026-11.zim.meta4"
                      length="166000000" />
              </entry>
              <entry>
                <id>urn:uuid:skip-no-zim</id>
                <title>Non Zim Entry</title>
                <link rel="alternate" type="text/html" href="https://example.org/info.html" />
              </entry>
            </feed>
        """.trimIndent()

        val packs = OpenSearchCatalog.parseOpdsEntries(xml)
        assertEquals(1, packs.size)
        val p = packs.first()
        assertEquals("urn:uuid:1111", p.id)
        assertEquals("WikiMed Mini", p.title)
        assertEquals("Compact medical reference.", p.summary)
        assertEquals("https://download.kiwix.org/zim/wikipedia_en_medicine_mini_2026-11.zim", p.downloadUrl)
        assertEquals("wikipedia_en_medicine_mini_2026-11.zim", p.fileName)
        assertEquals(166_000_000L, p.sizeBytes)
        assertEquals(340_000, p.articleCount)
    }

    @Test
    fun readTextBoundedEnforcesByteLimit() {
        val exact = "a".repeat(64)
        assertEquals(exact, OpenSearchCatalog.readTextBounded(ByteArrayInputStream(exact.toByteArray()), 64))

        val tooBig = "b".repeat(65)
        try {
            OpenSearchCatalog.readTextBounded(ByteArrayInputStream(tooBig.toByteArray()), 64)
            fail("Expected IOException when exceeding byte limit")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    fun formatSizeAndCountUseLocaleUsRegardlessOfDefaultLocale() {
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("1.50 GB", OpenSearchCatalog.formatSize(1_500_000_000L))
            assertEquals("2.5 MB", OpenSearchCatalog.formatSize(2_500_000L))
            assertEquals("1.2M", OpenSearchCatalog.formatCount(1_200_000))
        } finally {
            Locale.setDefault(prev)
        }
    }

    // ---------------------------------------------------------------------------
    // OpenSearchAi citation numbering, parseTopics, stripThinking
    // ---------------------------------------------------------------------------

    @Test
    fun formatCitedExcerptsNumbersSequentiallyWhenBlankExcerptsAreSkipped() {
        val dummyFile = File("test.zim")
        val h1 = ZimReader.SearchHit(dummyFile, "Wiki", 1, "Blank Hit", "Blank", 'C', 100)
        val h2 = ZimReader.SearchHit(dummyFile, "Wiki", 2, "Solar still", "Solar_still", 'C', 90)
        val h3 = ZimReader.SearchHit(dummyFile, "Wiki", 3, "Dehydration", "Dehydration", 'C', 80)

        val (block, used) = OpenSearchAi.formatCitedExcerpts(
            listOf(
                h1 to "   ",
                h2 to "A solar still condenses moisture from soil or plants.",
                h3 to "Dehydration occurs when water loss exceeds intake.",
            ),
        )

        assertEquals(listOf(h2, h3), used)
        assertTrue("First cited source must be [1] Solar still, got:\n$block", block.contains("[1] Solar still (Wiki):"))
        assertTrue("Second cited source must be [2] Dehydration, got:\n$block", block.contains("[2] Dehydration (Wiki):"))
        assertFalse("Must not skip to [3] or reference blank hit", block.contains("[3]") || block.contains("Blank Hit"))
    }

    @Test
    fun openSearchAiParseTopicsAndStripThinkingHandleEdgeCases() {
        val raw = "<think>let me plan\ninternal notes</think>\n1. Desert survival\n- Solar still, solar still; Topic: Water purification | Boiling"
        val stripped = OpenSearchAi.stripThinking(raw)
        assertFalse(stripped.contains("internal notes"))

        val topics = OpenSearchAi.parseTopics(stripped)
        assertEquals(listOf("Desert survival", "Solar still", "Boiling"), topics)

        // Incomplete mid-stream <think> tag is stripped cleanly
        assertEquals("Answer: ", OpenSearchAi.stripThinking("Answer: <think>still thinking..."))
    }

    @Test
    fun answerSystemPromptAllowsGeneralKnowledgeFallbackWhenExcerptsArePartial() {
        val withExcerpts = OpenSearchAi.buildAnswerSystemPrompt(hasExcerpts = true)
        assertTrue("Excerpt prompt must instruct citing sources like [1], got:\n$withExcerpts", withExcerpts.contains("[1]"))
        assertTrue("Excerpt prompt must handle only-partially-relevant excerpts, got:\n$withExcerpts", withExcerpts.contains("partially relevant"))
        assertTrue("Excerpt prompt must fall back to general offline knowledge instead of refusing, got:\n$withExcerpts",
            withExcerpts.contains("general offline knowledge") && withExcerpts.contains("Never refuse"))
        assertTrue("Excerpt prompt must distinguish general knowledge from downloaded packs, got:\n$withExcerpts",
            withExcerpts.contains("downloaded packs"))

        val noExcerpts = OpenSearchAi.buildAnswerSystemPrompt(hasExcerpts = false)
        assertTrue("No-excerpt prompt must note the missing downloaded-pack match, got:\n$noExcerpts", noExcerpts.contains("downloaded packs"))
        assertTrue("No-excerpt prompt must still give a concise practical general-knowledge answer, got:\n$noExcerpts",
            noExcerpts.contains("general-knowledge") && noExcerpts.contains("practical") && noExcerpts.contains("concise"))
    }

    @Test
    fun parseTopicsCapsAtEightDistinctTitles() {
        val raw = "Wilderness survival, Water purification, Solar still, Rainwater harvesting, Dew, " +
            "Drinking water, Dehydration, Survival skills, Desert survival, Boiling"
        val topics = OpenSearchAi.parseTopics(raw)
        assertEquals("parseTopics must cap the plan at 8 titles", 8, topics.size)
        assertEquals(
            listOf(
                "Wilderness survival", "Water purification", "Solar still", "Rainwater harvesting",
                "Dew", "Drinking water", "Dehydration", "Survival skills",
            ),
            topics,
        )
    }

    // ---------------------------------------------------------------------------
    // BrightKbBridge JSON parsing, URL normalization, loopback LAN & size cap
    // ---------------------------------------------------------------------------

    @Test
    fun brightKbParseFeedJsonAndNormalizeBaseUrl() {
        val objJson = """
            {
              "engine": { "version": "2.4.1" },
              "modules": {
                "food-nutrition": {
                  "name": "Food & Nutrition",
                  "version": "1.2",
                  "size_mb": 420.4,
                  "description": "Herbs & food science",
                  "url": "https://brightkb.com/files/food.bkb"
                }
              }
            }
        """.trimIndent()
        val prev = Locale.getDefault()
        val feed = try {
            Locale.setDefault(Locale.GERMANY)
            BrightKbBridge.parseFeedJson(objJson)
        } finally {
            Locale.setDefault(prev)
        }
        assertEquals("2.4.1", feed.engineVersion)
        assertEquals(1, feed.modules.size)
        assertEquals("Food & Nutrition", feed.modules[0].name)
        assertEquals("420 MB", feed.modules[0].sizeLabel)

        val arrJson = """
            {
              "version": "2.5.0",
              "modules": [
                { "id": "nat-med", "name": "Natural Medicine", "version": "1.0", "size": 500000000 }
              ]
            }
        """.trimIndent()
        val arrFeed = BrightKbBridge.parseFeedJson(arrJson)
        assertEquals("2.5.0", arrFeed.engineVersion)
        assertEquals("500.0 MB", arrFeed.modules[0].sizeLabel)

        assertEquals("http://192.168.1.50:27495", BrightKbBridge.normalizeBaseUrl(" 192.168.1.50:27495/ "))
        assertEquals("https://kb.local", BrightKbBridge.normalizeBaseUrl("https://kb.local///"))
        try {
            BrightKbBridge.normalizeBaseUrl("   ")
            fail("Blank URL must throw IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun brightKbBridgeLoopbackQueryAndSizeCapEnforcement() = runBlocking {
        withLoopbackServer(
            setup = { server ->
                server.createContext("/v1/models") { ex ->
                    val body = """{"data":[{"id":"brightkb"}]}""".toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                server.createContext("/v1/chat/completions") { ex ->
                    val body = """{"model":"brightkb-v2","choices":[{"message":{"content":"Boil water for 1 minute."}}]}"""
                        .toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                server.createContext("/huge/v1/models") { ex ->
                    val oversized = ByteArray(BrightKbBridge.MAX_RESPONSE_BYTES + 1024) { 'x'.code.toByte() }
                    ex.sendResponseHeaders(200, oversized.size.toLong())
                    ex.responseBody.use { it.write(oversized) }
                }
                server.createContext("/err500/v1/chat/completions") { ex ->
                    val body = "server boom".toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(500, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                server.createContext("/huge500/v1/chat/completions") { ex ->
                    val oversized = ByteArray(BrightKbBridge.MAX_RESPONSE_BYTES + 1024) { 'x'.code.toByte() }
                    ex.sendResponseHeaders(500, oversized.size.toLong())
                    ex.responseBody.use { it.write(oversized) }
                }
            },
        ) { baseUrl ->
            val connRes = BrightKbBridge.testConnection(baseUrl)
            assertTrue("testConnection failed: ${connRes.exceptionOrNull()}", connRes.isSuccess)
            assertEquals("Connected (1 BrightKB model ready)", connRes.getOrThrow())

            val queryRes = BrightKbBridge.queryServer(baseUrl, "how to purify water")
            assertTrue("queryServer failed: ${queryRes.exceptionOrNull()}", queryRes.isSuccess)
            assertEquals("Boil water for 1 minute.", queryRes.getOrThrow().answerText)
            assertEquals("brightkb-v2", queryRes.getOrThrow().modelLabel)

            val hugeRes = BrightKbBridge.testConnection("$baseUrl/huge")
            assertTrue("Oversized response must fail cleanly instead of OOM", hugeRes.isFailure)

            val err500Res = BrightKbBridge.queryServer("$baseUrl/err500", "test")
            assertTrue("HTTP 500 response should surface as a failure, got: ${err500Res.exceptionOrNull()}", err500Res.isFailure)
            assertTrue("HTTP 500 message should contain \"HTTP 500\", got: ${err500Res.exceptionOrNull()}", (err500Res.exceptionOrNull()?.message ?: "").contains("HTTP 500"))

            val huge500Res = BrightKbBridge.queryServer("$baseUrl/huge500", "test")
            assertTrue("Oversized errorStream must fail cleanly instead of OOM", huge500Res.isFailure)
        }
    }

    @Test
    fun brightKbParseLiveVersionsJsonSchema() {
        val liveJson = """
            {
              "program": { "latest": "0.5.4", "released": "2026-11-27" },
              "modules": [
                {
                  "slug": "alternative-medicine",
                  "name": "Natural Medicine",
                  "description": "Herbs and remedies.",
                  "version": "1.4.0",
                  "facts": 20775287,
                  "size_bytes": 1282018587,
                  "url": "https://brightkb.com/files/alternative-medicine-1.4.0.ikm"
                }
              ]
            }
        """.trimIndent()
        val feed = BrightKbBridge.parseFeedJson(liveJson)
        assertEquals("0.5.4", feed.engineVersion)
        assertEquals(1, feed.modules.size)
        val m = feed.modules[0]
        assertEquals("alternative-medicine", m.id)
        assertEquals("Natural Medicine", m.name)
        assertEquals("1.4.0", m.version)
        assertTrue("Expected GB size in '${m.sizeLabel}'", m.sizeLabel.contains("GB"))
        assertTrue("Expected facts count in '${m.sizeLabel}'", m.sizeLabel.contains("facts"))
    }

    // ---------------------------------------------------------------------------
    // OpenSearchActivity.sanitizeReaderFileName
    // ---------------------------------------------------------------------------

    @Test
    fun sanitizeReaderFileNameNeverProducesBlankOrDotFile() {
        assertEquals("Open Search Article", sanitizeReaderFileName(""))
        assertEquals("Open Search Article", sanitizeReaderFileName("///:***???"))
        assertEquals("Open Search Article", sanitizeReaderFileName("..."))
        assertEquals("Water Solar still", sanitizeReaderFileName("  Water / Solar: still?  "))
        val longTitle = "A".repeat(120)
        assertEquals(72, sanitizeReaderFileName(longTitle).length)
    }

    // ---------------------------------------------------------------------------
    // R13-2: featured packs (15, ordered most-popular-first) and theme palette mapping
    // ---------------------------------------------------------------------------

    @Test
    fun featuredPacksHasAllFifteenOrderedWithUniqueIdsAndHttpsUrls() {
        val packs = OpenSearchCatalog.featuredPacks
        assertEquals(15, packs.size)
        val ids = packs.map { it.id }
        val localFileNames = packs.map { it.localFileName }
        assertEquals(15, ids.distinct().size)
        assertEquals(15, localFileNames.distinct().size)
        assertTrue(packs.all { it.fallbackUrl.startsWith("https://") })
        val originalIds = setOf(
            "wikipedia_top_mini", "wikimed_mini", "cooking_qa",
            "military_medicine", "appropedia", "wikivet",
        )
        assertTrue(ids.containsAll(originalIds))
        assertEquals("wikipedia_top_mini", packs[0].id)
        assertEquals("wikimed_mini", packs[1].id)
        assertEquals("wikivet", packs[13].id)
        assertEquals("chemistry_mini", packs[14].id)
    }

    @Test
    fun openSearchPaletteMapsDarkAndLightImageThemesCleanly() {
        val midnight = ImageThemes.ALL.first { it.name == "Midnight" }
        val daylight = ImageThemes.ALL.first { it.name == "Daylight" }
        assertTrue("Midnight must resolve as a dark theme", midnight.dark)
        assertFalse("Daylight must resolve as a light theme", daylight.dark)

        val darkPalette = openSearchPaletteFrom(midnight, false)
        assertEquals(Color(midnight.bg), darkPalette.bg)
        assertEquals(Color(midnight.card), darkPalette.card)
        assertEquals(Color(midnight.a1), darkPalette.accent)
        assertEquals(Color(midnight.a2), darkPalette.accentSoft)
        assertEquals(Color(midnight.line), darkPalette.border)
        assertEquals(Color(midnight.text), darkPalette.inkPrimary)

        val lightPalette = openSearchPaletteFrom(daylight, false)
        assertEquals(Color(daylight.bg), lightPalette.bg)
        assertEquals(Color(daylight.card), lightPalette.card)
        assertEquals(Color(daylight.a1), lightPalette.accent)
        assertEquals(Color(daylight.a2), lightPalette.accentSoft)
        assertEquals(Color(daylight.line), lightPalette.border)
        assertEquals(Color(daylight.text), lightPalette.inkPrimary)

        // The two themes must stay visually distinct and readable.
        assertNotEquals(darkPalette.bg, lightPalette.bg)
        assertNotEquals(darkPalette.inkPrimary, lightPalette.inkPrimary)
        assertTrue(darkPalette.inkPrimary != darkPalette.bg)
        assertTrue(lightPalette.inkPrimary != lightPalette.bg)
    }

    @Test
    fun removeRecentQueriesDeletesOnlySelectedAndPreservesUnchecked() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        // Start from a clean slate so shared SharedPreferences state cannot skew results.
        ctx.getSharedPreferences("open_search_prefs", Context.MODE_PRIVATE)
            .edit()
            .remove("recent_queries")
            .apply()
        BrightKbBridge.addRecentQuery(ctx, "q1")
        BrightKbBridge.addRecentQuery(ctx, "q2")
        BrightKbBridge.addRecentQuery(ctx, "q3")
        BrightKbBridge.removeRecentQueries(ctx, setOf("q1", "q3"))
        assertEquals(listOf("q2"), BrightKbBridge.getRecentQueries(ctx))
    }

    @Test
    fun aiModeBatteryLabelsAndDescriptionsArePopulated() {
        for (mode in OpenSearchAi.AiMode.entries) {
            val label = mode.batteryLabel
            assertTrue("${mode.name} batteryLabel must be non-blank", label.isNotBlank())
            val expected = when (mode) {
                OpenSearchAi.AiMode.INSTANT -> "Low"
                OpenSearchAi.AiMode.QUICK -> "Medium"
                OpenSearchAi.AiMode.BETTER -> "High"
            }
            assertTrue("${mode.name} batteryLabel must contain '$expected'", label.contains(expected))
            assertTrue("${mode.name} modeDescription must be non-blank", mode.modeDescription.isNotBlank())
        }
    }
    // ---------------------------------------------------------------------------
    // R16-1: Smart routing, curated starter topics & small-pack full-text fallback
    // ---------------------------------------------------------------------------

    private fun fakeModule(name: String, title: String): OpenSearchCatalog.InstalledModule =
        OpenSearchCatalog.InstalledModule(
            file = File(name), title = title, description = "", date = "", articleCount = 0, sizeBytes = 0L,
        )

    @Test
    fun routerRoutesMedicalCookingAndVetQueriesToMatchingPacksOnly() {
        val installed = listOf(
            fakeModule("wikimed_mini.zim", "WikiMed"),
            fakeModule("military_medicine.zim", "Military Medicine"),
            fakeModule("wikipedia.zim", "Wikipedia"),
            fakeModule("cooking_qa.zim", "Cooking QA"),
            fakeModule("gardening_qa.zim", "Gardening QA"),
            fakeModule("woodworking_qa.zim", "Woodworking QA"),
            fakeModule("mechanics_qa.zim", "Mechanics QA"),
            fakeModule("wikivet.zim", "WikiVet"),
        )

        val medical = OpenSearchRouter.routeModules("shingles rash on my back", installed).map { it.file.name }
        assertTrue(medical.contains("wikimed_mini.zim"))
        assertTrue(medical.contains("military_medicine.zim"))
        assertTrue(medical.contains("wikipedia.zim"))
        assertFalse(medical.contains("cooking_qa.zim"))
        assertFalse(medical.contains("gardening_qa.zim"))
        assertFalse(medical.contains("woodworking_qa.zim"))
        assertFalse(medical.contains("mechanics_qa.zim"))
        assertTrue(medical.size <= 4)

        val cooking = OpenSearchRouter.routeModules("why did my mayonnaise split in the fridge", installed).map { it.file.name }
        assertTrue(cooking.contains("cooking_qa.zim"))
        assertFalse(cooking.contains("wikimed_mini.zim"))

        val vet = OpenSearchRouter.routeModules("my dog ate a bar of chocolate", installed).map { it.file.name }
        assertTrue(vet.contains("wikivet.zim"))
        assertTrue(vet.size <= 4)
        assertFalse(vet.contains("cooking_qa.zim"))
        assertFalse(vet.contains("gardening_qa.zim"))
        assertFalse(vet.contains("woodworking_qa.zim"))

        val noMatch = OpenSearchRouter.routeModules("what is the capital of france", installed)
        assertEquals(installed, noMatch)
        assertTrue(OpenSearchRouter.routeModules("shingles rash", emptyList()).isEmpty())
    }

    @Test
    fun curatedStarterTopicsFilterBySelectedPackPaths() {
        val wikiMed = fakeModule("wikimed_mini.zim", "WikiMed")
        val wikipedia = fakeModule("wikipedia.zim", "Wikipedia")
        val installed = listOf(wikiMed, wikipedia)

        val all = OpenSearchRouter.curatedStarterTopics(installed)
        assertEquals(6, all.size)
        assertTrue(all.any { it.label == "Tourniquet" && it.packFileName == "wikimed_mini.zim" })
        assertTrue(all.any { it.label == "Photosynthesis" && it.packFileName == "wikipedia.zim" })

        val filtered = OpenSearchRouter.curatedStarterTopics(installed, setOf(wikiMed.file.absolutePath))
        assertEquals(3, filtered.size)
        assertTrue(filtered.all { it.packFileName == "wikimed_mini.zim" })
        assertTrue(filtered.any { it.label == "Tourniquet" })
    }

    @Test
    fun smallPackFullTextFallbackFindsTourniquetInsideManualBody() {
        val dest = File(tempFolder.newFolder("fieldmanual"), "fm_4_25_11.zim")
        dest.writeBytes(buildFieldManualZimBytes())
        ZimReader.open(dest).use { reader ->
            assertNotNull(reader)
            val hits = reader!!.searchByTopics("tourniquet", emptyList())
            assertTrue(hits.isNotEmpty())
            assertEquals("FM 4-25.11 Field Manual", hits.first().title)
            assertTrue(hits.first().score >= 450)
        }
    }

    // Small synthetic ZIM (legacy title table included) so searchByTopics can scan entry bodies.
    private fun buildFieldManualZimBytes(): ByteArray {
        val manualHtml = "<html><head><title>FM 4-25.11 Field Manual</title></head><body><p>In severe bleeding apply a windlass tourniquet above the wound and twist the rod until bleeding stops.</p></body></html>"
            .toByteArray(Charsets.UTF_8)
        val metaTitle = "Field Manual Pack".toByteArray(Charsets.UTF_8)
        val counter = "text/html=1".toByteArray(Charsets.UTF_8)

        data class EntrySpec(val ns: Char, val url: String, val title: String, val blob: ByteArray)
        val specs = listOf(
            EntrySpec('C', "fm_4_25_11", "FM 4-25.11 Field Manual", manualHtml),
            EntrySpec('M', "Counter", "Counter", counter),
            EntrySpec('M', "Title", "Title", metaTitle),
        ).sortedWith(compareBy({ it.ns.code }, { it.url }))

        fun encodeUncompressedCluster(payload: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(1) // uncompressed
            out.write(intToLE(8))
            out.write(intToLE(8 + payload.size))
            out.write(payload)
            return out.toByteArray()
        }

        val clusters = specs.map { encodeUncompressedCluster(it.blob) }
        val entries = specs.mapIndexed { idx, s ->
            val urlB = s.url.toByteArray(Charsets.UTF_8)
            val titleB = s.title.toByteArray(Charsets.UTF_8)
            val buf = ByteArray(16 + urlB.size + 1 + titleB.size + 1)
            buf[3] = s.ns.code.toByte()
            intToLE(idx).forEachIndexed { j, b -> buf[8 + j] = b } // cluster = idx, blob = 0
            var p = 16
            urlB.forEach { buf[p++] = it }
            buf[p++] = 0
            titleB.forEach { buf[p++] = it }
            buf
        }

        val mimeBytes = "text/html\u0000\u0000".toByteArray(Charsets.UTF_8)
        val mimePos = 80
        val dirPos = mimePos + mimeBytes.size
        val dirSize = entries.sumOf { it.size }
        val urlPtrPos = dirPos + dirSize
        val clusterPtrPos = urlPtrPos + specs.size * 8
        val clustersStart = clusterPtrPos + clusters.size * 8

        val entryOffsets = LongArray(entries.size)
        var eo = dirPos.toLong()
        entries.forEachIndexed { i, b -> entryOffsets[i] = eo; eo += b.size }

        val clusterOffsets = LongArray(clusters.size)
        var co = clustersStart.toLong()
        clusters.forEachIndexed { i, b -> clusterOffsets[i] = co; co += b.size }

        val titleTablePos = clustersStart + clusters.sumOf { it.size }
        val titleTable = ByteArray(specs.size * 4)
        var tp = 0
        for (i in specs.indices) {
            intToLE(i).forEachIndexed { j, b -> titleTable[tp + j] = b }
            tp += 4
        }

        val out = ByteArrayOutputStream()
        val hdr = ByteArray(80)
        intToLE(0x044D495A).forEachIndexed { j, b -> hdr[j] = b }
        intToLE(6).forEachIndexed { j, b -> hdr[4 + j] = b }
        intToLE(1).forEachIndexed { j, b -> hdr[6 + j] = b }
        intToLE(specs.size).forEachIndexed { j, b -> hdr[24 + j] = b }
        intToLE(clusters.size).forEachIndexed { j, b -> hdr[28 + j] = b }
        longToLE(urlPtrPos.toLong()).forEachIndexed { j, b -> hdr[32 + j] = b }
        longToLE(titleTablePos.toLong()).forEachIndexed { j, b -> hdr[40 + j] = b }
        longToLE(clusterPtrPos.toLong()).forEachIndexed { j, b -> hdr[48 + j] = b }
        longToLE(mimePos.toLong()).forEachIndexed { j, b -> hdr[56 + j] = b }
        intToLE(0).forEachIndexed { j, b -> hdr[64 + j] = b }
        out.write(hdr)
        out.write(mimeBytes)
        entries.forEach { out.write(it) }
        entryOffsets.forEach { out.write(longToLE(it)) }
        clusterOffsets.forEach { out.write(longToLE(it)) }
        clusters.forEach { out.write(it) }
        out.write(titleTable)
        return out.toByteArray()
    }
    // ---- R17-1: Real A-Z / Random pack browsing + compact smart badge ----

    @Test
    fun browseByLetterReturnsCleanAlphabeticalArticlesAndSkipsBoilerplate() {
        val dest = File(tempFolder.newFolder("browsezim"), "browse_test.zim")
        dest.writeBytes(buildBrowseZimBytes())
        ZimReader.open(dest).use { reader ->
            assertNotNull(reader)
            val hits = reader!!.browseByLetter('A', 0, 10)
            assertEquals(listOf("Apple pie", "Aspirin"), hits.map { it.title })
            assertTrue(hits.all { it.namespace == 'C' })
        }
    }

    @Test
    fun smartBadgeFormattingCapsLongPackListsToSingleCompactLine() {
        val allLabel = "\uD83C\uDFAF Smart: All 15 packs"
        assertEquals(allLabel, formatSmartRoutedSummary((0 until 15).map { "Pack $it" }, 15))
        val cappedLabel = "\uD83C\uDFAF Smart: WikiMed, Military Medicine +2 more"
        assertEquals(cappedLabel, formatSmartRoutedSummary(listOf("WikiMed", "Military Medicine", "Pack C", "Pack D"), 15))
    }

    // Synthetic ZIM with a title table SORTED BY TITLE so browseByLetter's
    // binary search over titleTable works. Directory order (ns then URL):
    // 0 C/Apple_pie, 1 C/Aspirin, 2 C/Biosand_filter, 3 C/Category_Bad,
    // 4 C/Main_Page, 5 M/Counter, 6 M/Title.
    private fun buildBrowseZimBytes(): ByteArray {
        val htmlApple = "<html>Apple pie recipe</html>".toByteArray(Charsets.UTF_8)
        val htmlAspirin = "<html>Aspirin pain relief</html>".toByteArray(Charsets.UTF_8)
        val htmlBiosand = "<html>Biosand filter build guide</html>".toByteArray(Charsets.UTF_8)
        val htmlCategory = "<html>Category page</html>".toByteArray(Charsets.UTF_8)
        val htmlMain = "<html>Welcome to the test pack</html>".toByteArray(Charsets.UTF_8)
        val counterBlob = "text/html=1".toByteArray(Charsets.UTF_8)
        val titleBlob = "Browse Test Pack".toByteArray(Charsets.UTF_8)

        data class EntrySpec(val ns: Char, val url: String, val title: String, val blob: ByteArray)

        val specs = listOf(
            EntrySpec('C', "Apple_pie", "Apple pie", htmlApple),
            EntrySpec('C', "Aspirin", "Aspirin", htmlAspirin),
            EntrySpec('C', "Biosand_filter", "Biosand filter", htmlBiosand),
            EntrySpec('C', "Category_Bad", "Category:Bad", htmlCategory),
            EntrySpec('C', "Main_Page", "Main Page", htmlMain),
            EntrySpec('M', "Counter", "Counter", counterBlob),
            EntrySpec('M', "Title", "Title", titleBlob),
        ).sortedWith(compareBy({ it.ns.code }, { it.url }))

        fun encodeUncompressedCluster(payload: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(1) // uncompressed
            out.write(intToLE(8))
            out.write(intToLE(8 + payload.size))
            out.write(payload)
            return out.toByteArray()
        }

        val clusters = specs.map { encodeUncompressedCluster(it.blob) }

        val entries = specs.mapIndexed { idx, s ->
            val urlB = s.url.toByteArray(Charsets.UTF_8)
            val titleB = s.title.toByteArray(Charsets.UTF_8)
            val buf = ByteArray(16 + urlB.size + 1 + titleB.size + 1)
            buf[3] = s.ns.code.toByte()
            intToLE(idx).forEachIndexed { j, b -> buf[8 + j] = b } // cluster = idx, blob = 0
            var p = 16
            urlB.forEach { buf[p++] = it }
            buf[p++] = 0
            titleB.forEach { buf[p++] = it }
            buf
        }

        val mimeBytes = "text/html\u0000\u0000".toByteArray(Charsets.UTF_8)
        val mimePos = 80
        val dirPos = mimePos + mimeBytes.size
        val dirSize = entries.sumOf { it.size }
        val urlPtrPos = dirPos + dirSize
        val clusterPtrPos = urlPtrPos + specs.size * 8
        val clustersStart = clusterPtrPos + clusters.size * 8
        val entryOffsets = LongArray(specs.size)
        var eo = dirPos.toLong()
        entries.forEachIndexed { i, b -> entryOffsets[i] = eo; eo += b.size }
        val clusterOffsets = LongArray(specs.size)
        var co = clustersStart.toLong()
        clusters.forEachIndexed { i, b -> clusterOffsets[i] = co; co += b.size }
        val titleTablePos = clustersStart + clusters.sumOf { it.size }

        // Title table sorted BY TITLE: Apple pie(0), Aspirin(1), Biosand filter(2),
        // Category:Bad(3), Counter(5), Main Page(4), Title(6).
        val titleOrder = intArrayOf(0, 1, 2, 3, 5, 4, 6)
        val titleTable = ByteArray(specs.size * 4)
        var tp = 0
        for (i in specs.indices) {
            intToLE(titleOrder[i]).forEachIndexed { j, b -> titleTable[tp + j] = b }
            tp += 4
        }

        val out = ByteArrayOutputStream()
        val hdr = ByteArray(80)
        intToLE(0x044D495A).forEachIndexed { j, b -> hdr[j] = b }
        intToLE(6).forEachIndexed { j, b -> hdr[4 + j] = b }
        intToLE(1).forEachIndexed { j, b -> hdr[6 + j] = b }
        intToLE(specs.size).forEachIndexed { j, b -> hdr[24 + j] = b }
        intToLE(clusters.size).forEachIndexed { j, b -> hdr[28 + j] = b }
        longToLE(urlPtrPos.toLong()).forEachIndexed { j, b -> hdr[32 + j] = b }
        longToLE(titleTablePos.toLong()).forEachIndexed { j, b -> hdr[40 + j] = b }
        longToLE(clusterPtrPos.toLong()).forEachIndexed { j, b -> hdr[48 + j] = b }
        longToLE(mimePos.toLong()).forEachIndexed { j, b -> hdr[56 + j] = b }
        intToLE(0).forEachIndexed { j, b -> hdr[64 + j] = b }
        out.write(hdr)
        out.write(mimeBytes)
        entries.forEach { out.write(it) }
        entryOffsets.forEach { out.write(longToLE(it)) }
        clusterOffsets.forEach { out.write(longToLE(it)) }
        clusters.forEach { out.write(it) }
        out.write(titleTable)
        return out.toByteArray()
    }

    @Test
    fun isCleanExploreTitleRejectsFormulaAndCodeNoiseWhileKeepingReadableTopics() {
        // Obvious formula / equation / code noise is rejected.
        assertFalse(ZimReader.isCleanExploreTitle("A242"))
        assertFalse(ZimReader.isCleanExploreTitle("A = Z + N"))
        assertFalse(ZimReader.isCleanExploreTitle("C6H12O6"))
        assertFalse(ZimReader.isCleanExploreTitle("B12"))
        // Readable topics survive.
        assertTrue(ZimReader.isCleanExploreTitle("Acid"))
        assertTrue(ZimReader.isCleanExploreTitle("Antibiotic"))
        assertTrue(ZimReader.isCleanExploreTitle("Biosand water filter"))
        assertTrue(ZimReader.isCleanExploreTitle("Vitamin B12"))
    }

    @Test
    fun packDropdownModeStateIsMutuallyExclusive() {
        assertEquals(
            PackFilterSelection.SMART,
            resolvePackFilterSelection(true, emptySet()),
        )
        assertEquals(
            PackFilterSelection.ALL,
            resolvePackFilterSelection(false, emptySet()),
        )
        assertEquals(
            PackFilterSelection.CUSTOM,
            resolvePackFilterSelection(false, setOf("/a.zim")),
        )
    }

    @Test
    fun computeAiLineCenterOffsetCentersSpokenLineInViewport() {
        // Line centre 820 in a 1000px viewport -> +320 (scroll item up so the line sits dead centre).
        assertEquals(320, computeAiLineCenterOffset(1000, 800f, 840f))
        // Line centre 120 in a 1000px viewport -> -380 (push item down so the line sits dead centre).
        assertEquals(-380, computeAiLineCenterOffset(1000, 100f, 140f))
    }

    @Test
    fun computeAiParagraphLineCenterOffsetAccountsForParagraphOffsetInCard() {
        // Paragraph 1: card offset 0 must behave exactly like computeAiLineCenterOffset -> -380.
        assertEquals(-380, computeAiParagraphLineCenterOffset(1000, 0f, 100f, 140f))
        // Paragraph 2+: line centre 600+60 = 660 minus 500 viewport half-height -> +160
        // (scroll DOWN to paragraph 2 instead of snapping back to paragraph 1).
        assertEquals(160, computeAiParagraphLineCenterOffset(1000, 600f, 40f, 80f))
    }
}
