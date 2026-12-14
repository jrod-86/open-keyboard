// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Open Reader (test 404/405, Jarrod): NaturalReader-style offline book & text library.
 * Streams PDF (PDFBox-Android, Apache-2.0), EPUB, DOCX, RTF, HTML, MD, TXT, and pasted text
 * without loading huge files into RAM, unwraps broken line breaks, and remembers exact resume position.
 */
data class ReaderChapter(val title: String, val paragraphs: List<String>)

data class ReaderBookmark(
    val id: String,
    val chapterIndex: Int,
    val paragraphIndex: Int,
    val snippet: String,
    val createdAt: Long = System.currentTimeMillis(),
)

data class ReaderBook(
    val id: String,
    val title: String,
    val author: String = "",
    val chapterIndex: Int = 0,
    val paragraphIndex: Int = 0,
    val chapterCount: Int = 1,
    val totalParagraphs: Int = 0,
    val updatedAt: Long = System.currentTimeMillis(),
    val sizeBytes: Long = 0L,
    val totalWords: Int = 0,
    val thumbPath: String = "",
    val addedDate: String = "",
) {
    /** Estimated minutes left to listen at ~155 words/min. */
    fun minutesLeft(): Int {
        if (totalWords <= 0 || totalParagraphs <= 0) return 0
        val doneFrac = if (chapterCount <= 1) {
            (paragraphIndex.toFloat() / totalParagraphs).coerceIn(0f, 1f)
        } else {
            (chapterIndex.toFloat() / chapterCount).coerceIn(0f, 0.95f)
        }
        val remWords = (totalWords * (1f - doneFrac)).toInt()
        return maxOf(1, remWords / 155)
    }

    fun sizeLabel(): String = when {
        sizeBytes >= 1_048_576L -> "${(sizeBytes / 1_048_576L).coerceAtLeast(1)} MB"
        sizeBytes >= 1024L -> "${(sizeBytes / 1024L).coerceAtLeast(1)} KB"
        sizeBytes > 0L -> "$sizeBytes B"
        else -> "${maxOf(1, totalWords / 150)} KB"
    }
}

object BookReaderStore {
    @Volatile private var pdfBoxInited = false

    // ---- zip-bomb / size hardening caps (open-read-hardening) ----
    /** Cap for a single SAF import copy (importUri). */
    internal const val MAX_IMPORT_FILE_BYTES = 200L * 1024 * 1024
    /** Cap for word/document.xml inside a DOCX. */
    internal const val MAX_DOCX_ENTRY_BYTES = 64L * 1024 * 1024
    /** Cap for any single zip entry read from an EPUB. */
    internal const val MAX_EPUB_ENTRY_BYTES = 64L * 1024 * 1024
    /** Cap for the cumulative decompressed bytes of all EPUB entries read. */
    internal const val MAX_EPUB_TOTAL_BYTES = 256L * 1024 * 1024
    /** Cap for a fetched web page (importUrl), matching the TXT import cap. */
    internal const val MAX_WEB_PAGE_BYTES = 15 * 1024 * 1024

    /**
     * Reads [input] fully in 8 KB chunks but refuses to buffer more than [maxBytes],
     * so a zip bomb (or any lying stream) cannot OOM the process.
     * @throws IllegalStateException if more than [maxBytes] are read.
     */
    internal fun readBoundedBytes(input: java.io.InputStream, maxBytes: Long, label: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw IllegalStateException("$label is too large (max ${maxBytes / (1024 * 1024)} MB)")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Streams [input] into [out] but refuses to copy more than [maxBytes] (bounded SAF import). */
    private fun copyBounded(input: java.io.InputStream, out: java.io.OutputStream, maxBytes: Long) {
        val buf = ByteArray(65536)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IllegalStateException("File too large (max ${maxBytes / (1024 * 1024)} MB)")
            out.write(buf, 0, n)
        }
    }
    private fun dir(ctx: Context) = File(ctx.filesDir, "reader").apply { mkdirs() }
    private fun indexFile(ctx: Context) = File(dir(ctx), "library.json")
    private fun contentFile(ctx: Context, id: String) = File(dir(ctx), "book_$id.json")
    private fun thumbFile(ctx: Context, id: String) = File(dir(ctx), "thumb_$id.jpg")
    private fun bookmarksFile(ctx: Context, id: String) = File(dir(ctx), "bm_$id.json")

    fun bookmarks(ctx: Context, bookId: String): List<ReaderBookmark> = runCatching {
        val f = bookmarksFile(ctx, bookId)
        if (!f.isFile) return emptyList()
        val arr = JSONArray(f.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            ReaderBookmark(
                id = o.getString("id"),
                chapterIndex = o.optInt("ch", 0),
                paragraphIndex = o.optInt("p", 0),
                snippet = o.optString("s", ""),
                createdAt = o.optLong("at", 0L),
            )
        }.sortedWith(compareBy({ it.chapterIndex }, { it.paragraphIndex }))
    }.getOrDefault(emptyList())

    private fun saveBookmarks(ctx: Context, bookId: String, list: List<ReaderBookmark>) {
        val arr = JSONArray()
        for (b in list) {
            arr.put(JSONObject().put("id", b.id).put("ch", b.chapterIndex).put("p", b.paragraphIndex).put("s", b.snippet).put("at", b.createdAt))
        }
        runCatching { bookmarksFile(ctx, bookId).writeText(arr.toString()) }
    }

    /** Toggles a bookmark on (chapterIndex, paragraphIndex). Returns true if added, false if removed. */
    fun toggleBookmark(ctx: Context, bookId: String, chapterIndex: Int, paragraphIndex: Int, text: String): Boolean {
        val cur = bookmarks(ctx, bookId)
        val existing = cur.firstOrNull { it.chapterIndex == chapterIndex && it.paragraphIndex == paragraphIndex }
        return if (existing != null) {
            saveBookmarks(ctx, bookId, cur.filter { it.id != existing.id })
            false
        } else {
            val snippet = text.trim().take(80).let { withEllipsis(it, 80) }
            val bm = ReaderBookmark("${chapterIndex}_${paragraphIndex}_${System.currentTimeMillis()}", chapterIndex, paragraphIndex, snippet)
            saveBookmarks(ctx, bookId, cur + bm)
            true
        }
    }

    fun deleteBookmark(ctx: Context, bookId: String, bookmarkId: String) {
        saveBookmarks(ctx, bookId, bookmarks(ctx, bookId).filter { it.id != bookmarkId })
    }

    fun list(ctx: Context): List<ReaderBook> = runCatching {
        val f = indexFile(ctx)
        if (!f.isFile) return emptyList()
        val arr = JSONArray(f.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val at = o.optLong("at", 0L)
            ReaderBook(
                id = o.getString("id"),
                title = o.optString("title", "Untitled"),
                author = o.optString("author", ""),
                chapterIndex = o.optInt("ch", 0),
                paragraphIndex = o.optInt("p", 0),
                chapterCount = o.optInt("chCount", 1),
                totalParagraphs = o.optInt("total", 0),
                updatedAt = at,
                sizeBytes = o.optLong("sz", 0L),
                totalWords = o.optInt("words", 0),
                thumbPath = o.optString("thumb", ""),
                addedDate = o.optString("date", "").ifBlank { formatDate(at) },
            )
        }.sortedByDescending { it.updatedAt }
    }.getOrDefault(emptyList())

    private fun formatDate(ms: Long): String = runCatching {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(if (ms > 0L) ms else System.currentTimeMillis()))
    }.getOrDefault("")

    /** Truncates [text] to [maxLen] chars, appending an ellipsis (…) only when it exactly fills [maxLen]. */
    internal fun withEllipsis(text: String, maxLen: Int): String = if (text.length == maxLen) "$text…" else text

    private fun saveIndex(ctx: Context, books: List<ReaderBook>) {
        val arr = JSONArray()
        for (b in books) {
            arr.put(JSONObject()
                .put("id", b.id)
                .put("title", b.title)
                .put("author", b.author)
                .put("ch", b.chapterIndex)
                .put("p", b.paragraphIndex)
                .put("chCount", b.chapterCount)
                .put("total", b.totalParagraphs)
                .put("at", b.updatedAt)
                .put("sz", b.sizeBytes)
                .put("words", b.totalWords)
                .put("thumb", b.thumbPath)
                .put("date", b.addedDate))
        }
        runCatching { indexFile(ctx).writeText(arr.toString()) }
    }

    fun loadChapters(ctx: Context, id: String): List<ReaderChapter> = runCatching {
        val f = contentFile(ctx, id)
        if (!f.isFile) return emptyList()
        val arr = JSONArray(f.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val ps = o.getJSONArray("p")
            ReaderChapter(
                title = o.optString("t", "Section ${i + 1}"),
                paragraphs = (0 until ps.length()).map { ps.getString(it) },
            )
        }
    }.getOrDefault(emptyList())

    fun addBook(
        ctx: Context,
        title: String,
        author: String,
        chapters: List<ReaderChapter>,
        sizeBytes: Long = 0L,
        thumbSrc: File? = null,
    ): ReaderBook {
        val clean = chapters.map { it.copy(paragraphs = it.paragraphs.filter { p -> p.isNotBlank() }) }
            .filter { it.paragraphs.isNotEmpty() }
            .ifEmpty { throw IllegalStateException("No readable text found in this file (scanned image PDFs need OCR first).") }
        val id = System.currentTimeMillis().toString(36) + "_" + (100..999).random()
        val arr = JSONArray()
        var words = 0
        for (ch in clean) {
            arr.put(JSONObject().put("t", ch.title).put("p", JSONArray(ch.paragraphs)))
            for (p in ch.paragraphs) words += p.split(' ').count { it.isNotBlank() }
        }
        val outContent = contentFile(ctx, id)
        outContent.writeText(arr.toString())
        var savedThumb = ""
        if (thumbSrc != null && thumbSrc.isFile) {
            val dst = thumbFile(ctx, id)
            runCatching { thumbSrc.copyTo(dst, overwrite = true); savedThumb = dst.path }
        }
        val now = System.currentTimeMillis()
        val book = ReaderBook(
            id = id,
            title = title.trim().ifBlank { "Untitled" },
            author = author.trim(),
            chapterIndex = 0,
            paragraphIndex = 0,
            chapterCount = clean.size,
            totalParagraphs = clean.sumOf { it.paragraphs.size },
            updatedAt = now,
            sizeBytes = if (sizeBytes > 0L) sizeBytes else outContent.length(),
            totalWords = words,
            thumbPath = savedThumb,
            addedDate = formatDate(now),
        )
        saveIndex(ctx, listOf(book) + list(ctx))
        return book
    }

    fun rename(ctx: Context, id: String, newTitle: String) {
        val t = newTitle.trim()
        if (t.isEmpty()) return
        saveIndex(ctx, list(ctx).map { if (it.id == id) it.copy(title = t) else it })
    }

    fun updateProgress(ctx: Context, id: String, chapterIndex: Int, paragraphIndex: Int) {
        val books = list(ctx).map {
            if (it.id == id) it.copy(chapterIndex = chapterIndex, paragraphIndex = paragraphIndex, updatedAt = System.currentTimeMillis()) else it
        }
        saveIndex(ctx, books)
    }

    fun delete(ctx: Context, id: String) {
        contentFile(ctx, id).delete()
        thumbFile(ctx, id).delete()
        bookmarksFile(ctx, id).delete()
        saveIndex(ctx, list(ctx).filter { it.id != id })
    }

    /** Renders page 1 of a PDF into a crisp 240x240 JPEG cover thumbnail for the NaturalReader-style Library list. */
    private fun renderPdfThumb(ctx: Context, pdf: File): File? = runCatching {
        val out = File(ctx.cacheDir, "pdf_thumb_${System.currentTimeMillis()}.jpg")
        ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                if (r.pageCount <= 0) return null
                r.openPage(0).use { page ->
                    val scale = 240f / maxOf(page.width, page.height, 1)
                    val w = (page.width * scale).toInt().coerceIn(80, 280)
                    val h = (page.height * scale).toInt().coerceIn(80, 280)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                    bmp.recycle()
                }
            }
        }
        out
    }.getOrNull()

    /**
     * Normalizes a user-typed web link for [importUrl]:
     * - trims whitespace,
     * - prepends `https://` to bare domains and upgrades non-loopback `http://` links to `https://`,
     * - rejects non-HTTP(S) schemes (`file://`, `ftp://`, `javascript:` ...) so nothing but
     *   real web links can sneak in, and re-checks the scheme case-insensitively via [java.net.URI].
     * @throws IllegalStateException for blank input or non-HTTP(S) schemes.
     */
    internal fun normalizeImportUrl(raw: String): String {
        val url = raw.trim()
        if (url.isEmpty()) throw IllegalStateException("Only HTTP/HTTPS web links are supported")
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            if ("://" in url) throw IllegalStateException("Only HTTP/HTTPS web links are supported")
            // Reject scheme-like prefixes such as "javascript:alert(1)" (a colon that is not a :port).
            val colon = url.indexOf(':')
            if (colon >= 0) {
                val afterColon = url.substring(colon + 1)
                if (afterColon.isEmpty() || !afterColon[0].isDigit()) {
                    throw IllegalStateException("Only HTTP/HTTPS web links are supported")
                }
            }
        }
        val normalized = if (url.startsWith("http://", true) || url.startsWith("https://", true)) url else "https://$url"
        val scheme = runCatching { java.net.URI(normalized).scheme?.lowercase(Locale.US) }.getOrNull()
        if (scheme != "http" && scheme != "https") throw IllegalStateException("Only HTTP/HTTPS web links are supported")
        // Decision 1 (d1-cleartext-http): plain http:// is upgraded to https:// so the app never
        // sends cleartext, except for loopback hosts used by KeyboardMcpServer/ZonosTts/unit-test servers.
        if (scheme == "http") {
            val host = runCatching { java.net.URI(normalized).host?.lowercase(Locale.US) }.getOrNull()
            if (host != "localhost" && host != "127.0.0.1") {
                return "https://" + normalized.substring(normalized.indexOf(':') + 3)
            }
        }
        return normalized
    }

    /** Imports a webpage article cleanly via Jsoup (strips nav/ads/scripts). */
    fun importUrl(ctx: Context, rawUrl: String): ReaderBook {
        val url = normalizeImportUrl(rawUrl)
        val res = try {
            Jsoup.connect(url)
            .userAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
            .timeout(20_000)
            .maxBodySize(MAX_WEB_PAGE_BYTES) // a huge web page cannot OOM the process
            .followRedirects(true)
            .execute()
        } catch (e: Exception) {
            // Decision 1 (d1-cleartext-http): TLS failures / NSC cleartext blocks get a clear message.
            throw noHttpsError(e, url)
        }
        // Refuse a silent https:// -> http:// downgrade (a MITM could strip TLS on redirect).
        if (url.startsWith("https://", true) && res.url().protocol.equals("http", true)) {
            throw IllegalStateException("This site does not support HTTPS (insecure HTTP links are not supported): $url redirected to http")
        }
        val doc = res.parse()
        val title = doc.title().trim().ifBlank { url.substringAfter("://").substringBefore('/') }
        val paras = splitLongParagraphs(extractJsoupParagraphs(doc))
        return addBook(ctx, title, url.substringAfter("://").substringBefore('/'), listOf(ReaderChapter(title, paras)))
    }

    /** Decision 1 (d1-cleartext-http): turns TLS/cleartext failures into a clear user-facing message. */
    private fun noHttpsError(e: Exception, attempted: String): IllegalStateException {
        val insecure = e is javax.net.ssl.SSLException ||
            e.message.orEmpty().contains("CLEARTEXT", ignoreCase = true)
        return if (insecure) {
            IllegalStateException(
                "This site does not support HTTPS (insecure HTTP links are not supported): $attempted", e,
            )
        } else {
            IllegalStateException("Couldn't import that page: ${e.message.orEmpty().ifBlank { e.javaClass.simpleName }}", e)
        }
    }

    // ---- parsers: PDF, EPUB, DOCX, RTF, HTML, TXT/MD, pasted text ----

    fun importUri(ctx: Context, uri: Uri): ReaderBook {
        val displayName = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Imported book"
        val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase()
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val baseTitle = displayName.substringBeforeLast('.').ifBlank { displayName }

        // Copy to a temp file so PDFs/EPUBs/DOCXs stream from disk instead of blowing up RAM (fixes test 404 OOM!)
        val tmp = File(ctx.cacheDir, "reader_import_${System.currentTimeMillis()}.tmp")
        try {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { out -> copyBounded(input, out, MAX_IMPORT_FILE_BYTES) }
            } ?: throw IllegalStateException("Couldn't read that file")

            val head = ByteArray(16)
            val headLen = tmp.inputStream().use { it.read(head) }.coerceAtLeast(0)
            val headStr = String(head, 0, headLen, Charsets.ISO_8859_1)

            val isPdf = ext == "pdf" || "pdf" in mime || headStr.startsWith("%PDF-")
            val isEpub = ext == "epub" || "epub" in mime
            val isDocx = ext == "docx" || "wordprocessingml" in mime
            val isRtf = ext == "rtf" || "rtf" in mime || headStr.startsWith("{\\rtf")
            val isHtml = ext == "html" || ext == "htm" || "html" in mime
            val isText = ext in setOf("txt", "md", "markdown", "csv", "log", "text", "") || mime.startsWith("text/")

            val fileSize = tmp.length()
            return when {
                isPdf -> {
                    val thumb = renderPdfThumb(ctx, tmp)
                    try {
                        val (t, a, chs) = parsePdf(ctx, tmp, baseTitle)
                        addBook(ctx, t, a, chs, sizeBytes = fileSize, thumbSrc = thumb)
                    } finally { thumb?.delete() }
                }
                isEpub -> {
                    val (t, a, chs) = parseEpub(tmp, baseTitle)
                    addBook(ctx, t, a, chs, sizeBytes = fileSize)
                }
                isDocx -> {
                    val paras = parseDocx(tmp)
                    addBook(ctx, baseTitle, "", listOf(ReaderChapter(baseTitle, splitLongParagraphs(paras))), sizeBytes = fileSize)
                }
                isRtf -> {
                    val text = stripRtf(decodeTextFile(tmp))
                    addBook(ctx, baseTitle, "", listOf(ReaderChapter(baseTitle, textToParagraphs(text))), sizeBytes = fileSize)
                }
                isHtml -> {
                    val paras = htmlToParagraphs(decodeTextFile(tmp))
                    addBook(ctx, baseTitle, "", listOf(ReaderChapter(baseTitle, splitLongParagraphs(paras))), sizeBytes = fileSize)
                }
                isText -> {
                    if (fileSize > 15L * 1024 * 1024) throw IllegalStateException("Text file is too large (>15 MB)")
                    val text = decodeTextFile(tmp)
                    if (looksBinary(text)) throw IllegalStateException("Unsupported binary file. Try PDF, EPUB, DOCX, RTF, HTML, or TXT.")
                    addBook(ctx, baseTitle, "", listOf(ReaderChapter(baseTitle, textToParagraphs(text))), sizeBytes = fileSize)
                }
                else -> throw IllegalStateException("Unsupported file type (.$ext). Supported: PDF, EPUB, DOCX, RTF, HTML, TXT.")
            }
        } finally {
            tmp.delete()
        }
    }

    fun fromPastedText(ctx: Context, title: String, text: String): ReaderBook {
        val paras = textToParagraphs(text)
        val autoTitle = title.trim().ifBlank {
            paras.firstOrNull()?.take(48)?.trim()?.let { withEllipsis(it, 48) } ?: "Pasted text"
        }
        return addBook(ctx, autoTitle, "", listOf(ReaderChapter(autoTitle, paras)))
    }

    /** Streams PDF text page-by-page using disk-backed PDFBox-Android (low RAM, handles big books cleanly). */
    private fun parsePdf(ctx: Context, file: File, fallbackTitle: String): Triple<String, String, List<ReaderChapter>> {
        if (!pdfBoxInited) {
            PDFBoxResourceLoader.init(ctx.applicationContext)
            pdfBoxInited = true
        }
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val info = doc.documentInformation
            val title = info?.title?.trim()?.takeIf { it.isNotBlank() } ?: fallbackTitle
            val author = info?.author?.trim().orEmpty()
            val pageCount = doc.numberOfPages
            if (pageCount <= 0) throw IllegalStateException("This PDF has no pages.")

            val stripper = PDFTextStripper().apply {
                sortByPosition = true
                addMoreFormatting = false
            }
            // Extract every page into ONE continuous scrollable book (test 412, Jarrod) — no artificial 10-page cutoff!
            val allParas = ArrayList<String>()
            var textPages = 0
            for (p in 1..pageCount) {
                stripper.startPage = p
                stripper.endPage = p
                val raw = runCatching { stripper.getText(doc).orEmpty() }.getOrDefault("")
                val paras = textToParagraphs(raw, dropPageNumbers = true)
                if (paras.isNotEmpty()) {
                    textPages++
                    allParas.addAll(paras)
                }
            }
            android.util.Log.w("OpenReader", "PDF '$title': $pageCount pages ($textPages with text), ${allParas.size} paragraphs")
            val chapters = if (allParas.isNotEmpty()) listOf(ReaderChapter(title, allParas)) else emptyList()
            return Triple(title, author, chapters)
        }
    }

    /** Detects UTF-8 / UTF-16LE / UTF-16BE BOMs so Windows/macOS text files never turn into garbled characters. */
    internal fun decodeTextFile(file: File): String {
        val bytes = file.readBytes()
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        val offset = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
        val utf8 = String(bytes, offset, bytes.size - offset, Charsets.UTF_8)
        // Fall back to Windows-1252 if UTF-8 produced replacement chars
        return if ('\uFFFD' in utf8) String(bytes, offset, bytes.size - offset, Charset.forName("windows-1252")) else utf8
    }

    internal fun looksBinary(s: String): Boolean {
        val sample = s.take(1024)
        if (sample.isEmpty()) return false
        val bad = sample.count { ch -> ch.code < 32 && ch != '\n' && ch != '\r' && ch != '\t' }
        return bad.toFloat() / sample.length > 0.08f
    }

    /** Cleans RTF control words/groups into plain readable text. */
    internal fun stripRtf(rtf: String): String {
        val s = rtf
            .replace(Regex("""\{\\\*[^{}]*\}"""), "")
            .replace(Regex("""\\par\b|\\line\b"""), "\n\n")
            .replace(Regex("""\\tab\b"""), " ")
            .replace(Regex("""\\'([0-9a-fA-F]{2})""")) { m -> m.groupValues[1].toInt(16).toChar().toString() }
            .replace(Regex("""\\u(-?\d+)\??""")) { m ->
                val code = m.groupValues[1].toIntOrNull() ?: 32
                (if (code < 0) code + 65536 else code).toChar().toString()
            }
            .replace(Regex("""\\[a-zA-Z]+-?\d*\s?"""), "")
            .replace("{", "").replace("}", "")
        return s
    }

    /**
     * Turns raw text (from PDF, TXT, MD, RTF, or clipboard) into clean, naturally flowing paragraphs:
     * - Dehyphenates broken words across line wraps ("some-\nthing" -> "something")
     * - Merges hard-wrapped mid-sentence lines into proper paragraphs
     * - Strips stray control chars, markdown symbols, and isolated page numbers
     */
    fun textToParagraphs(raw: String, dropPageNumbers: Boolean = false): List<String> {
        var s = raw
            .replace("\uFEFF", "")
            .replace("\u00AD", "") // soft hyphen
            .replace("\uFFFD", "") // replacement char from bad font encodings
            .replace("\uFB00", "ff").replace("\uFB01", "fi").replace("\uFB02", "fl")
            .replace("\uFB03", "ffi").replace("\uFB04", "ffl")
            .replace(Regex("[\\uE000-\\uF8FF]"), "") // private-use PDF icon glyphs
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]"), " ")
            // Collapse PDF Table-of-Contents dot leaders ("Chapter 1 . . . . . . . 14" -> "Chapter 1 — 14")
            .replace(Regex("(?:\\.\\s*){4,}"), " — ")
            .replace(Regex("(?:…\\s*){2,}"), " — ")
            .replace(Regex("(?:·\\s*){4,}"), " — ")
            .replace(Regex("(?:_\\s*){4,}"), " ")
            // Dehyphenate words split across a line wrap
            .replace(Regex("([A-Za-z])-\\n([a-z])"), "$1$2")
            .trim()
        if (s.isEmpty()) return emptyList()

        val rawLines = s.split('\n')
        val paragraphs = ArrayList<String>()
        val buf = StringBuilder()

        fun flush() {
            val clean = buf.toString()
                .replace(Regex("(?m)^#{1,6}\\s+"), "")
                .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
                .replace(Regex("__([^_]+)__"), "$1")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (clean.isNotEmpty()) paragraphs += clean
            buf.clear()
        }

        for (lineRaw in rawLines) {
            val line = lineRaw.trim()
            if (line.isEmpty()) {
                flush()
                continue
            }
            // Skip lone page numbers like "14" or "- 14 -" in PDFs
            if (dropPageNumbers && Regex("^[-–—\\s]*\\d{1,4}[-–—\\s]*$").matches(line)) continue

            if (buf.isEmpty()) {
                buf.append(line)
            } else {
                val prev = buf.toString().trimEnd()
                val endsSentence = prev.endsWith('.') || prev.endsWith('!') || prev.endsWith('?') ||
                    prev.endsWith(':') || prev.endsWith('”') || prev.endsWith('"')
                val startsNewBlock = line.startsWith("•") || line.startsWith("- ") || line.startsWith("* ") ||
                    Regex("^(Chapter|CHAPTER|Part|PART|Section)\\b").containsMatchIn(line)
                // If the previous line was short and ended a sentence, or this starts a bullet/heading, break paragraph;
                // otherwise unwrap the hard line break smoothly into the same paragraph!
                if (startsNewBlock || (endsSentence && prev.length < 72)) {
                    flush()
                    buf.append(line)
                } else {
                    buf.append(' ').append(line)
                }
            }
        }
        flush()
        return splitLongParagraphs(paragraphs)
    }

    /** Keeps highlighted sections bite-sized (~380 chars max) so TTS stays snappy and highlighting follows smoothly. */
    internal fun splitLongParagraphs(paragraphs: List<String>, maxLen: Int = 380): List<String> {
        val out = ArrayList<String>(paragraphs.size)
        val sentenceSplit = Regex("(?<=[.!?\"”])\\s+(?=[A-Z0-9\"“‘(])")
        for (p in paragraphs) {
            val clean = p.replace(Regex("\\s+"), " ").trim()
            if (clean.isEmpty()) continue
            if (clean.length <= maxLen) { out += clean; continue }
            val sentences = clean.split(sentenceSplit)
            val buf = StringBuilder()
            for (s in sentences) {
                if (buf.isNotEmpty() && buf.length + s.length + 1 > maxLen) {
                    out += buf.toString().trim()
                    buf.clear()
                }
                if (buf.isNotEmpty()) buf.append(' ')
                buf.append(s)
            }
            if (buf.isNotEmpty()) out += buf.toString().trim()
        }
        return out
    }

    internal fun parseDocx(file: File, maxEntryBytes: Long = MAX_DOCX_ENTRY_BYTES): List<String> {
        val xmlBytes = ZipFile(file).use { z ->
            val e = z.getEntry("word/document.xml") ?: throw IllegalStateException("Not a valid DOCX file")
            readBoundedBytes(z.getInputStream(e), maxEntryBytes, "word/document.xml")
        }
        val xml = String(xmlBytes, Charsets.UTF_8)
        val doc = Jsoup.parse(xml, "", org.jsoup.parser.Parser.xmlParser())
        val out = ArrayList<String>()
        for (p in doc.select("w|p, p")) {
            val line = p.text().replace(Regex("\\s+"), " ").trim()
            if (line.isNotEmpty()) out += line
        }
        return out
    }

    internal fun parseEpub(
        file: File,
        fallbackTitle: String,
        maxEntryBytes: Long = MAX_EPUB_ENTRY_BYTES,
        maxTotalBytes: Long = MAX_EPUB_TOTAL_BYTES,
    ): Triple<String, String, List<ReaderChapter>> {
        ZipFile(file).use { z ->
            var totalRead = 0L
            fun readStr(path: String): String? {
                val e = z.getEntry(path) ?: z.getEntry(path.trimStart('/')) ?: return null
                // Zip-bomb protection: per-entry cap AND a cumulative cap across all entries read.
                val bytes = readBoundedBytes(z.getInputStream(e), maxEntryBytes, path)
                totalRead += bytes.size
                if (totalRead > maxTotalBytes) {
                    throw IllegalStateException("EPUB is too large (max ${maxTotalBytes / (1024 * 1024)} MB decompressed)")
                }
                return String(bytes, Charsets.UTF_8)
            }
            val container = readStr("META-INF/container.xml") ?: ""
            val opfPath = Regex("""full-path\s*=\s*["']([^"']+)["']""").find(container)?.groupValues?.get(1)
                ?: z.entries().asSequence().map { it.name }.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
                ?: throw IllegalStateException("Not a valid EPUB book")
            val opfDir = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            val opf = readStr(opfPath) ?: throw IllegalStateException("Missing EPUB spine")

            val opfDoc = Jsoup.parse(opf, "", org.jsoup.parser.Parser.xmlParser())
            val title = opfDoc.selectFirst("dc|title, title")?.text()?.trim()?.ifBlank { fallbackTitle } ?: fallbackTitle
            val author = opfDoc.selectFirst("dc|creator, creator")?.text()?.trim().orEmpty()

            val manifest = HashMap<String, String>()
            for (item in opfDoc.select("manifest > item, item")) {
                val id = item.attr("id")
                val href = item.attr("href")
                if (id.isNotBlank() && href.isNotBlank()) {
                    manifest[id] = runCatching { java.net.URLDecoder.decode(href, "UTF-8") }.getOrDefault(href)
                }
            }
            val spineIds = opfDoc.select("spine > itemref, itemref").map { it.attr("idref") }.filter { it.isNotBlank() }
            val htmlPaths = spineIds.mapNotNull { manifest[it] }
                .map { if (it.startsWith("/")) it.drop(1) else opfDir + it }
                .ifEmpty {
                    z.entries().asSequence().map { it.name }
                        .filter { it.endsWith(".xhtml", true) || it.endsWith(".html", true) || it.endsWith(".htm", true) }
                        .sorted().toList()
                }

            val chapters = ArrayList<ReaderChapter>()
            for (path in htmlPaths) {
                val raw = readStr(path) ?: continue
                val doc = Jsoup.parse(raw)
                val paras = splitLongParagraphs(extractJsoupParagraphs(doc))
                if (paras.isEmpty()) continue
                val heading = doc.selectFirst("h1, h2, h3")?.text()?.trim()?.take(60)?.takeIf { it.isNotBlank() }
                    ?: doc.title().trim().take(60).takeIf { it.isNotBlank() && !it.equals(title, true) }
                    ?: "Chapter ${chapters.size + 1}"
                chapters += ReaderChapter(heading, paras)
            }
            return Triple(title, author, chapters)
        }
    }

    internal fun htmlToParagraphs(html: String): List<String> = extractJsoupParagraphs(Jsoup.parse(html))

    private fun extractJsoupParagraphs(doc: org.jsoup.nodes.Document): List<String> {
        doc.select("script, style, nav, head, noscript, svg").remove()
        val out = ArrayList<String>()
        val blocks = doc.body()?.select("p, h1, h2, h3, h4, h5, h6, li, blockquote")
        if (!blocks.isNullOrEmpty()) {
            for (el in blocks) {
                // Skip container elements that wrap other selected block elements
                if (el.select("p, h1, h2, h3, h4, h5, h6, li, blockquote").size > 1) continue
                val text = el.text().replace(Regex("\\s+"), " ").trim()
                if (text.isNotEmpty()) out += text
            }
        }
        if (out.isEmpty()) {
            val bodyText = doc.body()?.wholeText().orEmpty()
            return textToParagraphs(bodyText)
        }
        return out
    }
}
