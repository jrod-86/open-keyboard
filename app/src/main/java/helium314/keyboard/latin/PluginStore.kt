// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Open Keyboard (test 225, Jarrod's plugin store): free, open source plugin apps you can add to the keyboard. The list
 * lives on GitHub (one JSON file anyone can suggest additions to), so it can grow without a keyboard update. Getting
 * one opens F-Droid or its download page; Android's own installer does the rest, and a new plugin starts switched off.
 */
object PluginStore {
    const val LIST_URL = "https://raw.githubusercontent.com/jrod-86/open-keyboard/apk/plugin-store.json"

    /** Cap on store-list JSON reads (HTTP and cache): a huge or malicious response can't OOM us. */
    const val MAX_JSON_BYTES = 1_048_576
    private val SHA256_HEX = Regex("^[0-9a-f]{64}$")

    class Item(
        val packageName: String, val name: String, val emoji: String, val description: String, val author: String,
        val source: String?, val download: String?, val fdroid: String?, val offline: Boolean, val size: String?,
        val usesModels: String?, val sha256: String = "",
    )

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "plugin-store.json")

    /** The store list: fresh from GitHub, or the last one saved if the phone is offline. Call off the main thread. */
    fun load(ctx: Context): Pair<List<Item>, String?> {
        val fresh = runCatching {
            val c = URL(LIST_URL).openConnection() as HttpURLConnection
            c.connectTimeout = 8_000; c.readTimeout = 8_000
            try { if (c.responseCode == 200) c.inputStream.use { readBoundedText(it) } else null } finally { c.disconnect() }
        }.getOrNull()
        if (fresh != null && runCatching { parse(fresh) }.isSuccess) {
            runCatching { cacheFile(ctx).writeText(fresh) }
            return parse(fresh) to null
        }
        // the cached copy counts against the same cap: an oversized cache file is ignored, not read whole
        val saved = runCatching {
            cacheFile(ctx).takeIf { it.length() <= MAX_JSON_BYTES }?.inputStream()?.use { readBoundedText(it) }
        }.getOrNull()
        return if (saved != null) (runCatching { parse(saved) }.getOrDefault(emptyList()) to "Showing the list from last time (no internet).")
        else emptyList<Item>() to "Couldn't get the store list. Check the internet and try again."
    }

    /** Reads at most [maxBytes] bytes of UTF-8 text; throws if the stream has more, so a huge response can't OOM us. */
    internal fun readBoundedText(input: InputStream, maxBytes: Int = MAX_JSON_BYTES): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("store list is bigger than $maxBytes bytes")
            out.write(buf, 0, n)
        }
        return out.toString("UTF-8")
    }

    internal fun parse(json: String): List<Item> {
        val arr = JSONObject(json).getJSONArray("plugins")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            fun opt(k: String) = o.optString(k, "").ifBlank { null }
            // optional integrity check: kept only if it looks like a real SHA-256 hex digest, else dropped (backwards compatible)
            val sha = o.optString("sha256", "").trim().lowercase()
            Item(o.getString("package"), o.getString("name"), o.optString("emoji", "🧩"), o.optString("description", ""),
                o.optString("author", ""), opt("source"), opt("download"), opt("fdroid"), o.optBoolean("offline", false),
                opt("size"), opt("uses_models"), if (SHA256_HEX.matches(sha)) sha else "")
        }
    }

    fun isInstalled(ctx: Context, item: Item) = runCatching { ctx.packageManager.getPackageInfo(item.packageName, 0) }.isSuccess

    /** The APK Installer plugin app (test 228): installs store plugins in one tap, without a browser. */
    const val INSTALLER = "io.github.jrod86.okinstaller"
    fun hasInstaller(ctx: Context) = runCatching { ctx.packageManager.getPackageInfo(INSTALLER, 0) }.isSuccess

    /** F-Droid if it's there (and F-Droid is installed), then the APK Installer app, otherwise the download page. */
    fun get(ctx: Context, item: Item) {
        val apk = item.download?.takeIf { it.startsWith("https://") && it.endsWith(".apk") }
        if (item.fdroid == null && apk != null && hasInstaller(ctx)) {
            val install = Intent("io.github.jrod86.openkeyboard.INSTALL", Uri.parse(apk)).setPackage(INSTALLER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (item.sha256.isNotEmpty()) install.putExtra("sha256", item.sha256)
            if (runCatching { ctx.startActivity(install) }.isSuccess) return
        }
        val fdroid = item.fdroid?.let { Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$it")).setPackage("org.fdroid.fdroid") }
        val intent = fdroid?.takeIf { it.resolveActivity(ctx.packageManager) != null }
            ?: fallbackUrl(item.download ?: item.source)?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)) }
            ?: return
        runCatching { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** Last-resort ACTION_VIEW URL: trusted only over https:// — http://, file://, javascript: etc. are ignored.
     *  (The F-Droid market://details?id=... intent above is deliberately untouched by this guard.) */
    internal fun fallbackUrl(candidate: String?): String? = candidate?.takeIf { it.startsWith("https://") }

    fun openSource(ctx: Context, item: Item) {
        val url = item.source ?: return
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun uninstall(ctx: Context, item: Item) {
        runCatching { ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${item.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}