// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import com.github.luben.zstd.ZstdInputStream
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.tukaani.xz.XZInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Open Search (test 455): pure-Kotlin native openZIM v5 / v6.x offline archive reader.
 *
 * Reads standard Kiwix .zim files directly on Android with zero GPL-incompatible binaries:
 * - ZIM v5 (header titlePtrPos, 'A' namespace) AND modern 2026 ZIM v6.1-6.3
 *   ('X/listing/titleOrdered/v1' title table, 'C' content namespace, 'M' metadata)
 * - Uncompressed, XZ/LZMA2 (org.tukaani:xz, Public Domain), and Zstd (zstd-jni, BSD-2-Clause) clusters
 * - Standard 4-byte and extended 8-byte cluster blob offset tables
 * - O(log N) binary search over hundreds of thousands of offline titles in < 5 ms
 */
class ZimReader private constructor(
    val file: File,
    private val raf: RandomAccessFile,
    val majorVersion: Int,
    val minorVersion: Int,
    val articleCount: Int,
    val clusterCount: Int,
    private val urlPtrPos: Long,
    private val clusterPtrPos: Long,
    val mainPageIndex: Int,
    val mimeTypes: List<String>,
    val title: String,
    val description: String,
    val date: String,
    val language: String,
    val displayArticleCount: Int,
    private val titleTableFileOffset: Long,
    private val titleTableInMemory: ByteArray?,
    val titleTableCount: Int,
) : Closeable {

    data class DirEntry(
        val index: Int,
        val mimeType: Int,
        val namespace: Char,
        val url: String,
        val title: String,
        val clusterNumber: Int,
        val blobNumber: Int,
        val redirectIndex: Int,
    ) {
        val isRedirect: Boolean get() = mimeType == 0xFFFF
        val displayTitle: String get() = title.ifBlank { url.substringAfterLast('/').replace('_', ' ') }
    }

    data class SearchHit(
        val moduleFile: File,
        val moduleName: String,
        val entryIndex: Int,
        val title: String,
        val url: String,
        val namespace: Char,
        val score: Int,
    )

    sealed class ArticleBlock {
        data class Heading(val level: Int, val text: String) : ArticleBlock()
        data class Paragraph(val text: String) : ArticleBlock()
        data class Bullet(val text: String) : ArticleBlock()
    }

    data class ArticleLink(val label: String, val targetUrl: String)

    data class ArticleContent(
        val moduleFile: File,
        val moduleName: String,
        val entryIndex: Int,
        val title: String,
        val url: String,
        val namespace: Char,
        val blocks: List<ArticleBlock>,
        val plainTextForReader: String,
        val links: List<ArticleLink>,
    )

    private val lock = Any()

    // Set under `lock` by close(); every public read/search entry point checks it first so
    // post-close() calls return null / emptyList() instead of touching a closed RandomAccessFile.
    private var closed = false

    /** Decompressed cluster bytes + the cluster's extended-offset flag, cached together so LRU
     *  eviction and close() can never desynchronise two parallel maps. */
    private data class CachedCluster(val data: ByteArray, val extended: Boolean)

    // Small LRU cache of decompressed cluster bytes so opening nearby articles is instant
    private val clusterCache = object : LinkedHashMap<Int, CachedCluster>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, CachedCluster>?): Boolean = size > 5
    }

    fun readEntry(index: Int): DirEntry? = synchronized(lock) {
        if (closed) return@synchronized null
        try {
            readEntryLocked(raf, urlPtrPos, articleCount, index)
        } catch (_: IOException) {
            null
        }
    }

    fun search(rawQuery: String, maxResults: Int = 25): List<SearchHit> {
        val topics = extractSmartTopics(rawQuery)
        return searchByTopics(rawQuery, topics, maxResults)
    }

    /**
     * Smart multi-topic offline search (test 457): handles both short keywords ("Vitamin D") and
     * natural-language questions ("how to find water if I'm lost in the desert") by probing
     * stop-word-filtered keywords, bigrams, and optional AI-generated encyclopedia topics.
     */
    fun searchByTopics(rawQuery: String, topics: List<String>, maxResults: Int = 25): List<SearchHit> =
        try {
            searchByTopicsGuarded(rawQuery, topics, maxResults)
        } catch (_: IOException) {
            emptyList()
        }

    private fun searchByTopicsGuarded(rawQuery: String, topics: List<String>, maxResults: Int): List<SearchHit> {
        val query = rawQuery.trim()
        if ((query.isEmpty() && topics.isEmpty()) || titleTableCount <= 0) return emptyList()
        val qLower = query.lowercase()
        val keywords = extractKeywords(query)
        val isNaturalQuestion = isNaturalQuestionQuery(qLower)

        val candidateIndices = LinkedHashSet<Int>(maxResults * 5)

        synchronized(lock) {
            if (closed) return emptyList()
            val prefixes = LinkedHashSet<String>()
            // 1. Direct query variants (important for short exact lookups like "Magnesium" or "Vitamin D")
            if (query.isNotEmpty() && !isNaturalQuestion) {
                prefixes += query
                prefixes += query.replaceFirstChar { it.uppercaseChar() }
                prefixes += toTitleCase(query)
                prefixes += query.uppercase()
                prefixes += qLower
            }
            // 2. Smart topics (either AI-generated or keyword/concept-expanded)
            for (topic in topics) {
                val t = topic.trim()
                if (t.length < 2) continue
                prefixes += t
                prefixes += t.replaceFirstChar { it.uppercaseChar() }
                prefixes += toTitleCase(t)
                if (t.length <= 5 && t.all { it.isLetter() }) prefixes += t.uppercase()
            }
            // 3. Individual meaningful keywords (after stripping filler words like "how", "to", "if", "i'm", "the")
            for (kw in keywords) {
                prefixes += kw.replaceFirstChar { it.uppercaseChar() }
                if (kw.length <= 5) prefixes += kw.uppercase()
            }

            val perPrefixLimit = if (prefixes.size <= 5) 32 else 18
            for (prefix in prefixes) {
                if (prefix.isBlank()) continue
                collectPrefixMatchesLocked(prefix, perPrefixLimit, candidateIndices)
                if (candidateIndices.size >= maxResults * 10) break
            }

            // 4. For compact-to-medium archives (<= SUBSTRING_SCAN_MAX_TITLES: Appropedia, Military Medicine, Cooking Q&A ~59k, WikiVet),
            //    also run a fast time-capped substring scan using meaningful keywords!
            if (candidateIndices.size < maxResults * 2 && titleTableCount <= SUBSTRING_SCAN_MAX_TITLES && keywords.isNotEmpty()) {
                val deadline = System.currentTimeMillis() + SUBSTRING_SCAN_BUDGET_MS
                val minMatch = if (keywords.size >= 3) 2 else 1
                for (pos in 0 until titleTableCount) {
                    if ((pos and 255) == 0 && System.currentTimeMillis() > deadline) break
                    val entryIdx = readTitleIndexLocked(pos)
                    if (entryIdx < 0 || entryIdx in candidateIndices) continue
                    val e = readEntryLocked(raf, urlPtrPos, articleCount, entryIdx) ?: continue
                    val tLower = e.displayTitle.lowercase()
                    val matchedCount = keywords.count { tLower.contains(it) }
                    if (matchedCount >= minMatch) {
                        candidateIndices += entryIdx
                        if (candidateIndices.size >= maxResults * 4) break
                    }
                }
            }

            val topicLowers = topics.map { it.trim().lowercase() }.filter { it.length >= 2 }
            val topicWords = topicLowers.flatMap { extractKeywords(it) }.distinct()
            // Query and topic keyword lists share words (e.g. "water"); only count DISTINCT words for the
            // natural-question bonus so a generic 1-word title can't double-count an overlap and win +180.
            val distinctQueryAndTopicWords = (keywords + topicWords).distinct()

            // 5. Filter to HTML content entries & rank by topic/keyword relevance (demoting pop-culture noise on questions)
            val results = ArrayList<SearchHit>(min(candidateIndices.size, maxResults * 3))
            val seenTargets = HashSet<Int>()

            for (idx in candidateIndices) {
                val raw = readEntryLocked(raf, urlPtrPos, articleCount, idx) ?: continue
                if (raw.namespace != 'C' && raw.namespace != 'A') continue
                val resolved = resolveRedirectLocked(raw) ?: continue
                if (!isHtmlMime(resolved.mimeType)) continue
                if (!seenTargets.add(resolved.index)) continue

                val disp = raw.displayTitle.trim()
                if (disp.isBlank() || disp.startsWith("_")) continue
                val dLower = disp.lowercase()

                var score = 0
                if (dLower == qLower) score += 1200
                else if (!isNaturalQuestion && dLower.startsWith(qLower)) score += 850

                // Strong reward for exact/prefix match on AI or expanded topics
                val exactTopicIdx = topicLowers.indexOfFirst { dLower == it }
                if (exactTopicIdx >= 0) {
                    score += 950 - exactTopicIdx * 25
                } else {
                    val prefixTopicIdx = topicLowers.indexOfFirst { dLower.startsWith(it) }
                    if (prefixTopicIdx >= 0) score += 620 - prefixTopicIdx * 20
                }

                // Reward matching distinct keywords from user's question + expanded topics
                val qHits = keywords.count { containsWordOrStem(dLower, it) }
                val tHits = topicWords.count { containsWordOrStem(dLower, it) }
                score += qHits * 220 + tHits * 95
                if (keywords.size >= 2 && qHits >= 2) score += 260
                // Natural questions: strongly prefer concrete multi-word article matches over single-word titles
                val distinctWordHits = distinctQueryAndTopicWords.count { containsWordOrStem(dLower, it) }
                if (isNaturalQuestion && (topicLowers.any { it.contains(' ') && containsWordOrStem(dLower, it) } || distinctWordHits >= 2)) {
                    score += 180
                }

                if (score <= 0) continue

                // Demote pop-culture / unrelated disambiguation titles when asking practical questions
                if (isNaturalQuestion && isPopCultureNoise(dLower)) {
                    score -= 480
                }
                // Slight preference for concise canonical titles over overly long obscure sub-pages
                score -= min(disp.length, 100)

                if (score <= 0) continue

                results += SearchHit(
                    moduleFile = file,
                    moduleName = title,
                    entryIndex = resolved.index,
                    title = disp,
                    url = resolved.url,
                    namespace = resolved.namespace,
                    score = score,
                )
            }

            // 6. Bounded full-text fallback for small packs: when nothing matched any title,
            //    scan HTML article bodies so handbook-style packs (e.g. Military Medicine /
            //    irp.fas.org field manuals) still find a keyword like "tourniquet" mentioned
            //    inside the body text. Capped at 120 HTML entries, a 350 ms time budget and
            //    32 KiB per blob, only for small archives (1..2000 articles).
            if (results.isEmpty() && articleCount in 1..2000 && keywords.isNotEmpty()) {
                val bodyDeadline = System.currentTimeMillis() + 350L
                var scannedHtml = 0
                for (pos in 0 until titleTableCount) {
                    if (scannedHtml >= 120) break
                    if (System.currentTimeMillis() > bodyDeadline) break
                    val entryIdx = readTitleIndexLocked(pos)
                    if (entryIdx < 0) continue
                    val raw = readEntryLocked(raf, urlPtrPos, articleCount, entryIdx) ?: continue
                    if (raw.namespace != 'C' && raw.namespace != 'A') continue
                    val resolved = resolveRedirectLocked(raw) ?: continue
                    if (!isHtmlMime(resolved.mimeType)) continue
                    if (!seenTargets.add(resolved.index)) continue
                    val disp = raw.displayTitle.trim()
                    if (disp.isBlank() || disp.startsWith("_")) continue
                    scannedHtml++
                    val blob = readBlobLocked(resolved.clusterNumber, resolved.blobNumber) ?: continue
                    val bodyLower = String(blob, 0, minOf(blob.size, 32_768), Charsets.ISO_8859_1).lowercase()
                    val matchedWords = keywords.count { bodyLower.contains(it) }
                    if (matchedWords >= 1) {
                        results += SearchHit(
                            moduleFile = file,
                            moduleName = title,
                            entryIndex = resolved.index,
                            title = disp,
                            url = resolved.url,
                            namespace = resolved.namespace,
                            score = 380 + matchedWords * 80,
                        )
                    }
                }
            }

            return results
                .sortedWith(compareByDescending<SearchHit> { it.score }.thenBy { it.title.length })
                .take(maxResults)
        }
    }

    /**
     * Reads the highest-signal paragraphs from an article matching [keywords], ideal for
     * feeding grounded offline facts to Qwen RAG or displaying a concise preview snippet.
     */
    fun readRelevantExcerpt(entryIndex: Int, keywords: List<String>, maxChars: Int = 900): String {
        val article = readArticle(entryIndex) ?: return ""
        val paragraphs = article.blocks.mapNotNull { b ->
            when (b) {
                is ArticleBlock.Paragraph -> b.text
                is ArticleBlock.Bullet -> "• ${b.text}"
                is ArticleBlock.Heading -> null
            }
        }.filter { it.length >= 25 }
        if (paragraphs.isEmpty()) return article.plainTextForReader.take(maxChars)

        val kw = keywords.map { it.lowercase() }.filter { it.length >= 2 }.distinct()
        val scored = paragraphs.mapIndexed { idx, p ->
            val pl = p.lowercase()
            val hits = kw.count { pl.contains(it) }
            // Keep intro paragraph + highest keyword-density paragraphs
            val bonus = if (idx == 0) 2 else if (idx == 1) 1 else 0
            Triple(idx, hits * 3 + bonus, p)
        }

        val ranked = scored
            .sortedWith(compareByDescending<Triple<Int, Int, String>> { it.second }.thenBy { it.first })
            .take(5)

        // R13-1: Pack highest-scoring keyword paragraphs first so a long intro paragraph never
        // starves deep keyword hits, then re-sort the chosen slices back into document order.
        val chosen = ArrayList<Pair<Int, String>>(ranked.size)
        var used = 0
        for ((idx, _, p) in ranked) {
            val sep = if (chosen.isNotEmpty()) 1 else 0
            if (used + sep + p.length <= maxChars) {
                chosen += idx to p
                used += sep + p.length
            } else {
                val rem = maxChars - used - sep
                if (rem > 80) {
                    chosen += idx to (p.take(rem - 1) + '…')
                    used = maxChars
                }
                if (used >= maxChars - 80) break
            }
        }
        chosen.sortBy { it.first }

        val sb = StringBuilder(maxChars + 64)
        for ((_, text) in chosen) {
            if (sb.isNotEmpty()) sb.append("\n")
            sb.append(text)
        }
        return sb.toString().trim()
    }

    /** Returns a small sample of interesting starting articles (Main Page + first few readable entries). */
    fun sampleArticles(limit: Int = 8): List<SearchHit> = synchronized(lock) {
        if (closed) return@synchronized emptyList()
        try {
            val out = ArrayList<SearchHit>(limit)
            val seen = HashSet<Int>()

            // The header-declared main page is the pack author's explicit starting point, so it
            // is always included first (score 999). Boilerplate/foreign titles are filtered out
            // of the sampled list below instead.
            if (mainPageIndex in 0 until articleCount) {
                val mp = readEntryLocked(raf, urlPtrPos, articleCount, mainPageIndex)
                val resolved = mp?.let { resolveRedirectLocked(it) }
                if (resolved != null && isHtmlMime(resolved.mimeType) && seen.add(resolved.index)) {
                    out += SearchHit(file, title, resolved.index, resolved.displayTitle, resolved.url, resolved.namespace, 999)
                }
            }

            if (titleTableCount > 0) {
                val step = (titleTableCount / (limit + 2).coerceAtLeast(1)).coerceAtLeast(1)
                var pos = step / 2
                while (pos < titleTableCount && out.size < limit) {
                    val idx = readTitleIndexLocked(pos)
                    val raw = readEntryLocked(raf, urlPtrPos, articleCount, idx)
                    val resolved = raw?.let { resolveRedirectLocked(it) }
                    if (resolved != null &&
                        (resolved.namespace == 'C' || resolved.namespace == 'A') &&
                        isHtmlMime(resolved.mimeType) &&
                        seen.add(resolved.index)
                    ) {
                        val label = resolved.displayTitle.trim()
                        if (isUsefulBrowseTitle(label, resolved.url)) {
                            out += SearchHit(file, title, resolved.index, label, resolved.url, resolved.namespace, 500)
                            pos += step
                            continue
                        }
                        // Rejected (boilerplate / foreign / noise): probe the next few entries
                        // one-by-one before resuming the wide step, so the limit still gets
                        // filled with clean guides instead of wiki junk.
                        var probes = 3
                        while (probes > 0 && pos + 1 < titleTableCount && out.size < limit) {
                            pos += 1
                            probes -= 1
                            val pIdx = readTitleIndexLocked(pos)
                            val pRaw = readEntryLocked(raf, urlPtrPos, articleCount, pIdx)
                            val pResolved = pRaw?.let { resolveRedirectLocked(it) }
                            if (pResolved != null &&
                                (pResolved.namespace == 'C' || pResolved.namespace == 'A') &&
                                isHtmlMime(pResolved.mimeType) &&
                                seen.add(pResolved.index)
                            ) {
                                val pLabel = pResolved.displayTitle.trim()
                                if (isUsefulBrowseTitle(pLabel, pResolved.url)) {
                                    out += SearchHit(file, title, pResolved.index, pLabel, pResolved.url, pResolved.namespace, 500)
                                    probes = 0
                                }
                            }
                        }
                    }
                    pos += step
                }
            }
            out
        } catch (_: IOException) {
            emptyList()
        }
    }

    fun readArticle(entryIndex: Int): ArticleContent? = synchronized(lock) {
        if (closed) return@synchronized null
        try {
            val raw = readEntryLocked(raf, urlPtrPos, articleCount, entryIndex) ?: return@synchronized null
            val entry = resolveRedirectLocked(raw) ?: return@synchronized null
            val bytes = readBlobLocked(entry.clusterNumber, entry.blobNumber) ?: return@synchronized null
            val html = bytes.toString(Charsets.UTF_8)
            parseHtmlArticle(entry, html)
        } catch (_: IOException) {
            null
        }
    }

    fun readArticleByHref(currentUrl: String, currentNs: Char, rawHref: String): ArticleContent? = synchronized(lock) {
        if (closed) return@synchronized null
        try {
            val cleanHref = rawHref.substringBefore('#').substringBefore('?').trim()
            if (cleanHref.isEmpty() ||
                cleanHref.startsWith("http://", true) ||
                cleanHref.startsWith("https://", true) ||
                cleanHref.startsWith("mailto:", true)
            ) return@synchronized null

            val decoded = runCatching { URLDecoder.decode(cleanHref, "UTF-8") }.getOrDefault(cleanHref)
            val candidates = LinkedHashSet<Pair<Char, String>>()

            // Resolve relative path against currentUrl
            val resolvedRel = resolveRelativePath(currentUrl, decoded)
            candidates += currentNs to resolvedRel
            candidates += currentNs to decoded.trimStart('/')
            candidates += currentNs to resolvedRel.replace(' ', '_')
            if (decoded.startsWith("../A/") || decoded.startsWith("/A/")) {
                candidates += 'A' to decoded.substringAfter("/A/")
            }
            if (decoded.startsWith("../C/") || decoded.startsWith("/C/")) {
                candidates += 'C' to decoded.substringAfter("/C/")
            }
            if (currentNs == 'C') candidates += 'A' to resolvedRel
            else candidates += 'C' to resolvedRel

            for ((ns, target) in candidates) {
                val found = findByUrlLocked(raf, urlPtrPos, articleCount, ns, target) ?: continue
                val entry = resolveRedirectLocked(found) ?: continue
                if (!isHtmlMime(entry.mimeType)) continue
                val bytes = readBlobLocked(entry.clusterNumber, entry.blobNumber) ?: continue
                return parseHtmlArticle(entry, bytes.toString(Charsets.UTF_8))
            }
            null
        } catch (_: IOException) {
            null
        }
    }

    private fun parseHtmlArticle(entry: DirEntry, html: String): ArticleContent {
        val doc = Jsoup.parse(html)
        val pageTitle = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.title().trim().takeIf { it.isNotBlank() }
            ?: entry.displayTitle

        // Collect useful internal links before pruning navigation
        val linkMap = LinkedHashMap<String, ArticleLink>()
        val contentRoot: Element = doc.selectFirst("main, #content, #mw-content-text, .mw-parser-output, article, body")
            ?: doc.body()

        for (a in contentRoot.select("a[href]")) {
            if (linkMap.size >= 24) break
            val href = a.attr("href").trim()
            val label = a.text().trim()
            if (label.length !in 2..60) continue
            if (href.isEmpty() || href.startsWith("#") || href.startsWith("http", true) || href.startsWith("javascript:", true)) continue
            if (href.endsWith(".png", true) || href.endsWith(".jpg", true) || href.endsWith(".svg", true) || href.endsWith(".css", true)) continue
            if (label.startsWith("[") && label.endsWith("]")) continue
            // R15-2: skip wiki boilerplate / namespace / foreign-language junk links so
            // Related Offline Topics chips stay useful.
            if (!isUsefulBrowseTitle(label, href)) continue
            val key = label.lowercase()
            if (key !in linkMap && key != pageTitle.lowercase()) {
                linkMap[key] = ArticleLink(label, href)
            }
        }

        // Strip scripts, styles, infoboxes, edit tags, citation superscripts, navboxes
        contentRoot.select(
            "script, style, noscript, nav, header, footer, aside, " +
                ".navbox, .vertical-navbox, .sistersitebox, .mw-editsection, " +
                ".reference, sup.reference, .hatnote, .ambox, .mbox-small, " +
                ".toc, #toc, .mw-jump-link, .noprint, .metadata, .catlinks, " +
                "table.infobox, table.wikitable.mw-collapsible, .shortdescription"
        ).remove()

        val blocks = ArrayList<ArticleBlock>(48)
        val readerBuf = StringBuilder(2048)
        readerBuf.append(pageTitle).append("\n\n")

        var totalChars = 0
        val maxChars = 48_000

        fun addHeading(level: Int, text: String) {
            val t = cleanWhitespace(text)
            if (t.length < 2 || t.equals(pageTitle, ignoreCase = true)) return
            if (t.equals("References", true) || t.equals("External links", true) ||
                t.equals("Further reading", true) || t.equals("Navigation menu", true)
            ) return
            blocks += ArticleBlock.Heading(level, t)
            readerBuf.append("\n").append(t).append(".\n\n")
            totalChars += t.length
        }

        fun addParagraph(text: String) {
            val t = cleanWhitespace(text)
            if (t.length < 2) return
            blocks += ArticleBlock.Paragraph(t)
            readerBuf.append(t).append("\n\n")
            totalChars += t.length
        }

        fun addBullet(text: String) {
            val t = cleanWhitespace(text)
            if (t.length < 2) return
            blocks += ArticleBlock.Bullet(t)
            readerBuf.append("- ").append(t).append("\n")
            totalChars += t.length
        }

        var stopAtFooterSection = false
        for (el in contentRoot.select("h2, h3, h4, p, li, blockquote, pre")) {
            if (totalChars >= maxChars || stopAtFooterSection) break
            // Avoid duplicating nested elements (e.g. <p> inside <li>)
            if (el.tagName() == "p" && el.parents().any { it.tagName() == "li" || it.tagName() == "blockquote" }) continue
            val tag = el.tagName().lowercase()
            val txt = cleanWhitespace(el.text())
            if (txt.isBlank()) continue
            when (tag) {
                "h2" -> {
                    if (txt.equals("References", true) || txt.equals("External links", true) ||
                        txt.equals("Sources", true) || txt.equals("Notes", true)
                    ) {
                        stopAtFooterSection = true
                    } else {
                        addHeading(2, txt)
                    }
                }
                "h3", "h4" -> addHeading(3, txt)
                "li" -> if (txt.length >= 4) addBullet(txt)
                else -> addParagraph(txt)
            }
        }

        // Fallback if the HTML uses bare <div> text without <p> tags
        if (blocks.isEmpty()) {
            val rawText = cleanWhitespace(contentRoot.text())
            if (rawText.isNotBlank()) {
                rawText.chunked(1200).take(25).forEach { addParagraph(it) }
            }
        }

        return ArticleContent(
            moduleFile = file,
            moduleName = title,
            entryIndex = entry.index,
            title = pageTitle,
            url = entry.url,
            namespace = entry.namespace,
            blocks = blocks,
            plainTextForReader = readerBuf.toString().trim(),
            links = linkMap.values.toList(),
        )
    }

    private fun isHtmlMime(mimeIdx: Int): Boolean {
        if (mimeIdx < 0 || mimeIdx >= mimeTypes.size) return false
        val m = mimeTypes[mimeIdx]
        return m.startsWith("text/html", ignoreCase = true) || m.startsWith("application/xhtml", ignoreCase = true)
    }

    private fun resolveRedirectLocked(entry: DirEntry): DirEntry? {
        var cur = entry
        var hops = 0
        while (cur.isRedirect && hops < 6) {
            cur = readEntryLocked(raf, urlPtrPos, articleCount, cur.redirectIndex) ?: return null
            hops++
        }
        return if (cur.isRedirect) null else cur
    }

    private fun readTitleIndexLocked(pos: Int): Int {
        if (pos < 0 || pos >= titleTableCount) return -1
        val mem = titleTableInMemory
        if (mem != null) {
            val off = pos * 4
            if (off + 4 > mem.size) return -1
            return (mem[off].toInt() and 0xFF) or
                ((mem[off + 1].toInt() and 0xFF) shl 8) or
                ((mem[off + 2].toInt() and 0xFF) shl 16) or
                ((mem[off + 3].toInt() and 0xFF) shl 24)
        }
        raf.seek(titleTableFileOffset + pos.toLong() * 4L)
        return readUInt32LE(raf).toInt()
    }

    private fun collectPrefixMatchesLocked(prefix: String, limit: Int, out: MutableSet<Int>) {
        // Binary search lower_bound in titleTable (sorted UTF-8 byte order / lexicographical)
        var lo = 0
        var hi = titleTableCount
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val entryIdx = readTitleIndexLocked(mid)
            val entry = readEntryLocked(raf, urlPtrPos, articleCount, entryIdx)
            val t = entry?.displayTitle ?: ""
            if (compareUtf8(t, prefix) < 0) lo = mid + 1 else hi = mid
        }

        val prefixLower = prefix.lowercase()
        var pos = lo
        var checked = 0
        while (pos < titleTableCount && checked < limit * 2 && out.size < 200) {
            val entryIdx = readTitleIndexLocked(pos)
            val entry = readEntryLocked(raf, urlPtrPos, articleCount, entryIdx) ?: break
            val t = entry.displayTitle
            if (!t.startsWith(prefix, ignoreCase = false) && !t.lowercase().startsWith(prefixLower)) break
            out += entryIdx
            pos++
            checked++
        }
    }

    // ---------------------------------------------------------------------
    // R17-1: Real A-Z / Random pack browsing for the Search tab explorer.
    // ---------------------------------------------------------------------

    /**
     * Returns clean, useful article hits for the alphabetical (A-Z) or Random/Surprise
     * browse mode. When [letter] != null ('A'..'Z'), binary-searches the title index
     * table for the letter prefix (trying upper case then lower case), scans forward
     * skipping non-HTML or boilerplate entries and returns up to [limit] clean hits,
     * skipping the first [offset] valid matches. Stops when the title no longer starts
     * with the letter (ignoreCase) or after checking 400 entries. When [letter] == null,
     * picks evenly spaced stride positions starting at (offset * 17) % titleTableCount,
     * probing up to 4 entries at each stride for useful titles.
     */
    fun browseByLetter(letter: Char?, offset: Int = 0, limit: Int = 20): List<SearchHit> =
        synchronized(lock) {
            if (closed || titleTableCount <= 0) return@synchronized emptyList()
            val cap = limit.coerceIn(1, 200)
            val out = ArrayList<SearchHit>(cap)
            val seen = HashSet<Int>()
            if (letter != null) {
                var pos = lowerBoundForTitlePrefix(letter.uppercaseChar().toString())
                val probeTitle = titleEntryAt(pos)?.displayTitle ?: ""
                if (!probeTitle.startsWith(letter, ignoreCase = true)) {
                    pos = lowerBoundForTitlePrefix(letter.lowercaseChar().toString())
                }
                var checked = 0
                var valid = 0
                while (pos < titleTableCount && checked < 400) {
                    val raw = titleEntryAt(pos) ?: break
                    val disp = raw.displayTitle.trim()
                    if (!disp.startsWith(letter, ignoreCase = true)) break
                    checked++
                    val resolved = resolveRedirectLocked(raw)
                    val isClean = resolved != null &&
                        (resolved.namespace == 'C' || resolved.namespace == 'A') &&
                        isHtmlMime(resolved.mimeType) &&
                        isCleanExploreTitle(disp, resolved.url) &&
                        seen.add(resolved.index)
                    if (isClean) {
                        if (valid >= offset && out.size < cap) {
                            out += SearchHit(
                                moduleFile = file,
                                moduleName = title,
                                entryIndex = resolved.index,
                                title = disp,
                                url = resolved.url,
                                namespace = resolved.namespace,
                                score = 450,
                            )
                        }
                        valid++
                    }
                    pos++
                }
            } else {
                val total = titleTableCount.coerceAtLeast(1)
                val stride = (titleTableCount / (cap * 4)).coerceAtLeast(1)
                var pos = (offset * 17) % total
                var probes = 0
                while (out.size < cap && probes < total && pos < total) {
                    for (k in 0 until 4) {
                        if (out.size >= cap) break
                        val raw = titleEntryAt((pos + k) % total) ?: continue
                        val disp = raw.displayTitle.trim()
                        if (disp.isBlank() || disp.startsWith("_")) continue
                        val resolved = resolveRedirectLocked(raw) ?: continue
                        if ((resolved.namespace != 'C' && resolved.namespace != 'A') ||
                            !isHtmlMime(resolved.mimeType) ||
                            !isCleanExploreTitle(disp, resolved.url) ||
                            !seen.add(resolved.index)
                        ) continue
                        out += SearchHit(
                            moduleFile = file,
                            moduleName = title,
                            entryIndex = resolved.index,
                            title = disp,
                            url = resolved.url,
                            namespace = resolved.namespace,
                            score = 450,
                        )
                    }
                    probes++
                    pos += stride
                }
            }
            return@synchronized out
        }

    /** Binary-search lower bound in the title index table for the given title prefix. */
    private fun lowerBoundForTitlePrefix(prefix: String): Int {
        var lo = 0
        var hi = titleTableCount
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val entryIdx = readTitleIndexLocked(mid)
            val entry = readEntryLocked(raf, urlPtrPos, articleCount, entryIdx)
            val t = entry?.displayTitle ?: ""
            if (compareUtf8(t, prefix) < 0) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** Reads the directory entry at title index table position [pos] (null when out of range). */
    private fun titleEntryAt(pos: Int): DirEntry? {
        val entryIdx = readTitleIndexLocked(pos)
        if (entryIdx < 0) return null
        return readEntryLocked(raf, urlPtrPos, articleCount, entryIdx)
    }

    private fun readBlobLocked(clusterNumber: Int, blobNumber: Int): ByteArray? {
        // Fast path: check cluster cache
        clusterCache[clusterNumber]?.let { cached ->
            return extractBlobFromBuffer(cached.data, blobNumber, cached.extended)
        }

        // Shared bounds-checked cluster reader (companion helper) — also used by the static
        // path in open(), so there is a single decode implementation for both.
        return when (val res = readClusterBlob(raf, clusterPtrPos, clusterCount, clusterNumber, blobNumber)
            ?: return null
        ) {
            // Uncompressed cluster: the reader already extracted this single blob, so do NOT
            // run it through extractBlobFromBuffer a second time.
            is ClusterReadResult.SingleBlob -> res.bytes
            // Compressed cluster: cache reasonable-sized clusters (<= 4 MB) and extract the
            // requested blob; oversized clusters are still returned but never cached.
            is ClusterReadResult.DecompressedCluster -> {
                if (res.data.size <= 4 * 1024 * 1024) {
                    clusterCache[clusterNumber] = CachedCluster(res.data, res.extended)
                }
                extractBlobFromBuffer(res.data, blobNumber, res.extended)
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            clusterCache.clear()
            runCatching { raf.close() }
        }
    }

    private class BoundedRafInputStream(
        private val raf: RandomAccessFile,
        startPos: Long,
        private var remaining: Long,
    ) : InputStream() {
        private var pos = startPos

        override fun read(): Int {
            if (remaining <= 0) return -1
            raf.seek(pos)
            val b = raf.read()
            if (b >= 0) {
                pos++
                remaining--
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val toRead = min(len.toLong(), remaining).toInt()
            raf.seek(pos)
            val n = raf.read(b, off, toRead)
            if (n > 0) {
                pos += n
                remaining -= n
            }
            return n
        }
    }

    companion object {
        private const val ZIM_MAGIC = 0x044D495A
        /** R13-1: raised from 35,000 so question-titled packs like Cooking Q&A (~59k) get substring-scanned under a tight time cap. */
        internal const val SUBSTRING_SCAN_MAX_TITLES = 120_000
        internal const val SUBSTRING_SCAN_BUDGET_MS = 220L

        /** R15-2: True only for clean, useful, English titles suitable for pack browsing.
         *  Filters wiki boilerplate (Main Page / Welcome / Index / Home), wiki namespaces
         *  (Category:, Portal:, Template:, User:, File:, Help:, Special:, Talk:, Wikipedia:,
         *  Appropedia:), UN SDG pages, foreign-language subpage URLs (/es, /fr, ...) and
         *  non-Latin-script titles, so browse cards and Related Topics stay useful. */
        internal fun isUsefulBrowseTitle(title: String, url: String = ""): Boolean {
            val t = title.trim()
            if (t.length !in 2..80) return false
            if (t.startsWith("_")) return false
            val low = t.lowercase()
            val genericExact = setOf("main page", "welcome", "index", "home")
            if (low in genericExact || low.startsWith("welcome ") || low.startsWith("main page ")) return false
            val nsPrefixes = listOf(
                "category:", "portal:", "template:", "user:", "file:", "help:", "special:",
                "talk:", "wikipedia:", "appropedia:", "sustainable development goal", "sdg ",
            )
            if (nsPrefixes.any { low.startsWith(it) }) return false
            val u = url.trim().lowercase()
            val foreignSuffixes = listOf("/es", "/fr", "/pt", "/de", "/zh", "/ar", "/ru", "/it", "/ja", "/ko")
            val foreignMid = listOf("/es/", "/fr/", "/pt/", "/de/", "/zh/", "/ar/", "/ru/")
            if (foreignSuffixes.any { u.endsWith(it) } || foreignMid.any { u.contains(it) }) return false
            if (t.any { it.isLetter() && it.code > 0x024F }) return false
            return true
        }

        /** R18-1: stricter filter for the A-Z explore list: also drops formula/equation/code
         *  noise like "A242", "A = Z + N", "C6H12O6", "B12" while keeping readable topics. */
        internal fun isCleanExploreTitle(title: String, url: String = ""): Boolean {
            if (!isUsefulBrowseTitle(title, url)) return false
            if (title.any { it in "[]=<>{}+\\" }) return false
            val digits = title.count { it.isDigit() }
            val letters = title.count { it.isLetter() }
            if (digits > 0 && letters < 4) return false
            if (digits > 0 && digits * 2 >= letters) return false
            return true
        }

        private val STOP_WORDS = setOf(
            "a", "an", "and", "are", "as", "at", "be", "best", "but", "by", "can", "could",
            "did", "do", "does", "for", "from", "get", "good", "had", "has", "have", "help",
            "how", "i", "if", "im", "in", "into", "is", "it", "its", "make", "me", "my",
            "need", "of", "on", "or", "our", "out", "please", "should", "so", "some", "tell",
            "that", "the", "their", "them", "there", "these", "they", "this", "to", "up",
            "use", "using", "want", "was", "way", "ways", "we", "were", "what", "when",
            "where", "which", "who", "why", "will", "with", "would", "you", "your", "find",
        )

        private val POP_CULTURE_MARKERS = listOf(
            "(film)", "(song)", "(album)", "(band)", "(tv series)", "(video game)",
            "(novel)", "(comics)", "(magazine)", "(character)", "(disambiguation)",
            "(surname)", "(given name)", "(mechanics)", "shock absorber",
            "desert eagle", "desert storm", "desert fox", "desert rose", "desert island",
        )

        /** True for multi-word practical questions ("how ...", "what ...", 4+ words, trailing "?");
         *  false for short factual lookups like "Solar system", "Cold war" or "Vitamin B12". */
        private fun isNaturalQuestionQuery(qLower: String): Boolean =
            qLower.split(Regex("\\s+")).size >= 4 ||
                qLower.endsWith("?") ||
                qLower.startsWith("how ") || qLower.startsWith("what ") ||
                qLower.startsWith("why ") || qLower.startsWith("where ") ||
                qLower.startsWith("when ") || qLower.startsWith("can ")

        /** Extracts clean meaningful keywords from any natural-language question. */
        fun extractKeywords(rawQuery: String): List<String> {
            val cleaned = rawQuery.lowercase()
                .replace("'", "")
                .replace(Regex("[^a-z0-9\\s-]"), " ")
            val tokens = cleaned.split(Regex("\\s+"))
                .filter { it.length >= 2 && it !in STOP_WORDS }
                .distinct()
            return if (tokens.isNotEmpty()) tokens else cleaned.split(Regex("\\s+")).filter { it.length >= 2 }.distinct()
        }

        /**
         * Builds smart encyclopedia/handbook lookup topics from a natural question with zero AI overhead.
         * Example: "how to find water if I'm lost in the desert" ->
         *   ["Desert survival", "Solar still", "Water purification", "Dehydration", "Drinking water", "Wilderness survival", "Water", "Desert"]
         */
        fun extractSmartTopics(rawQuery: String): List<String> {
            val qLower = rawQuery.trim().lowercase()
            if (qLower.isEmpty()) return emptyList()
            val kw = extractKeywords(rawQuery)
            val out = LinkedHashSet<String>()

            // Domain-aware practical expansions for common survival, health, nutrition, off-grid questions
            val kwSet = kw.toSet()
            // Natural-question intent: short factual lookups ("Solar system", "Cold war", "Vitamin B12")
            // must NOT trigger the broad domain rules below.
            val isNaturalQ = isNaturalQuestionQuery(qLower)
            if ("water" in kwSet && ("desert" in kwSet || "lost" in kwSet || "survival" in kwSet || "survive" in kwSet || "emergency" in kwSet || "wilderness" in kwSet ||
                "wild" in kwSet || "bush" in kwSet || "woods" in kwSet || "forest" in kwSet || "outdoors" in kwSet || "camping" in kwSet || "hiking" in kwSet || "stranded" in kwSet)) {
                out += "Desert survival"
                out += "Solar still"
                out += "Water purification"
                out += "Dehydration"
                out += "Drinking water"
                out += "Wilderness survival"
                out += "Survival skills"
                out += "Rainwater harvesting"
            } else if ("water" in kwSet && ("purify" in kwSet || "filter" in kwSet || "clean" in kwSet || "drink" in kwSet || "boil" in kwSet)) {
                out += "Water purification"
                out += "Solar water disinfection"
                out += "Water filter"
                out += "Drinking water"
                out += "Boiling"
            }
            if ("desert" in kwSet && ("lost" in kwSet || "survive" in kwSet || "survival" in kwSet || "heat" in kwSet)) {
                out += "Desert survival"
                out += "Heat stroke"
                out += "Dehydration"
                out += "Wilderness survival"
            }
            if ("fire" in kwSet && ("start" in kwSet || "without" in kwSet || "matches" in kwSet || "survival" in kwSet || "wood" in kwSet)) {
                out += "Fire making"
                out += "Bow drill"
                out += "Fire striker"
                out += "Tinder"
            }
            if ("bleeding" in kwSet || "wound" in kwSet || "tourniquet" in kwSet || "cut" in kwSet) {
                out += "First aid"
                out += "Tourniquet"
                out += "Bleeding"
                out += "Wound"
                out += "Hemorrhage"
            }
            if ("snake" in kwSet && "bite" in kwSet || "snakebite" in kwSet) {
                out += "Snakebite"
                out += "Venomous snake"
                out += "First aid"
            }
            // Shelter / cold domain (natural questions only; "Cold war" must not trigger)
            if ((isNaturalQ && ("shelter" in kwSet || "cold" in kwSet || "freezing" in kwSet)) || "hypothermia" in kwSet) {
                out += "Hypothermia"
                out += "Shelter"
                out += "Survival skills"
            }
            // Heat / sunstroke domain (natural questions only; "Solar system" must not trigger)
            if ((isNaturalQ && "heat" in kwSet) || "heatstroke" in kwSet || "sunstroke" in kwSet) {
                out += "Heat stroke"
                out += "Dehydration"
                out += "First aid"
            }
            // First aid / medical emergencies with targeted subtopics only
            if (("first" in kwSet && "aid" in kwSet) || "cpr" in kwSet || "anaphylaxis" in kwSet || "choking" in kwSet ||
                (isNaturalQ && ("burn" in kwSet || "burns" in kwSet || "fracture" in kwSet || "sprain" in kwSet || "poison" in kwSet ||
                    "injury" in kwSet || "infection" in kwSet || "fever" in kwSet || "allergy" in kwSet || "bleeding" in kwSet))) {
                out += "First aid"
                if ("burn" in kwSet || "burns" in kwSet) { out += "Burns" }
                if ("choking" in kwSet) { out += "Choking" }
                if ("cpr" in kwSet) { out += "CPR" }
                if ("fracture" in kwSet || "sprain" in kwSet) { out += "Fracture" }
                if ("poison" in kwSet) { out += "Poisoning" }
                if ("allergy" in kwSet || "anaphylaxis" in kwSet) { out += "Anaphylaxis" }
                if ("infection" in kwSet) { out += "Infection" }
                if ("fever" in kwSet) { out += "Fever" }
            }
            // Gardening / compost / soil / seeds (natural questions only; off-grid split out below)
            if (isNaturalQ && ("garden" in kwSet || "gardening" in kwSet || "compost" in kwSet || "soil" in kwSet || "seeds" in kwSet ||
                ("vegetable" in kwSet && ("grow" in kwSet || "growing" in kwSet || "plant" in kwSet || "planting" in kwSet || "start" in kwSet)))) {
                out += "Vegetable gardening"
                out += "Compost"
                out += "Soil"
                out += "Seeds"
            }
            // Off-grid / solar power (explicit off-grid, or natural solar + electricity context)
            if ("off-grid" in kwSet || (isNaturalQ && "solar" in kwSet &&
                ("power" in kwSet || "panel" in kwSet || "panels" in kwSet || "electricity" in kwSet || "battery" in kwSet || "energy" in kwSet || "grid" in kwSet))) {
                out += "Off-grid"
                out += "Solar power"
                out += "Photovoltaics"
            }
            // Food preservation / fermentation / canning / drying
            // (NEVER triggered by bare food/meat/fruit/vegetable; natural questions only)
            if (isNaturalQ && ("preserve" in kwSet || "preservation" in kwSet || "ferment" in kwSet || "fermentation" in kwSet ||
                "canning" in kwSet || "dehydrate" in kwSet || "dehydration" in kwSet || "drying" in kwSet ||
                "pickle" in kwSet || "pickling" in kwSet || "curing" in kwSet ||
                ("dry" in kwSet && ("food" in kwSet || "meat" in kwSet || "fruit" in kwSet || "vegetable" in kwSet)))) {
                out += "Food preservation"
                out += "Fermentation"
                out += "Canning"
                out += "Food drying"
            }
            // Pets / livestock health (multi-keyword questions only)
            if (kw.size >= 2 && ("dog" in kwSet || "cat" in kwSet || "horse" in kwSet || "chicken" in kwSet || "livestock" in kwSet) &&
                ("sick" in kwSet || "injury" in kwSet || "poison" in kwSet || "vaccine" in kwSet || "parasite" in kwSet || "care" in kwSet)) {
                out += "Dog care"
                out += "Cat care"
                out += "Veterinary first aid"
                out += "Livestock"
            }
            // Nutrition / vitamins / minerals / gut / immune / sleep (natural questions only)
            if (isNaturalQ && ("vitamin" in kwSet || "vitamins" in kwSet || "mineral" in kwSet || "minerals" in kwSet ||
                "nutrition" in kwSet || "diet" in kwSet || "gut" in kwSet || "immune" in kwSet ||
                "sleep" in kwSet || "inflammation" in kwSet)) {
                out += "Nutrition"
                if ("vitamin" in kwSet || "vitamins" in kwSet) { out += "Vitamin" }
                if ("mineral" in kwSet || "minerals" in kwSet) { out += "Mineral (nutrient)" }
                if ("diet" in kwSet || "gut" in kwSet) { out += "Diet (nutrition)" }
                if ("immune" in kwSet || "inflammation" in kwSet) { out += "Immune system" }
                if ("sleep" in kwSet) { out += "Sleep" }
            }

            // Adjacent keyword bigrams (both orders for natural encyclopedia titles)
            if (kw.size >= 2) {
                for (i in 0 until min(kw.size - 1, 4)) {
                    out += "${kw[i]} ${kw[i + 1]}"
                    out += "${kw[i + 1]} ${kw[i]}"
                }
            }
            // Individual keywords (longest / most specific first)
            kw.sortedByDescending { it.length }.forEach { out += it }
            return out.take(12)
        }

        private fun containsWordOrStem(titleLower: String, word: String): Boolean {
            if (titleLower.contains(word)) return true
            if (word.length >= 5 && word.endsWith("s") && titleLower.contains(word.dropLast(1))) return true
            if (word.length >= 6 && word.endsWith("ing") && titleLower.contains(word.dropLast(3))) return true
            return false
        }

        private fun isPopCultureNoise(titleLower: String): Boolean =
            POP_CULTURE_MARKERS.any { titleLower.contains(it) }

        fun open(file: File): ZimReader? {
            if (!file.exists() || !file.isFile || file.length() < 80L) return null
            val raf = runCatching { RandomAccessFile(file, "r") }.getOrNull() ?: return null
            return try {
                val hdr = ByteArray(80)
                raf.seek(0)
                raf.readFully(hdr)
                val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
                val magic = bb.int
                if (magic != ZIM_MAGIC) {
                    raf.close()
                    return null
                }
                val major = bb.short.toInt() and 0xFFFF
                val minor = bb.short.toInt() and 0xFFFF
                bb.position(24) // skip 16-byte UUID
                val articleCount = bb.int
                val clusterCount = bb.int
                val urlPtrPos = bb.long
                val titlePtrPos = bb.long
                val clusterPtrPos = bb.long
                val mimeListPos = bb.long
                val mainPage = bb.int

                // Read null-terminated MIME list
                val mimes = ArrayList<String>(16)
                raf.seek(mimeListPos)
                val mimeRaw = ByteArray(4096)
                val mimeRead = raf.read(mimeRaw).coerceAtLeast(0)
                var mp = 0
                while (mp < mimeRead) {
                    var end = mp
                    while (end < mimeRead && mimeRaw[end] != 0.toByte()) end++
                    if (end == mp) break
                    mimes += String(mimeRaw, mp, end - mp, Charsets.UTF_8)
                    mp = end + 1
                }

                // Helper to read small metadata blobs before instance construction
                fun readMeta(name: String): String {
                    val e = findByUrlLocked(raf, urlPtrPos, articleCount, 'M', name) ?: return ""
                    if (e.isRedirect) return ""
                    val bytes = readSingleBlobStatic(raf, clusterPtrPos, clusterCount, e.clusterNumber, e.blobNumber)
                        ?: return ""
                    return bytes.toString(Charsets.UTF_8).trim()
                }

                val metaTitle = readMeta("Title").ifBlank {
                    file.nameWithoutExtension.replace('_', ' ').replace('-', ' ')
                }
                val metaDesc = readMeta("Description")
                val metaDate = readMeta("Date")
                val metaLang = readMeta("Language").ifBlank { "eng" }
                val metaCounter = readMeta("Counter")

                // Locate sorted title table:
                // 1) Modern ZIM v6.1+ stores it at X/listing/titleOrdered/v1
                // 2) Legacy ZIM v5 stores it at header titlePtrPos
                var titleFileOff = -1L
                var titleMem: ByteArray? = null
                var titleCount = 0

                val v1Entry = findByUrlLocked(raf, urlPtrPos, articleCount, 'X', "listing/titleOrdered/v1")
                if (v1Entry != null && !v1Entry.isRedirect &&
                    v1Entry.clusterNumber in 0 until clusterCount && v1Entry.blobNumber >= 0
                ) {
                    val fileLen = raf.length()
                    raf.seek(clusterPtrPos + v1Entry.clusterNumber.toLong() * 8L)
                    val cOff = readUInt64LE(raf)
                    if (cOff >= 80L && cOff < fileLen) {
                        raf.seek(cOff)
                        val info = raf.read()
                        if (info >= 0) {
                            val comp = info and 0x0F
                            val ext = (info and 0x10) != 0
                            if (comp == 0 || comp == 1) {
                                val offSz = if (ext) 8L else 4L
                                // Same bounds checks as readClusterBlob: firstOffset lives at table index
                                // 0; derive the blob count and validate start/end as Long before use.
                                raf.seek(cOff + 1L)
                                val firstOffset = if (ext) readUInt64LE(raf) else readUInt32LE(raf)
                                if (firstOffset >= offSz * 2L && firstOffset % offSz == 0L) {
                                    val blobCount = (firstOffset / offSz) - 1L
                                    if (v1Entry.blobNumber.toLong() < blobCount) {
                                        raf.seek(cOff + 1L + v1Entry.blobNumber.toLong() * offSz)
                                        val start = if (ext) readUInt64LE(raf) else readUInt32LE(raf)
                                        val end = if (ext) readUInt64LE(raf) else readUInt32LE(raf)
                                        if (start >= firstOffset && end >= start &&
                                            cOff + 1L + end <= fileLen &&
                                            (end - start) / 4L <= Int.MAX_VALUE.toLong()
                                        ) {
                                            titleFileOff = cOff + 1L + start
                                            titleCount = ((end - start) / 4L).toInt()
                                        }
                                    }
                                }
                            } else {
                                val raw = readSingleBlobStatic(raf, clusterPtrPos, clusterCount, v1Entry.clusterNumber, v1Entry.blobNumber)
                                if (raw != null) {
                                    titleMem = raw
                                    titleCount = raw.size / 4
                                }
                            }
                        }
                    }
                }

                if (titleCount == 0 && titlePtrPos >= 80L && titlePtrPos < raf.length()) {
                    titleFileOff = titlePtrPos
                    titleCount = articleCount
                }

                val htmlCount = parseHtmlCount(metaCounter) ?: titleCount.takeIf { it > 0 } ?: articleCount

                ZimReader(
                    file = file,
                    raf = raf,
                    majorVersion = major,
                    minorVersion = minor,
                    articleCount = articleCount,
                    clusterCount = clusterCount,
                    urlPtrPos = urlPtrPos,
                    clusterPtrPos = clusterPtrPos,
                    mainPageIndex = mainPage,
                    mimeTypes = mimes,
                    title = metaTitle,
                    description = metaDesc,
                    date = metaDate,
                    language = metaLang,
                    displayArticleCount = htmlCount,
                    titleTableFileOffset = titleFileOff,
                    titleTableInMemory = titleMem,
                    titleTableCount = titleCount,
                )
            } catch (_: Throwable) {
                runCatching { raf.close() }
                null
            }
        }

        private fun parseHtmlCount(counter: String): Int? {
            if (counter.isBlank()) return null
            // Example: "text/html=340299;image/png=120"
            for (part in counter.split(';')) {
                val kv = part.split('=')
                if (kv.size == 2 && kv[0].trim().startsWith("text/html", true)) {
                    return kv[1].trim().toIntOrNull()
                }
            }
            return null
        }

        private fun readEntryLocked(raf: RandomAccessFile, urlPtrPos: Long, articleCount: Int, index: Int): DirEntry? {
            if (index < 0 || index >= articleCount) return null
            raf.seek(urlPtrPos + index.toLong() * 8L)
            val offset = readUInt64LE(raf)
            if (offset < 80L || offset >= raf.length()) return null
            raf.seek(offset)
            var buf = ByteArray(512)
            var n = raf.read(buf)
            if (n < 14) return null
            val mime = (buf[0].toInt() and 0xFF) or ((buf[1].toInt() and 0xFF) shl 8)
            val ns = (buf[3].toInt() and 0xFF).toChar()
            val headerSize = if (mime == 0xFFFF) 12 else 16
            if (mime != 0xFFFF && n < 18) return null
            // Long URL+title entries can exceed the initial 512-byte window. If fewer than two
            // NUL terminators are present after the fixed header, grow the buffer up to a
            // 4,096-byte safety cap so both strings are read intact instead of being silently
            // truncated at 512 bytes.
            if (countNulFrom(buf, headerSize, n) < 2 && n < 4096) {
                val bigger = ByteArray(4096)
                buf.copyInto(bigger)
                raf.seek(offset + n)
                // A single read() may return short, so keep accumulating until EOF, two NUL
                // terminators are found, or the 4,096-byte safety cap is reached.
                while (n < 4096 && countNulFrom(bigger, headerSize, n) < 2) {
                    val more = raf.read(bigger, n, 4096 - n)
                    if (more <= 0) break
                    n += more
                }
                buf = bigger
            }
            return if (mime == 0xFFFF) {
                val rIdx = intLE(buf, 8)
                val (url, title) = readTwoNullStrings(buf, 12, n)
                DirEntry(index, mime, ns, url, title, -1, -1, rIdx)
            } else {
                val cluster = intLE(buf, 8)
                val blob = intLE(buf, 12)
                val (url, title) = readTwoNullStrings(buf, 16, n)
                DirEntry(index, mime, ns, url, title, cluster, blob, -1)
            }
        }

        /** Counts up to two NUL terminators in `buf` starting at [from]. */
        private fun countNulFrom(buf: ByteArray, from: Int, limit: Int): Int {
            var count = 0
            var i = from
            while (i < limit && count < 2) {
                if (buf[i] == 0.toByte()) count++
                i++
            }
            return count
        }

        private fun findByUrlLocked(
            raf: RandomAccessFile,
            urlPtrPos: Long,
            articleCount: Int,
            ns: Char,
            url: String,
        ): DirEntry? {
            var lo = 0
            var hi = articleCount - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val e = readEntryLocked(raf, urlPtrPos, articleCount, mid) ?: return null
                val cmp = if (e.namespace != ns) e.namespace.code - ns.code else compareUtf8(e.url, url)
                when {
                    cmp == 0 -> return e
                    cmp < 0 -> lo = mid + 1
                    else -> hi = mid - 1
                }
            }
            return null
        }

        /** Decompressed-size safety cap for a single article cluster (24 MB). */
        private const val MAX_DECOMPRESSED_CLUSTER_BYTES = 24L * 1024 * 1024

        /** Decompressed-size safety cap for a compressed `X/listing/titleOrdered/v1` title table (32 MB). */
        private const val MAX_DECOMPRESSED_TITLE_TABLE_BYTES = 32L * 1024 * 1024

        /**
         * Result of [readClusterBlob]. Distinguishes:
         *  - [SingleBlob]: an uncompressed cluster whose requested blob is already extracted
         *    (the caller must NOT extract it again).
         *  - [DecompressedCluster]: a fully decompressed compressed cluster; the caller must
         *    extract the requested blob from it (and may cache it).
         */
        private sealed class ClusterReadResult {
            /** An already-extracted single blob (uncompressed cluster path). */
            class SingleBlob(val bytes: ByteArray) : ClusterReadResult()

            /** A fully decompressed cluster plus its extended-offset flag (compressed path). */
            class DecompressedCluster(val data: ByteArray, val extended: Boolean) : ClusterReadResult()
        }

        /**
         * Shared, bounds-checked reader for one blob from one cluster. Used by both the instance
         * path ([readBlobLocked]) and the static open() path ([readSingleBlobStatic]), so there is
         * a single decode implementation. Returns a [ClusterReadResult.SingleBlob] (already-extracted
         * blob) for uncompressed clusters, or a [ClusterReadResult.DecompressedCluster] (fully
         * decompressed cluster + extended-offset flag) for compressed clusters, or null for ANY
         * corrupt / truncated / out-of-bounds input.
         *
         * Validation performed:
         *  - `clusterNumber in 0 until clusterCount`, `blobNumber >= 0`
         *  - `clusterOffset >= 80 && clusterOffset < fileLen`
         *  - `nextOffset >= clusterOffset + 1 && nextOffset <= fileLen`
         *  - Uncompressed: `firstOffset >= offSize * 2`, `firstOffset % offSize == 0`,
         *    `blobNumber < (firstOffset / offSize) - 1`, `start >= firstOffset`, `end >= start`,
         *    `clusterOffset + 1 + end <= nextOffset`, and `(end - start)` validated as Long
         *    (>= 0 and <= cap) BEFORE converting to Int.
         *  - Compressed (Zstd/XZ): decompressed with an explicit byte cap; exceeding the cap
         *    returns null cleanly (never partial bytes).
         */
        private fun readClusterBlob(
            raf: RandomAccessFile,
            clusterPtrPos: Long,
            clusterCount: Int,
            clusterNumber: Int,
            blobNumber: Int,
            maxDecompressedBytes: Long = MAX_DECOMPRESSED_CLUSTER_BYTES,
        ): ClusterReadResult? {
            if (clusterNumber < 0 || clusterNumber >= clusterCount || blobNumber < 0) return null
            val fileLen = runCatching { raf.length() }.getOrNull() ?: return null

            val clusterOffset = try {
                raf.seek(clusterPtrPos + clusterNumber.toLong() * 8L)
                readUInt64LE(raf)
            } catch (_: IOException) {
                return null
            }
            val nextOffset = try {
                if (clusterNumber + 1 < clusterCount) {
                    raf.seek(clusterPtrPos + (clusterNumber + 1L) * 8L)
                    readUInt64LE(raf)
                } else {
                    fileLen
                }
            } catch (_: IOException) {
                return null
            }
            if (clusterOffset < 80L || clusterOffset >= fileLen) return null
            if (nextOffset < clusterOffset + 1L || nextOffset > fileLen) return null

            val info = try {
                raf.seek(clusterOffset)
                raf.read()
            } catch (_: IOException) {
                return null
            }
            if (info < 0) return null
            val comp = info and 0x0F
            val extended = (info and 0x10) != 0
            val offSz = if (extended) 8L else 4L

            if (comp == 0 || comp == 1) {
                // Uncompressed cluster: validate the first offset, derive the blob count, then
                // read start/end as Long and validate everything BEFORE converting to Int.
                val firstOffset = try {
                    raf.seek(clusterOffset + 1L)
                    if (extended) readUInt64LE(raf) else readUInt32LE(raf)
                } catch (_: IOException) {
                    return null
                }
                if (firstOffset < offSz * 2L || firstOffset % offSz != 0L) return null
                val blobCount = (firstOffset / offSz) - 1L
                if (blobNumber.toLong() >= blobCount) return null
                val pos = clusterOffset + 1L + blobNumber.toLong() * offSz
                val start = try {
                    raf.seek(pos)
                    if (extended) readUInt64LE(raf) else readUInt32LE(raf)
                } catch (_: IOException) {
                    return null
                }
                val end = try {
                    raf.seek(pos + offSz)
                    if (extended) readUInt64LE(raf) else readUInt32LE(raf)
                } catch (_: IOException) {
                    return null
                }
                if (start < firstOffset || end < start || clusterOffset + 1L + end > nextOffset) return null
                val lenLong = end - start
                if (lenLong < 0L || lenLong > maxDecompressedBytes) return null
                val out = ByteArray(lenLong.toInt())
                try {
                    raf.seek(clusterOffset + 1L + start)
                    raf.readFully(out)
                } catch (_: IOException) {
                    return null
                }
                return ClusterReadResult.SingleBlob(out)
            }

            // Compressed cluster (Zstd = 5, XZ/LZMA2 = 4): decompress under an explicit cap.
            val data: ByteArray = try {
                val bounded = BoundedRafInputStream(raf, clusterOffset + 1L, nextOffset - clusterOffset - 1L)
                val stream: InputStream = when (comp) {
                    5 -> ZstdInputStream(bounded)
                    4 -> XZInputStream(bounded)
                    else -> null
                } ?: return null
                stream.use { ins ->
                    val baos = ByteArrayOutputStream(65536)
                    val buf = ByteArray(32768)
                    var total = 0L
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        baos.write(buf, 0, n)
                        total += n
                        if (total > maxDecompressedBytes) break
                    }
                    // Never return (or cache) truncated bytes when the cap was exceeded.
                    if (total > maxDecompressedBytes) null else baos.toByteArray()
                }
            } catch (_: Throwable) {
                null
            } ?: return null
            return ClusterReadResult.DecompressedCluster(data, extended)
        }

        private fun readSingleBlobStatic(
            raf: RandomAccessFile,
            clusterPtrPos: Long,
            clusterCount: Int,
            clusterNumber: Int,
            blobNumber: Int,
        ): ByteArray? {
            // Compressed title tables can exceed 16 MB, so use the higher title-table cap here.
            val res = readClusterBlob(
                raf, clusterPtrPos, clusterCount, clusterNumber, blobNumber,
                MAX_DECOMPRESSED_TITLE_TABLE_BYTES,
            ) ?: return null
            return when (res) {
                is ClusterReadResult.SingleBlob -> res.bytes
                is ClusterReadResult.DecompressedCluster -> extractBlobFromBuffer(res.data, blobNumber, res.extended)
            }
        }

        private fun extractBlobFromBuffer(data: ByteArray, blobNumber: Int, extended: Boolean): ByteArray? {
            if (blobNumber < 0) return null
            val offSz = if (extended) 8 else 4
            if (data.size < offSz * 2) return null
            val pos = blobNumber.toLong() * offSz
            if (pos + offSz.toLong() * 2 > data.size.toLong()) return null
            // firstOffset always lives at table index 0; validate it, derive the blob count,
            // then validate this blobNumber against it.
            val firstOffset = if (extended) longLE(data, 0) else intLE(data, 0).toLong() and 0xFFFFFFFFL
            if (firstOffset < offSz * 2L || firstOffset % offSz != 0L || firstOffset > data.size.toLong()) return null
            val blobCount = (firstOffset / offSz) - 1L
            if (blobNumber.toLong() >= blobCount) return null
            val start = if (extended) longLE(data, pos.toInt()) else intLE(data, pos.toInt()).toLong() and 0xFFFFFFFFL
            val end = if (extended) longLE(data, (pos + offSz).toInt()) else intLE(data, (pos + offSz).toInt()).toLong() and 0xFFFFFFFFL
            if (start < firstOffset || end < start || end > data.size.toLong()) return null
            val lenLong = end - start
            if (lenLong > Int.MAX_VALUE.toLong()) return null
            return data.copyOfRange(start.toInt(), end.toInt())
        }

        private fun readTwoNullStrings(buf: ByteArray, start: Int, limit: Int): Pair<String, String> {
            var z1 = start
            while (z1 < limit && buf[z1] != 0.toByte()) z1++
            val s1 = String(buf, start, (z1 - start).coerceAtLeast(0), Charsets.UTF_8)
            var z2 = z1 + 1
            while (z2 < limit && buf[z2] != 0.toByte()) z2++
            val s2 = if (z1 + 1 < limit) String(buf, z1 + 1, (z2 - z1 - 1).coerceAtLeast(0), Charsets.UTF_8) else ""
            return s1 to s2
        }

        /**
         * Reads a little-endian unsigned 32-bit integer. Uses readFully so a premature EOF
         * throws EOFException instead of silently masking -1 reads into 0xFF bytes.
         */
        private fun readUInt32LE(raf: RandomAccessFile): Long {
            val b = ByteArray(4)
            raf.readFully(b)
            return (b[0].toLong() and 0xFF) or
                ((b[1].toLong() and 0xFF) shl 8) or
                ((b[2].toLong() and 0xFF) shl 16) or
                ((b[3].toLong() and 0xFF) shl 24)
        }

        /** Reads a little-endian unsigned 64-bit integer; EOFException on premature EOF. */
        private fun readUInt64LE(raf: RandomAccessFile): Long {
            val lo = readUInt32LE(raf)
            val hi = readUInt32LE(raf)
            return lo or (hi shl 32)
        }

        private fun intLE(b: ByteArray, o: Int): Int =
            (b[o].toInt() and 0xFF) or
                ((b[o + 1].toInt() and 0xFF) shl 8) or
                ((b[o + 2].toInt() and 0xFF) shl 16) or
                ((b[o + 3].toInt() and 0xFF) shl 24)

        private fun longLE(b: ByteArray, o: Int): Long {
            val lo = intLE(b, o).toLong() and 0xFFFFFFFFL
            val hi = intLE(b, o + 4).toLong() and 0xFFFFFFFFL
            return lo or (hi shl 32)
        }

        private fun compareUtf8(a: String, b: String): Int {
            val ab = a.toByteArray(Charsets.UTF_8)
            val bb = b.toByteArray(Charsets.UTF_8)
            val lim = min(ab.size, bb.size)
            for (i in 0 until lim) {
                val d = (ab[i].toInt() and 0xFF) - (bb[i].toInt() and 0xFF)
                if (d != 0) return d
            }
            return ab.size - bb.size
        }

        private fun toTitleCase(s: String): String =
            s.split(' ').joinToString(" ") { w -> w.lowercase().replaceFirstChar { it.uppercaseChar() } }

        private fun cleanWhitespace(s: String): String =
            s.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()

        private fun resolveRelativePath(currentUrl: String, href: String): String {
            if (href.startsWith("/")) return href.trimStart('/')
            val baseDir = currentUrl.substringBeforeLast('/', "")
            val combined = if (baseDir.isEmpty()) href else "$baseDir/$href"
            val stack = ArrayDeque<String>()
            for (seg in combined.split('/')) {
                when (seg) {
                    "", "." -> {}
                    ".." -> if (stack.isNotEmpty()) stack.removeLast()
                    else -> stack.addLast(seg)
                }
            }
            return stack.joinToString("/")
        }
    }
}
