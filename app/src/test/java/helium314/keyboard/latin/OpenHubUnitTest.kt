// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import android.content.pm.ProviderInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileNotFoundException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Safety-net unit tests for Open Hub: [McpServers], [PluginStore], [ModelManager], [KeyboardMcpServer]
 * and [ModelProvider]. Written before the security hardening of Jobs 1c-1e, to pin down the current
 * behaviour so refactoring can't quietly change it.
 *
 * No real network anywhere: the HTTP server is tested by calling the real
 * [KeyboardMcpServer.handle] over a loopback `ServerSocket(0)` socket pair (never the hardcoded port).
 */
@RunWith(RobolectricTestRunner::class)
class OpenHubUnitTest {
    private lateinit var ctx: Context

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
    }

    // ---------- McpServers.commandName ----------

    @Test fun `commandName lowercases and strips everything non-alphanumeric`() {
        assertEquals("getweatherv2", McpServers.commandName("Get_Weather-v2!"))
        assertEquals("write", McpServers.commandName("Write"))
        assertEquals("listmodels", McpServers.commandName("list_models"))
        assertEquals("abc123", McpServers.commandName("ABC123"))
        assertEquals("a1b2", McpServers.commandName("a-1/b 2!"))
    }

    @Test fun `commandName handles empty and symbol-only names`() {
        assertEquals("", McpServers.commandName(""))
        assertEquals("", McpServers.commandName("___-!"))
        // letters outside a-z (e.g. Khmer or accented) are stripped
        assertEquals("crire", McpServers.commandName("Écrire"))
    }

    // ---------- McpServers.arguments ----------

    private fun testTool(schema: JSONObject?) =
        McpServers.Tool(McpServers.Server("test", "http://localhost/mcp", "k"), "test", "a test tool", schema)

    private fun schema(vararg props: Pair<String, String>, required: List<String> = emptyList()): JSONObject {
        val o = JSONObject().put("type", "object")
        val p = JSONObject()
        props.forEach { (name, type) -> p.put(name, JSONObject().put("type", type)) }
        o.put("properties", p)
        if (required.isNotEmpty()) o.put("required", JSONArray(required))
        return o
    }

    @Test fun `arguments parses a single key equals value param`() {
        val tool = testTool(schema("city" to "string", required = listOf("city")))
        val args = McpServers.arguments(tool, "city=Sydney")
        assertEquals("Sydney", args.getString("city"))
        assertEquals(1, args.length())
    }

    @Test fun `arguments keeps quoted values with spaces intact`() {
        val tool = testTool(schema("city" to "string"))
        val args = McpServers.arguments(tool, "city=\"Sydney Opera House\"")
        assertEquals("Sydney Opera House", args.getString("city"))
    }

    @Test fun `arguments converts number integer and boolean params`() {
        val tool = testTool(schema("count" to "integer", "ratio" to "number", "flag" to "boolean"))
        val args = McpServers.arguments(tool, "count=5 ratio=1.5 flag=yes")
        assertEquals(5L, args.getLong("count"))
        assertEquals(1.5, args.getDouble("ratio"), 1e-9)
        assertTrue(args.getBoolean("flag"))
        // "TRUE" counts as true too (case-insensitive), anything else is false
        assertTrue(McpServers.arguments(tool, "flag=TRUE").getBoolean("flag"))
        assertFalse(McpServers.arguments(tool, "flag=no").getBoolean("flag"))
    }

    @Test fun `arguments drops params whose value does not fit their type`() {
        val tool = testTool(schema("count" to "integer"))
        // pairs are all known, so no fallback happens; the bad number is just dropped
        assertEquals(0, McpServers.arguments(tool, "count=abc").length())
        assertEquals(0, McpServers.arguments(tool, "count=5.5").length()) // integer, not a whole number
    }

    @Test fun `arguments parses several params at once`() {
        val tool = testTool(schema("city" to "string", "count" to "integer", "flag" to "boolean"))
        val args = McpServers.arguments(tool, "city=Perth count=3 flag=yes extra=ignored")
        // "extra" is not in the schema, so the whole input falls back to the single-text-field path
        assertEquals("city=Perth count=3 flag=yes extra=ignored", args.getString("city"))
        val args2 = McpServers.arguments(tool, "city=Perth count=3 flag=yes")
        assertEquals("Perth", args2.getString("city"))
        assertEquals(3L, args2.getLong("count"))
        assertTrue(args2.getBoolean("flag"))
    }

    @Test fun `arguments with empty typed text returns empty args`() {
        val tool = testTool(schema("city" to "string", required = listOf("city")))
        assertEquals(0, McpServers.arguments(tool, "").length())
        assertEquals(0, McpServers.arguments(tool, "   ").length())
    }

    @Test fun `arguments puts free text into the single required string field`() {
        val tool = testTool(schema("query" to "string", required = listOf("query")))
        val args = McpServers.arguments(tool, "how do I boil an egg")
        assertEquals("how do I boil an egg", args.getString("query"))
    }

    @Test fun `arguments splits two required text fields into first word and the rest`() {
        val tool = testTool(schema("repo" to "string", "question" to "string", required = listOf("repo", "question")))
        val args = McpServers.arguments(tool, "owner/repo how does it work")
        assertEquals("owner/repo", args.getString("repo"))
        assertEquals("how does it work", args.getString("question"))
    }

    @Test fun `arguments puts a JSON object body into the first text field as-is`() {
        // current contract: arguments() only understands key=value pairs, so a JSON body is taken verbatim
        val tool = testTool(schema("city" to "string", required = listOf("city")))
        val args = McpServers.arguments(tool, """{"city":"Sydney"}""")
        assertEquals("""{"city":"Sydney"}""", args.getString("city"))
    }

    @Test fun `arguments without a schema or with unknown params returns empty args`() {
        assertEquals(0, McpServers.arguments(testTool(null), "city=Sydney").length())
        assertEquals(0, McpServers.arguments(testTool(null), "hello there").length())
        // known schema, but the typed param is unknown -> falls back, and the tool has no text field at all
        val tool = testTool(schema("count" to "integer", required = listOf("count")))
        assertEquals(0, McpServers.arguments(tool, "city=Sydney").length())
    }

    // ---------- PluginStore.parse ----------

    @Test fun `parse reads every field of a full entry`() {
        val json = """{"plugins":[{"package":"com.example.a","name":"App A","emoji":"🧩","description":"Does things",""" +
            """"author":"Jane","source":"https://example.com/src","download":"https://example.com/a.apk",""" +
            """"fdroid":"com.example.a","offline":true,"size":"12 MB","uses_models":"voice"}]}"""
        val items = PluginStore.parse(json)
        assertEquals(1, items.size)
        val item = items[0]
        assertEquals("com.example.a", item.packageName)
        assertEquals("App A", item.name)
        assertEquals("🧩", item.emoji)
        assertEquals("Does things", item.description)
        assertEquals("Jane", item.author)
        assertEquals("https://example.com/src", item.source)
        assertEquals("https://example.com/a.apk", item.download)
        assertEquals("com.example.a", item.fdroid)
        assertTrue(item.offline)
        assertEquals("12 MB", item.size)
        assertEquals("voice", item.usesModels)
    }

    @Test fun `parse defaults missing optional fields`() {
        val items = PluginStore.parse("""{"plugins":[{"package":"com.b","name":"B"}]}""")
        assertEquals(1, items.size)
        val item = items[0]
        assertEquals("com.b", item.packageName)
        assertEquals("B", item.name)
        assertEquals("🧩", item.emoji) // default emoji
        assertEquals("", item.description)
        assertEquals("", item.author)
        assertEquals(null, item.source)
        assertEquals(null, item.download)
        assertEquals(null, item.fdroid)
        assertFalse(item.offline)
        assertEquals(null, item.size)
        assertEquals(null, item.usesModels)
    }

    @Test fun `parse turns blank optional fields into null`() {
        val items = PluginStore.parse("""{"plugins":[{"package":"c","name":"C","source":"   ","size":""}]}""")
        assertEquals(null, items[0].source)
        assertEquals(null, items[0].size)
    }

    @Test fun `parse fails on an entry missing a required field`() {
        // current contract before Job 1c hardens it: a missing "package" or "name" throws
        assertFailsWith<JSONException> { PluginStore.parse("""{"plugins":[{"name":"No package"}]}""") }
        assertFailsWith<JSONException> { PluginStore.parse("""{"plugins":[{"package":"x.y"}]}""") }
        assertFailsWith<JSONException> { PluginStore.parse("""{"nonsense":true}""") } // no "plugins" key at all
    }

    @Test fun `parse returns an empty list for an empty array`() {
        assertEquals(emptyList(), PluginStore.parse("""{"plugins":[]}"""))
    }

    @Test fun `parse keeps several entries in order`() {
        val items = PluginStore.parse(
            """{"plugins":[{"package":"one","name":"One"},{"package":"two","name":"Two"}]}""")
        assertEquals(listOf("one", "two"), items.map { it.packageName })
    }

    // ---------- ModelManager.Entry.id ----------

    @Test fun `entry id is the part of the path under files with slashes replaced`() {
        val f = File("/data/user/0/io.github.jrod86.openkeyboard/files/voice-models/model.bin")
        val id = ModelManager.Entry("Voice typing", "Voice typing", f, 10).id
        // the documented rule, applied to the path the JVM's File actually keeps
        assertEquals(f.path.substringAfter("/files/").replace('/', '_'), id)
        // on Android (forward-slash paths) the id is exactly the part under /files/:
        if (f.path.startsWith("/")) assertEquals("voice-models_model.bin", id)
    }

    @Test fun `entry id joins nested folders with underscores`() {
        val f = File("/data/user/0/io.github.jrod86.openkeyboard/files/tts-models/kokoro-v1/voice.bin")
        val id = ModelManager.Entry("Kokoro voices", "TTS", f, 10).id
        assertEquals(f.path.substringAfter("/files/").replace('/', '_'), id)
        if (f.path.startsWith("/")) assertEquals("tts-models_kokoro-v1_voice.bin", id)
    }

    @Test fun `entry id is stable for the same file`() {
        val f = File("/data/user/0/io.github.jrod86.openkeyboard/files/ocr/ocr.bin")
        val a = ModelManager.Entry("Scan text", "Scan text", f, 1).id
        val b = ModelManager.Entry("Scan text", "Scan text", f, 1).id
        val c = ModelManager.Entry("Something else", "other apps", File(f.path), 2).id
        assertEquals(a, b)
        assertEquals(a, c) // name and usedBy don't matter, only the path
    }

    @Test fun `entry id without a files folder keeps the whole path`() {
        val f = File("leftover-model.bin")
        assertEquals(f.path, ModelManager.Entry("n", "u", f, 1).id)
    }

    // ---------- KeyboardMcpServer: HTTP, auth and limits ----------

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

    private fun key() = KeyboardMcpServer.key(ctx)

    @Test fun `POST mcp without authorization returns 401`() {
        val body = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""
        val (code, _) = sendRequest("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body")
        assertEquals(401, code)
    }

    @Test fun `POST mcp with a wrong key returns 401`() {
        val body = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""
        val (code, resp) = sendRequest("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer not-the-key\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body")
        assertEquals(401, code)
        assertTrue(resp.contains("error"))
    }

    @Test fun `wrong path with a valid key returns 404`() {
        val (code, _) = sendRequest("POST /other HTTP/1.1\r\nAuthorization: Bearer ${key()}\r\nContent-Length: 2\r\n\r\n{}")
        assertEquals(404, code)
    }

    @Test fun `GET mcp with a valid key returns 405`() {
        val (code, _) = sendRequest("GET /mcp HTTP/1.1\r\nAuthorization: Bearer ${key()}\r\n\r\n")
        assertEquals(405, code)
    }

    @Test fun `POST mcp without Content-Length returns 411`() {
        val (code, _) = sendRequest("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer ${key()}\r\n\r\n")
        assertEquals(411, code)
    }

    @Test fun `POST mcp bigger than 200000 bytes returns 413`() {
        val (code, _) = sendRequest("POST /mcp HTTP/1.1\r\nAuthorization: Bearer ${key()}\r\nContent-Length: 200001\r\n\r\n")
        assertEquals(413, code)
    }

    @Test fun `exactly 200000 bytes passes the size check`() {
        val body = "x".repeat(200_000) // not valid JSON, so it must fail parsing (400), not the size limit (413)
        val (code, _) = sendRequest("POST /mcp HTTP/1.1\r\nAuthorization: Bearer ${key()}\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body")
        assertEquals(400, code)
    }

    @Test fun `ping with a valid key returns 200 and a JSON-RPC result`() {
        val body = """{"jsonrpc":"2.0","id":7,"method":"ping"}"""
        val (code, resp) = sendRequest("POST /mcp HTTP/1.1\r\nAuthorization: Bearer ${key()}\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body")
        assertEquals(200, code)
        val answer = JSONObject(resp)
        assertEquals("2.0", answer.getString("jsonrpc"))
        assertEquals(7, answer.getInt("id"))
        assertTrue(answer.has("result"))
        assertFalse(answer.has("error"))
    }

    @Test fun `initialize with a valid key returns 200 and server info`() {
        val body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}"""
        val (code, resp) = sendRequest("POST /mcp HTTP/1.1\r\nAuthorization: Bearer ${key()}\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body")
        assertEquals(200, code)
        val result = JSONObject(resp).getJSONObject("result")
        assertEquals("open-keyboard", result.getJSONObject("serverInfo").getString("name"))
        assertEquals("2025-06-18", result.getString("protocolVersion"))
    }

    @Test fun `unknown method returns 200 with a JSON-RPC error`() {
        val body = """{"jsonrpc":"2.0","id":3,"method":"bogus"}"""
        val (code, resp) = sendRequest("POST /mcp HTTP/1.1\r\nAuthorization: Bearer ${key()}\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body")
        assertEquals(200, code)
        assertEquals(-32601, JSONObject(resp).getJSONObject("error").getInt("code"))
    }

    @Test fun `a notification without an id returns 202`() {
        val body = """{"jsonrpc":"2.0","method":"notifications/initialized"}"""
        val (code, _) = sendRequest("POST /mcp HTTP/1.1\r\nAuthorization: Bearer ${key()}\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body")
        assertEquals(202, code)
    }

    @Test fun `DELETE mcp with a valid key returns 200`() {
        val (code, _) = sendRequest("DELETE /mcp HTTP/1.1\r\nAuthorization: Bearer ${key()}\r\n\r\n")
        assertEquals(200, code)
    }

    // ---------- ModelProvider security ----------

    private fun provider(): ModelProvider = ModelProvider().also {
        it.attachInfo(ctx, ProviderInfo().apply { authority = "io.github.jrod86.openkeyboard.testmodels" })
    }

    /** Creates a real downloaded model folder so ModelManager.list() has something to share. */
    private fun makeVoiceModel(): ModelManager.Entry {
        val dir = File(ctx.filesDir, "voice-models")
        dir.mkdirs()
        File(dir, "m.bin").writeText("fake model data")
        return ModelManager.list(ctx).first { it.name == "Voice typing" }
    }

    @Test fun `openFile refuses anything but read mode`() {
        val entry = makeVoiceModel()
        val uri = Uri.parse("content://io.github.jrod86.openkeyboard.testmodels/${entry.id}/m.bin")
        val p = provider()
        assertFailsWith<SecurityException> { p.openFile(uri, "rw") }
        assertFailsWith<SecurityException> { p.openFile(uri, "w") }
    }

    @Test fun `openFile refuses path traversal`() {
        val entry = makeVoiceModel()
        val p = provider()
        // "../.." climbs out of the model's own folder, so the canonical file check must reject it
        val uri = Uri.parse("content://io.github.jrod86.openkeyboard.testmodels/${entry.id}/../../secret.txt")
        assertFailsWith<FileNotFoundException> { p.openFile(uri, "r") }
    }

    @Test fun `openFile refuses an unknown model id`() {
        val p = provider()
        assertFailsWith<FileNotFoundException> {
            p.openFile(Uri.parse("content://io.github.jrod86.openkeyboard.testmodels/no_such_model/m.bin"), "r")
        }
    }

    @Test fun `openFile reads a model file for a switched-on plugin app`() {
        val entry = makeVoiceModel()
        val uri = Uri.parse("content://io.github.jrod86.openkeyboard.testmodels/${entry.id}/m.bin")
        val pfd = provider().openFile(uri, "r") // the test process is "O-Board" itself, always allowed
        assertNotNull(pfd)
        pfd.close()
    }
}