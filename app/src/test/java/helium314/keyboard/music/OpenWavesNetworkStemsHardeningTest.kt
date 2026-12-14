// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package helium314.keyboard.music

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Open Waves Slice 2 (Gate 3): network, downloads, stems & DJ announcer hardening.
 * Exercises [WavesNet], the hardened Podcasts/Audiobooks downloads (success, truncation,
 * cancellation), lyrics parsing, StemProcessor mixing/reset, Stems.export guards and the
 * Announcer voice chain, all against a loopback HTTP server so no real network is touched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenWavesNetworkStemsHardeningTest {

    private val ctx get() = RuntimeEnvironment.getApplication()

    @After
    fun teardown() {
        // leave the stem sliders exactly as we found them
        Stems.live = floatArrayOf(1f, 1f, 1f, 1f)
    }

    // ---- helpers ----

    private fun startServer(path: String, handler: (HttpExchange) -> Unit): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(path, handler)
        server.start()
        return server
    }

    /** Raw TCP server that sends a Content-Length larger than the body and immediately closes (TCP FIN). */
    private fun startTruncatedServer(claimedBytes: Int, actualBytes: Int): ServerSocket {
        val ss = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        Thread {
            runCatching {
                ss.accept().use { sock ->
                    val br = sock.getInputStream().bufferedReader()
                    while (true) { val line = br.readLine(); if (line.isNullOrEmpty()) break }
                    val out = sock.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: $claimedBytes\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    out.write(ByteArray(actualBytes) { (it % 127).toByte() })
                    out.flush()
                }
            }
        }.apply { isDaemon = true; start() }
        return ss
    }

    private fun HttpServer.port(): Int = address.port

    /** Pump the Robolectric main looper (paused mode) while [cond] holds, up to [timeoutMs]. */
    private fun pumpMainLooperWhile(cond: () -> Boolean, timeoutMs: Long = 15_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (cond() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    /** Pump the main looper until [done] fires; the download coroutines post progress/cleanup on Main. */
    private fun awaitDone(done: CountDownLatch, timeoutMs: Long = 20_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (done.count > 0 && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals("background task did not finish", 0, done.count)
    }

    /** An InputStream whose skip() never skips more than one byte at a time. */
    private class ShortSkipStream(data: ByteArray) : InputStream() {
        private var pos = 0
        private val src = data
        override fun read(): Int = if (pos < src.size) src[pos++].toInt() and 0xFF else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= src.size) return -1
            val n = minOf(len, src.size - pos)
            System.arraycopy(src, pos, b, off, n)
            pos += n
            return n
        }
        override fun skip(n: Long): Long = minOf(1L, n, (src.size - pos).toLong()).let { if (it <= 0) 0 else { pos += it.toInt(); it } }
    }

    // ---- WavesNet.readBoundedBytes / readBoundedText ----

    @Test
    fun `readBoundedBytes accepts data within the cap`() {
        val data = ByteArray(1000) { (it % 256).toByte() }
        assertArrayEquals(data, WavesNet.readBoundedBytes(ByteArrayInputStream(data), 1000))
        assertArrayEquals(data, WavesNet.readBoundedBytes(ByteArrayInputStream(data), 5000))
    }

    @Test
    fun `readBoundedBytes rejects data over the cap`() {
        val data = ByteArray(1025) { 7 }
        try {
            WavesNet.readBoundedBytes(ByteArrayInputStream(data), 1024)
            throw AssertionError("expected IllegalStateException for over-cap response")
        } catch (e: IllegalStateException) {
            assertTrue("message was: ${e.message}", e.message!!.contains("byte limit"))
        }
    }

    @Test
    fun `readBoundedText decodes UTF-8`() {
        val text = "héllo — Open Waves"
        val got = WavesNet.readBoundedText(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))
        assertEquals(text, got)
    }

    // ---- WavesNet.openFollowingRedirects ----

    @Test
    fun `openFollowingRedirects rejects non-http schemes`() {
        try {
            WavesNet.openFollowingRedirects("file:///etc/hosts")
            throw AssertionError("expected IllegalArgumentException for file:// URL")
        } catch (e: IllegalArgumentException) {
            assertTrue("message was: ${e.message}", e.message!!.contains("http"))
        }
    }

    @Test
    fun `openFollowingRedirects rejects a 302 to a non-http scheme`() {
        val srv = startServer("/tofile") { ex ->
            ex.responseHeaders.add("Location", "file:///etc/hosts")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        try {
            WavesNet.openFollowingRedirects("http://127.0.0.1:${srv.port()}/tofile")
            throw AssertionError("expected IllegalArgumentException for file:// redirect target")
        } catch (e: IllegalArgumentException) {
            assertTrue("message was: ${e.message}", e.message!!.contains("http"))
        } finally {
            srv.stop(0)
        }
    }

    @Test
    fun `openFollowingRedirects follows a 302 to the final body`() {
        val finalSrv = startServer("/final") { ex ->
            val body = "final-body".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        val redirectSrv = startServer("/start") { ex ->
            ex.responseHeaders.add("Location", "http://127.0.0.1:${finalSrv.port()}/final")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        try {
            val conn = WavesNet.openFollowingRedirects("http://127.0.0.1:${redirectSrv.port()}/start")
            val text = conn.inputStream.use { WavesNet.readBoundedText(it) }
            conn.disconnect()
            assertEquals("final-body", text)
        } finally {
            finalSrv.stop(0); redirectSrv.stop(0)
        }
    }

    @Test
    fun `openFollowingRedirects rejects an empty Location header`() {
        val srv = startServer("/noloc") { ex ->
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        try {
            WavesNet.openFollowingRedirects("http://127.0.0.1:${srv.port()}/noloc")
            throw AssertionError("expected IllegalStateException for empty Location")
        } catch (e: IllegalStateException) {
            assertTrue("message was: ${e.message}", e.message!!.contains("Empty redirect location"))
        } finally {
            srv.stop(0)
        }
    }

    @Test
    fun `openFollowingRedirects throws on HTTP 500`() {
        val srv = startServer("/boom") { ex ->
            ex.sendResponseHeaders(500, -1)
            ex.responseBody.close()
        }
        try {
            WavesNet.openFollowingRedirects("http://127.0.0.1:${srv.port()}/boom")
            throw AssertionError("expected IllegalStateException for HTTP 500")
        } catch (e: IllegalStateException) {
            assertEquals("HTTP 500", e.message)
        } finally {
            srv.stop(0)
        }
    }

    @Test
    fun `openFollowingRedirects stops after maxRedirects`() {
        val srv = startServer("/loop") { ex ->
            ex.responseHeaders.add("Location", "/loop") // relative self-redirect, forever
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        try {
            WavesNet.openFollowingRedirects("http://127.0.0.1:${srv.port()}/loop", maxRedirects = 2)
            throw AssertionError("expected IllegalStateException for redirect loop")
        } catch (e: IllegalStateException) {
            assertTrue("message was: ${e.message}", e.message!!.contains("Too many redirects"))
        } finally {
            srv.stop(0)
        }
    }

    @Test
    fun `httpGetText fetches a bounded body`() {
        val srv = startServer("/text") { ex ->
            val body = "hello bounded world".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        try {
            assertEquals("hello bounded world", WavesNet.httpGetText("http://127.0.0.1:${srv.port()}/text"))
        } finally {
            srv.stop(0)
        }
    }

    // ---- WavesNet.replaceFileSafely / writeTextAtomically / skipFully ----

    @Test
    fun `replaceFileSafely replaces an existing target cleanly`() {
        val dir = File(ctx.filesDir, "ow-test-replace").apply { mkdirs() }
        val part = File(dir, "x.part"); part.writeText("new contents")
        val target = File(dir, "x"); target.writeText("old contents")
        assertTrue(WavesNet.replaceFileSafely(part, target))
        assertEquals("new contents", target.readText())
        assertFalse("part file must be gone", part.exists())
        assertFalse("no stale .bak must remain", File(dir, "x.bak").exists())
    }

    @Test
    fun `replaceFileSafely returns false and keeps the target when the part is missing`() {
        val dir = File(ctx.filesDir, "ow-test-replace2").apply { mkdirs() }
        val target = File(dir, "x"); target.writeText("keep me")
        assertFalse(WavesNet.replaceFileSafely(File(dir, "missing.part"), target))
        assertEquals("keep me", target.readText())
        assertFalse("no stray .bak must remain", File(dir, "x.bak").exists())
    }

    @Test
    fun `writeTextAtomically creates parents and leaves no tmp file`() {
        val target = File(ctx.filesDir, "ow-test-atomic/nested/deep/out.txt")
        WavesNet.writeTextAtomically(target, "atomic write")
        assertEquals("atomic write", target.readText())
        assertFalse("no .tmp sibling must remain", File(target.absolutePath + ".tmp").exists())
        // overwriting works too
        WavesNet.writeTextAtomically(target, "second write")
        assertEquals("second write", target.readText())
    }

    @Test
    fun `skipFully copes with short-skip streams and short EOF`() {
        val data = ByteArray(100) { it.toByte() }
        val stream = ShortSkipStream(data)
        assertEquals(100L, WavesNet.skipFully(stream, 100L))
        // asking for more than the stream holds returns what was actually skipped
        val stream2 = ShortSkipStream(ByteArray(30))
        assertEquals(30L, WavesNet.skipFully(stream2, 100L))
        val stream3 = ShortSkipStream(ByteArray(0))
        assertEquals(0L, WavesNet.skipFully(stream3, 50L))
    }

    // ---- PodcastStore.downloadEpisode ----

    @Test
    fun `podcast episode download saves the file and clears progress`() {
        val srv = startServer("/feed") { ex ->
            val body = ByteArray(50_000) { (it % 251).toByte() }
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        try {
            val ep = PodcastEpisode("ep-ok", "show", "Show", "Ep", "http://127.0.0.1:${srv.port()}/feed")
            val target = File(File(ctx.filesDir, "music/podcast_dl"), "ep-ok.audio")
            val part = File(File(ctx.filesDir, "music/podcast_dl"), "ep-ok.part")
            target.delete(); part.delete()
            var result: Result<File>? = null
            val done = CountDownLatch(1)
            runBlocking {
                launch(Dispatchers.Default) {
                    result = PodcastStore.downloadEpisode(ctx, ep)
                    done.countDown()
                }
                awaitDone(done)
            }
            val r = result!!
            assertTrue("download should succeed: ${r.exceptionOrNull()}", r.isSuccess)
            assertEquals(target.absolutePath, r.getOrNull()!!.absolutePath)
            assertTrue(target.exists())
            assertEquals(50_000L, target.length())
            assertFalse("part file must be cleaned up", part.exists())
            assertFalse("progress must be cleared", PodcastStore.downloadProgress.containsKey("ep-ok"))
        } finally {
            srv.stop(0)
        }
    }

    @Test
    fun `truncated podcast download fails and cleans up`() {
        val ss = startTruncatedServer(claimedBytes = 1000, actualBytes = 400)
        try {
            val ep = PodcastEpisode("ep-trunc", "show", "Show", "Ep", "http://127.0.0.1:${ss.localPort}/trunc")
            val part = File(File(ctx.filesDir, "music/podcast_dl"), "ep-trunc.part")
            part.delete()
            var result: Result<File>? = null
            val done = CountDownLatch(1)
            runBlocking {
                val job = launch(Dispatchers.Default) {
                    result = PodcastStore.downloadEpisode(ctx, ep)
                    done.countDown()
                }
                try {
                    awaitDone(done)
                } finally {
                    job.cancel()
                    pumpMainLooperWhile({ !job.isCompleted }, 5_000)
                }
            }
            val r = result!!
            assertTrue("truncated download must fail", r.isFailure)
            val msg = r.exceptionOrNull()?.message ?: ""
            assertTrue(
                "failure should mention truncation or a short stream (was: $msg)",
                msg.contains("truncated", ignoreCase = true) ||
                    msg.contains("stream", ignoreCase = true) ||
                    msg.contains("EOF", ignoreCase = true),
            )
            assertFalse("part file must be deleted", part.exists())
            assertFalse("progress must be cleared", PodcastStore.downloadProgress.containsKey("ep-trunc"))
        } finally {
            runCatching { ss.close() }
        }
    }

    @Test
    fun `cancelled podcast download cleans up part file and progress`() {
        val firstChunkSent = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        val srv = startServer("/slow") { ex ->
            ex.sendResponseHeaders(200, 64 * 1024) // 64 KiB promised...
            val os = ex.responseBody
            os.write(ByteArray(16 * 1024) { (it % 251).toByte() }) // ...first chunk only...
            os.flush()
            firstChunkSent.countDown()
            releaseServer.await() // ...then hold the connection open until the test says go
            runCatching { os.close() }
        }
        try {
            val ep = PodcastEpisode("ep-cancel", "show", "Show", "Ep", "http://127.0.0.1:${srv.port()}/slow")
            val dir = File(ctx.filesDir, "music/podcast_dl")
            val part = File(dir, "ep-cancel.part")
            val target = File(dir, "ep-cancel.audio")
            part.delete(); target.delete()
            var outcome = "not-run"
            runBlocking {
                val job = launch(Dispatchers.Default) {
                    outcome = try {
                        val r = PodcastStore.downloadEpisode(ctx, ep)
                        if (r.isSuccess) "success" else "failure:${r.exceptionOrNull()?.message ?: ""}"
                    } catch (ce: CancellationException) {
                        "cancelled"
                    }
                }
                try {
                    // downloadEpisode posts its first progress tick on Main BEFORE opening
                    // the connection, so the server only sees traffic once we pump the
                    // looper. Never block the test thread on a latch here — that starves
                    // Dispatchers.Main and deadlocks the whole download.
                    pumpMainLooperWhile({ firstChunkSent.count > 0 }, 10_000)
                    assertEquals("server should send the first chunk", 0L, firstChunkSent.count)
                    // pump the main looper until the spinner appears (progress is posted on Main)
                    pumpMainLooperWhile({ !PodcastStore.downloadProgress.containsKey("ep-cancel") })
                    assertTrue("download progress should have started", PodcastStore.downloadProgress.containsKey("ep-cancel"))
                    job.cancel()
                    // keep pumping until the job finishes (NonCancellable cleanup runs on Main)
                    pumpMainLooperWhile({ !job.isCompleted }, 10_000)
                    assertTrue("download job must complete after cancel", job.isCompleted)
                } finally {
                    // Even if an assertion fails above, keep pumping until the
                    // NonCancellable + Main cleanup completes so runBlocking can never hang.
                    releaseServer.countDown()
                    job.cancel()
                    pumpMainLooperWhile({ !job.isCompleted }, 10_000)
                }
            }
            // cleanup invariants must hold after cancellation
            assertFalse("part file must be deleted after cancel", part.exists())
            assertFalse("progress must be cleared after cancel", PodcastStore.downloadProgress.containsKey("ep-cancel"))
            assertEquals("cancellation must surface as 'cancelled' (was: $outcome)", "cancelled", outcome)
        } finally {
            releaseServer.countDown()
            srv.stop(0)
        }
    }

    // ---- AudiobookStore.downloadChapter ----

    @Test
    fun `audiobook chapter download saves the file and clears progress`() {
        val srv = startServer("/chap") { ex ->
            val body = ByteArray(20_000) { (it % 199).toByte() }
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        try {
            val ch = BookChapter(2, "Chapter Two", "http://127.0.0.1:${srv.port()}/chap")
            val key = "bookX_2"
            val target = File(File(ctx.filesDir, "music/book_dl"), "$key.mp3")
            val part = File(File(ctx.filesDir, "music/book_dl"), "$key.part")
            target.delete(); part.delete()
            var result: Result<File>? = null
            val done = CountDownLatch(1)
            runBlocking {
                launch(Dispatchers.Default) {
                    result = AudiobookStore.downloadChapter(ctx, "bookX", ch)
                    done.countDown()
                }
                awaitDone(done)
            }
            val r = result!!
            assertTrue("download should succeed: ${r.exceptionOrNull()}", r.isSuccess)
            assertEquals(target.absolutePath, r.getOrNull()!!.absolutePath)
            assertEquals(20_000L, target.length())
            assertFalse("part file must be cleaned up", part.exists())
            assertFalse("progress must be cleared", AudiobookStore.downloadProgress.containsKey(key))
        } finally {
            srv.stop(0)
        }
    }

    @Test
    fun `truncated audiobook chapter download fails and cleans up`() {
        val ss = startTruncatedServer(claimedBytes = 900, actualBytes = 300)
        try {
            val ch = BookChapter(1, "Chapter One", "http://127.0.0.1:${ss.localPort}/chaptrunc")
            val key = "bookY_1"
            val part = File(File(ctx.filesDir, "music/book_dl"), "$key.part")
            part.delete()
            var result: Result<File>? = null
            val done = CountDownLatch(1)
            runBlocking {
                val job = launch(Dispatchers.Default) {
                    result = AudiobookStore.downloadChapter(ctx, "bookY", ch)
                    done.countDown()
                }
                try {
                    awaitDone(done)
                } finally {
                    job.cancel()
                    pumpMainLooperWhile({ !job.isCompleted }, 5_000)
                }
            }
            val r = result!!
            assertTrue("truncated chapter download must fail", r.isFailure)
            assertFalse("part file must be deleted", part.exists())
            assertFalse("progress must be cleared", AudiobookStore.downloadProgress.containsKey(key))
        } finally {
            runCatching { ss.close() }
        }
    }

    @Test
    fun `cancelled audiobook chapter download cleans up part file and progress`() {
        val firstChunkSent = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        val srv = startServer("/slow-book") { ex ->
            ex.sendResponseHeaders(200, 64 * 1024) // 64 KiB promised...
            val os = ex.responseBody
            os.write(ByteArray(16 * 1024) { (it % 251).toByte() }) // ...first chunk only...
            os.flush()
            firstChunkSent.countDown()
            releaseServer.await() // ...then hold the connection open until the test says go
            runCatching { os.close() }
        }
        try {
            val ch = BookChapter(0, "Chapter One", "http://127.0.0.1:${srv.port()}/slow-book")
            val key = "bookC_0"
            val part = File(File(ctx.filesDir, "music/book_dl"), "$key.part")
            val target = File(File(ctx.filesDir, "music/book_dl"), "$key.mp3")
            part.delete(); target.delete()
            var outcome = "not-run"
            runBlocking {
                val job = launch(Dispatchers.Default) {
                    outcome = try {
                        val r = AudiobookStore.downloadChapter(ctx, "bookC", ch)
                        if (r.isSuccess) "success" else "failure:${r.exceptionOrNull()?.message ?: ""}"
                    } catch (ce: CancellationException) {
                        "cancelled"
                    }
                }
                try {
                    // Same Main-looper pump pattern as the podcast cancellation test: the
                    // first progress tick is posted on Main before the connection opens.
                    pumpMainLooperWhile({ firstChunkSent.count > 0 }, 10_000)
                    assertEquals("server should send the first chunk", 0L, firstChunkSent.count)
                    pumpMainLooperWhile({ !AudiobookStore.downloadProgress.containsKey(key) })
                    assertTrue("download progress should have started", AudiobookStore.downloadProgress.containsKey(key))
                    job.cancel()
                    pumpMainLooperWhile({ !job.isCompleted }, 10_000)
                    assertTrue("download job must complete after cancel", job.isCompleted)
                } finally {
                    // Even if an assertion fails above, keep pumping until the
                    // NonCancellable + Main cleanup completes so runBlocking can never hang.
                    releaseServer.countDown()
                    job.cancel()
                    pumpMainLooperWhile({ !job.isCompleted }, 10_000)
                }
            }
            assertFalse("part file must be deleted after cancel", part.exists())
            assertFalse("progress must be cleared after cancel", AudiobookStore.downloadProgress.containsKey(key))
            assertEquals("cancellation must surface as 'cancelled' (was: $outcome)", "cancelled", outcome)
        } finally {
            releaseServer.countDown()
            srv.stop(0)
        }
    }

    // ---- duration & HTML parsing ----

    @Test
    fun `parseDurationMs handles seconds clock and hms formats`() {
        val parsers = listOf<Pair<String, (String) -> Long>>(
            "podcast" to PodcastStore::parseDurationMs,
            "audiobook" to AudiobookStore::parseDurationMs,
        )
        for ((label, parse) in parsers) {
            assertEquals("$label: plain seconds", 90_000L, parse("90"))
            assertEquals("$label: m:ss", 90_000L, parse("1:30"))
            assertEquals("$label: h:mm:ss", 3_723_000L, parse("1:02:03"))
            assertEquals("$label: empty", 0L, parse(""))
            assertEquals("$label: garbage", 0L, parse("not a duration"))
            assertEquals("$label: whitespace", 60_000L, parse("  60  "))
        }
    }

    @Test
    fun `stripHtml removes tags decodes entities and collapses whitespace`() {
        val strippers = listOf(PodcastStore::stripHtml, AudiobookStore::stripHtml)
        for (strip in strippers) {
            assertEquals("clean text", strip("<p>  clean   text </p>"))
            assertEquals("a & b", strip("a &amp; b"))
            assertEquals("say \"hi\"", strip("say &quot;hi&quot;"))
            assertEquals("it's", strip("it&#39;s"))
            assertEquals("a b", strip("a&nbsp;&nbsp;&nbsp;b"))
            assertEquals("deeply nested", strip("<div><span><b>deeply</b>   <i>nested</i></span></div>"))
        }
    }

    // ---- Lyrics.parse ----

    @Test
    fun `Lyrics parse reads timed LRC lines with correct times`() {
        val lrc = """
            [00:01.00]First line
            [00:04.50]Second line
            [ar:Test Artist]
            [ti:Test Title]
        """.trimIndent()
        val lyrics = Lyrics.parse(lrc, "test")
        assertTrue("timed LRC should parse", lyrics != null)
        assertTrue("should be synced", lyrics!!.synced)
        assertEquals(2, lyrics.lines.size)
        assertEquals("First line", lyrics.lines[0].text)
        assertEquals(1000L, lyrics.lines[0].timeMs)
        assertEquals("Second line", lyrics.lines[1].text)
        assertEquals(4500L, lyrics.lines[1].timeMs)
    }

    @Test
    fun `Lyrics parse applies offset tag`() {
        val lrc = """
            [offset:500]
            [00:02.00]Shifted line
            [00:05.00]Another line
        """.trimIndent()
        val lyrics = Lyrics.parse(lrc, "test")
        assertTrue(lyrics != null && lyrics.synced)
        assertEquals(1500L, lyrics!!.lines[0].timeMs) // 2000 - 500
        assertEquals(4500L, lyrics.lines[1].timeMs) // 5000 - 500
    }

    @Test
    fun `Lyrics parse keeps enhanced LRC word marks`() {
        // two timed lines so the result is recognised as synced LRC
        val lrc = """
            [00:01.00]<00:01.00>Hello <00:01.50>world
            [00:03.00]<00:03.00>Goodbye now
        """.trimIndent()
        val lyrics = Lyrics.parse(lrc, "test")
        assertTrue("enhanced LRC should parse", lyrics != null)
        assertTrue(lyrics!!.synced)
        val line = lyrics.lines.first { it.timeMs == 1000L }
        assertEquals("Hello world", line.text)
        assertTrue("word marks expected, got: ${line.marks}", line.marks.size >= 2)
        assertEquals(0 to 1000L, line.marks[0]) // "Hello" starts at char 0 at 1 s
        assertEquals(6 to 1500L, line.marks[1]) // "world" starts at char 6 at 1.5 s
    }

    @Test
    fun `Lyrics parse returns plain text with time minus one`() {
        val lyrics = Lyrics.parse("just some\nplain words", "test")
        assertTrue(lyrics != null)
        assertFalse(lyrics!!.synced)
        assertEquals(2, lyrics.lines.size)
        assertEquals(-1L, lyrics.lines[0].timeMs)
        assertEquals("just some", lyrics.lines[0].text)
    }

    @Test
    fun `Lyrics parse returns null for blank input`() {
        assertTrue(Lyrics.parse("", "test") == null)
        assertTrue(Lyrics.parse("   \n  \n\t", "test") == null)
    }

    // ---- StemProcessor ----

    @Test
    fun `StemProcessor rejects bad formats and accepts 8-channel input`() {
        val proc = StemProcessor()
        // sampleRate = 0 -> NOT_SET
        assertSame(AudioProcessor.AudioFormat.NOT_SET, proc.configure(AudioProcessor.AudioFormat(0, 8, C.ENCODING_PCM_16BIT)))
        // wrong channel count (stereo, not the 8-channel stem file) -> NOT_SET
        assertSame(AudioProcessor.AudioFormat.NOT_SET, proc.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)))
        // the real thing: 44.1 kHz 8-channel 16-bit -> mixed stereo output format
        val out = proc.configure(AudioProcessor.AudioFormat(44100, 8, C.ENCODING_PCM_16BIT))
        assertTrue("valid format must be accepted", out !== AudioProcessor.AudioFormat.NOT_SET)
        assertEquals(44100, out.sampleRate)
        assertEquals(2, out.channelCount)
    }

    @Test
    fun `StemProcessor mixes 8 channels down to stereo honouring live gains`() {
        val oldLive = Stems.live
        try {
            // mute the vocals stem completely; leave the rest at full
            Stems.live = floatArrayOf(0f, 1f, 1f, 1f)
            val proc = StemProcessor()
            proc.configure(AudioProcessor.AudioFormat(44100, 8, C.ENCODING_PCM_16BIT))
            proc.flush()
            // one second of 8-channel audio: strong 1 kHz signal in the vocals pair only, silence elsewhere
            val frames = 44100
            val inputBuf = makeStemInput(frames, vocalOnly = true)
            proc.queueInput(inputBuf)
            val out = proc.getOutput()
            assertTrue("stereo output expected", out.remaining() == frames * 4)
            val shorts = out.asShortBuffer()
            // skip the first 0.2 s so the gain glide (40 ms at 44.1 kHz) has fully settled
            repeat((frames / 5) * 2) { shorts.get() }
            var peak = 0
            var count = 0
            while (shorts.hasRemaining()) {
                val v = shorts.get().toInt()
                if (abs(v) > peak) peak = abs(v)
                count++
            }
            assertTrue("muted vocals must silence the output after the glide (peak=$peak over $count samples)", peak <= 2)
        } finally {
            Stems.live = oldLive
        }
    }

    @Test
    fun `StemProcessor passes audio through at unity gain`() {
        val oldLive = Stems.live
        try {
            Stems.live = floatArrayOf(1f, 1f, 1f, 1f)
            val proc = StemProcessor()
            proc.configure(AudioProcessor.AudioFormat(44100, 8, C.ENCODING_PCM_16BIT))
            proc.flush()
            val frames = 4410
            proc.queueInput(makeStemInput(frames, vocalOnly = true))
            val out = proc.getOutput()
            assertEquals(frames * 4, out.remaining())
            val shorts = out.asShortBuffer()
            var nonZero = 0
            while (shorts.hasRemaining()) {
                if (shorts.get().toInt() != 0) nonZero++
            }
            assertTrue("unity gain must pass the vocals through", nonZero > frames)
        } finally {
            Stems.live = oldLive
        }
    }

    @Test
    fun `StemProcessor reset is clean and it reconfigures`() {
        val oldLive = Stems.live
        try {
            Stems.live = floatArrayOf(0f, 1f, 1f, 1f)
            val proc = StemProcessor()
            proc.configure(AudioProcessor.AudioFormat(44100, 8, C.ENCODING_PCM_16BIT))
            proc.flush()
            proc.queueInput(makeStemInput(2048, vocalOnly = true))
            proc.getOutput()
            proc.reset() // gains glide back to 1
            // after a reset the processor accepts a fresh format and still processes audio
            val out = proc.configure(AudioProcessor.AudioFormat(48000, 8, C.ENCODING_PCM_16BIT))
            assertTrue(out !== AudioProcessor.AudioFormat.NOT_SET)
            assertEquals(48000, out.sampleRate)
            assertEquals(2, out.channelCount)
            proc.flush()
            Stems.live = floatArrayOf(1f, 1f, 1f, 1f)
            proc.queueInput(makeStemInput(2048, vocalOnly = true))
            val produced = proc.getOutput()
            assertTrue("reset processor must still produce output", produced.remaining() > 0)
        } finally {
            Stems.live = oldLive
        }
    }

    /** [frames] of 8-channel audio with the signal in the vocals pair only. */
    private fun makeStemInput(frames: Int, vocalOnly: Boolean): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * 16).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val t = i.toDouble() / 44100.0
            val vocal = (0.7 * 32767.0 * sin(2.0 * PI * 800.0 * t)).toInt().toShort()
            for (s in 0 until 4) {
                val v = if (s == 0 && vocalOnly) vocal else 0
                buf.putShort(v)
                buf.putShort(v)
            }
        }
        buf.flip()
        return buf
    }

    // ---- Stems.export guards ----

    @Test
    fun `Stems export rejects a missing stem file`() {
        val song = Song(9001L, "Ghost", "Nobody", "Nowhere", 1L, "ra", 1000L, 1, 1, 2024, 0L, "/ghost")
        assertTrue("no stem file for this song yet", !Stems.wav(ctx, 9001L).exists())
        try {
            runBlocking { Stems.export(ctx, song, each = false) }
            throw AssertionError("expected IllegalStateException when the song has not been split")
        } catch (e: IllegalStateException) {
            assertTrue("message was: ${e.message}", e.message!!.contains("split the song first"))
        }
    }

    @Test
    fun `Stems export rejects a stem file of 44 bytes or less`() {
        val stemFile = Stems.wav(ctx, 9002L)
        stemFile.parentFile?.mkdirs()
        stemFile.writeText("") // 0 bytes: header-only file cannot be right
        val song = Song(9002L, "Empty", "Nobody", "Nowhere", 1L, "ra", 1000L, 1, 1, 2024, 0L, "/empty")
        try {
            runBlocking { Stems.export(ctx, song, each = false) }
            throw AssertionError("expected IllegalStateException for an empty stem file")
        } catch (e: IllegalStateException) {
            assertTrue("message was: ${e.message}", e.message!!.contains("empty or damaged"))
        } finally {
            stemFile.delete()
        }
    }

    // ---- Announcer.warmBroadcastVoice ----

    @Test
    fun `warmBroadcastVoice keeps its output finite on real audio`() {
        val rate = 44100
        val samples = FloatArray(rate) { i ->
            val t = i.toDouble() / rate
            (0.8 * sin(2.0 * PI * 440.0 * t) + 0.1 * sin(2.0 * PI * 7311.0 * t)).toFloat()
        }
        val out = Announcer.warmBroadcastVoice(samples, rate)
        assertEquals(samples.size, out.size)
        for (v in out) assertTrue("every sample must be finite", v.isFinite())
    }

    @Test
    fun `warmBroadcastVoice passes arrays under 64 samples straight through`() {
        val tiny = floatArrayOf(0.1f, -0.2f, 0.3f)
        val out = Announcer.warmBroadcastVoice(tiny, 44100)
        assertTrue("tiny arrays must be returned unchanged", out === tiny || out.contentEquals(tiny))
    }
}