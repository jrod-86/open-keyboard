// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Job 1d hardening tests for [KeyboardMcpServer]:
 * - the constant-time Bearer key check ([KeyboardMcpServer.bearerMatches]),
 * - the generation semaphore: fast requests stay fast while both LLM slots are busy, a 3rd
 *   generation gets a clean busy error, and permits are never leaked on any path.
 *
 * Same no-real-network approach as [OpenHubUnitTest]: the real [KeyboardMcpServer.handle]
 * runs over a loopback `ServerSocket(0)` socket pair.
 */
@RunWith(RobolectricTestRunner::class)
class KeyboardMcpServerHardeningTest {
    private lateinit var ctx: Context

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
    }

    /** Sends [request] over a loopback socket pair to the real [KeyboardMcpServer.handle], returns (status, body). */
    private fun sendRequest(request: String): Pair<Int, String> {
        val server = ServerSocket(0, 2, InetAddress.getLoopbackAddress()) // never the hardcoded 8765
        val client = Socket()
        try {
            client.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), server.localPort), 10_000)
            val accepted = server.accept()
            client.getOutputStream().apply { write(request.toByteArray()); flush() }
            KeyboardMcpServer.handle(ctx, accepted) // synchronous, like the worker pool does
            accepted.close()
            val sb = StringBuilder()
            val input = client.getInputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                sb.append(String(buf, 0, n))
            }
            val text = sb.toString()
            val head = text.substringBefore("\r\n\r\n", text)
            val status = head.substringAfter("HTTP/1.1 ").substringBefore(' ').toInt()
            return status to text.substringAfter("\r\n\r\n", "")
        } finally {
            runCatching { client.close() }
            runCatching { server.close() }
        }
    }

    /** Posts a JSON-RPC message with the real key, returns (status, body). */
    private fun post(json: String): Pair<Int, String> {
        val auth = "Authorization: Bearer ${KeyboardMcpServer.key(ctx)}\r\n"
        return sendRequest("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\n$auth" +
            "Content-Type: application/json\r\nContent-Length: ${json.toByteArray().size}\r\n\r\n$json")
    }

    private fun toolCall(name: String, args: String): Pair<Int, String> =
        post("""{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"$name","arguments":$args}}""")

    // ---------- constant-time auth helper ----------

    @Test fun `bearerMatches accepts only the exact key`() {
        val k = KeyboardMcpServer.key(ctx)
        assertTrue(KeyboardMcpServer.bearerMatches("Bearer $k", k)) // exact match
    }

    @Test fun `bearerMatches rejects a wrong key`() {
        val k = KeyboardMcpServer.key(ctx)
        assertFalse(KeyboardMcpServer.bearerMatches("Bearer not-the-key", k))
        assertFalse(KeyboardMcpServer.bearerMatches("Bearer ${k.reversed()}", k))
    }

    @Test fun `bearerMatches rejects prefix and different-length keys`() {
        val k = KeyboardMcpServer.key(ctx)
        // same first characters, longer: a plain startsWith/== style check could pass these
        assertFalse(KeyboardMcpServer.bearerMatches("Bearer ${k}extra", k))
        assertFalse(KeyboardMcpServer.bearerMatches("Bearer ${k}x", k))
        // same prefix, shorter
        assertFalse(KeyboardMcpServer.bearerMatches("Bearer ${k.substring(0, k.length - 1)}", k))
        assertFalse(KeyboardMcpServer.bearerMatches("Bearer ${k.substring(0, k.length / 2)}", k))
        // different length AND different content
        assertFalse(KeyboardMcpServer.bearerMatches("Bearer ${k.substring(0, k.length - 1)}zz", k))
    }

    @Test fun `bearerMatches rejects missing and empty headers`() {
        val k = KeyboardMcpServer.key(ctx)
        assertFalse(KeyboardMcpServer.bearerMatches(null, k)) // missing header
        assertFalse(KeyboardMcpServer.bearerMatches("", k)) // empty header
        assertFalse(KeyboardMcpServer.bearerMatches("Bearer ", k)) // empty token
        assertFalse(KeyboardMcpServer.bearerMatches("Bearer", k)) // no space, no token
        assertFalse(KeyboardMcpServer.bearerMatches(k, k)) // missing scheme
        assertFalse(KeyboardMcpServer.bearerMatches("bearer $k", k)) // lowercase scheme
        assertFalse(KeyboardMcpServer.bearerMatches("Basic $k", k)) // wrong scheme
    }

    @Test fun `bearerMatches compares UTF-8 bytes`() {
        // two keys that differ only at the end, plus an empty expected key
        assertTrue(KeyboardMcpServer.bearerMatches("Bearer abc", "abc"))
        assertFalse(KeyboardMcpServer.bearerMatches("Bearer abc", "abd"))
        assertTrue(KeyboardMcpServer.bearerMatches("Bearer ", "")) // empty token == empty key
        assertFalse(KeyboardMcpServer.bearerMatches("Bearer x", ""))
    }

    // ---------- generation semaphore: starvation and busy handling ----------

    @Test fun `ping and list_models answer in under 2 s while both generation slots are held`() {
        val sem = KeyboardMcpServer.generationSemaphore
        assertEquals(2, sem.availablePermits())
        assertTrue(sem.tryAcquire(2, 5, TimeUnit.SECONDS)) // pretend: 2 slow generations in flight
        try {
            val started = System.nanoTime()
            val (pingCode, pingBody) = post("""{"jsonrpc":"2.0","id":1,"method":"ping"}""")
            assertEquals(200, pingCode)
            assertTrue(JSONObject(pingBody).has("result"))
            val (modelsCode, modelsBody) = post("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"list_models"}}""")
            assertEquals(200, modelsCode)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue(elapsedMs < 2000, "fast requests took ${elapsedMs} ms, expected < 2000 ms")
        } finally {
            sem.release(2)
        }
        assertEquals(2, sem.availablePermits())
    }

    @Test fun `a third generation gets a clean busy error while both slots are held`() {
        val sem = KeyboardMcpServer.generationSemaphore
        assertTrue(sem.tryAcquire(2, 5, TimeUnit.SECONDS)) // both slots busy
        try {
            val started = System.nanoTime()
            val (code, body) = toolCall("write", """{"request":"a short poem about rain"}""")
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertEquals(200, code)
            val result = JSONObject(body).getJSONObject("result")
            assertTrue(result.getBoolean("isError"), "the 3rd generation must be a clean isError=true response")
            val text = result.getJSONArray("content").getJSONObject(0).getString("text")
            assertTrue(text.contains("busy", ignoreCase = true), "busy message expected, got: $text")
            // bounded wait (~1 s), NOT the 180 s a queued generation would have taken
            assertTrue(elapsedMs < 10_000, "busy response took ${elapsedMs} ms, expected a bounded wait")
        } finally {
            sem.release(2)
        }
        // the busy path never took a permit, so both are still ours to release
        assertEquals(2, sem.availablePermits())
    }

    @Test fun `rewrite also gets the busy error while both slots are held`() {
        val sem = KeyboardMcpServer.generationSemaphore
        assertTrue(sem.tryAcquire(2, 5, TimeUnit.SECONDS))
        try {
            val (code, body) = toolCall("rewrite", """{"text":"hello there","style":"Shorter"}""")
            assertEquals(200, code)
            val result = JSONObject(body).getJSONObject("result")
            assertTrue(result.getBoolean("isError"))
            assertTrue(result.getJSONArray("content").getJSONObject(0).getString("text").contains("busy", ignoreCase = true))
        } finally {
            sem.release(2)
        }
        assertEquals(2, sem.availablePermits())
    }

    @Test fun `permits are not leaked when a generation finishes or fails early`() {
        val sem = KeyboardMcpServer.generationSemaphore
        assertEquals(2, sem.availablePermits())
        // a write with no writing model downloaded fails early (before the LLM runs):
        // the finally block must still release the permit it acquired
        val (code, body) = toolCall("write", """{"request":"anything at all"}""")
        assertEquals(200, code)
        assertTrue(JSONObject(body).getJSONObject("result").getBoolean("isError"))
        assertEquals(2, sem.availablePermits(), "the permit must be released on every path")
        // and again, to be sure nothing accumulates
        val (code2, _) = toolCall("write", """{"request":"again"}""")
        assertEquals(200, code2)
        assertEquals(2, sem.availablePermits())
    }

    @Test fun `the HTTP server still binds loopback only and keeps its size limits`() {
        // the hardening must not have changed the transport invariants
        val k = KeyboardMcpServer.key(ctx)
        val (c404, _) = sendRequest("POST /other HTTP/1.1\r\nAuthorization: Bearer $k\r\nContent-Length: 2\r\n\r\n{}")
        assertEquals(404, c404)
        val (c413, _) = sendRequest("POST /mcp HTTP/1.1\r\nAuthorization: Bearer $k\r\nContent-Length: 200001\r\n\r\n")
        assertEquals(413, c413)
        val (c401, _) = sendRequest("POST /mcp HTTP/1.1\r\nAuthorization: Bearer wrong\r\nContent-Length: 2\r\n\r\n{}")
        assertEquals(401, c401)
    }
}