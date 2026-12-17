// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import android.content.Context
import org.mockito.Mockito
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.io.File

class PopularityTest {
    @Test fun singleChartTemplates() {
        val wt = """
{{Infobox song}}
==Charts==
{| class="wikitable"
{{single chart|Australia|1|artist=Ed Sheeran|song=Shape of You}}
{{single chart|Billboardhot100|1|artist=Ed Sheeran|song=Shape of You|rowheader=true}}
{{Single chart|UK2|1|artist=Ed Sheeran}}
{{single chart|Billboardadultpopsongs|2|artist=Ed Sheeran}}
|}"""
        assertArrayEquals(intArrayOf(1, 1, 1), Popularity.peaksIn(wt))
    }
    @Test fun oldTables() {
        val wt = """
{| class="wikitable"
|-
|US ''[[Billboard Hot 100|Billboard]]'' Hot 100
| 7
|-
|US ''Billboard'' Adult Contemporary
| 2
|-
|Australia ([[ARIA Charts|ARIA]]) || 12
|}"""
        assertArrayEquals(intArrayOf(7, 12, 0), Popularity.peaksIn(wt))
    }

    private fun song(i: Int) = Song(i.toLong(), "Song $i", "Artist $i", "Album $i", i.toLong(), "", 180000L, i, 0, 2020, 0L, "/p$i.mp3")

    @Test fun r112BatchesListenBrainzCallsPerSubBatch() = runBlocking {
        val songs = (1..12).map { song(it) }
        val listens = mutableListOf<List<String>>()
        val map = mutableMapOf<String, Pop>()
        val reached = Popularity.lookUpWith(
            Mockito.mock(Context::class.java), songs, { _, _, _ -> },
            fetchRecordingIds = { s -> listOf("mbid${s.id}") },
            fetchListenCounts = { ids ->
                listens.add(ids)
                ids.associate { id -> val n = id.removePrefix("mbid").toLong(); id to (n to n * 10L) }
            },
            fetchChartPeaks = { s -> intArrayOf(s.track, s.track + 1, s.track + 2, 2000 + s.track) },
            onSave = { },
            map = map
        )
        assertTrue(reached)
        assertEquals(2, listens.size)
        assertEquals(10, listens[0].size)
        assertEquals(2, listens[1].size)
        assertEquals(12, map.size)
        for (i in 1..12) {
            val pop = map.getValue(Popularity.key(song(i)))
            assertEquals(i.toLong(), pop.plays)
            assertEquals(i.toLong() * 10, pop.listeners)
            assertEquals(i, pop.us)
            assertEquals(i + 1, pop.au)
            assertEquals(i + 2, pop.uk)
        }
    }

    @Test fun r112SavesOncePerSubBatchNotPerSong() = runBlocking {
        val songs = (1..12).map { song(it) }
        var saves = 0
        val reached = Popularity.lookUpWith(
            Mockito.mock(Context::class.java), songs, { _, _, _ -> },
            fetchRecordingIds = { s -> listOf("mbid${s.id}") },
            fetchListenCounts = { ids -> ids.associate { it to (1L to 1L) } },
            fetchChartPeaks = { _ -> null },
            onSave = { saves++ },
            map = mutableMapOf()
        )
        assertTrue(reached)
        assertEquals(2, saves)
    }

    @Test fun r112FailedListenBrainzLeavesSongsWithIdsForRetry() = runBlocking {
        val songs = listOf(song(1), song(2))
        val map = mutableMapOf<String, Pop>()
        val reached = Popularity.lookUpWith(
            Mockito.mock(Context::class.java), songs, { _, _, _ -> },
            fetchRecordingIds = { s -> if (s.id == 1L) listOf("mbid1") else emptyList() },
            fetchListenCounts = { null },
            fetchChartPeaks = { s -> if (s.id == 1L) intArrayOf(3, 4, 5, 2001) else intArrayOf(6, 7, 8, 2002) },
            onSave = { },
            map = map
        )
        assertTrue(reached)
        assertEquals(1, map.size)
        assertNull(map[Popularity.key(song(1))])
        val pop = map.getValue(Popularity.key(song(2)))
        assertEquals(0L, pop.plays)
        assertEquals(0L, pop.listeners)
        assertEquals(6, pop.us)
        assertEquals(7, pop.au)
        assertEquals(8, pop.uk)
        assertEquals(2002, pop.year)
    }

    @Test fun r112SongFixerUsesMutexForMusicBrainzRateLimit() {
        var dir: File? = File(System.getProperty("user.dir"))
        var src: File? = null
        while (dir != null && src == null) {
            val d = dir
            val a = File(d, "src/main/java/helium314/keyboard/music/SongFixer.kt")
            val b = File(d, "app/src/main/java/helium314/keyboard/music/SongFixer.kt")
            if (a.exists()) src = a
            else if (b.exists()) src = b
            dir = dir.parentFile
        }
        assertNotNull(src)
        val s = src!!.readText()
        assertTrue(s.contains("mbRateLimit = Mutex()"))
        assertTrue(s.contains("mbRateLimit.withLock"))
    }

    @Test fun scanEtaUsesFallbackThenLiveMeasuredRate() {
        // Before 5 songs finished: uses fallbackSecPerSong (1.6 s/song -> 2950 * 1.6 / 60 = 79 min)
        assertEquals(79, ScanEta.estimateMinutes(2950, sessionDone = 2, sessionStartMs = 1_000L, fallbackSecPerSong = 1.6, nowMs = 5_000L))
        // After 10 songs in 20 s (2.0 s/song): 2940 * 2.0 / 60 = 98 min
        assertEquals(98, ScanEta.estimateMinutes(2940, sessionDone = 10, sessionStartMs = 1_000L, fallbackSecPerSong = 1.6, nowMs = 21_000L))
        // Zero remaining returns 0
        assertEquals(0, ScanEta.estimateMinutes(0, sessionDone = 10, sessionStartMs = 1_000L, fallbackSecPerSong = 1.6, nowMs = 21_000L))
    }

    @Test fun scanEtaFormatsMinutesAndHours() {
        assertEquals("1 min", ScanEta.format(0))
        assertEquals("45 min", ScanEta.format(45))
        assertEquals("1 h", ScanEta.format(60))
        assertEquals("1 h 25 min", ScanEta.format(85))
    }
}
