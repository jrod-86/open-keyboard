// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import android.content.Context
import helium314.keyboard.latin.WriterClient
import helium314.keyboard.latin.WritingTools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Open Search (test 457, Jarrod): Offline RAG ("Offline Perplexity") powered by O-Board's
 * already-downloaded local Qwen models via the shared cross-process [WriterClient] / [WriterService]:
 * - [AiMode.INSTANT]: pure fast .zim search (zero AI, zero battery)
 * - [AiMode.QUICK]:   Qwen2.5 1.5B (1.1 GB, fast)
 * - [AiMode.BETTER]:  Qwen3 4B (2.5 GB, smarter reasoning)
 *
 * Pipeline:
 * 1. Qwen translates a natural-language question ("how to find water if I'm lost in the desert")
 *    into 5-6 focused encyclopedia/handbook lookup topics ("Desert survival, Solar still, Water purification...").
 * 2. Open Search retrieves matching offline .zim articles across all installed packs and extracts
 *    the most keyword-relevant paragraphs from the top 4 distinct articles.
 * 3. Qwen streams a practical, grounded offline answer citing the retrieved sources — ready to
 *    open any source article or send straight to Open Read for Supertonic 3 narration.
 */
object OpenSearchAi {
    private const val PREF_FILE = "open_search_prefs"
    private const val KEY_AI_MODE = "ai_search_mode"

    enum class AiMode(val id: String, val chipLabel: String, val fullLabel: String, val modelId: String?) {
        INSTANT("instant", "⚡ Instant", "Instant (No AI)", null),
        QUICK("quick", "✨ Quick 1.5B", "Qwen 1.5B (Quick)", WritingTools.QUICK.id),
        BETTER("better", "🧠 Better 4B", "Qwen 4B (Better)", WritingTools.BETTER.id);

    /** Rough battery impact of the mode, shown in the search tab explainer strip. */
    val batteryLabel: String
        get() = when (this) {
            INSTANT -> "Low battery"
            QUICK -> "Medium battery"
            BETTER -> "High battery"
        }

    /** Plain-English explanation of what the selected mode actually does. */
    val modeDescription: String
        get() = when (this) {
            INSTANT -> "Searches titles across your downloaded offline packs immediately — no AI runs, so it's instant and uses almost no battery."
            QUICK -> "Runs a small offline AI (1.5B) to pick search topics, read your top matching articles, and write a fast cited summary."
            BETTER -> "Runs a smarter offline AI (4B) for harder questions, symptom reasoning, and richer multi-pack answers — slower and uses more battery."
        }
    }

    data class AiAnswerResult(
        val query: String,
        val mode: AiMode,
        val topics: List<String>,
        val answerText: String,
        val sources: List<ZimReader.SearchHit>,
        val expandedHits: List<ZimReader.SearchHit>,
    )

    fun getMode(ctx: Context): AiMode {
        val saved = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).getString(KEY_AI_MODE, AiMode.INSTANT.id)
        return AiMode.entries.firstOrNull { it.id == saved } ?: AiMode.INSTANT
    }

    fun setMode(ctx: Context, mode: AiMode) {
        ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_AI_MODE, mode.id)
            .apply()
    }

    fun isModelReady(ctx: Context, mode: AiMode): Boolean = when (mode) {
        AiMode.INSTANT -> true
        AiMode.QUICK -> WritingTools.isReady(ctx, WritingTools.QUICK)
        AiMode.BETTER -> WritingTools.isReady(ctx, WritingTools.BETTER)
    }

    fun modelFor(mode: AiMode): WritingTools.Model? = when (mode) {
        AiMode.INSTANT -> null
        AiMode.QUICK -> WritingTools.QUICK
        AiMode.BETTER -> WritingTools.BETTER
    }

    suspend fun runSmartSearch(
        ctx: Context,
        mode: AiMode,
        question: String,
        filterFile: File? = null,
        filterFiles: Set<File> = emptySet(),
        smartRouting: Boolean = true,
        onStage: (String) -> Unit,
        onTopicsReady: (List<String>, List<ZimReader.SearchHit>) -> Unit,
        onStreamText: (String) -> Unit,
    ): Result<AiAnswerResult> {
        val cleanQ = question.trim()
        runCatching {
                android.util.Log.d("OpenSearchAi", "runSmartSearch mode=${mode.name} questionLen=${cleanQ.length}")
        }
        val modelId = mode.modelId ?: return Result.failure(IllegalStateException("Select Quick 1.5B or Better 4B for AI answers"))
        if (!isModelReady(ctx, mode)) {
            val m = modelFor(mode)!!
            return Result.failure(IllegalStateException("${m.label} (${m.sizeText}) isn't downloaded yet"))
        }

        return try {
            // Stage 1: Ask Qwen to translate the natural question into up to 8 crisp lookup topics
            onStage("Understanding your question…")
            val planSystem = "You are an offline encyclopedia search planner. Output ONLY up to 8 short English Wikipedia, medical, or survival handbook article titles (1 to 3 words each), separated by commas. No numbering, no bullets, no colons, no prices, no explanations, and never answer the question. Example: Wilderness survival, Water purification, Solar still, Rainwater harvesting, Dew, Drinking water"
            val planPrompt = buildPlanPrompt(cleanQ, mode)
            val rawTopics = try {
                WriterClient.ask(
                    ctx = ctx,
                    system = planSystem,
                    prompt = planPrompt,
                    maxTokens = stage1MaxTokens(mode),
                    modelId = modelId,
                ).orEmpty()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                ""
            }

            val queryIsLatin = cleanQ.none { it.isLetter() && it.code > 0x024F }
            val aiTopics = parseTopics(stripThinking(rawTopics), queryIsLatin)
            val fallbackTopics = ZimReader.extractSmartTopics(cleanQ)
            val combinedTopics = LinkedHashSet<String>().apply {
                addAll(aiTopics)
                addAll(fallbackTopics)
            }.take(12)

            currentCoroutineContext().ensureActive()

            // Stage 2: Search all installed .zim packs with AI topics + natural-language fallback
            runCatching {
                android.util.Log.d("OpenSearchAi", "planned topics: ${combinedTopics.size}")
            }
            onStage("Searching offline libraries…")
            // Smart auto-category routing: pick only the packs that match the query
            // domain unless the caller explicitly filtered packs.
            val routedFiles = if (filterFiles.isEmpty() && filterFile == null && smartRouting) {
                val installed = OpenSearchCatalog.listInstalledModules(ctx)
                OpenSearchRouter.routeModules(cleanQ, installed).map { it.file }.toSet()
            } else {
                if (filterFile != null) setOf(filterFile) else filterFiles
            }
            val expandedHits = OpenSearchCatalog.searchByTopics(
                ctx = ctx,
                originalQuery = cleanQ,
                topics = combinedTopics,
                filterFiles = routedFiles,
                maxTotal = 40,
            )
            runCatching {
                android.util.Log.d("OpenSearchAi", "offline search hits: ${expandedHits.size}")
            }
            onTopicsReady(combinedTopics.take(6), expandedHits)

            currentCoroutineContext().ensureActive()

            // Stage 3: Read high-signal excerpts from the top 4 diverse offline articles (R13-1: dedup titles + cap per pack)
            val topSources = selectDiverseTopSources(expandedHits, maxSources = 4, maxPerModule = 2)
            onStage(
                if (topSources.isNotEmpty()) "Reading ${topSources.size} offline article${if (topSources.size == 1) "" else "s"}…"
                else "Thinking offline…",
            )
            val keywords = ZimReader.extractKeywords(cleanQ) + combinedTopics.flatMap { ZimReader.extractKeywords(it) }
            val excerpts = withContext(Dispatchers.IO) {
                val candidateExcerpts = ArrayList<Pair<ZimReader.SearchHit, String>>(topSources.size)
                var budget = 3200
                for (hit in topSources) {
                    currentCoroutineContext().ensureActive()
                    if (budget < 300) break
                    val reader = OpenSearchCatalog.getOrOpenReader(hit.moduleFile) ?: continue
                    val snippet = reader.readRelevantExcerpt(hit.entryIndex, keywords, maxChars = budget.coerceAtMost(950))
                    candidateExcerpts += hit to snippet
                    if (snippet.isNotBlank()) budget -= snippet.length
                }
                formatCitedExcerpts(candidateExcerpts)
            }
            val contextBlock = excerpts.first
            val citedSources = excerpts.second

            currentCoroutineContext().ensureActive()

            // Stage 4: Stream a clear, practical, grounded answer from Qwen
            onStage("Writing offline answer (${mode.chipLabel})…")
            val answerSystem = buildAnswerSystemPrompt(hasExcerpts = contextBlock.isNotBlank())
            val answerPrompt = if (contextBlock.isNotBlank()) {
                "Offline library excerpts:\n$contextBlock\n\nQuestion: $cleanQ\n\nAnswer:"
            } else {
                "Question: $cleanQ\n\nAnswer:"
            }

            val finalRaw = WriterClient.ask(
                ctx = ctx,
                system = answerSystem,
                prompt = answerPrompt,
                maxTokens = stage4MaxTokens(mode),
                modelId = modelId,
                onPiece = { sofar ->
                    val cleaned = stripThinking(sofar)
                    if (cleaned.isNotBlank()) onStreamText(cleaned)
                },
            )
            // A concurrent cancellation can make WriterClient.ask return null; check the
            // cancellation state FIRST so the caller sees CancellationException instead
            // of a misleading IllegalStateException("model is busy").
            currentCoroutineContext().ensureActive()
            val finalAnswer = finalRaw ?: error("The local AI model is busy right now — try again in a moment")

            val finalClean = stripThinking(finalAnswer).trim()
            if (finalClean.isBlank()) error("Local AI returned an empty response")

            Result.success(
                AiAnswerResult(
                    query = cleanQ,
                    mode = mode,
                    topics = combinedTopics.take(6),
                    answerText = finalClean,
                    sources = citedSources.ifEmpty { topSources },
                    expandedHits = expandedHits,
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Formats non-blank excerpts with 1-based citation numbers that strictly match the index of
     * each entry in the returned `usedSources` list (skipping blank excerpts without leaving gaps).
     */
    internal fun formatCitedExcerpts(
        candidates: List<Pair<ZimReader.SearchHit, String>>,
        maxTotalChars: Int = 3200,
    ): Pair<String, List<ZimReader.SearchHit>> {
        val sb = StringBuilder(maxTotalChars + 256)
        val usedSources = ArrayList<ZimReader.SearchHit>(candidates.size)
        var budget = maxTotalChars
        for ((hit, rawSnippet) in candidates) {
            if (budget < 300) break
            val snippet = rawSnippet.trim()
            if (snippet.isBlank()) continue
            val clipped = if (snippet.length > budget) snippet.take(budget) else snippet
            usedSources += hit
            sb.append("[").append(usedSources.size).append("] ").append(hit.title)
                .append(" (").append(hit.moduleName).append("):\n")
                .append(clipped).append("\n\n")
            budget -= clipped.length
        }
        return sb.toString().trim() to usedSources
    }

    /**
     * Builds the system prompt for the final answer. When offline excerpts are available the model
     * should cite them with [1]/[2] AND still give a clear practical answer from general offline
     * knowledge when the excerpts only partially match, briefly noting which parts came from
     * general knowledge vs the downloaded packs (never refusing over loosely related excerpts).
     */
    internal fun buildAnswerSystemPrompt(hasExcerpts: Boolean): String {
        return if (hasExcerpts) {
            "You are Open Search, a helpful offline knowledge assistant. Answer the user's question clearly and practically using the offline library excerpts provided below. " +
                "Put the source number like [1] or [2] right after facts from the excerpts (example: 'Tighten until bleeding stops [1].'). " +
                "Ignore any excerpt that is clearly about a different topic or species (for example, do not use a pet article for a human medical question). " +
                "If the excerpts are only partially relevant, or don't directly answer the question, STILL give a clear, practical answer from your general offline knowledge, " +
                "briefly noting which parts came from general knowledge and which came from the downloaded packs. " +
                "Never refuse just because the excerpts don't contain the answer. " +
                "Write in clean, short paragraphs or simple numbered steps. " +
                "Do not invent fake statistics or citations. Never repeat the same step, sentence, or phrase twice. " +
                "Keep the answer concise, accurate, and easy to listen to."
        } else {
            "You are Open Search, a helpful offline knowledge assistant. No directly matching article was found in the user's downloaded packs. " +
                "Note briefly that it wasn't found in the downloaded offline packs. " +
                "If the question asks about live, current, local-store, or future events (prices, weather, store hours, sports, or awards), " +
                "say clearly that you are offline and cannot check live or future information—do not guess winners, dates, or hours. " +
                "Otherwise give a concise, practical general-knowledge answer. Do not invent [1] or other bracketed citations."
        }
    }

    internal fun parseTopics(raw: String, queryIsLatin: Boolean = true): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.replace('\n', ',')
            .split(',', ';', '|')
            .map { s ->
                s.replace(Regex("^\\s*[\\d•\\-*]+\\.?\\s*"), "")
                    .trim(' ', '"', '\'', '.', ':', '-', '(', ')')
            }
            .filter {
                it.length in 2..42 &&
                    !it.startsWith("topic", ignoreCase = true) &&
                    ':' !in it &&
                    '$' !in it &&
                    (!queryIsLatin || it.none { ch -> ch.isLetter() && ch.code > 0x024F })
            }
            .distinctBy { it.lowercase() }
            .take(8)
    }

    /** R14-1: Cleans markdown bold/headings/bullets so copied or Open Read TTS text is neat & natural. */
    internal fun stripMarkdownForSpeech(raw: String): String {
        if (raw.isBlank()) return ""
        val cleanedLines = raw.replace("\r\n", "\n")
            .replace('\r', '\n')
            .lines()
            .map { line ->
                var s = line.replace(Regex("^\\s*#{1,6}\\s+"), "")
                s = s.replace(Regex("^(\\s*)[-*]\\s+"), "$1• ")
                s = s.replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
                s = s.replace(Regex("__(.+?)__"), "$1")
                s = s.replace(Regex("`([^`]+)`"), "$1")
                s = s.replace("**", "")
                s.trimEnd()
            }
        return cleanedLines.joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    /** R13-1: Stage 1 topic-planner token budget (gives Qwen3 4B enough headroom). */
    internal fun stage1MaxTokens(mode: AiMode): Int = if (mode == AiMode.BETTER) 160 else 100

    /** R13-1 / R14-1: Stage 4 answer token budget (prevents Qwen3 4B & Quick 1.5B mid-sentence truncation). */
    internal fun stage4MaxTokens(mode: AiMode): Int = if (mode == AiMode.BETTER) 640 else 520

    /** R13-1: Appends /no_think for Qwen3 4B in Stage 1 so <think> blocks never eat the topic budget. */
    internal fun buildPlanPrompt(question: String, mode: AiMode): String =
        if (mode == AiMode.BETTER) "Question: $question /no_think\nTopics:"
        else "Question: $question\nTopics:"

    /**
     * R13-1: Picks up to [maxSources] diverse top articles without letting one large pack (e.g. Wikipedia)
     * crowd out specialist packs (Military Medicine, Cooking Q&A, Appropedia, WikiVet).
     * Pass 1 deduplicates normalized titles and caps each module to [maxPerModule]; Pass 2 fills any
     * remaining slots (e.g. when the user filtered to a single pack).
     */
    internal fun selectDiverseTopSources(
        hits: List<ZimReader.SearchHit>,
        maxSources: Int = 4,
        maxPerModule: Int = 2,
    ): List<ZimReader.SearchHit> {
        if (hits.isEmpty() || maxSources <= 0) return emptyList()
        val chosen = ArrayList<ZimReader.SearchHit>(maxSources)
        val seenTitles = HashSet<String>()
        val countByModule = HashMap<File, Int>()
        for (hit in hits) {
            if (chosen.size >= maxSources) break
            val normTitle = hit.title.trim().lowercase()
            if (normTitle in seenTitles) continue
            val modCount = countByModule[hit.moduleFile] ?: 0
            if (modCount >= maxPerModule) continue
            chosen += hit
            seenTitles += normTitle
            countByModule[hit.moduleFile] = modCount + 1
        }
        if (chosen.size < maxSources) {
            for (hit in hits) {
                if (chosen.size >= maxSources) break
                val normTitle = hit.title.trim().lowercase()
                if (normTitle in seenTitles) continue
                chosen += hit
                seenTitles += normTitle
            }
        }
        return chosen
    }

    /** Strips Qwen3 `<think>...</think>` reasoning blocks cleanly (including mid-stream incomplete tags). */
    internal fun stripThinking(text: String): String {
        var s = text
        while (true) {
            val start = s.indexOf("<think>")
            if (start < 0) break
            val end = s.indexOf("</think>", start + 7)
            s = if (end >= 0) {
                s.removeRange(start, end + 8)
            } else {
                s.substring(0, start)
            }
        }
        return s.trimStart()
    }
}
