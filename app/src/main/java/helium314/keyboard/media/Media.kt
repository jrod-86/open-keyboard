// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.media

import android.content.ClipDescription
import android.content.Context
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import helium314.keyboard.latin.utils.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.Executors

/** Settings for GIF search, kept in their own small preferences file. */
object MediaPrefs {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("stickers_gifs", Context.MODE_PRIVATE)

    /** GIF search is off until the user turns it on, because searches go to an online service. */
    fun gifsEnabled(ctx: Context) = prefs(ctx).getBoolean("gifs_enabled", false)
    fun setGifsEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("gifs_enabled", on).apply()

    fun klipyKey(ctx: Context) = prefs(ctx).getString("klipy_key", "")!!.trim()
    fun setKlipyKey(ctx: Context, key: String) = prefs(ctx).edit().putString("klipy_key", key.trim()).apply()

    fun gifsReady(ctx: Context) = gifsEnabled(ctx) && klipyKey(ctx).isNotEmpty()

    /** Random id KLIPY asks for, so it can tell users apart. Not linked to anything else. */
    fun customerId(ctx: Context): String {
        val p = prefs(ctx)
        p.getString("customer_id", null)?.let { return it }
        return UUID.randomUUID().toString().also { p.edit().putString("customer_id", it).apply() }
    }
}

data class Gif(val id: String, val previewUrl: String, val sendUrl: String, val pngUrl: String?, val width: Int, val height: Int)

/** Hardening cap for every Klipy.download() response body. */
internal const val MAX_DOWNLOAD_BYTES = 200 * 1024 * 1024

/**
 * Resolves a redirect `Location` header against the [current] URL and enforces https-only.
 * Throws [IllegalStateException] when [location] is null/blank or the resolved URL is not https.
 */
internal fun resolveHttpsRedirect(current: String, location: String?): String {
    val loc = location?.trim().orEmpty()
    if (loc.isEmpty()) throw IllegalStateException("redirect without a usable Location header")
    val resolved = if (loc.startsWith("http://") || loc.startsWith("https://")) loc
    else URL(URL(current), loc).toString()
    if (!resolved.startsWith("https://")) throw IllegalStateException("redirect left https: $resolved")
    return resolved
}

/** Reads at most [maxBytes] bytes from [input]; throws [java.io.IOException] when it holds more. */
internal fun readBounded(input: java.io.InputStream, maxBytes: Int): ByteArray {
    require(maxBytes >= 0) { "maxBytes must not be negative" }
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(maxOf(1, minOf(maxBytes, 65536)))
    while (true) {
        // Read one byte past the cap so an overflowing stream is detected, not silently truncated.
        val room = maxBytes - out.size() + 1
        val n = input.read(buf, 0, minOf(buf.size, room))
        if (n < 0) break
        out.write(buf, 0, n)
        if (out.size() > maxBytes) throw java.io.IOException("more than $maxBytes bytes")
    }
    return out.toByteArray()
}

/**
 * Writes [bytes] to [dest] via a temp file ([dest] plus [suffix]) and renames it into place,
 * so a half-written file is never seen. Creates [dest]'s parent directories first.
 */
internal fun writeAtomically(dest: File, bytes: ByteArray, suffix: String) {
    dest.parentFile?.mkdirs()
    val part = File(dest.path + suffix)
    part.writeBytes(bytes)
    part.renameTo(dest)
}

/** Talks to the KLIPY GIF API (https://docs.klipy.com). Only used when the user turns GIFs on. */
object Klipy {
    private const val BASE = "https://api.klipy.com/api/v1/"

    /** Trending GIFs when [query] is null, otherwise a search. Runs on the calling (background) thread. */
    fun gifs(ctx: Context, query: String?, stickers: Boolean = false): List<Gif> {
        val key = MediaPrefs.klipyKey(ctx)
        val kind = if (stickers) "stickers" else "gifs"
        val formats = if (stickers) "gif,png" else "gif"
        val params = "per_page=30&customer_id=${MediaPrefs.customerId(ctx)}&content_filter=medium&format_filter=$formats"
        val url = if (query == null) "$BASE$key/$kind/trending?$params"
            else "$BASE$key/$kind/search?q=${URLEncoder.encode(query, "UTF-8")}&$params"
        val json = JSONObject(String(download(url)))
        val items = json.getJSONObject("data").getJSONArray("data")
        return (0 until items.length()).mapNotNull { i ->
            runCatching {
                val item = items.getJSONObject(i)
                val file = item.getJSONObject("file")
                val sm = file.getJSONObject("sm").getJSONObject("gif")
                val md = file.optJSONObject("md")?.optJSONObject("gif") ?: sm
                val png = file.optJSONObject("md")?.optJSONObject("png")?.optString("url")?.takeIf { it.isNotEmpty() }
                Gif(item.get("id").toString(), sm.getString("url"), md.getString("url"), png, sm.optInt("width"), sm.optInt("height"))
            }.getOrNull()
        }
    }

    /** Downloads bytes over https only, following redirects, capped at [MAX_DOWNLOAD_BYTES]. */
    fun download(url: String): ByteArray {
        if (!url.startsWith("https://")) throw java.io.IOException("not an https URL: $url")
        var current = url
        var conn = URL(current).openConnection() as HttpURLConnection
        var redirects = 0
        while (true) {
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.instanceFollowRedirects = true
            val code = conn.responseCode
            if (code in 300..399) {
                if (redirects++ >= 5) throw java.io.IOException("too many redirects from $current")
                val next = resolveHttpsRedirect(current, conn.getHeaderField("Location"))
                conn.disconnect()
                conn = URL(next).openConnection() as HttpURLConnection
                current = next
                continue
            }
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            break
        }
        val declared = conn.contentLengthLong
        if (declared > MAX_DOWNLOAD_BYTES) {
            conn.disconnect()
            throw java.io.IOException("declared size $declared exceeds the $MAX_DOWNLOAD_BYTES byte cap")
        }
        return try {
            conn.inputStream.use { readBounded(it, MAX_DOWNLOAD_BYTES) }
        } finally {
            conn.disconnect()
        }
    }
}

/** Sends a sticker or GIF into the app being typed in, the same way Gboard does. */
object MediaSender {
    private var sentAt = 0L

    /** Some apps (Messenger) close the keyboard when a sticker arrives; true just after sending one. */
    @JvmStatic fun justSent() = android.os.SystemClock.uptimeMillis() - sentAt < 2000

    private val io = Executors.newFixedThreadPool(2)

    /**
     * A picture from the Image maker, sent when the keyboard is back in the chat it was opened from.
     * The Image maker runs in its own process, so it hands the picture over as this file.
     */
    fun pendingFile(c: Context) = File(File(c.cacheDir, "media").apply { mkdirs() }, "image_maker_send.png")

    @JvmStatic fun sendPending(ime: InputMethodService) {
        val pending = pendingFile(ime)
        if (!pending.isFile) return
        val ei = ime.currentInputEditorInfo ?: return
        if (ei.packageName == ime.packageName) return
        // forget a picture left over from long ago
        if (System.currentTimeMillis() - pending.lastModified() > 10 * 60_000) { pending.delete(); return }
        val f = File(pending.parentFile, "made_picture_${System.currentTimeMillis()}.png")
        if (!pending.renameTo(f)) return
        main.postDelayed({ if (f.isFile) commit(ime, f, "image/png", "Picture", null) }, 300)
    }
    private val main = Handler(Looper.getMainLooper())

    /** Sends a GIF, or a sticker (animated if the app takes GIFs, otherwise a still PNG with a clear background). */
    fun sendGif(ime: InputMethodService, gif: Gif, sticker: Boolean = false) {
        val accepted = ime.currentInputEditorInfo?.let { EditorInfoCompat.getContentMimeTypes(it) } ?: emptyArray()
        val takesGif = accepted.any { ClipDescription.compareMimeTypes("image/gif", it) }
        val usePng = sticker && gif.pngUrl != null && !takesGif
        val url = if (usePng) gif.pngUrl!! else gif.sendUrl
        val mime = if (usePng) "image/png" else "image/gif"
        val label = if (sticker) "Sticker" else "GIF"
        MediaRecents.add(ime, RecentItem.Online(gif, sticker))
        io.execute {
            val file = runCatching {
                val f = File(mediaDir(ime), "${label.lowercase()}_${gif.id.filter { it.isLetterOrDigit() }}.${if (usePng) "png" else "gif"}")
                if (!f.isFile) f.writeBytes(Klipy.download(url))
                f
            }.onFailure { Log.e("MediaSender", "download failed", it) }.getOrNull()
            main.post {
                if (file == null) toast(ime, "Couldn't download that ${label.lowercase()}")
                else commit(ime, file, mime, label, Uri.parse(url))
            }
        }
    }

    /** Sends a sticker from one of the user's own packs. */
    fun sendPackSticker(ime: InputMethodService, file: File) {
        // Record usage & recents off the UI thread so sticker sending is instant (test 422, Jarrod)
        io.execute {
            runCatching {
                MediaRecents.add(ime, RecentItem.PackSticker(file))
                StickerPacks.used(ime, file)
            }
        }
        // Messenger and friends keep a GIF animated but turn an animated WebP into a still photo
        val wantGif = prefersGif(ime)
        val alt = if (wantGif) File(file.parentFile, "alt/${file.nameWithoutExtension}.gif") else null
        if (alt != null && alt.isFile) {
            commit(ime, alt, "image/gif", "Sticker", null)
            return
        }
        if (wantGif) {
            // Check cached .alt_urls off UI thread if not cached yet
            val cachedUrl = altUrlCached(file)
            if (cachedUrl != null) {
                io.execute {
                    val ok = runCatching {
                        val bytes = Klipy.download(cachedUrl)
                        writeAtomically(alt!!, bytes, ".part" + Thread.currentThread().id)
                    }.isSuccess
                    main.post {
                        if (ok && alt!!.isFile) commit(ime, alt, "image/gif", "Sticker", null)
                        else commit(ime, file, StickerPacks.mimeOf(file), "Sticker", null)
                    }
                }
                return
            }
        }
        commit(ime, file, StickerPacks.mimeOf(file), "Sticker", null)
    }

    private val prefetcher = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val prefetching = java.util.Collections.synchronizedSet(HashSet<String>())
    private val altUrlMapCache = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()

    /** In apps that get GIFs (Messenger…), fetch a pack's GIF copies entirely off the UI thread (test 422, Jarrod). */
    fun prefetchAlts(ime: InputMethodService, files: List<File>) {
        if (!prefersGif(ime) || files.isEmpty()) return
        val copy = files.toList()
        prefetcher.execute {
            val packDir = copy.firstOrNull()?.parentFile ?: return@execute
            val urls = loadAltUrls(packDir)
            if (urls.isEmpty()) return@execute
            for (file in copy) {
                val alt = File(packDir, "alt/${file.nameWithoutExtension}.gif")
                if (alt.isFile || !prefetching.add(alt.path)) continue
                val url = urls[file.nameWithoutExtension]
                if (url == null) { prefetching.remove(alt.path); continue }
                runCatching {
                    if (!alt.isFile) {
                        val bytes = Klipy.download(url)
                        writeAtomically(alt, bytes, ".pre")
                    }
                }
                prefetching.remove(alt.path)
            }
        }
    }

    private fun loadAltUrls(packDir: File): Map<String, String> {
        val key = packDir.path
        altUrlMapCache[key]?.let { return it }
        val f = File(packDir, ".alt_urls")
        val map = if (f.isFile) {
            runCatching {
                f.readLines().mapNotNull { line ->
                    val eq = line.indexOf('=')
                    if (eq > 0) line.substring(0, eq) to line.substring(eq + 1) else null
                }.toMap()
            }.getOrDefault(emptyMap())
        } else emptyMap()
        altUrlMapCache[key] = map
        return map
    }

    private fun altUrlCached(file: File): String? {
        val dir = file.parentFile ?: return null
        return loadAltUrls(dir)[file.nameWithoutExtension]
    }

    private fun prefersGif(ime: InputMethodService): Boolean {
        val ei = ime.currentInputEditorInfo ?: return false
        val accepted = EditorInfoCompat.getContentMimeTypes(ei)
        return StickerSharePolicy.prefersGif(
            ei.packageName,
            accepted.any { ClipDescription.compareMimeTypes("image/webp", it) },
            accepted.any { ClipDescription.compareMimeTypes("image/gif", it) },
        )
    }

    private fun mediaDir(ctx: Context) = File(ctx.cacheDir, "media").apply {
        mkdirs()
        // keep the cache small
        listFiles()?.sortedBy { it.lastModified() }?.dropLast(40)?.forEach { it.delete() }
    }

    private fun commit(ime: InputMethodService, file: File, mime: String, label: String, link: Uri?) {
        val editorInfo = ime.currentInputEditorInfo
        val ic = ime.currentInputConnection
        if (editorInfo == null || ic == null) return
        val accepted = EditorInfoCompat.getContentMimeTypes(editorInfo)
        val fits = accepted.any { ClipDescription.compareMimeTypes(mime, it) }
            || (mime == "image/gif" && accepted.any { ClipDescription.compareMimeTypes("image/png", it) })
        if (!fits) {
            toast(ime, "This app doesn't accept ${label.lowercase()}s here")
            return
        }
        val uri = FileProvider.getUriForFile(ime, ime.packageName + ".media", file)
        val info = InputContentInfoCompat(uri, ClipDescription(label, arrayOf(mime)), link)
        sentAt = android.os.SystemClock.uptimeMillis()
        val ok = InputConnectionCompat.commitContent(ic, editorInfo, info, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
        if (!ok) toast(ime, "This app didn't accept the ${label.lowercase()}")
    }

    private fun toast(ctx: Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()
}

/**
 * The user's own sticker packs (for example a favourite character), kept on the phone in
 * files/sticker-packs/<pack name>/. A pack is made from photos in the gallery or imported from a .zip.
 */
object StickerPacks {
    private const val MAX_SIZE = 512

    /** Per-entry and whole-pack unpack caps for importZips, so one huge zip cannot cause OOM. */
    internal const val MAX_STICKER_ENTRY_BYTES = 20 * 1024 * 1024
    internal const val MAX_STICKER_PACK_BYTES = 250 * 1024 * 1024

    fun root(ctx: Context) = File(ctx.filesDir, "sticker-packs").apply { mkdirs() }

    fun packs(ctx: Context): List<File> =
        root(ctx).listFiles()?.filter { it.isDirectory && stickers(it).isNotEmpty() }?.sortedBy { it.name.lowercase() } ?: emptyList()

    private const val USE_PREFS = "sticker_use"
    private const val HALF_LIFE_MS = 7 * 24 * 3600 * 1000.0

    /** Remembers a sticker was sent, so it moves up its pack. */
    fun used(ctx: Context, file: File) {
        val prefs = ctx.getSharedPreferences(USE_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val (score, at) = useOf(prefs.getString(file.path, null))
        prefs.edit().putString(file.path, "${decayed(score, at, now) + 1}:$now").apply()
    }

    private fun useOf(s: String?): Pair<Double, Long> =
        s?.split(':')?.let { (it[0].toDoubleOrNull() ?: 0.0) to (it.getOrNull(1)?.toLongOrNull() ?: 0L) } ?: (0.0 to 0L)

    private fun decayed(score: Double, at: Long, now: Long) = score * Math.pow(0.5, (now - at) / HALF_LIFE_MS)

    /** A pack's stickers with the last one sent first, then the most used, then the rest in order. */
    fun byUse(ctx: Context, pack: File): List<File> {
        val list = stickers(pack)
        val prefs = ctx.getSharedPreferences(USE_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val uses = list.associateWith { useOf(prefs.getString(it.path, null)) }
        val latest = list.filter { uses[it]!!.second > 0 }.maxByOrNull { uses[it]!!.second }
        val rest = list.filter { it != latest }
            .sortedByDescending { val (sc, at) = uses[it]!!; decayed(sc, at, now) } // stable: unused keep their order
        return listOfNotNull(latest) + rest
    }

    fun stickers(pack: File): List<File> =
        pack.listFiles()?.filter { it.isFile && it.extension.lowercase() in listOf("png", "webp", "gif", "jpg", "jpeg") }
            ?.sortedBy { it.name } ?: emptyList()

    fun mimeOf(file: File) = when (file.extension.lowercase()) {
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "jpg", "jpeg" -> "image/jpeg"
        else -> "image/png"
    }

    fun delete(pack: File) = pack.deleteRecursively()

    internal fun safeName(name: String) = name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().take(40).ifEmpty { "My pack" }

    private fun newPackDir(ctx: Context, name: String): File {
        val base = safeName(name)
        var dir = File(root(ctx), base)
        var i = 2
        while (dir.exists()) dir = File(root(ctx), "$base $i").also { i++ }
        return dir.apply { mkdirs() }
    }

    /** Adds a sticker made in the sticker maker to the pack with this name, making the pack if needed. */
    fun addMade(ctx: Context, name: String, bmp: android.graphics.Bitmap) {
        val dir = File(root(ctx), safeName(name)).apply { mkdirs() }
        File(dir, "made_${System.currentTimeMillis()}.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Makes a pack from pictures the user picked. Returns how many stickers were added. */
    fun createFromImages(ctx: Context, name: String, uris: List<Uri>): Int {
        val dir = newPackDir(ctx, name)
        var count = 0
        uris.forEachIndexed { i, uri ->
            runCatching {
                val mime = ctx.contentResolver.getType(uri) ?: ""
                val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                saveSticker(dir, "%03d".format(i), bytes, mime)
                count++
            }.onFailure { Log.e("StickerPacks", "could not add picture", it) }
        }
        if (count == 0) dir.deleteRecursively()
        return count
    }

    /** Imports a pack someone shared or downloaded as a .zip of pictures. Returns how many stickers were added. */
    fun importZip(ctx: Context, name: String, uri: Uri): Int =
        ctx.contentResolver.openInputStream(uri)!!.use { importZip(ctx, name, it, null) }

    /** Store packs remember their id, so the store can show them as installed. */
    fun storeId(pack: File) = File(pack, ".store_id").takeIf { it.isFile }?.readText()?.trim()

    fun installedStoreIds(ctx: Context) = packs(ctx).mapNotNull { storeId(it) }.toSet()

    fun importZip(ctx: Context, name: String, stream: java.io.InputStream, storeId: String?, altUrl: String? = null): Int =
        importZips(ctx, name, listOf(stream), storeId, altUrl)

    fun importZips(ctx: Context, name: String, streams: List<java.io.InputStream>, storeId: String?, altUrl: String? = null): Int {
        val dir = newPackDir(ctx, name)
        if (storeId != null) File(dir, ".store_id").writeText(storeId)
        val stickers = linkedMapOf<String, Pair<String, ByteArray>>() // origBaseName -> (ext, bytes)
        val inlineAlt = hashMapOf<String, ByteArray>()
        var totalUnpacked = 0L
        streams@ for (input in streams) {
            val zip = java.util.zip.ZipInputStream(input)
            while (true) {
                if (totalUnpacked >= MAX_STICKER_PACK_BYTES) break@streams
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val ext = entry.name.substringAfterLast('.', "").lowercase()
                val inlineAltEntry = entry.name.startsWith("alt/") && ext == "gif"
                val stickerEntry = ext in listOf("png", "webp", "gif", "jpg", "jpeg") && !entry.name.contains("__MACOSX")
                if (!inlineAltEntry && !stickerEntry) continue
                // Oversized entries are skipped cleanly; ZipInputStream resyncs at the next entry.
                val bytes = runCatching { readBounded(zip, MAX_STICKER_ENTRY_BYTES) }.getOrNull() ?: continue
                totalUnpacked += bytes.size
                if (inlineAltEntry) {
                    inlineAlt[entry.name.substringAfterLast('/').substringBeforeLast('.')] = bytes
                } else {
                    val origBase = entry.name.substringAfterLast('/').substringBeforeLast('.')
                    stickers[origBase] = ext to bytes
                }
            }
        }
        var count = 0
        val savedAs = LinkedHashMap<String, String>()
        for ((origBase, pair) in stickers.entries.sortedBy { it.key }) {
            if (count >= 200) break
            val (ext, bytes) = pair
            runCatching {
                val saved = "%03d".format(count)
                saveSticker(dir, saved, bytes, if (ext == "gif") "image/gif" else if (ext == "webp") "image/webp" else "image/$ext")
                savedAs[origBase] = saved
                inlineAlt[origBase]?.let { gifBytes ->
                    File(dir, "alt").mkdirs()
                    runCatching { File(dir, "alt/$saved.gif").writeBytes(gifBytes) }
                }
                count++
            }
        }
        if (count == 0) dir.deleteRecursively()
        else if (altUrl != null) {
            // GIF copies stay online until an app needs one: "<saved name>=<url>" per line
            File(dir, ".alt_urls").writeText(savedAs.entries.joinToString("\n") { (orig, saved) -> "$saved=$altUrl$orig.gif" })
        }
        return count
    }

    /** Animated pictures are kept as they are; still pictures are shrunk to sticker size and saved as PNG. */
    private fun saveSticker(dir: File, baseName: String, bytes: ByteArray, mime: String) {
        // keep animations as they are; a still WebP becomes PNG, which more apps take as a sticker
        val animatedWebp = mime == "image/webp" && bytes.size > 40 && String(bytes, 12, 4, Charsets.ISO_8859_1) == "VP8X" && (bytes[20].toInt() and 0x02) != 0
        if (mime == "image/gif" || animatedWebp) {
            File(dir, "$baseName.${mime.substringAfter('/')}").writeBytes(bytes)
            return
        }
        val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("not a picture")
        val scale = minOf(1f, MAX_SIZE.toFloat() / maxOf(bmp.width, bmp.height))
        val out = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1),
            (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
        File(dir, "$baseName.png").outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
}

/** One thing sent from the keyboard, for the Recent tab: a KLIPY GIF or sticker, a pack sticker, or an emoji. */
sealed class RecentItem {
    data class Online(val gif: Gif, val sticker: Boolean) : RecentItem()
    data class PackSticker(val file: File) : RecentItem()
    data class Emoji(val text: String) : RecentItem()

    val key: String get() = when (this) {
        is Online -> "o:${gif.id}:$sticker"
        is PackSticker -> "p:${file.absolutePath}"
        is Emoji -> "e:$text"
    }
}

/** The most recently sent stickers, GIFs and emojis, newest first. Kept on the phone only. */
object MediaRecents {
    private const val MAX = 48
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("stickers_gifs", Context.MODE_PRIVATE)

    fun list(ctx: Context): List<RecentItem> {
        val arr = runCatching { org.json.JSONArray(prefs(ctx).getString("recents", "[]")) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            runCatching {
                val o = arr.getJSONObject(i)
                when (o.getString("t")) {
                    "o" -> RecentItem.Online(Gif(o.getString("id"), o.getString("pv"), o.getString("su"),
                        o.optString("png").takeIf { it.isNotEmpty() }, o.optInt("w"), o.optInt("h")), o.optBoolean("s"))
                    "p" -> File(o.getString("f")).takeIf { it.isFile }?.let { RecentItem.PackSticker(it) }
                    else -> RecentItem.Emoji(o.getString("e"))
                }
            }.getOrNull()
        }
    }

    fun add(ctx: Context, item: RecentItem) {
        val items = (listOf(item) + list(ctx).filter { it.key != item.key }).take(MAX)
        val arr = org.json.JSONArray()
        items.forEach { it ->
            arr.put(JSONObject().apply {
                when (it) {
                    is RecentItem.Online -> { put("t", "o"); put("id", it.gif.id); put("pv", it.gif.previewUrl); put("su", it.gif.sendUrl)
                        put("png", it.gif.pngUrl ?: ""); put("w", it.gif.width); put("h", it.gif.height); put("s", it.sticker) }
                    is RecentItem.PackSticker -> { put("t", "p"); put("f", it.file.absolutePath) }
                    is RecentItem.Emoji -> { put("t", "e"); put("e", it.text) }
                }
            })
        }
        prefs(ctx).edit().putString("recents", arr.toString()).apply()
    }

    @JvmStatic
    fun addEmoji(ctx: Context, text: String?) {
        if (!text.isNullOrBlank()) add(ctx, RecentItem.Emoji(text))
    }
}
