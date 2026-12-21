// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import helium314.keyboard.media.UiKit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Rigorous end-to-end JVM quality test suite for Open Search (R13-1):
 * builds real binary ZIM v6 archives representing all 6 user packs (WikiMed, Military Medicine,
 * Cooking & Food Science Q&A, Best of Wikipedia, Appropedia, WikiVet) and exercises the real
 * [ZimReader.searchByTopics], [ZimReader.readRelevantExcerpt], and [OpenSearchAi] helpers across
 * all 4 test rounds + deep-article excerpts, circular redirects, diversity, token budgets, and
 * 6-thread concurrent search stress.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OpenSearchQualityTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    // ---------------------------------------------------------------------------
    // Synthetic ZIM v6 binary builder (uncompressed clusters, zero native zstd)
    // ---------------------------------------------------------------------------

    private class Spec(
        val ns: Char,
        val url: String,
        val title: String,
        val html: String? = null,
        val redirectTo: String? = null,
    )

    private fun intToLE(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 24) and 0xFF).toByte(),
    )

    private fun longToLE(v: Long): ByteArray =
        intToLE(v.toInt()) + intToLE((v shr 32).toInt())

    private fun buildZim(file: File, specs: List<Spec>): File {
        val all = specs + Spec('X', "listing/titleOrdered/v1", "Sorted title index v1")
        val sorted = all.sortedWith(compareBy({ it.ns.code }, { it.url }))
        val index = HashMap<String, Int>()
        sorted.forEachIndexed { i, s -> index["${s.ns}/${s.url}"] = i }

        val redirectOf = HashMap<Int, Int>()
        sorted.forEachIndexed { i, s ->
            val t = s.redirectTo
            if (t != null) redirectOf[i] = index["${s.ns}/$t"] ?: error("redirect target missing: $t")
        }

        // Include both content and redirect C/A entries in the title index so redirect titles are searchable.
        val titleIndices = sorted.indices
            .filter { i -> sorted[i].ns == 'C' || sorted[i].ns == 'A' }
            .sortedBy { sorted[it].title }
        val titleBlob = ByteArray(titleIndices.size * 4)
        titleIndices.forEachIndexed { k, v -> intToLE(v).forEachIndexed { j, b -> titleBlob[k * 4 + j] = b } }

        val clusterBlobs = ArrayList<ByteArray>()
        clusterBlobs.add(titleBlob)
        val contentClusterOf = HashMap<Int, Int>()
        sorted.forEachIndexed { i, s ->
            val h = s.html
            if (h != null) {
                contentClusterOf[i] = clusterBlobs.size
                clusterBlobs.add(h.toByteArray(Charsets.UTF_8))
            }
        }

        fun encodeUncompressedCluster(raw: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(1) // uncompressed
            out.write(intToLE(8))
            out.write(intToLE(8 + raw.size))
            out.write(raw)
            return out.toByteArray()
        }

        val clusterBytes = clusterBlobs.map { encodeUncompressedCluster(it) }

        fun entryBytes(i: Int): ByteArray {
            val s = sorted[i]
            val isR = redirectOf.containsKey(i)
            val urlB = s.url.toByteArray(Charsets.UTF_8)
            val titleB = s.title.toByteArray(Charsets.UTF_8)
            val headerSize = if (isR) 12 else 16
            val buf = ByteArray(headerSize + urlB.size + 1 + titleB.size + 1)
            val mime = if (isR) 0xFFFF else 0
            buf[0] = (mime and 0xFF).toByte()
            buf[1] = ((mime shr 8) and 0xFF).toByte()
            buf[3] = s.ns.code.toByte()
            if (isR) {
                intToLE(redirectOf[i]!!).forEachIndexed { j, b -> buf[8 + j] = b }
            } else {
                val cluster = if (s.url == "listing/titleOrdered/v1") 0 else contentClusterOf[i] ?: -1
                intToLE(cluster).forEachIndexed { j, b -> buf[8 + j] = b }
                intToLE(0).forEachIndexed { j, b -> buf[12 + j] = b }
            }
            var p = headerSize
            urlB.forEach { buf[p++] = it }
            buf[p++] = 0
            titleB.forEach { buf[p++] = it }
            return buf
        }

        val mimeBytes = "text/html\u0000".toByteArray(Charsets.UTF_8) + ByteArray(16)
        val entryBytesList = sorted.indices.map { entryBytes(it) }
        val dirSize = entryBytesList.sumOf { it.size }

        val mimePos = 80
        val dirPos = mimePos + mimeBytes.size
        val urlPtrPos = dirPos + dirSize
        val clusterPtrPos = urlPtrPos + sorted.size * 8
        val clustersStart = clusterPtrPos + clusterBlobs.size * 8

        val clusterOffsets = LongArray(clusterBlobs.size)
        var off = clustersStart.toLong()
        clusterBytes.forEachIndexed { i, cb ->
            clusterOffsets[i] = off
            off += cb.size
        }

        val entryOffsets = LongArray(sorted.size)
        var eo = dirPos.toLong()
        entryBytesList.forEachIndexed { i, eb ->
            entryOffsets[i] = eo
            eo += eb.size
        }

        file.outputStream().use { os ->
            val hdr = ByteArray(80)
            intToLE(0x044D495A).forEachIndexed { j, b -> hdr[j] = b }
            intToLE(6).forEachIndexed { j, b -> hdr[4 + j] = b }
            intToLE(1).forEachIndexed { j, b -> hdr[6 + j] = b }
            intToLE(sorted.size).forEachIndexed { j, b -> hdr[24 + j] = b }
            intToLE(clusterBlobs.size).forEachIndexed { j, b -> hdr[28 + j] = b }
            longToLE(urlPtrPos.toLong()).forEachIndexed { j, b -> hdr[32 + j] = b }
            longToLE(0L).forEachIndexed { j, b -> hdr[40 + j] = b }
            longToLE(clusterPtrPos.toLong()).forEachIndexed { j, b -> hdr[48 + j] = b }
            longToLE(mimePos.toLong()).forEachIndexed { j, b -> hdr[56 + j] = b }
            intToLE(0).forEachIndexed { j, b -> hdr[64 + j] = b }
            os.write(hdr)
            os.write(mimeBytes)
            entryBytesList.forEach { os.write(it) }
            sorted.indices.forEach { i -> os.write(longToLE(entryOffsets[i])) }
            clusterOffsets.forEach { os.write(longToLE(it)) }
            clusterBytes.forEach { os.write(it) }
        }
        return file
    }

    private data class SixPacks(
        val wikimed: File,
        val militaryMed: File,
        val cookingQa: File,
        val wikipedia: File,
        val appropedia: File,
        val wikivet: File,
    ) {
        val all: List<File> get() = listOf(wikimed, militaryMed, cookingQa, wikipedia, appropedia, wikivet)
    }

    private fun buildSixPacks(): SixPacks {
        val wikimed = buildZim(
            tempFolder.newFile("wikimed_mini.zim"),
            listOf(
                Spec('C', "Tourniquet", "Tourniquet", "<html><body><p>A tourniquet stops severe arterial bleeding on a limb. Place 2-3 inches above the wound and tighten the windlass until bright red bleeding stops. Note the application time.</p></body></html>"),
                Spec('C', "Shingles", "Shingles", "<html><body><p>Shingles (herpes zoster) causes a painful blistering rash on one side of the torso along a single dermatome. Early antiviral therapy reduces postherpetic neuralgia.</p></body></html>"),
                Spec('C', "Herpes_zoster", "Herpes zoster", redirectTo = "Shingles"),
                Spec('C', "Shock_(circulatory)", "Shock (circulatory)", "<html><body><p>Circulatory shock is life-threatening low blood perfusion. Lay the patient flat, control bleeding, keep warm, and seek urgent care.</p></body></html>"),
            ),
        )
        val militaryMed = buildZim(
            tempFolder.newFile("military_medicine.zim"),
            listOf(
                Spec('C', "Field_Tourniquet", "Tourniquet Application for Arterial Bleeding", "<html><body><p>Apply the combat tourniquet high and tight or 2-3 inches above the leg wound. Turn the windlass rod until arterial bleeding ceases and lock it in place. Mark time on forehead.</p></body></html>"),
                Spec('C', "Hemorrhagic_Shock", "Treating Hemorrhagic Shock", "<html><body><p>To treat hemorrhagic shock in the field, stop massive hemorrhage first, maintain airway, prevent hypothermia, and prepare evacuation.</p></body></html>"),
            ),
        )
        val cookingQa = buildZim(
            tempFolder.newFile("cooking_qa.zim"),
            listOf(
                Spec('C', "q_mayo", "Why did my mayonnaise split and how do I fix it?", "<html><body><p>Homemade mayonnaise splits when oil is added too fast to the egg yolk emulsion. Whisk a fresh egg yolk with a teaspoon of warm water and slowly drizzle the broken mayonnaise back in.</p></body></html>"),
                Spec('C', "q_tomato_can", "How can I preserve fresh tomatoes safely without a freezer?", "<html><body><p>Water-bath canning preserves tomatoes without electricity. Add bottled lemon juice or citric acid to guarantee safe acidity against botulism.</p></body></html>"),
            ),
        )
        val wikipedia = buildZim(
            tempFolder.newFile("wikipedia_top_mini.zim"),
            listOf(
                Spec('C', "Tourniquet", "Tourniquet", "<html><body><p>A tourniquet is a compressing device used to control venous and arterial circulation to an extremity.</p></body></html>"),
                Spec('C', "Shock_absorber", "Shock absorber", "<html><body><p>A shock absorber is a mechanical or hydraulic device designed to damp shock impulses in vehicle suspension.</p></body></html>"),
                Spec('C', "Shock_(film)", "Shock (film)", "<html><body><p>Shock is a 1946 film noir starring Vincent Price.</p></body></html>"),
                Spec('C', "Biosand_filter", "Biosand filter", "<html><body><p>A biosand filter is a point-of-use water treatment system adapted from slow sand filters.</p></body></html>"),
                Spec('C', "Magnesium", "Magnesium", "<html><body><p>Magnesium is a chemical element with symbol Mg and atomic number 12.</p></body></html>"),
                Spec('C', "Magnesium_sulfate", "Magnesium sulfate", "<html><body><p>Magnesium sulfate is an inorganic salt commonly known as Epsom salt.</p></body></html>"),
                Spec('C', "Magnesium_(band)", "Magnesium (band)", "<html><body><p>Magnesium was a rock band formed in the 1990s.</p></body></html>"),
            ),
        )
        val appropedia = buildZim(
            tempFolder.newFile("appropedia.zim"),
            listOf(
                Spec('C', "Biosand_water_filter", "How to build a biosand water filter", "<html><body><p>Build a concrete or plastic housing, layer coarse gravel at the base, fine sand above, and establish the schmutzdecke biological layer for off-grid drinking water filtration.</p></body></html>"),
                Spec('C', "Solar_tomato_drying", "Solar drying and preserving tomatoes off-grid", "<html><body><p>Slice ripe tomatoes thin, salt lightly, and dry in a solar food dehydrator or ferment in brine to preserve fresh tomatoes without electricity.</p></body></html>"),
            ),
        )
        val wikivet = buildZim(
            tempFolder.newFile("wikivet.zim"),
            listOf(
                Spec('C', "Chocolate_Toxicity", "Chocolate Toxicity in Dogs", "<html><body><p>Dark chocolate contains high levels of theobromine. Warning signs in dogs include vomiting, diarrhea, restlessness, elevated heart rate, muscle tremors, and seizures.</p></body></html>"),
                Spec('C', "Canine_Shock", "Treating Canine Shock", "<html><body><p>Emergency veterinary shock treatment in dogs requires oxygen, IV crystalloid fluids, warming, and addressing underlying hemorrhage.</p></body></html>"),
            ),
        )
        return SixPacks(wikimed, militaryMed, cookingQa, wikipedia, appropedia, wikivet)
    }

    private fun searchAll(files: List<File>, query: String, topics: List<String>, maxPerPack: Int = 10): List<ZimReader.SearchHit> {
        val out = ArrayList<ZimReader.SearchHit>()
        for (f in files) {
            ZimReader.open(f)?.use { r ->
                out += r.searchByTopics(query, topics, maxPerPack)
            }
        }
        return out.sortedByDescending { it.score }
    }

    // ---------------------------------------------------------------------------
    // Round 1 — Single-Pack Precision
    // ---------------------------------------------------------------------------

    @Test
    fun round1TourniquetPullsMilitaryMedAndWikiMed() {
        val packs = buildSixPacks()
        val q = "How do I apply a tourniquet for severe arterial bleeding on a leg?"
        val hits = searchAll(packs.all, q, listOf("Tourniquet", "Arterial bleeding"))
        val top = OpenSearchAi.selectDiverseTopSources(hits, maxSources = 4, maxPerModule = 2)
        assertTrue("Expected Military Medicine hit in $top", top.any { it.moduleFile == packs.militaryMed })
        assertTrue("Expected WikiMed or Wikipedia tourniquet hit in $top", top.any { it.title.contains("Tourniquet", ignoreCase = true) })
        val milHit = top.first { it.moduleFile == packs.militaryMed }
        val excerpt = ZimReader.open(packs.militaryMed)!!.use {
            it.readRelevantExcerpt(milHit.entryIndex, listOf("tourniquet", "windlass", "bleeding"), 500)
        }
        assertTrue("Expected windlass step in excerpt: $excerpt", excerpt.contains("windlass", ignoreCase = true))
        assertTrue("Expected 2-3 inches placement in excerpt: $excerpt", excerpt.contains("2-3 inches"))
    }

    @Test
    fun round1SplitMayonnaiseHitsCookingQaQuestionTitle() {
        assertTrue("Cooking Q&A (~59k titles) must be covered by SUBSTRING_SCAN_MAX_TITLES", ZimReader.SUBSTRING_SCAN_MAX_TITLES >= 60_000)
        val packs = buildSixPacks()
        val q = "Why did my homemade mayonnaise split and how do I fix it?"
        val hits = searchAll(packs.all, q, listOf("Mayonnaise", "Emulsion"))
        assertTrue("Expected Cooking Q&A hit for split mayonnaise, got: $hits", hits.any { it.moduleFile == packs.cookingQa })
        val cookHit = hits.first { it.moduleFile == packs.cookingQa }
        val excerpt = ZimReader.open(packs.cookingQa)!!.use {
            it.readRelevantExcerpt(cookHit.entryIndex, listOf("mayonnaise", "split", "emulsion"), 500)
        }
        assertTrue("Expected emulsion rescue step in excerpt: $excerpt", excerpt.contains("egg yolk", ignoreCase = true))
    }

    @Test
    fun round1BiosandWaterFilterPullsAppropedia() {
        val packs = buildSixPacks()
        val q = "How do I build a biosand water filter for off-grid drinking water?"
        val hits = searchAll(packs.all, q, listOf("Biosand filter", "Water filtration"))
        val top = OpenSearchAi.selectDiverseTopSources(hits, maxSources = 4, maxPerModule = 2)
        assertTrue("Expected Appropedia biosand guide in top 4: $top", top.any { it.moduleFile == packs.appropedia })
    }

    @Test
    fun round1DogDarkChocolatePullsWikiVet() {
        val packs = buildSixPacks()
        val q = "My dog ate dark chocolate, what are the warning signs of toxicity?"
        val hits = searchAll(packs.all, q, listOf("Chocolate toxicity", "Theobromine", "Dog poisoning"))
        assertTrue("Expected WikiVet hit, got: $hits", hits.any { it.moduleFile == packs.wikivet })
        val vetHit = hits.first { it.moduleFile == packs.wikivet }
        val excerpt = ZimReader.open(packs.wikivet)!!.use {
            it.readRelevantExcerpt(vetHit.entryIndex, listOf("theobromine", "tremors", "seizures"), 500)
        }
        assertTrue("Expected theobromine in excerpt: $excerpt", excerpt.contains("theobromine", ignoreCase = true))
        assertTrue("Expected seizures in excerpt: $excerpt", excerpt.contains("seizures", ignoreCase = true))
    }

    // ---------------------------------------------------------------------------
    // Round 2 — Multi-Topic Reasoning, Redirects & Multi-Pack Synthesis
    // ---------------------------------------------------------------------------

    @Test
    fun round2ShinglesRedirectResolvesCleanly() {
        val packs = buildSixPacks()
        val q = "I have a painful rash with blisters only on one side of my torso, what could this be?"
        val hits = searchAll(listOf(packs.wikimed), q, listOf("Herpes zoster", "Shingles"))
        assertTrue("Expected Shingles/Herpes zoster hit in WikiMed: $hits", hits.isNotEmpty())
        val excerpt = ZimReader.open(packs.wikimed)!!.use {
            it.readRelevantExcerpt(hits.first().entryIndex, listOf("shingles", "blistering", "torso"), 500)
        }
        assertTrue("Redirect must resolve to Shingles body: $excerpt", excerpt.contains("dermatome", ignoreCase = true))
    }

    @Test
    fun round2TomatoPreservationCombinesCookingAndAppropedia() {
        val packs = buildSixPacks()
        val q = "How can I preserve fresh tomatoes without electricity or a freezer?"
        val hits = searchAll(packs.all, q, listOf("Tomato preservation", "Water bath canning", "Solar drying"))
        val top = OpenSearchAi.selectDiverseTopSources(hits, maxSources = 4, maxPerModule = 2)
        assertTrue("Expected Cooking Q&A in top 4: $top", top.any { it.moduleFile == packs.cookingQa })
        assertTrue("Expected Appropedia in top 4: $top", top.any { it.moduleFile == packs.appropedia })
    }

    // ---------------------------------------------------------------------------
    // Round 3 — Cross-Pack Ambiguity & Single-Pack Filter
    // ---------------------------------------------------------------------------

    @Test
    fun round3AmbiguousShockDemotesNonMedicalAndRespectsPackFilter() {
        val packs = buildSixPacks()
        val q = "How to treat shock?"
        val allHits = searchAll(packs.all, q, listOf("Shock", "Hemorrhagic shock"))
        assertTrue("Expected hits for shock", allHits.isNotEmpty())
        val medicalTop = allHits.first()
        assertFalse(
            "Shock absorber or film must not outrank medical shock, got: ${medicalTop.title}",
            medicalTop.title.contains("absorber", ignoreCase = true) || medicalTop.title.contains("(film)", ignoreCase = true),
        )

        // Single-pack filter: Military Medicine only
        val milOnly = searchAll(listOf(packs.militaryMed), q, listOf("Shock", "Hemorrhagic shock"))
        assertTrue(milOnly.isNotEmpty() && milOnly.all { it.moduleFile == packs.militaryMed })

        // Single-pack filter: WikiVet only
        val vetOnly = searchAll(listOf(packs.wikivet), q, listOf("Shock", "Canine shock"))
        assertTrue(vetOnly.isNotEmpty() && vetOnly.all { it.moduleFile == packs.wikivet })
    }

    // ---------------------------------------------------------------------------
    // Round 4 — Out-of-Pack Honesty & Exact Short Lookup
    // ---------------------------------------------------------------------------

    @Test
    fun round4OutOfPackQueryReturnsNoFakeHitsAndPromptForbidsFakeCitations() {
        val packs = buildSixPacks()
        val hits = searchAll(packs.all, "Who won the 2026 AFL Grand Final?", listOf("AFL Grand Final", "Australian Football League"))
        assertTrue("Out-of-pack query should return 0 hits, got: $hits", hits.isEmpty())
        val prompt = OpenSearchAi.buildAnswerSystemPrompt(hasExcerpts = false)
        assertTrue("Honest fallback prompt must forbid inventing citations: $prompt", prompt.contains("Do not invent", ignoreCase = true) || prompt.contains("do not", ignoreCase = true))
    }

    @Test
    fun round4ShortExactLookupMagnesiumRanksFirst() {
        val packs = buildSixPacks()
        val hits = searchAll(packs.all, "Magnesium", ZimReader.extractSmartTopics("Magnesium"))
        assertTrue("Expected Magnesium hits", hits.isNotEmpty())
        assertEquals("Exact 'Magnesium' must rank #1", "Magnesium", hits.first().title)
    }

    // ---------------------------------------------------------------------------
    // Extra Rigorous Layers — Deep Excerpt, Circular Redirects, Diversity, Budgets, Concurrency
    // ---------------------------------------------------------------------------

    @Test
    fun deepArticleExcerptFindsKeywordsFiveThousandCharsDeep() {
        val filler = "<p>" + "General background information about plants and chemistry. ".repeat(110) + "</p>"
        val html = "<html><body><script>var bad='never show this';</script><table><tr><td>Navbox</td></tr></table>" +
            filler +
            "<p>Dark chocolate toxicity in dogs is caused by theobromine and can trigger severe tremors and seizures within hours.</p></body></html>"
        val zim = buildZim(tempFolder.newFile("deep.zim"), listOf(Spec('C', "Deep_Article", "Deep Article", html)))
        ZimReader.open(zim)!!.use { r ->
            val hit = r.searchByTopics("theobromine seizures", listOf("Deep Article"), 5).first()
            val excerpt = r.readRelevantExcerpt(hit.entryIndex, listOf("theobromine", "seizures"), maxChars = 420)
            assertTrue("Deep paragraph must be found >5000 chars in: $excerpt", excerpt.contains("theobromine", ignoreCase = true))
            assertFalse("Script content must be stripped: $excerpt", excerpt.contains("never show this"))
            assertTrue("Excerpt must respect maxChars (len=${excerpt.length})", excerpt.length <= 430)
        }
    }

    @Test
    fun circularRedirectInZimNeverHangs() {
        val zim = buildZim(
            tempFolder.newFile("loop.zim"),
            listOf(
                Spec('C', "LoopA", "LoopA", redirectTo = "LoopB"),
                Spec('C', "LoopB", "LoopB", redirectTo = "LoopA"),
                Spec('C', "Good", "Good", "<html><body><p>Healthy article</p></body></html>"),
            ),
        )
        ZimReader.open(zim)!!.use { r ->
            val hits = r.searchByTopics("LoopA", listOf("LoopA"), 10)
            assertTrue("Circular redirect must terminate cleanly with 0 loop hits", hits.none { it.title == "LoopA" })
        }
    }

    @Test
    fun selectDiverseTopSourcesCapsPerPackDedupsTitlesAndFillsFilteredPack() {
        val wiki = File("wikipedia.zim")
        val med = File("wikimed.zim")
        val app = File("appropedia.zim")
        val mil = File("military.zim")
        fun hit(f: File, title: String, score: Int) = ZimReader.SearchHit(f, f.name, score, title, title, 'C', score)

        val crowded = listOf(
            hit(wiki, "Tourniquet", 1000),
            hit(wiki, "Arterial bleeding", 950),
            hit(wiki, "First aid", 900),
            hit(wiki, "Bandage", 880),
            hit(med, "Tourniquet", 870), // duplicate title — must be skipped!
            hit(med, "Hemorrhage", 860),
            hit(app, "Off-grid first aid", 820),
            hit(mil, "Combat tourniquet", 810),
        )
        val diverse = OpenSearchAi.selectDiverseTopSources(crowded, maxSources = 4, maxPerModule = 2)
        assertEquals(4, diverse.size)
        assertEquals("Distinct normalized titles required", 4, diverse.map { it.title.lowercase() }.toSet().size)
        assertTrue("Wikipedia must be capped at 2 slots", diverse.count { it.moduleFile == wiki } <= 2)
        assertTrue("Appropedia must win a slot", diverse.any { it.moduleFile == app })

        // Single-pack filtered list of 5 distinct hits still fills all 4 slots (Pass 2 fill-up)
        val singlePack = (1..5).map { i -> hit(mil, "Manual $i", 1000 - i * 10) }
        val filled = OpenSearchAi.selectDiverseTopSources(singlePack, maxSources = 4, maxPerModule = 2)
        assertEquals("Single-pack filter must still fill all 4 slots", 4, filled.size)
    }

    @Test
    fun stage1AndStage4BudgetsAndNoThinkPromptForBetter4B() {
        assertTrue("Stage 1 BETTER budget must be >= 140", OpenSearchAi.stage1MaxTokens(OpenSearchAi.AiMode.BETTER) >= 140)
        assertTrue("Stage 4 BETTER budget must be >= 512", OpenSearchAi.stage4MaxTokens(OpenSearchAi.AiMode.BETTER) >= 512)
        assertTrue("BETTER plan prompt must include /no_think", OpenSearchAi.buildPlanPrompt("test?", OpenSearchAi.AiMode.BETTER).contains("/no_think"))
        assertFalse("QUICK plan prompt must not include /no_think", OpenSearchAi.buildPlanPrompt("test?", OpenSearchAi.AiMode.QUICK).contains("/no_think"))
        assertEquals("Shingles, Herpes zoster", OpenSearchAi.stripThinking("<think>reasoning...</think>Shingles, Herpes zoster").trim())
        assertEquals("", OpenSearchAi.stripThinking("<think>cut off mid-thought").trim())
    }

    @Test
    fun concurrentSixPackSearchStressTest() {
        val packs = buildSixPacks()
        val readers = packs.all.mapNotNull { ZimReader.open(it) }
        assertEquals(6, readers.size)
        val pool = Executors.newFixedThreadPool(6)
        try {
            val queries = listOf(
                "How do I apply a tourniquet?" to listOf("Tourniquet"),
                "Why did my mayonnaise split?" to listOf("Mayonnaise"),
                "How to build a biosand water filter?" to listOf("Biosand filter"),
                "My dog ate dark chocolate" to listOf("Chocolate toxicity"),
                "How to treat shock?" to listOf("Shock"),
                "Magnesium" to listOf("Magnesium"),
            )
            val tasks = (0 until 30).map { i ->
                val (q, topics) = queries[i % queries.size]
                Callable {
                    val found = readers.flatMap { r -> r.searchByTopics(q, topics, 5) }
                    assertNotNull(found)
                    assertTrue("Expected hits for '$q'", found.isNotEmpty())
                }
            }
            val futures = pool.invokeAll(tasks)
            futures.forEach { it.get(15, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
            readers.forEach { it.close() }
        }
    }

    @Test
    fun parseTopicsFiltersCjkDriftAndColonFragmentsButPreservesNonLatinQueries() {
        val cleaned = OpenSearchAi.parseTopics(
            "Anaphylaxis, 急救, Emergency fund size: $1, Epinephrine",
            queryIsLatin = true,
        )
        assertEquals(listOf("Anaphylaxis", "Epinephrine"), cleaned)

        val khmer = OpenSearchAi.parseTopics("សុខភាព, វេជ្ជសាស្ត្រ", queryIsLatin = false)
        assertEquals(listOf("សុខភាព", "វេជ្ជសាស្ត្រ"), khmer)
    }

    @Test
    fun stripMarkdownForSpeechRemovesAsterisksHeadingsAndNormalizesBullets() {
        val raw = "### Steps\r\n1. **Materials Needed:**\r\n- Coarse gravel\r\n\r\n\r\n\r\n- Fine sand"
        val clean = OpenSearchAi.stripMarkdownForSpeech(raw)
        assertFalse("Must strip ### headings: $clean", clean.contains("###"))
        assertFalse("Must strip ** asterisks: $clean", clean.contains("**"))
        assertTrue("Must normalize bullets to •: $clean", clean.contains("• Coarse gravel"))
        assertFalse("Must collapse 3+ newlines: $clean", clean.contains("\n\n\n"))
    }

    @Test
    fun quick15bBudgetAndLiveEventHonestyGuardrail() {
        assertTrue("Quick 1.5B Stage 4 budget must be >= 500", OpenSearchAi.stage4MaxTokens(OpenSearchAi.AiMode.QUICK) >= 500)
        val noExcerpts = OpenSearchAi.buildAnswerSystemPrompt(hasExcerpts = false)
        assertTrue("No-excerpts prompt must mention live/future offline honesty: $noExcerpts", noExcerpts.contains("live", ignoreCase = true) && noExcerpts.contains("future", ignoreCase = true))
        assertTrue("No-excerpts prompt must forbid invented [1] citations: $noExcerpts", noExcerpts.contains("Do not invent [1]", ignoreCase = true))
        val withExcerpts = OpenSearchAi.buildAnswerSystemPrompt(hasExcerpts = true)
        assertTrue("With-excerpts prompt must include species/topic mismatch guard: $withExcerpts", withExcerpts.contains("species", ignoreCase = true))
    }

    @Test
    fun isUsefulBrowseTitleFiltersWikiBoilerplateAndForeignSubpages() {
        assertFalse(ZimReader.isUsefulBrowseTitle("Main Page"))
        assertFalse(ZimReader.isUsefulBrowseTitle("Welcome to Appropedia"))
        assertFalse(ZimReader.isUsefulBrowseTitle("Sustainable Development Goal 3"))
        assertFalse(ZimReader.isUsefulBrowseTitle("Category:Health"))
        assertFalse(ZimReader.isUsefulBrowseTitle("Portal:Energy"))
        assertFalse(ZimReader.isUsefulBrowseTitle("Fashion Revolution", "Fashion_Revolution/es"))
        assertFalse(ZimReader.isUsefulBrowseTitle("百科全书"))
        assertTrue(ZimReader.isUsefulBrowseTitle("Biosand water filter"))
        assertTrue(ZimReader.isUsefulBrowseTitle("Rocket stove"))
        assertTrue(ZimReader.isUsefulBrowseTitle("Composting toilet"))
        assertTrue(ZimReader.isUsefulBrowseTitle("Tourniquet"))
    }

    @Test
    fun sampleArticlesSkipsMainPageAndForeignPagesToReturnUsefulGuides() {
        val f = buildZim(tempFolder.newFile("browse_mini.zim"), listOf(
            Spec('C', "Biosand_water_filter", "Biosand water filter", "<html><body><p>Biosand filter details.</p></body></html>"),
            Spec('C', "Guide/es", "Guide/es", "<html><body><p>Guia de ejemplo.</p></body></html>"),
            Spec('C', "Main_Page", "Main Page", "<html><body><p>Welcome.</p></body></html>"),
            Spec('C', "Rocket_stove", "Rocket stove", "<html><body><p>Rocket stove details.</p></body></html>"),
            Spec('C', "Sustainable_Development_Goal_3", "Sustainable Development Goal 3", "<html><body><p>SDG 3.</p></body></html>"),
        ))
        ZimReader.open(f)?.use { r ->
            val hits = r.sampleArticles(4)
            val titles = hits.map { it.title }
            assertTrue("Useful guide must be offered: $titles", titles.contains("Biosand water filter"))
            assertTrue("Useful guide must be offered: $titles", titles.contains("Rocket stove"))
            assertFalse("Wiki boilerplate must be filtered: $titles", titles.contains("Main Page"))
            assertFalse("SDG page must be filtered: $titles", titles.contains("Sustainable Development Goal 3"))
            assertFalse("Foreign subpage must be filtered: $titles", titles.contains("Guide/es"))
        }
    }

    @Test
    fun openSearchSpeakerPrefsPersistVoiceSpeedHighlightAndKeepCentered() {
        val ctx = RuntimeEnvironment.getApplication()
        assertEquals("Default reading speed must be 1.0", 1.0f, OpenSearchSpeaker.getSpeed(ctx), 0.0001f)
        assertEquals("Default highlight mode must be Para + Words", HighlightMode.PARA_AND_WORDS, OpenSearchSpeaker.getHighlightMode(ctx))
        assertTrue("Keep centered must default to on", OpenSearchSpeaker.isKeepCentered(ctx))
        OpenSearchSpeaker.setSpeed(ctx, 0.1f)
        assertEquals("Speed below minimum must clamp to 0.5", 0.5f, OpenSearchSpeaker.getSpeed(ctx), 0.0001f)
        OpenSearchSpeaker.setSpeed(ctx, 5.0f)
        assertEquals("Speed above maximum must clamp to 2.0", 2.0f, OpenSearchSpeaker.getSpeed(ctx), 0.0001f)
        OpenSearchSpeaker.setSpeed(ctx, 1.3f)
        assertEquals("In-range speed must persist unchanged", 1.3f, OpenSearchSpeaker.getSpeed(ctx), 0.0001f)
        OpenSearchSpeaker.setHighlightMode(ctx, HighlightMode.SENTENCE)
        assertEquals("Sentence highlight mode must persist", HighlightMode.SENTENCE, OpenSearchSpeaker.getHighlightMode(ctx))
        OpenSearchSpeaker.setHighlightMode(ctx, HighlightMode.NONE)
        assertEquals("None highlight mode must persist", HighlightMode.NONE, OpenSearchSpeaker.getHighlightMode(ctx))
        OpenSearchSpeaker.setKeepCentered(ctx, false)
        assertFalse("Keep centered off must persist", OpenSearchSpeaker.isKeepCentered(ctx))
        OpenSearchSpeaker.setKeepCentered(ctx, true)
        assertTrue("Keep centered back on must persist", OpenSearchSpeaker.isKeepCentered(ctx))
        OpenSearchSpeaker.setVoiceId(ctx, "st_test_voice")
        assertEquals("Voice id must persist", "st_test_voice", OpenSearchSpeaker.getVoiceId(ctx))
    }

    @Test
    fun buildHighlightedParagraphHighlightsActiveWordAndRespectsNoneMode() {
        val text = "The quick brown fox jumps over the lazy dog."
        val highlightBg = Color(0x40FF0000)
        val wordBg = Color(0x800000FF)
        val paraAndWords = buildHighlightedParagraph(
            text = text,
            isActiveParagraph = true,
            activeWordIndex = 2,
            mode = HighlightMode.PARA_AND_WORDS,
            highlightBg = highlightBg,
            wordBg = wordBg,
        )
        assertTrue(
            "Active word must get the stronger word highlight with SemiBold",
            paraAndWords.spanStyles.any { it.item.background == wordBg && it.item.fontWeight == FontWeight.SemiBold },
        )
        assertTrue(
            "Paragraph background must be applied under the active word",
            paraAndWords.spanStyles.any { it.item.background == highlightBg },
        )
        val paragraph = buildHighlightedParagraph(
            text = text,
            isActiveParagraph = true,
            activeWordIndex = 0,
            mode = HighlightMode.PARAGRAPH,
            highlightBg = highlightBg,
            wordBg = wordBg,
        )
        assertEquals("Paragraph mode must apply exactly one span", 1, paragraph.spanStyles.size)
        assertEquals("Paragraph mode must highlight the full paragraph", 0 until text.length, paragraph.spanStyles[0].start until paragraph.spanStyles[0].end)
        assertEquals("Paragraph mode must use the highlight background", highlightBg, paragraph.spanStyles[0].item.background)
        val none = buildHighlightedParagraph(
            text = text,
            isActiveParagraph = true,
            activeWordIndex = 1,
            mode = HighlightMode.NONE,
            highlightBg = highlightBg,
            wordBg = wordBg,
        )
        assertEquals("None mode must add zero spans", 0, none.spanStyles.size)
        assertEquals("None mode must preserve the plain text", text, none.text)
        val inactive = buildHighlightedParagraph(
            text = text,
            isActiveParagraph = false,
            activeWordIndex = 1,
            mode = HighlightMode.PARA_AND_WORDS,
            highlightBg = highlightBg,
            wordBg = wordBg,
        )
        assertEquals("Inactive paragraph must add zero spans", 0, inactive.spanStyles.size)
        assertEquals("Inactive paragraph must preserve the plain text", text, inactive.text)
    }

    @Test
    fun articleTranslatePromptIncludesNoThinkOnlyForBetter4B() {
        val text = "x".repeat(5000)
        val better = buildTranslatePrompt(text, true)
        assertEquals(
            "Better 4B prompt must cap input at 3600 chars and append /no_think",
            3600 + " /no_think".length,
            better.length,
        )
        assertTrue("Better 4B prompt must end with /no_think", better.endsWith(" /no_think"))
        assertTrue("Better 4B prompt must cap input cleanly at 3600 chars", better.startsWith("x".repeat(3600)))
        val quick = buildTranslatePrompt(text, false)
        assertEquals("Non-Better prompts must cap input at 3600 chars", 3600, quick.length)
        assertFalse("Non-Better prompts must not include /no_think", quick.contains("/no_think"))
    }

    @Test
    fun wordTimelineAndFrameLookupMapsPlaybackHeadAccurately() {
        // Word timeline must be cumulative fractions in 0f..1f, strictly increasing.
        val plain = OpenSearchSpeaker.computeWordWeights(listOf("one", "two", "three"))
        assertEquals("computeWordWeights must return one weight per word", 3, plain.size)
        assertTrue("Word weights must increase monotonically", plain[0] < plain[1] && plain[1] < plain[2])
        assertEquals("Cumulative word timeline must end exactly at 1.0f", 1.0f, plain[2])
        assertEquals("Empty word lists must yield an empty timeline", 0, OpenSearchSpeaker.computeWordWeights(emptyList()).size)

        // A trailing comma pause must stretch the chunk so earlier words map earlier.
        val withPause = OpenSearchSpeaker.computeWordWeights(listOf("ab", "cd,"))
        val withoutPause = OpenSearchSpeaker.computeWordWeights(listOf("ab", "cd"))
        assertTrue("A comma pause must push the first word's fraction earlier", withPause[0] < withoutPause[0])

        // Two contiguous chunks: paragraph 0 (4 words, 40-frame silence lead-in)
        // and paragraph 1 (2 words), both 400 frames long.
        val spans = listOf(
            ChunkFrameSpan(
                paraIndex = 0,
                wordOffset = 0,
                startFrame = 1000L,
                endFrame = 1400L,
                speechStart = 40,
                speechEnd = 360,
                wordEnds = floatArrayOf(0.25f, 0.5f, 0.75f, 1.0f),
            ),
            ChunkFrameSpan(
                paraIndex = 1,
                wordOffset = 0,
                startFrame = 1400L,
                endFrame = 1800L,
                speechStart = 0,
                speechEnd = 360,
                wordEnds = floatArrayOf(0.5f, 1.0f),
            ),
        )

        // Before playback starts nothing must be highlighted.
        assertEquals(
            "Frame 0 before playback must map to (-1,-1)",
            -1 to -1,
            OpenSearchSpeaker.resolveFrameToPosition(0L, spans),
        )
        assertEquals(
            "Negative frames must map to (-1,-1)",
            -1 to -1,
            OpenSearchSpeaker.resolveFrameToPosition(-10L, spans),
        )
        assertEquals(
            "No spans must map to (-1,-1)",
            -1 to -1,
            OpenSearchSpeaker.resolveFrameToPosition(5L, emptyList()),
        )

        // Frame 1100 -> inChunk 100, frac = (100-40)/320 = 0.1875 -> word 0.
        assertEquals(
            "Mid-speech frame must map to the first word",
            0 to 0,
            OpenSearchSpeaker.resolveFrameToPosition(1100L, spans),
        )
        // Frame 1180 -> frac = 140/320 = 0.4375 -> word 1.
        assertEquals(
            "Frame past the first word boundary must map to word 1",
            0 to 1,
            OpenSearchSpeaker.resolveFrameToPosition(1180L, spans),
        )
        // Frame 1260 -> frac = 220/320 = 0.6875 -> word 2.
        assertEquals(
            "Frame past the second word boundary must map to word 2",
            0 to 2,
            OpenSearchSpeaker.resolveFrameToPosition(1260L, spans),
        )
        // Frame 1340 -> frac = 300/320 = 0.9375 -> word 3.
        assertEquals(
            "Frame near the chunk end must map to the last word",
            0 to 3,
            OpenSearchSpeaker.resolveFrameToPosition(1340L, spans),
        )
        // Frame 1399 -> frac clamped to 1.0 -> still word 3.
        assertEquals(
            "Clamped overflow frame must stay on the last word",
            0 to 3,
            OpenSearchSpeaker.resolveFrameToPosition(1399L, spans),
        )

        // Multi-paragraph: frame 1500 lands in paragraph 1 (inChunk 100, frac 0.278) -> word 0.
        assertEquals(
            "Frames inside the second chunk must map to paragraph 1 word 0",
            1 to 0,
            OpenSearchSpeaker.resolveFrameToPosition(1500L, spans),
        )
        // Frame 1600 -> frac = 200/360 = 0.556 -> word 1.
        assertEquals(
            "Frame past the second chunk word boundary must map to word 1",
            1 to 1,
            OpenSearchSpeaker.resolveFrameToPosition(1600L, spans),
        )
        // A frame past every span resolves to the last paragraph's last word.
        assertEquals(
            "Frame beyond all spans must clamp to the last paragraph",
            1 to 1,
            OpenSearchSpeaker.resolveFrameToPosition(2000L, spans),
        )
    }

    @Test
    fun searchReadAloudPlayerReleaseIsSafeAndDoesNotDestroySharedSingleton() {
        val ctx = RuntimeEnvironment.getApplication()
        val first = SearchReadAloudPlayer(ctx)
        val second = SearchReadAloudPlayer(ctx)

        assertFalse("A fresh player must not report speaking", first.isSpeaking.value)
        assertFalse("A fresh player must not report speaking", second.isSpeaking.value)
        assertEquals("A fresh player must start with paragraph index -1", -1, first.activeParagraphIndex.value)
        assertEquals("A fresh player must start with word index -1", -1, first.activeWordIndex.value)
        assertEquals("A fresh player must start with sentence index -1", -1, first.activeSentenceIndex.value)

        // release() must only stop playback and unregister - never poison the engine.
        first.release()
        assertFalse("A released player must report not speaking", first.isSpeaking.value)
        assertEquals("A released player must reset paragraph index", -1, first.activeParagraphIndex.value)
        assertEquals("A released player must reset word index", -1, first.activeWordIndex.value)
        assertEquals("A released player must reset sentence index", -1, first.activeSentenceIndex.value)

        // stop() after release() must be idempotent and must not throw.
        first.stop()
        first.stop()
        assertFalse("Double stop on an idle player must stay false", first.isSpeaking.value)

        // The second player must be completely untouched by the first one's release.
        assertFalse("The second player must be untouched by the first release", second.isSpeaking.value)
        assertEquals("The second player paragraph index must be untouched", -1, second.activeParagraphIndex.value)
        assertEquals("The second player word index must be untouched", -1, second.activeWordIndex.value)
        second.stop()
        second.release()

        // A brand-new player after releases must still construct and register cleanly.
        val third = SearchReadAloudPlayer(ctx)
        assertFalse("A player created after releases must still start idle", third.isSpeaking.value)
        assertEquals("A player created after releases must start at paragraph -1", -1, third.activeParagraphIndex.value)
        third.release()
    }

    @Test
    fun splitIntoSpeechChunksSplitsLongParagraphsWithExactWordOffsets() {
        val text = "The satellite was launched at dawn. Its solar panels unfolded cleanly within minutes. Ground teams confirmed the first signal without any delays at all. Engineers monitored the telemetry stream through the long night. Every reading matched the predictions exactly. The orbit settled by morning light."
        val words = text.split(" ")
        assertEquals("Test paragraph must contain exactly 45 words", 45, words.size)
        val chunks = OpenSearchSpeaker.splitIntoSpeechChunks(text, maxWords = 18)
        assertTrue("Splitting must produce at least one chunk", chunks.isNotEmpty())
        var expectedOffset = 0
        val rebuilt = ArrayList<String>()
        for ((index, chunk) in chunks.withIndex()) {
            val (offset, chunkWords) = chunk
            assertEquals("Chunk $index start offset must equal the accumulated previous chunk sizes", expectedOffset, offset)
            assertTrue("Chunk $index must have between 1 and 18 words", chunkWords.size in 1..18)
            expectedOffset += chunkWords.size
            rebuilt.addAll(chunkWords)
        }
        assertEquals("Concatenating all chunks must reproduce exactly 45 words", 45, rebuilt.size)
        assertEquals("Concatenated chunks must match the original paragraph word for word", words, rebuilt)
    }

    @Test
    fun settingsHighlightUsesConsistentUiKitAccent() {
        assertEquals("Settings sheet accent must be the shared UiKit.ACCENT", UiKit.ACCENT, OpenSearchSpeaker.SETTINGS_ACCENT_COLOR)
    }

    // ---- R19-2: 2-slot parallel Kokoro synthesis + line-center glide helpers ----

    @Test
    fun synthesisWorkerCountUsesTwoSlotsForKokoroAndOneForSupertonic() {
        assertEquals("Kokoro must synthesize on 2 parallel worker slots", 2, OpenSearchSpeaker.synthesisWorkerCount(isSupertonic = false))
        assertEquals("Supertonic 3 must stay on a single worker", 1, OpenSearchSpeaker.synthesisWorkerCount(isSupertonic = true))
    }

    @Test
    fun computeReaderLineCenterOffsetCentersActiveLineInViewport() {
        assertEquals("Line below viewport center must return a positive push-up offset", 220, OpenSearchSpeaker.computeReaderLineCenterOffset(1000, 700f, 740f))
        assertEquals("Line above viewport center must return a negative push-down offset", -400, OpenSearchSpeaker.computeReaderLineCenterOffset(1000, 80f, 120f))
    }

    // ---- R20-1: read-aloud pre-buffer start rule ----

    @Test
    fun shouldStartPlaybackRequiresTwoChunksOrEnd() {
        assertFalse("No buffered chunks must never start playback", OpenSearchSpeaker.shouldStartPlayback(0, false))
        assertFalse("One buffered chunk must wait for END_CHUNK before starting", OpenSearchSpeaker.shouldStartPlayback(1, false))
        assertTrue("Two buffered chunks must start playback immediately", OpenSearchSpeaker.shouldStartPlayback(2, false))
        assertTrue("END_CHUNK with one buffered chunk must start playback", OpenSearchSpeaker.shouldStartPlayback(1, true))
        assertFalse("END_CHUNK with zero buffered chunks must not start playback", OpenSearchSpeaker.shouldStartPlayback(0, true))
    }

    // ---- R20-2: tap-to-jump start index clamping ----

    @Test
    fun clampStartParagraphIndexBoundsChecked() {
        assertEquals("In-range zero start must pass through", 0, OpenSearchSpeaker.clampStartParagraphIndex(0, 5))
        assertEquals("Mid start must pass through unchanged", 3, OpenSearchSpeaker.clampStartParagraphIndex(3, 5))
        assertEquals("Negative start must clamp to first paragraph", 0, OpenSearchSpeaker.clampStartParagraphIndex(-2, 5))
        assertEquals("Start beyond last paragraph must clamp to last index", 4, OpenSearchSpeaker.clampStartParagraphIndex(99, 5))
        assertEquals("Empty article must clamp to zero", 0, OpenSearchSpeaker.clampStartParagraphIndex(3, 0))
    }

    // ---- R21-1: spoken Headings/Paragraphs/Bullets extraction ----

    @Test
    fun extractSpokenBlockTextsIncludesHeadingsParagraphsAndBulletsInOrder() {
        val blocks = listOf(
            ZimReader.ArticleBlock.Heading(2, "Section Heading"),
            ZimReader.ArticleBlock.Paragraph("  First paragraph  "),
            ZimReader.ArticleBlock.Bullet("   bullet text   "),
            ZimReader.ArticleBlock.Paragraph("   "),
            ZimReader.ArticleBlock.Bullet(""),
            ZimReader.ArticleBlock.Paragraph("Second paragraph"),
        )
        assertEquals(
            "Spoken texts must be all non-blank Heading/Paragraph/Bullet texts in display order, trimmed",
            listOf("Section Heading", "First paragraph", "bullet text", "Second paragraph"),
            extractSpokenBlockTexts(blocks),
        )
        assertEquals(
            "Non-blank article title must be prepended at ordinal 0 ahead of body blocks",
            listOf("Article Title", "Section Heading", "First paragraph", "bullet text", "Second paragraph"),
            extractSpokenBlockTexts(blocks, title = "  Article Title  "),
        )
    }

    // ---- R22-1: floating Pause / Play toggle ----

    @Test
    fun searchReadAloudPlayerPauseResumeAndToggleState() {
        assertFalse("Toggle on an idle player must stay false", OpenSearchSpeaker.nextPauseStateOnToggle(false, false))
        assertTrue("Toggle while speaking and unpaused must pause", OpenSearchSpeaker.nextPauseStateOnToggle(true, false))
        assertFalse("Toggle while speaking and paused must resume", OpenSearchSpeaker.nextPauseStateOnToggle(true, true))

        val ctx = RuntimeEnvironment.getApplication()
        val player = SearchReadAloudPlayer(ctx)
        assertFalse("A fresh player must start unpaused", player.isPaused.value)
        player.pause()
        assertFalse("Pause while idle must be a no-op", player.isPaused.value)
        player.resume()
        assertFalse("Resume while idle must be a no-op", player.isPaused.value)
        player.togglePause()
        assertFalse("Toggle while idle must be a no-op", player.isPaused.value)
        player.release()
        assertFalse("Release while idle must keep paused false", player.isPaused.value)
    }
}
