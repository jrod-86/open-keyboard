// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Job 9c (App 9): unit tests for the hardened Open Waves helpers:
 *  - [WavesHttp.resolveRedirect]: http/https-only targets, blank rejection,
 *    https -> http downgrade rejection (also with requireHttps),
 *  - [WavesHttp.normalizeUrl]: bare/http -> https upgrade, loopback kept, scheme rejection
 *    (Decision 1 d1-cleartext-http),
 *  - [WavesHttp.readBounded]: 8 KB-chunked size cap (at-cap, under-cap, empty, over-cap),
 *  - [WavesHttp.openFollowRedirects] / [WavesHttp.httpGetText]: end-to-end against a local
 *    com.sun.net.httpserver.HttpServer (redirect following, non-200 handling, declared and
 *    chunked cap breaches, requireHttps, User-Agent passthrough),
 *  - [readBackupZip] (Extras311b): per-entry / total / entry-count caps and '..' skipping,
 *    verified with small default-parameter caps (no 256 MiB allocation needed).
 * Pure JVM tests: no Android/Robolectric runtime needed.
 */
class OpenWavesHardeningTest {

    private val agent = "OpenWaves-Test/1.0"

    // ---------------------------------------------------------------- resolveRedirect

    @Test
    fun resolveRedirect_acceptsHttpAndHttpsTargets() {
        assertEquals("https://example.com/b", WavesHttp.resolveRedirect("https://example.com/a", "https://example.com/b", false))
        assertEquals("https://example.com/x", WavesHttp.resolveRedirect("https://example.com/a", "/x", false))
        assertEquals("http://example.com/b", WavesHttp.resolveRedirect("http://example.com/a", "http://example.com/b", false))
        assertEquals("https://other.example.org/f", WavesHttp.resolveRedirect("https://example.com/a", "https://other.example.org/f", false))
    }

    @Test
    fun resolveRedirect_allowsHttpToHttpsUpgrade() {
        assertEquals("https://example.com/b", WavesHttp.resolveRedirect("http://example.com/a", "https://example.com/b", false))
    }

    @Test
    fun resolveRedirect_rejectsBlankLocation() {
        for (loc in listOf(null, "", "   "))
            assertThrows(IOException::class.java) { WavesHttp.resolveRedirect("https://example.com/a", loc, false) }
    }

    @Test
    fun resolveRedirect_rejectsDisallowedSchemes() {
        for (loc in listOf("file:///etc/passwd", "ftp://example.com/f", "javascript:alert(1)"))
            assertThrows(IOException::class.java) { WavesHttp.resolveRedirect("https://example.com/a", loc, false) }
    }

    @Test
    fun resolveRedirect_rejectsHttpsToHttpDowngrade() {
        assertThrows(IOException::class.java) { WavesHttp.resolveRedirect("https://example.com/a", "http://example.com/b", false) }
    }

    @Test
    fun resolveRedirect_downgradeMessageMentionsHttps() {
        val e = assertThrows(IOException::class.java) { WavesHttp.resolveRedirect("https://example.com/a", "http://example.com/b", false) }
        assertTrue(e.message!!.contains("HTTPS"))
    }

    @Test
    fun resolveRedirect_rejectsPlainHttpWhenRequireHttps() {
        assertThrows(IOException::class.java) { WavesHttp.resolveRedirect("http://example.com/a", "http://example.com/b", true) }
        assertThrows(IOException::class.java) { WavesHttp.resolveRedirect("https://example.com/a", "http://example.com/b", true) }
    }

    // ---------------------------------------------------------------- normalizeUrl (Decision 1)

    @Test
    fun normalizeUrl_upgradesBareDomainsToHttps() {
        assertEquals("https://example.com", WavesHttp.normalizeUrl("example.com"))
        assertEquals("https://example.com/path?q=1", WavesHttp.normalizeUrl("  example.com/path?q=1  "))
        // Ports are kept (the colon is a port, not a foreign scheme).
        assertEquals("https://example.com:8080/feed", WavesHttp.normalizeUrl("example.com:8080/feed"))
    }

    @Test
    fun normalizeUrl_upgradesNonLocalhostHttpToHttps() {
        assertEquals("https://example.com/x", WavesHttp.normalizeUrl("http://example.com/x"))
        assertEquals("https://EXAMPLE.com", WavesHttp.normalizeUrl("HTTP://EXAMPLE.com"))
    }

    @Test
    fun normalizeUrl_keepsLocalhostCleartext() {
        assertEquals("http://localhost:8080/mcp", WavesHttp.normalizeUrl("http://localhost:8080/mcp"))
        assertEquals("http://127.0.0.1:9000/say", WavesHttp.normalizeUrl("http://127.0.0.1:9000/say"))
    }

    @Test
    fun normalizeUrl_passesThroughHttps() {
        assertEquals("https://example.com/x", WavesHttp.normalizeUrl("https://example.com/x"))
    }

    @Test
    fun normalizeUrl_rejectsNonHttpSchemesAndBlank() {
        for (raw in listOf("", "   ", "file:///etc/passwd", "ftp://example.com/f", "javascript:alert(1)"))
            assertThrows("should reject: '$raw'", IOException::class.java) { WavesHttp.normalizeUrl(raw) }
    }

    // ---------------------------------------------------------------- readBounded

    @Test
    fun readBounded_returnsBodyUnderAndAtCap() {
        assertEquals(99, WavesHttp.readBounded(ByteArrayInputStream(ByteArray(99)), 100).size)
        assertEquals(100, WavesHttp.readBounded(ByteArrayInputStream(ByteArray(100)), 100).size)
        assertEquals(0, WavesHttp.readBounded(ByteArrayInputStream(ByteArray(0)), 100).size)
    }

    @Test
    fun readBounded_throwsWhenOverCap() {
        assertThrows(IOException::class.java) { WavesHttp.readBounded(ByteArrayInputStream(ByteArray(101)), 100) }
    }

    @Test
    fun readBounded_throwsAcrossChunkBoundary() {
        // 9000 bytes with an 8500-byte cap forces accumulation past the first 8192-byte chunk.
        val big = ByteArray(9000) { (it % 251).toByte() }
        val e = assertThrows(IOException::class.java) { WavesHttp.readBounded(ByteArrayInputStream(big), 8500) }
        assertTrue(e.message!!.contains("8500"))
    }

    @Test
    fun readBounded_preservesContent() {
        val data = "hello waves".toByteArray()
        assertArrayEquals(data, WavesHttp.readBounded(ByteArrayInputStream(data), 4096))
    }

    // ---------------------------------------------------------------- readBackupZip (Extras311b)

    private fun buildZip(files: Map<String, ByteArray>, dirs: List<String> = emptyList()): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
            for (d in dirs) z.putNextEntry(ZipEntry(d))
        }
        return out.toByteArray()
    }

    @Test
    fun readBackupZip_roundTripsEntries() {
        val zip = buildZip(mapOf("a.txt" to "one".toByteArray(), "b.txt" to "two".toByteArray()))
        val entries = readBackupZip(ByteArrayInputStream(zip))
        assertEquals(setOf("a.txt", "b.txt"), entries.keys)
        assertArrayEquals("one".toByteArray(), entries["a.txt"])
        assertArrayEquals("two".toByteArray(), entries["b.txt"])
    }

    @Test
    fun readBackupZip_skipsDirectoriesAndDotDotNames() {
        val zip = buildZip(
            mapOf("keep.txt" to "ok".toByteArray(), "notes/../evil.txt" to "bad".toByteArray()),
            dirs = listOf("adir/"),
        )
        val entries = readBackupZip(ByteArrayInputStream(zip))
        assertEquals(setOf("keep.txt"), entries.keys)
    }

    @Test
    fun readBackupZip_enforcesPerEntryCap() {
        val zip = buildZip(mapOf("a.txt" to ByteArray(100)))
        assertThrows(IllegalStateException::class.java) {
            readBackupZip(ByteArrayInputStream(zip), perEntryBytes = 50)
        }
    }

    @Test
    fun readBackupZip_enforcesTotalCap() {
        val zip = buildZip(mapOf("a.txt" to ByteArray(60), "b.txt" to ByteArray(60)))
        assertThrows(IllegalStateException::class.java) {
            readBackupZip(ByteArrayInputStream(zip), totalBytes = 100)
        }
    }

    @Test
    fun readBackupZip_enforcesEntryCount() {
        val zip = buildZip(mapOf("a.txt" to "1".toByteArray(), "b.txt" to "2".toByteArray(), "c.txt" to "3".toByteArray()))
        assertThrows(IllegalStateException::class.java) {
            readBackupZip(ByteArrayInputStream(zip), maxEntries = 2)
        }
    }

    // ---------------------------------------------------------------- local HTTP server (end-to-end)

    private lateinit var server: HttpServer
    private var port: Int = 0
    private val receivedAgent = ConcurrentHashMap<String, String>()

    @Before
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ok") { ex ->
            receivedAgent["/ok"] = ex.requestHeaders.getFirst("User-Agent") ?: ""
            val body = "hello waves".toByteArray()
            ex.responseHeaders.set("Content-Type", "text/plain")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/redirect") { ex ->
            ex.responseHeaders.set("Location", "/ok")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/loop") { ex ->
            ex.responseHeaders.set("Location", "/loop")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/notfound") { ex ->
            ex.sendResponseHeaders(404, -1)
            ex.responseBody.close()
        }
        server.createContext("/declared") { ex ->
            val body = ByteArray(2000) { 'x'.code.toByte() }
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/chunked") { ex ->
            val body = ByteArray(2000) { 'y'.code.toByte() }
            ex.sendResponseHeaders(200, 0) // 0 length => chunked, contentLengthLong == -1
            ex.responseBody.use { it.write(body) }
        }
        server.executor = null
        server.start()
        port = server.address.port
    }

    @After
    fun stopServer() {
        server.stop(0)
    }

    private fun url(path: String) = "http://127.0.0.1:$port$path"

    @Test
    fun httpGetText_returnsBodyAndSendsUserAgent() {
        assertEquals("hello waves", WavesHttp.httpGetText(url("/ok"), agent))
        assertEquals(agent, receivedAgent["/ok"])
    }

    @Test
    fun httpGetText_followsRelativeRedirect() {
        assertEquals("hello waves", WavesHttp.httpGetText(url("/redirect"), agent))
    }

    @Test
    fun httpGetText_non200ThrowsIllegalState() {
        val e = assertThrows(IllegalStateException::class.java) { WavesHttp.httpGetText(url("/notfound"), agent) }
        assertTrue(e.message!!.contains("404"))
    }

    @Test
    fun httpGetText_declaredContentLengthOverCapThrows() {
        val e = assertThrows(IOException::class.java) { WavesHttp.httpGetText(url("/declared"), agent, maxBytes = 1000) }
        assertTrue(e.message!!.contains("exceeds"))
    }

    @Test
    fun httpGetText_chunkedOverCapThrowsButLargeCapPasses() {
        assertThrows(IOException::class.java) { WavesHttp.httpGetText(url("/chunked"), agent, maxBytes = 1000) }
        assertEquals(2000, WavesHttp.httpGetText(url("/chunked"), agent, maxBytes = 4096)!!.length)
    }

    @Test
    fun openFollowRedirects_tooManyRedirectsThrows() {
        assertThrows(IOException::class.java) {
            WavesHttp.openFollowRedirects(url("/loop"), agent, maxHops = 2).disconnect()
        }
    }

    @Test
    fun initialUrl_mustBeHttpOrHttps() {
        assertThrows(IOException::class.java) { WavesHttp.httpGetText("file:///etc/passwd", agent) }
        assertThrows(IOException::class.java) { WavesHttp.httpGetText(url("/ok"), agent, requireHttps = true) }
    }
}