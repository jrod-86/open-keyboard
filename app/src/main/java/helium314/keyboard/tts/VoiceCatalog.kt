// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

/**
 * Pure, JVM-safe voice ranking helpers (R7-5).
 *
 * Grades: A+ > A > A- > B+ > B > B- > C+ > C > C-; anything unknown ranks last.
 * Used by Open Read, Open Chat, Text to Speech and Open Waves DJ to sort voice
 * lists highest-rated first and to select the DJ voices (everything above B).
 */
object VoiceCatalog {
    /** 0 = best (A+) … 8 = worst (C-); unknown grades get 99. */
    fun gradeRank(grade: String): Int = when (grade.trim().uppercase()) {
        "A+" -> 0
        "A" -> 1
        "A-" -> 2
        "B+" -> 3
        "B" -> 4
        "B-" -> 5
        "C+" -> 6
        "C" -> 7
        "C-" -> 8
        else -> 99
    }

    /** True for anything rated above plain B (i.e. A+, A, A-, B+). */
    fun isAboveB(grade: String) = gradeRank(grade) < gradeRank("B")

    /** Stable sort: equal grades keep their declaration order. */
    fun <T> sortByGrade(items: List<T>, gradeOf: (T) -> String): List<T> =
        items.sortedBy { gradeRank(gradeOf(it)) }

    fun kokoroMales(): List<KokoroTts.Voice> = sortByGrade(KokoroTts.VOICES.filter { !it.female }) { it.grade }
    fun kokoroFemales(): List<KokoroTts.Voice> = sortByGrade(KokoroTts.VOICES.filter { it.female }) { it.grade }
    fun supertonicMales(): List<SupertonicTts.Voice> = sortByGrade(SupertonicTts.VOICES.filter { !it.female }) { it.grade }
    fun supertonicFemales(): List<SupertonicTts.Voice> = sortByGrade(SupertonicTts.VOICES.filter { it.female }) { it.grade }

    /** DJ-eligible Kokoro voices: everything rated above B, highest-rated first. */
    fun djKokoroMales(): List<KokoroTts.Voice> = kokoroMales().filter { isAboveB(it.grade) }
    fun djKokoroFemales(): List<KokoroTts.Voice> = kokoroFemales().filter { isAboveB(it.grade) }
}