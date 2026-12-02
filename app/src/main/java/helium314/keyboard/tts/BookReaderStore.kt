// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Open Reader (test 404, Jarrod): NaturalReader-style offline book & text library.
 * Parses EPUB, DOCX, TXT, MD, HTML, and pasted text into chapters and bite-sized paragraphs,
 * and remembers your exact reading position per book in files/reader/.
 */
data class ReaderChapter(val title: String, val paragraphs: List<String>)

data class ReaderBook(
    val id: String,
    val title: String,
    val author: String = "",
    val chapterIndex: Int = 0,
    val paragraphIndex: Int = 0,
    val chapterCount: Int = 1,
    val totalParagraphs: Int = 0,
    val updatedAt: Long = System.currentTimeMillis(),
)

object BookReaderStore {
    private fun dir(ctx: Context) = File(ctx.filesDir, "reader").apply { mkdirs() }
    private fun indexFile(ctx: Context) = File(dir(ctx), "library.json")
    private fun contentFile(ctx: Context, id: String) = File(dir(ctx), "book_$id.json")

    fun list(ctx: Context): List<ReaderBook> = runCatching {
        val f = indexFile(ctx)
        if (!f.isFile) return emptyList()
        val arr = JSONArray(f.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            ReaderBook(
                id = o.getString("id"),
                title = o.optString("title", "Untitled"),
                author = o.optString("author", ""),
                chapterIndex = o.optInt("ch", 0),
                paragraphIndex = o.optInt("p", 0),
                chapterCount = o.optInt("chCount", 1),
                totalParagraphs = o.optInt("total", 0),
                updatedAt = o.optLong("at", 0L),
            )
        }.sortedByDescending { it.updatedAt }
    }.getOrDefault(emptyList())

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
                .put("at", b.updatedAt))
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
                title = o.optString("t", "Chapter ${i + 1}"),
                paragraphs = (0 until ps.length()).map { ps.getString(it) },
            )
        }
    }.getOrDefault(emptyList())

    fun addBook(ctx: Context, title: String, author: String, chapters: List<ReaderChapter>): ReaderBook {
        val clean = chapters.map { it.copy(paragraphs = it.paragraphs.filter { p -> p.isNotBlank() }) }
            .filter { it.paragraphs.isNotEmpty() }
            .ifEmpty { listOf(ReaderChapter("Text", listOf("(Empty document)"))) }
        val id = System.currentTimeMillis().toString(36) + "_" + (100..999).random()
        val arr = JSONArray()
        for (ch in clean) {
            arr.put(JSONObject().put("t", ch.title).put("p", JSONArray(ch.paragraphs)))
        }
        contentFile(ctx, id).writeText(arr.toString())
        val book = ReaderBook(
            id = id,
            title = title.trim().ifBlank { "Untitled" },
            author = author.trim(),
            chapterIndex = 0,
            paragraphIndex = 0,
            chapterCount = clean.size,
            totalParagraphs = clean.sumOf { it.paragraphs.size },
            updatedAt = System.currentTimeMillis(),
        )
        saveIndex(ctx, listOf(book) + list(ctx))
        return book
    }

    fun updateProgress(ctx: Context, id: String, chapterIndex: Int, paragraphIndex: Int) {
        val books = list(ctx).map {
            if (it.id == id) it.copy(chapterIndex = chapterIndex, paragraphIndex = paragraphIndex, updatedAt = System.currentTimeMillis()) else it
        }
        saveIndex(ctx, books)
    }

    fun delete(ctx: Context, id: String) {
        contentFile(ctx, id).delete()
        saveIndex(ctx, list(ctx).filter { it.id != id })
    }

    // ---- parsers: EPUB, DOCX, HTML, TXT/MD, pasted text ----

    fun importUri(ctx: Context, uri: Uri): ReaderBook {
        val displayName = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Imported book"
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val baseTitle = displayName.substringBeforeLast('.').ifBlank { displayName }
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Couldn't read that file")
        return when (ext) {
            "epub" -> {
                val (t, a, chs) = parseEpub(bytes, baseTitle)
                addBook(ctx, t, a, chs)
            }
            "docx" -> {
                val paras = parseDocx(bytes)
                addBook(ctx, baseTitle, "", listOf(ReaderChapter(baseTitle, splitLongParagraphs(paras))))
            }
            "html", "htm" -> {
                val paras = htmlToParagraphs(bytes.toString(Charsets.UTF_8))
                addBook(ctx, baseTitle, "", listOf(ReaderChapter(baseTitle, splitLongParagraphs(paras))))
            }
            else -> {
                val text = bytes.toString(Charsets.UTF_8)
                addBook(ctx, baseTitle, "", listOf(ReaderChapter(baseTitle, textToParagraphs(text))))
            }
        }
    }

    fun fromPastedText(ctx: Context, title: String, text: String): ReaderBook {
        val paras = textToParagraphs(text)
        val autoTitle = title.trim().ifBlank {
            paras.firstOrNull()?.take(48)?.trim()?.let { if (it.length == 48) "$it…" else it } ?: "Pasted text"
        }
        return addBook(ctx, autoTitle, "", listOf(ReaderChapter(autoTitle, paras)))
    }

    /** Splits plain text into clean, readable paragraphs (splitting giant walls of text at sentence boundaries). */
    fun textToParagraphs(raw: String): List<String> {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (normalized.isEmpty()) return emptyList()
        val rawBlocks = if ("\n\n" in normalized) normalized.split(Regex("\n\\s*\n+")) else normalized.split('\n')
        val cleaned = rawBlocks.map { block ->
            block.replace(Regex("(?m)^#{1,6}\\s+"), "")
                .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
                .replace(Regex("\\s+"), " ")
                .trim()
        }.filter { it.isNotEmpty() }
        return splitLongParagraphs(cleaned)
    }

    /** Keeps highlighted sections bite-sized (~380 chars max) so TTS stays snappy and highlighting follows smoothly. */
    private fun splitLongParagraphs(paragraphs: List<String>, maxLen: Int = 380): List<String> {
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

    private fun parseDocx(bytes: ByteArray): List<String> {
        val xml = unzipEntry(bytes, "word/document.xml")?.toString(Charsets.UTF_8)
            ?: throw IllegalStateException("Not a valid DOCX file")
        val out = ArrayList<String>()
        val pRegex = Regex("<w:p[\\s>].*?</w:p>", RegexOption.DOT_MATCHES_ALL)
        val tRegex = Regex("<w:t[^>]*>(.*?)</w:t>", RegexOption.DOT_MATCHES_ALL)
        for (m in pRegex.findAll(xml)) {
            val sb = StringBuilder()
            for (t in tRegex.findAll(m.value)) sb.append(decodeEntities(t.groupValues[1]))
            val line = sb.toString().replace(Regex("\\s+"), " ").trim()
            if (line.isNotEmpty()) out += line
        }
        return out
    }

    private fun parseEpub(bytes: ByteArray, fallbackTitle: String): Triple<String, String, List<ReaderChapter>> {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory) entries[e.name.replace('\\', '/')] = z.readBytes()
                z.closeEntry()
            }
        }
        val container = entries["META-INF/container.xml"]?.toString(Charsets.UTF_8) ?: ""
        val opfPath = Regex("""full-path\s*=\s*["']([^"']+)["']""").find(container)?.groupValues?.get(1)
            ?: entries.keys.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
            ?: throw IllegalStateException("Not a valid EPUB book")
        val opfDir = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val opf = entries[opfPath]?.toString(Charsets.UTF_8) ?: throw IllegalStateException("Missing EPUB spine")

        val title = Regex("<dc:title[^>]*>(.*?)</dc:title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(opf)?.groupValues?.get(1)?.let(::stripTags)?.trim()?.ifBlank { fallbackTitle } ?: fallbackTitle
        val author = Regex("<dc:creator[^>]*>(.*?)</dc:creator>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(opf)?.groupValues?.get(1)?.let(::stripTags)?.trim().orEmpty()

        // Map manifest id -> href
        val manifest = HashMap<String, String>()
        val itemRegex = Regex("<item\\b[^>]+>", RegexOption.IGNORE_CASE)
        val idAttr = Regex("""\bid\s*=\s*["']([^"']+)["']""")
        val hrefAttr = Regex("""\bhref\s*=\s*["']([^"']+)["']""")
        for (m in itemRegex.findAll(opf)) {
            val id = idAttr.find(m.value)?.groupValues?.get(1) ?: continue
            val href = hrefAttr.find(m.value)?.groupValues?.get(1) ?: continue
            manifest[id] = java.net.URLDecoder.decode(href, "UTF-8")
        }

        // Read spine order
        val spineIds = Regex("""<itemref\b[^>]*\bidref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(opf).map { it.groupValues[1] }.toList()
        val htmlPaths = spineIds.mapNotNull { manifest[it] }
            .map { if (it.startsWith("/")) it.drop(1) else opfDir + it }
            .ifEmpty { entries.keys.filter { it.endsWith(".xhtml", true) || it.endsWith(".html", true) || it.endsWith(".htm", true) }.sorted() }

        val chapters = ArrayList<ReaderChapter>()
        for ((idx, path) in htmlPaths.withIndex()) {
            val raw = entries[path]?.toString(Charsets.UTF_8) ?: continue
            val paras = splitLongParagraphs(htmlToParagraphs(raw))
            if (paras.isEmpty()) continue
            val heading = Regex("<h[1-3][^>]*>(.*?)</h[1-3]>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(raw)?.groupValues?.get(1)?.let(::stripTags)?.trim()?.take(60)
                ?.takeIf { it.isNotBlank() }
                ?: Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .find(raw)?.groupValues?.get(1)?.let(::stripTags)?.trim()?.take(60)
                    ?.takeIf { it.isNotBlank() && !it.equals(title, true) }
                ?: "Chapter ${chapters.size + 1}"
            chapters += ReaderChapter(heading, paras)
        }
        return Triple(title, author, chapters)
    }

    private fun htmlToParagraphs(html: String): List<String> {
        var s = html
            .replace(Regex("<script\\b[^>]*>.*?</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("<style\\b[^>]*>.*?</style>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("<head\\b[^>]*>.*?</head>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
        val out = ArrayList<String>()
        val blockRegex = Regex("<(p|h[1-6]|li|blockquote)\\b[^>]*>(.*?)</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        for (m in blockRegex.findAll(s)) {
            val text = stripTags(m.groupValues[2]).replace(Regex("\\s+"), " ").trim()
            if (text.isNotEmpty()) out += text
        }
        if (out.isEmpty()) {
            val fallback = stripTags(s.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n"))
            return textToParagraphs(fallback)
        }
        return out
    }

    private fun stripTags(s: String): String = decodeEntities(s.replace(Regex("<[^>]+>"), " "))

    private fun decodeEntities(s: String): String = s
        .replace("&nbsp;", " ").replace("&#160;", " ")
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")
        .replace("&mdash;", "—").replace("&ndash;", "–").replace("&hellip;", "…")
        .replace("&ldquo;", "“").replace("&rdquo;", "”").replace("&lsquo;", "‘").replace("&rsquo;", "’")
        .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: "" }
        .replace(Regex("&#x([0-9a-fA-F]+);")) { m -> m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: "" }

    private fun unzipEntry(bytes: ByteArray, target: String): ByteArray? {
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.name.equals(target, ignoreCase = true)) return z.readBytes()
                z.closeEntry()
            }
        }
        return null
    }
}
