// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Open Search (test 455): BrightKB Live Module Tracker + optional LAN/Local BrightKB Bridge.
 *
 * - Reads https://brightkb.com/files/versions.json (public catalog) so Jarrod can see every BrightKB
 *   module Mike Adams has released (Food & Nutrition, Natural Medicine, and future releases) + versions.
 * - Optionally queries a user-run BrightKB instance on LAN/PC/Raspberry Pi (OpenAI-compatible port :27495)
 *   so answers can be searched inside Open Search and sent straight to Open Read with one tap.
 * - Keeps zero BrightKB binaries or CC BY-NC data inside the O-Board APK.
 */
object BrightKbBridge {
    private const val PREF_FILE = "open_search_prefs"
    private const val KEY_SERVER_URL = "brightkb_server_url"
    private const val KEY_RECENT_QUERIES = "recent_queries"
    private const val VERSIONS_URL = "https://brightkb.com/files/versions.json"
    private const val UA = "OpenSearch/1.0 (Android; O-Board)"
    internal const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

    private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    data class BrightKbModuleInfo(
        val id: String,
        val name: String,
        val version: String,
        val sizeLabel: String,
        val description: String,
        val fileUrl: String,
    )

    data class BrightKbFeed(
        val engineVersion: String,
        val modules: List<BrightKbModuleInfo>,
    )

    data class BrightKbAnswer(
        val query: String,
        val answerText: String,
        val modelLabel: String,
    )

    fun getServerUrl(ctx: Context): String =
        ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).getString(KEY_SERVER_URL, "")?.trim().orEmpty()

    fun setServerUrl(ctx: Context, url: String) {
        val clean = url.trim().trimEnd('/')
        ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SERVER_URL, clean)
            .apply()
    }

    fun getRecentQueries(ctx: Context): List<String> {
        val raw = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).getString(KEY_RECENT_QUERIES, "").orEmpty()
        return raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.take(8)
    }

    fun addRecentQuery(ctx: Context, q: String) {
        val clean = q.trim()
        if (clean.length < 2) return
        val cur = getRecentQueries(ctx).filterNot { it.equals(clean, ignoreCase = true) }
        val updated = (listOf(clean) + cur).take(8)
        ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RECENT_QUERIES, updated.joinToString("\n"))
            .apply()
    }

    /** Removes the given recent queries (exact match) from the recent-search history. */
    fun removeRecentQueries(ctx: Context, toRemove: Set<String>) {
        if (toRemove.isEmpty()) return
        val remaining = getRecentQueries(ctx).filterNot { it in toRemove }
        ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RECENT_QUERIES, remaining.joinToString("\n"))
            .apply()
    }

    /** Fetches live BrightKB releases from brightkb.com/files/versions.json. */
    suspend fun fetchLiveCatalog(): Result<BrightKbFeed> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val conn = (URL(VERSIONS_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 12_000
                setRequestProperty("User-Agent", UA)
            }
            val body = try {
                if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
                conn.inputStream.use { OpenSearchCatalog.readTextBounded(it, MAX_RESPONSE_BYTES) }
            } finally {
                conn.disconnect()
            }
            parseFeedJson(body)
        }
    }

    internal fun parseFeedJson(body: String): BrightKbFeed {
        val root = JSONObject(body)
        val engineVer = root.optJSONObject("program")?.optString("latest").orEmpty()
            .ifBlank { root.optJSONObject("engine")?.optString("version").orEmpty() }
            .ifBlank { root.optString("version", "") }
        val modulesOut = ArrayList<BrightKbModuleInfo>()

        fun formatModuleMeta(m: JSONObject): String {
            val sizeBytes = m.optLong("size_bytes", 0L).takeIf { it > 0L } ?: m.optLong("size", 0L)
            val sizeMb = m.optDouble("size_mb", 0.0)
            val sizeStr = when {
                sizeBytes > 0L -> OpenSearchCatalog.formatSize(sizeBytes)
                sizeMb > 0.0 -> String.format(Locale.US, "%.0f MB", sizeMb)
                else -> m.optString("size_label", "")
            }
            val facts = m.optLong("facts", 0L)
            val factsStr = if (facts > 0L) "${OpenSearchCatalog.formatCount(facts.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())} facts" else ""
            return listOf(sizeStr, factsStr).filter { it.isNotBlank() }.joinToString(" · ")
        }

        val modsObj = root.optJSONObject("modules")
        if (modsObj != null) {
            val keys = modsObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val m = modsObj.optJSONObject(key) ?: continue
                modulesOut += BrightKbModuleInfo(
                    id = key,
                    name = m.optString("name", key.replace('-', ' ').replaceFirstChar { it.uppercaseChar() }),
                    version = m.optString("version", ""),
                    sizeLabel = formatModuleMeta(m),
                    description = m.optString("description", ""),
                    fileUrl = m.optString("url", m.optString("file", "")),
                )
            }
        } else {
            val modsArr = root.optJSONArray("modules")
            if (modsArr != null) {
                for (i in 0 until modsArr.length()) {
                    val m = modsArr.optJSONObject(i) ?: continue
                    val key = m.optString("slug", "").ifBlank { m.optString("id", m.optString("name", "mod_$i")) }
                    modulesOut += BrightKbModuleInfo(
                        id = key,
                        name = m.optString("name", key),
                        version = m.optString("version", ""),
                        sizeLabel = formatModuleMeta(m),
                        description = m.optString("description", ""),
                        fileUrl = m.optString("url", m.optString("file", "")),
                    )
                }
            }
        }
        return BrightKbFeed(engineVersion = engineVer, modules = modulesOut)
    }

    /** Checks whether a user-configured BrightKB server (:27495 OpenAI API) is reachable on LAN. */
    suspend fun testConnection(baseUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val clean = normalizeBaseUrl(baseUrl)
            val conn = (URL("$clean/v1/models").openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 6_000
                setRequestProperty("User-Agent", UA)
            }
            try {
                if (conn.responseCode !in 200..299) error("Server replied HTTP ${conn.responseCode}")
                val txt = conn.inputStream.use { OpenSearchCatalog.readTextBounded(it, MAX_RESPONSE_BYTES) }
                val count = runCatching { JSONObject(txt).optJSONArray("data")?.length() ?: 0 }.getOrDefault(0)
                if (count > 0) "Connected ($count BrightKB model${if (count == 1) "" else "s"} ready)"
                else "Connected to BrightKB server"
            } finally {
                conn.disconnect()
            }
        }
    }

    /** Queries the connected BrightKB server via its built-in OpenAI-compatible /v1/chat/completions endpoint. */
    suspend fun queryServer(baseUrl: String, query: String): Result<BrightKbAnswer> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val clean = normalizeBaseUrl(baseUrl)
            val payload = JSONObject().apply {
                put("model", "brightkb")
                put("stream", false)
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", query)
                    })
                })
            }.toString()

            val conn = (URL("$clean/v1/chat/completions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 25_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", UA)
            }
            val respText = try {
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.use { OpenSearchCatalog.readTextBounded(it, MAX_RESPONSE_BYTES) }.orEmpty()
                if (code !in 200..299) error("BrightKB HTTP $code: ${body.take(120)}")
                body
            } finally {
                conn.disconnect()
            }

            val root = JSONObject(respText)
            val content = root.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                ?.trim()
                .orEmpty()
            if (content.isBlank()) error("BrightKB returned an empty answer")
            val model = root.optString("model", "BrightKB")
            BrightKbAnswer(query = query, answerText = content, modelLabel = model)
        }
    }

    internal fun normalizeBaseUrl(raw: String): String {
        val t = raw.trim().trimEnd('/')
        require(t.isNotBlank()) { "Enter a BrightKB server URL first (e.g. http://192.168.1.50:27495)" }
        return if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "http://$t"
    }
}
