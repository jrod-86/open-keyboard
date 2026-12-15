// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import helium314.keyboard.music.Announcer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R7-5: pins Jarrod's Supertonic ratings, the grade ranking/sorting used by
 * VoiceCatalog, Male/Female separation + union coverage, the DJ above-B filter,
 * and Announcer.resolveKokoroVoice fallbacks. Pure JVM tests - no Robolectric.
 */
class VoiceCatalogAndPickerTest {

    @Test
    fun supertonicGradesPinned() {
        val expected = mapOf(
            "Aria" to "A+", "Liam" to "A+", "Maya" to "A",
            "Chloe" to "A-", "Lucas" to "A-", "Arthur" to "A-",
            "Clara" to "B+", "Ethan" to "B+",
            "Noah" to "B", "Zoe" to "C"
        )
        assertEquals(10, SupertonicTts.VOICES.size)
        for (v in SupertonicTts.VOICES) {
            assertEquals("grade for ${v.name}", expected[v.name], v.grade)
        }
    }

    @Test
    fun gradeRankOrderAndIsAboveB() {
        val grades = listOf("A+", "A", "A-", "B+", "B", "B-", "C+", "C", "C-")
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7, 8), grades.map { VoiceCatalog.gradeRank(it) })
        assertEquals(99, VoiceCatalog.gradeRank(""))
        assertEquals(99, VoiceCatalog.gradeRank("HD"))
        assertTrue(VoiceCatalog.isAboveB("A+"))
        assertTrue(VoiceCatalog.isAboveB("B+"))
        assertFalse(VoiceCatalog.isAboveB("B"))
        assertFalse(VoiceCatalog.isAboveB(""))
    }

    @Test
    fun allCatalogListsSortedHighestFirst() {
        fun ranksOf(grades: List<String>) = grades.map { VoiceCatalog.gradeRank(it) }
        val lists = listOf(
            VoiceCatalog.kokoroMales().map { it.grade },
            VoiceCatalog.kokoroFemales().map { it.grade },
            VoiceCatalog.supertonicMales().map { it.grade },
            VoiceCatalog.supertonicFemales().map { it.grade },
            VoiceCatalog.djKokoroMales().map { it.grade },
            VoiceCatalog.djKokoroFemales().map { it.grade }
        )
        for ((i, grades) in lists.withIndex()) {
            assertEquals("catalog list $i not sorted highest-first", ranksOf(grades), ranksOf(grades).sorted())
        }
    }

    @Test
    fun genderSeparationAndUnionCoverage() {
        val km = VoiceCatalog.kokoroMales()
        val kf = VoiceCatalog.kokoroFemales()
        assertEquals(KokoroTts.VOICES.size, km.size + kf.size)
        assertTrue(km.none { it.female })
        assertTrue(kf.all { it.female })
        val kokoroIds = (km + kf).map { it.id }
        assertEquals(kokoroIds.size, kokoroIds.toSet().size)
        assertEquals(KokoroTts.VOICES.map { it.id }.toSet(), kokoroIds.toSet())

        val sm = VoiceCatalog.supertonicMales()
        val sf = VoiceCatalog.supertonicFemales()
        assertEquals(SupertonicTts.VOICES.size, sm.size + sf.size)
        assertTrue(sm.none { it.female })
        assertTrue(sf.all { it.female })
        val stIds = (sm + sf).map { it.id }
        assertEquals(stIds.size, stIds.toSet().size)
        assertEquals(SupertonicTts.VOICES.map { it.id }.toSet(), stIds.toSet())
    }

    @Test
    fun djKokoroFilterIsAboveBOnly() {
        assertEquals(
            listOf("am_puck", "am_fenrir", "am_onyx", "bm_daniel", "bm_lewis", "am_adam"),
            VoiceCatalog.djKokoroMales().map { it.id }
        )
        assertEquals(
            listOf("af_heart", "af_bella", "af_kore"),
            VoiceCatalog.djKokoroFemales().map { it.id }
        )
        val djIds = (VoiceCatalog.djKokoroMales() + VoiceCatalog.djKokoroFemales()).map { it.id }
        assertEquals(9, djIds.size)
        for (excluded in listOf("am_michael", "af_sky", "af_sarah", "af_nicole")) {
            assertFalse("$excluded must not be a DJ voice", djIds.contains(excluded))
        }
    }

    @Test
    fun resolveKokoroVoiceFallsBackToHeart() {
        assertEquals("af_bella", Announcer.resolveKokoroVoice("af_bella").id)
        assertEquals("am_puck", Announcer.resolveKokoroVoice("am_puck").id)
        for (bad in listOf(null, "", "kokoro", "nope", "am_michael")) {
            assertEquals("fallback for $bad", "af_heart", Announcer.resolveKokoroVoice(bad).id)
        }
    }
}