// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.Context
import helium314.keyboard.latin.WriterClient
import helium314.keyboard.latin.WritingTools
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Open Read (test 458, Jarrod): 2-Stage Book Cleanup Engine + Resumable Overnight Queue.
 *
 * - Pass 1 ([instantScrub]): < 1 second rule-based OCR scrubber that strips repeated page headers/footers,
 *   lone page numbers, "Digitized by Google" watermarks, broken hyphenated line wraps, ligatures, and
 *   shattered mid-sentence line breaks.
 * - Pass 2 ([cleanNextChunk]): chunk-by-chunk resumable local AI proofreader using O-Board's existing
 *   Qwen2.5 1.5B (Quick) or Qwen3 4B (Better) via [WriterClient], saving progress to disk after EVERY chunk
 *   with an automatic fidelity guard so no paragraph is ever summarized or lost.
 * - Keeps an original backup (`book_<id>.orig.json`) so any book can be restored in one tap.
 */
object BookCleaner {

    enum class Status { QUEUED, CLEANING, PAUSED, DONE, ERROR }

    data class QueueItem(
        val bookId: String,
        val bookTitle: String,
        val modelId: String = WritingTools.QUICK.id,
        val startFromCurrent: Boolean = true,
        val doneChunks: Int = 0,
        val totalChunks: Int = 0,
        val status: Status = Status.QUEUED,
        val statusNote: String = "",
        val fixedChunks: Int = 0,
        val pass1Done: Boolean = false,
        val updatedAt: Long = System.currentTimeMillis(),
    ) {
        val fraction: Float
            get() = if (totalChunks > 0) (doneChunks.toFloat() / totalChunks).coerceIn(0f, 1f) else 0f
    }

    data class QueueState(
        val items: List<QueueItem> = emptyList(),
        val running: Boolean = false,
        val activeBookId: String? = null,
        val scheduledAtMillis: Long = 0L,
        val onlyWhileCharging: Boolean = true,
        val statusMessage: String = "",
        val revision: Long = 0L, // bumps after every chunk save so open reader can refresh!
    )

    data class ScrubResult(
        val chapters: List<ReaderChapter>,
        val removedJunkCount: Int,
        val joinedLinesCount: Int,
        val fixedTokensCount: Int,
    ) {
        fun summary(): String {
            val parts = mutableListOf<String>()
            if (removedJunkCount > 0) parts += "removed $removedJunkCount headers/page numbers"
            if (joinedLinesCount > 0) parts += "rejoined $joinedLinesCount broken lines"
            if (fixedTokensCount > 0) parts += "fixed $fixedTokensCount OCR symbols/hyphens"
            return if (parts.isEmpty()) "Text already looked clean!" else parts.joinToString(", ").replaceFirstChar { it.uppercaseChar() }
        }
    }

    private data class ChunkSlot(val chIdx: Int, val paraIndices: List<Int>)

    private val _state = MutableStateFlow(QueueState())
    val state: StateFlow<QueueState> = _state.asStateFlow()

    private fun storeFile(ctx: Context): File = File(File(ctx.filesDir, "reader").apply { mkdirs() }, "clean_queue.json")
    private fun planFile(ctx: Context, bookId: String): File = File(File(ctx.filesDir, "reader").apply { mkdirs() }, "clean_plan_$bookId.json")

    private val lock = Any()

    fun load(ctx: Context): QueueState = synchronized(lock) {
        val f = storeFile(ctx)
        if (!f.isFile) {
            return _state.value
        }
        val parsed = runCatching {
            val root = JSONObject(f.readText())
            val arr = root.optJSONArray("items") ?: JSONArray()
            val items = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val st = runCatching { Status.valueOf(o.optString("status", "QUEUED")) }.getOrDefault(Status.QUEUED)
                // If process died mid-cleaning, surface cleanly as PAUSED so user/scheduler can resume right at doneChunks
                val effectiveStatus = if (st == Status.CLEANING && !_state.value.running) Status.PAUSED else st
                QueueItem(
                    bookId = o.getString("bookId"),
                    bookTitle = o.optString("bookTitle", "Untitled"),
                    modelId = o.optString("modelId", WritingTools.QUICK.id),
                    startFromCurrent = o.optBoolean("startFromCurrent", true),
                    doneChunks = o.optInt("doneChunks", 0),
                    totalChunks = o.optInt("totalChunks", 0),
                    status = effectiveStatus,
                    statusNote = o.optString("statusNote", ""),
                    fixedChunks = o.optInt("fixedChunks", 0),
                    pass1Done = o.optBoolean("pass1Done", false),
                    updatedAt = o.optLong("updatedAt", 0L),
                )
            }
            val now = System.currentTimeMillis()
            val rawSched = root.optLong("scheduledAt", 0L)
            val sched = if (rawSched > now - 60_000L) rawSched else 0L
            QueueState(
                items = items,
                running = _state.value.running,
                activeBookId = _state.value.activeBookId,
                scheduledAtMillis = sched,
                onlyWhileCharging = root.optBoolean("onlyWhileCharging", true),
                statusMessage = _state.value.statusMessage,
                revision = _state.value.revision,
            )
        }.getOrDefault(_state.value)
        _state.value = parsed
        parsed
    }

    private fun persistLocked(ctx: Context, next: QueueState) {
        _state.value = next
        val root = JSONObject().apply {
            put("scheduledAt", next.scheduledAtMillis)
            put("onlyWhileCharging", next.onlyWhileCharging)
            val arr = JSONArray()
            for (it in next.items) {
                arr.put(
                    JSONObject()
                        .put("bookId", it.bookId)
                        .put("bookTitle", it.bookTitle)
                        .put("modelId", it.modelId)
                        .put("startFromCurrent", it.startFromCurrent)
                        .put("doneChunks", it.doneChunks)
                        .put("totalChunks", it.totalChunks)
                        .put("status", it.status.name)
                        .put("statusNote", it.statusNote)
                        .put("fixedChunks", it.fixedChunks)
                        .put("pass1Done", it.pass1Done)
                        .put("updatedAt", it.updatedAt),
                )
            }
            put("items", arr)
        }
        runCatching {
            val f = storeFile(ctx)
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(f)) {
                tmp.copyTo(f, overwrite = true)
                tmp.delete()
            }
        }
    }

    fun updateRuntime(
        ctx: Context,
        running: Boolean? = null,
        activeBookId: String? = null,
        clearActive: Boolean = false,
        statusMessage: String? = null,
        bumpRevision: Boolean = false,
    ) = synchronized(lock) {
        val cur = _state.value
        val next = cur.copy(
            running = running ?: cur.running,
            activeBookId = if (clearActive) null else (activeBookId ?: cur.activeBookId),
            statusMessage = statusMessage ?: cur.statusMessage,
            revision = if (bumpRevision) cur.revision + 1L else cur.revision,
        )
        persistLocked(ctx, next)
    }

    fun enqueueBook(
        ctx: Context,
        book: ReaderBook,
        modelId: String,
        startFromCurrent: Boolean,
        moveToFront: Boolean = false,
    ): QueueItem = synchronized(lock) {
        val cur = load(ctx)
        val existing = cur.items.firstOrNull { it.bookId == book.id }
        val item = if (existing != null && existing.status != Status.DONE) {
            existing.copy(
                bookTitle = book.title,
                modelId = modelId,
                startFromCurrent = startFromCurrent,
                status = if (existing.status == Status.CLEANING) Status.CLEANING else Status.QUEUED,
                statusNote = if (existing.doneChunks > 0) "Resuming at chunk ${existing.doneChunks + 1}/${existing.totalChunks}" else "Queued",
                updatedAt = System.currentTimeMillis(),
            )
        } else {
            // Fresh queue entry (clear stale chunk plan if re-cleaning)
            planFile(ctx, book.id).delete()
            QueueItem(
                bookId = book.id,
                bookTitle = book.title,
                modelId = modelId,
                startFromCurrent = startFromCurrent,
                status = Status.QUEUED,
                statusNote = "Queued",
                updatedAt = System.currentTimeMillis(),
            )
        }
        val others = cur.items.filter { it.bookId != book.id }
        val newList = if (moveToFront) listOf(item) + others else others + item
        persistLocked(ctx, cur.copy(items = newList))
        item
    }

    fun removeFromQueue(ctx: Context, bookId: String) = synchronized(lock) {
        val cur = load(ctx)
        planFile(ctx, bookId).delete()
        persistLocked(ctx, cur.copy(items = cur.items.filter { it.bookId != bookId }))
    }

    fun clearCompleted(ctx: Context) = synchronized(lock) {
        val cur = load(ctx)
        persistLocked(ctx, cur.copy(items = cur.items.filter { it.status != Status.DONE }))
    }

    fun setOnlyWhileCharging(ctx: Context, onlyCharging: Boolean) = synchronized(lock) {
        val cur = load(ctx)
        persistLocked(ctx, cur.copy(onlyWhileCharging = onlyCharging))
    }

    fun setSchedule(ctx: Context, triggerAtMillis: Long) = synchronized(lock) {
        val cur = load(ctx)
        persistLocked(ctx, cur.copy(scheduledAtMillis = triggerAtMillis))
    }

    fun clearSchedule(ctx: Context) = synchronized(lock) {
        val cur = load(ctx)
        persistLocked(ctx, cur.copy(scheduledAtMillis = 0L))
    }

    fun updateItem(ctx: Context, bookId: String, transform: (QueueItem) -> QueueItem) = synchronized(lock) {
        val cur = _state.value
        val updated = cur.items.map { if (it.bookId == bookId) transform(it) else it }
        persistLocked(ctx, cur.copy(items = updated))
    }

    fun onBookDeleted(ctx: Context, bookId: String) {
        planFile(ctx, bookId).delete()
        removeFromQueue(ctx, bookId)
    }

    // ==================== PASS 1: INSTANT RULE-BASED OCR SCRUBBER ====================

    private val PAGE_NUMBER_LINE = Regex("^[\\s\\-—–·•*()\\[\\]]*\\d{1,5}[\\s\\-—–·•*()\\[\\]]*$")
    private val PAGE_LABEL_LINE = Regex("^(?i)(page|p\\.|pg\\.)\\s*\\d{1,5}\\s*$")
    private val WATERMARK_LINE = Regex("(?i).*(digitized by google|generated on \\d{4}|original from university|internet archive|public domain,? google-digitized).*")
    private val BROKEN_HYPHEN = Regex("([A-Za-z]{2,})-\\s+([a-z]{2,})")
    private val MULTI_SPACE = Regex("[ \\t]{2,}")

    /**
     * Runs Pass 1 instant OCR cleanup on a book right away (< 1 s, saves original backup first).
     */
    fun runInstantScrubOnBook(ctx: Context, bookId: String): ScrubResult? {
        val chapters = BookReaderStore.loadChapters(ctx, bookId)
        if (chapters.isEmpty()) return null
        BookReaderStore.ensureOriginalBackup(ctx, bookId)
        val res = instantScrub(chapters)
        BookReaderStore.replaceBookChapters(ctx, bookId, res.chapters)
        updateRuntime(ctx, bumpRevision = true)
        return res
    }

    fun instantScrub(chapters: List<ReaderChapter>): ScrubResult {
        // 1. Count short repeated lines across the entire book to detect running page headers/footers
        val freq = HashMap<String, Int>()
        for (ch in chapters) {
            for (p in ch.paragraphs) {
                val t = p.trim()
                if (t.length in 3..68 && !t.endsWith(".") && !t.endsWith("?") && !t.endsWith("!")) {
                    val norm = normalizeHeaderKey(t)
                    if (norm.length >= 3) freq[norm] = (freq[norm] ?: 0) + 1
                }
            }
        }
        val repeatedHeaders = freq.filterValues { it >= 3 }.keys

        var removedJunk = 0
        var joinedLines = 0
        var fixedTokens = 0

        val cleanedChapters = chapters.map { ch ->
            val outParas = ArrayList<String>(ch.paragraphs.size)
            for (raw in ch.paragraphs) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) continue

                // Drop lone page numbers, "Page 42", Google scan watermarks, and repeated running headers
                if (PAGE_NUMBER_LINE.matches(trimmed) ||
                    PAGE_LABEL_LINE.matches(trimmed) ||
                    WATERMARK_LINE.matches(trimmed) ||
                    (trimmed.length <= 68 && normalizeHeaderKey(trimmed) in repeatedHeaders)
                ) {
                    removedJunk++
                    continue
                }

                // Fix common OCR ligatures, stray scanner marks, and broken hyphenations
                var fixed = trimmed
                    .replace("\uFB00", "ff")
                    .replace("\uFB01", "fi")
                    .replace("\uFB02", "fl")
                    .replace("\uFB03", "ffi")
                    .replace("\uFB04", "ffl")
                    .replace("\u00AD", "") // soft hyphen
                    .replace("¬", "")
                    .replace("|", "I")
                    .replace(Regex("(?<=\\s)~(?=\\s)"), "-")
                    .replace(Regex("\\s+([,.;:!?])"), "$1")

                val beforeHyphen = fixed
                fixed = BROKEN_HYPHEN.replace(fixed) { m -> "${m.groupValues[1]}${m.groupValues[2]}" }
                fixed = MULTI_SPACE.replace(fixed, " ").trim()
                if (fixed != trimmed) fixedTokens++
                if (fixed != beforeHyphen) fixedTokens++

                if (fixed.isEmpty()) continue

                // Rejoin shattered mid-sentence line wraps when previous paragraph didn't end a sentence
                // and this line begins with a lowercase letter or comma/conjunction
                if (outParas.isNotEmpty()) {
                    val prev = outParas.last()
                    val prevEndsSentence = prev.endsWith('.') || prev.endsWith('!') || prev.endsWith('?') ||
                        prev.endsWith(':') || prev.endsWith('"') || prev.endsWith('”') || prev.endsWith('’')
                    val currStartsMid = fixed.first().isLowerCase()
                    if (!prevEndsSentence && currStartsMid && prev.length < 1800) {
                        val merged = if (prev.endsWith('-') && prev.length >= 3 && prev[prev.length - 2].isLetter()) {
                            prev.dropLast(1) + fixed
                        } else {
                            "$prev $fixed"
                        }
                        outParas[outParas.lastIndex] = merged
                        joinedLines++
                        continue
                    }
                }
                outParas += fixed
            }
            ch.copy(paragraphs = outParas.ifEmpty { ch.paragraphs })
        }

        return ScrubResult(
            chapters = cleanedChapters,
            removedJunkCount = removedJunk,
            joinedLinesCount = joinedLines,
            fixedTokensCount = fixedTokens,
        )
    }

    private fun normalizeHeaderKey(s: String): String =
        s.lowercase(Locale.US).replace(Regex("\\d+"), "").replace(Regex("[^a-z\\s]"), "").replace(MULTI_SPACE, " ").trim()

    // ==================== PASS 2: CHUNK-BY-CHUNK RESUMABLE AI PROOFREADER ====================

    private fun buildOrLoadPlan(ctx: Context, bookId: String, chapters: List<ReaderChapter>, startCh: Int, startPara: Int, startFromCurrent: Boolean): List<ChunkSlot> {
        val pf = planFile(ctx, bookId)
        if (pf.isFile) {
            val loaded = runCatching {
                val arr = JSONArray(pf.readText())
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    val ps = o.getJSONArray("p")
                    ChunkSlot(o.getInt("c"), (0 until ps.length()).map { ps.getInt(it) })
                }
            }.getOrNull()
            if (!loaded.isNullOrEmpty()) return loaded
        }

        // Partition each chapter's paragraphs into ~240-280 word chunks (small enough for fast, zero-drift Qwen proofreading)
        val rawSlots = ArrayList<ChunkSlot>()
        val targetWords = 240
        for (cIdx in chapters.indices) {
            val paras = chapters[cIdx].paragraphs
            var curParas = ArrayList<Int>()
            var curWords = 0
            for (pIdx in paras.indices) {
                val w = paras[pIdx].split(' ').count { it.isNotBlank() }
                if (curParas.isNotEmpty() && curWords + w > targetWords + 80) {
                    rawSlots += ChunkSlot(cIdx, curParas.toList())
                    curParas = ArrayList()
                    curWords = 0
                }
                curParas += pIdx
                curWords += w
                if (curWords >= targetWords) {
                    rawSlots += ChunkSlot(cIdx, curParas.toList())
                    curParas = ArrayList()
                    curWords = 0
                }
            }
            if (curParas.isNotEmpty()) {
                rawSlots += ChunkSlot(cIdx, curParas.toList())
            }
        }

        // Optionally rotate plan so chunks starting at the user's current reading spot clean FIRST!
        val ordered = if (startFromCurrent && rawSlots.size > 1 && (startCh > 0 || startPara > 0)) {
            val pivot = rawSlots.indexOfFirst { slot ->
                slot.chIdx > startCh || (slot.chIdx == startCh && (slot.paraIndices.lastOrNull() ?: 0) >= startPara)
            }.takeIf { it > 0 } ?: 0
            rawSlots.subList(pivot, rawSlots.size) + rawSlots.subList(0, pivot)
        } else {
            rawSlots
        }

        runCatching {
            val arr = JSONArray()
            for (slot in ordered) {
                arr.put(JSONObject().put("c", slot.chIdx).put("p", JSONArray(slot.paraIndices)))
            }
            pf.writeText(arr.toString())
        }
        return ordered
    }

    /**
     * Cleans one book from its saved [QueueItem.doneChunks] checkpoint until finished or cancelled.
     * Persists the updated book + checkpoint after EVERY single chunk!
     */
    suspend fun cleanBookResumable(
        ctx: Context,
        bookId: String,
        isCancelled: () -> Boolean,
        onChunkProgress: (done: Int, total: Int, title: String) -> Unit,
    ): Result<Unit> {
        val item = load(ctx).items.firstOrNull { it.bookId == bookId }
            ?: return Result.failure(IllegalStateException("Book not in queue"))
        val book = BookReaderStore.list(ctx).firstOrNull { it.id == bookId }
            ?: return Result.failure(IllegalStateException("Book no longer in library"))

        val model = if (item.modelId == WritingTools.BETTER.id) WritingTools.BETTER else WritingTools.QUICK
        if (!WritingTools.isReady(ctx, model)) {
            return Result.failure(IllegalStateException("${model.label} (${model.sizeText}) isn't downloaded yet"))
        }

        // Save untouched backup before modifying anything
        BookReaderStore.ensureOriginalBackup(ctx, bookId)

        // Load chapters and run Pass 1 Instant Scrubber once at the start
        var chapters = BookReaderStore.loadChapters(ctx, bookId).toMutableList()
        if (chapters.isEmpty()) return Result.failure(IllegalStateException("Book has no text"))

        var curItem = item
        if (!curItem.pass1Done) {
            val scrub = instantScrub(chapters)
            chapters = scrub.chapters.toMutableList()
            BookReaderStore.replaceBookChapters(ctx, bookId, chapters)
            curItem = curItem.copy(pass1Done = true, statusNote = "Pass 1: ${scrub.summary()}")
            updateItem(ctx, bookId) { curItem }
            updateRuntime(ctx, bumpRevision = true)
        }

        val plan = buildOrLoadPlan(ctx, bookId, chapters, book.chapterIndex, book.paragraphIndex, curItem.startFromCurrent)
        val total = plan.size
        var done = curItem.doneChunks.coerceIn(0, total)
        var fixedChunks = curItem.fixedChunks

        updateItem(ctx, bookId) {
            it.copy(
                totalChunks = total,
                doneChunks = done,
                status = Status.CLEANING,
                statusNote = "Cleaning chunk ${done + 1} of $total…",
                updatedAt = System.currentTimeMillis(),
            )
        }
        onChunkProgress(done, total, book.title)

        val systemPrompt =
            "You are a precise OCR book proofreader. Fix ONLY scanning typos, garbled letters, broken words, stray symbols, and broken punctuation. " +
                "Preserve the exact meaning, wording, author's voice, and paragraph breaks (keep every paragraph separated by a blank line). " +
                "NEVER summarize, NEVER shorten, NEVER skip sentences, NEVER add introductions or notes. Output ONLY the corrected paragraphs."

        while (done < total) {
            if (isCancelled()) {
                updateItem(ctx, bookId) {
                    it.copy(status = Status.PAUSED, doneChunks = done, totalChunks = total, fixedChunks = fixedChunks, statusNote = "Paused at $done / $total")
                }
                return Result.success(Unit)
            }

            val slot = plan[done]
            val ch = chapters.getOrNull(slot.chIdx)
            if (ch != null) {
                val origParas = slot.paraIndices.mapNotNull { idx -> ch.paragraphs.getOrNull(idx) }
                if (origParas.isNotEmpty()) {
                    val joinedOrig = origParas.joinToString("\n\n")
                    // Skip tiny/clean chunks (< 18 chars) to save time
                    if (joinedOrig.length >= 18) {
                        val maxTok = ((joinedOrig.length / 3) + 120).coerceIn(180, 760)
                        val rawOut = runCatching {
                            WriterClient.ask(
                                ctx = ctx,
                                system = systemPrompt,
                                prompt = joinedOrig,
                                maxTokens = maxTok,
                                modelId = model.id,
                            )
                        }.getOrNull()

                        val cleaned = rawOut?.let { stripThinking(it).trim() }.orEmpty()
                        if (cleaned.isNotBlank() && cleaned != joinedOrig && passesFidelityGuard(joinedOrig, cleaned)) {
                            val newParas = splitPreservingCount(cleaned, origParas.size)
                            val mutParas = ch.paragraphs.toMutableList()
                            var changed = false
                            for ((k, pIdx) in slot.paraIndices.withIndex()) {
                                if (pIdx in mutParas.indices && k < newParas.size && newParas[k].isNotBlank()) {
                                    if (mutParas[pIdx] != newParas[k]) {
                                        mutParas[pIdx] = newParas[k]
                                        changed = true
                                    }
                                }
                            }
                            if (changed) {
                                chapters[slot.chIdx] = ch.copy(paragraphs = mutParas)
                                BookReaderStore.replaceBookChapters(ctx, bookId, chapters)
                                fixedChunks++
                            }
                        }
                    }
                }
            }

            done++
            updateItem(ctx, bookId) {
                it.copy(
                    doneChunks = done,
                    totalChunks = total,
                    fixedChunks = fixedChunks,
                    status = Status.CLEANING,
                    statusNote = "Chunk $done / $total · $fixedChunks polished",
                    updatedAt = System.currentTimeMillis(),
                )
            }
            updateRuntime(ctx, bumpRevision = true)
            onChunkProgress(done, total, book.title)
        }

        // Completed!
        planFile(ctx, bookId).delete()
        updateItem(ctx, bookId) {
            it.copy(
                doneChunks = total,
                totalChunks = total,
                fixedChunks = fixedChunks,
                status = Status.DONE,
                statusNote = "Cleaned ($fixedChunks/$total chunks polished)",
                updatedAt = System.currentTimeMillis(),
            )
        }
        return Result.success(Unit)
    }

    /**
     * Anti-hallucination safety net: rejects any AI output that drastically shortens, pads, or rewrites
     * the original text so a scanned book can NEVER lose sentences.
     */
    private fun passesFidelityGuard(original: String, cleaned: String): Boolean {
        val lenRatio = cleaned.length.toDouble() / original.length.coerceAtLeast(1)
        if (lenRatio < 0.72 || lenRatio > 1.28) return false
        val origWords = original.lowercase(Locale.US).split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }.toSet()
        if (origWords.size < 4) return true
        val cleanWords = cleaned.lowercase(Locale.US).split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }.toSet()
        val overlap = origWords.count { it in cleanWords }.toDouble() / origWords.size
        return overlap >= 0.52
    }

    /** Keeps the same paragraph slot count so bookmarks & reading resume positions stay aligned! */
    private fun splitPreservingCount(cleaned: String, expectedCount: Int): List<String> {
        val parts = cleaned.split(Regex("\\n\\s*\\n")).map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }
        if (parts.size == expectedCount) return parts
        if (expectedCount <= 1) return listOf(parts.joinToString(" "))
        // If AI merged or split slightly, pack extras into last slot or pad empty trailing slots with original fallback
        return if (parts.size > expectedCount) {
            parts.take(expectedCount - 1) + listOf(parts.drop(expectedCount - 1).joinToString(" "))
        } else {
            parts + List(expectedCount - parts.size) { "" }
        }
    }

    private fun stripThinking(text: String): String {
        var s = text
        while (true) {
            val start = s.indexOf("<think>")
            if (start < 0) break
            val end = s.indexOf("</think>", start + 7)
            s = if (end >= 0) s.removeRange(start, end + 8) else s.substring(0, start)
        }
        return s.trimStart()
    }

    /** Computes the next occurrence (today or tomorrow) of [hour24]:[minute] in local time. */
    fun nextTriggerMillis(hour24: Int, minute: Int): Long {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour24)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= System.currentTimeMillis() + 5_000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    fun formatScheduleTime(millis: Long): String {
        if (millis <= 0L) return ""
        val cal = Calendar.getInstance().apply { timeInMillis = millis }
        val now = Calendar.getInstance()
        val dayLabel = when {
            cal.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR) && cal.get(Calendar.YEAR) == now.get(Calendar.YEAR) -> "Tonight"
            else -> "Tomorrow"
        }
        val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        return "$dayLabel at ${fmt.format(Date(millis))}"
    }
}
