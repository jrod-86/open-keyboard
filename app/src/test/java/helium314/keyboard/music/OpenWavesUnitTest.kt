// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Job 9b (App 9): pure-JVM unit tests for Open Waves helpers that the existing music tests don't cover:
 * LRC offset/word-mark/boundary behaviour, playlist-import edge cases, ReplayGain tag parsing,
 * image size sniffing, song-title cleaning and the shuffle-bag key. No production code is changed.
 */
class OpenWavesUnitTest {

    // ---- case 1: LRC [offset:+N]/[offset:-N] shifts every time, negative results clamp to 0 ----
    @Test fun lrcOffsetShiftsAndClamps() {
        val pos = Lyrics.parse("[offset:1500]\n[00:01.00]a\n[00:02.00]b\n[00:03.00]c\n", "t")!!
        assertEquals(listOf(0L, 500L, 1500L), pos.lines.map { it.timeMs }) // 1000-1500 clamps to 0
        val neg = Lyrics.parse("[offset:-2000]\n[00:00.50]a\n[00:01.00]b\n", "t")!!
        assertEquals(listOf(2500L, 3000L), neg.lines.map { it.timeMs })
    }

    // ---- case 2: a single time tag is not enough for synced lyrics; plain lines survive ----
    @Test fun lrcSingleTimeTagFallsBackToPlain() {
        val l = Lyrics.parse("verse one\n[00:10.00]chorus\nverse two\n", "t")!!
        assertFalse(l.synced)
        assertEquals(listOf("verse one", "verse two"), l.lines.map { it.text })
        assertTrue(l.lines.all { it.timeMs == -1L })
        assertEquals(-1, l.lineAt(99_999))
    }

    // ---- case 3: enhanced-LRC word marks shift along with a repeated [00:10][01:30] line ----
    @Test fun enhancedLrcWordMarksShiftOnRepeatedLine() {
        val l = Lyrics.parse("[00:10.00][01:30.00]<00:10.10>Hi <00:10.60>There\n", "t")!!
        assertEquals(listOf(10_000L, 90_000L), l.lines.map { it.timeMs })
        val first = l.lines[0].marks
        val second = l.lines[1].marks
        assertTrue(first.isNotEmpty())
        assertEquals(first.map { it.first }, second.map { it.first }) // same character positions
        assertEquals(first.map { it.second + 80_000 }, second.map { it.second }) // shifted with the line
    }

    // ---- case 4: lineAt uses a +250 ms early window and returns -1 before the first line ----
    @Test fun lineAtBoundaryWindow() {
        val l = Lyrics.parse("[00:01.00]one\n[00:02.00]two\n[00:03.00]three\n", "t")!!
        assertEquals(-1, l.lineAt(0))
        assertEquals(-1, l.lineAt(749))
        assertEquals(0, l.lineAt(750)) // 1000 <= 750+250
        assertEquals(1, l.lineAt(1_750))
        assertEquals(2, l.lineAt(2_750))
        val plain = Lyrics.parse("just words\non lines\n", "t")!!
        assertEquals(-1, plain.lineAt(5_000))
    }

    // ---- case 5: sungChars is monotonic and saturates, with and without word marks ----
    @Test fun sungCharsPlainMonotonicAndSaturating() {
        val line = LyricLine(0, "Hello world", emptyList())
        var prev = -1f
        for (p in 0..2000 step 50) {
            val v = line.sungChars(p.toLong(), 1_000)
            assertTrue("non-negative at $p", v >= 0f)
            assertTrue("at most line length at $p", v <= line.text.length.toFloat())
            assertTrue("monotonic at $p", v >= prev)
            prev = v
        }
        assertEquals(line.text.length.toFloat(), line.sungChars(999_999, 1_000)) // saturates
        assertEquals(0f, line.sungChars(-5, 1_000)) // before the line starts
        assertEquals(0f, LyricLine(-1, "plain", emptyList()).sungChars(500, 0))
    }

    @Test fun sungCharsMarkedMonotonicAndSaturating() {
        val line = LyricLine(10_000, "Hi There", listOf(0 to 10_100, 3 to 10_600))
        var prev = -1f
        for (p in 9_000..13_000 step 25) {
            val v = line.sungChars(p.toLong(), 12_000)
            assertTrue("non-negative at $p", v >= 0f)
            assertTrue("at most line length at $p", v <= line.text.length.toFloat())
            assertTrue("monotonic at $p", v >= prev)
            prev = v
        }
        assertEquals(0f, line.sungChars(10_100, 12_000)) // up to the first mark
        assertEquals(line.text.length.toFloat(), line.sungChars(99_999, 12_000))
    }

    // ---- case 6: CSV quoted fields keep embedded commas, newlines and "" escapes in one field ----
    @Test fun csvQuotedFields() {
        val csv = "Track Name,Artist\n\"Line1, Line2\",\"X\"\n\"He said \"\"hi\"\"\",\"Y\"\n\"Multi\nline\",\"Z\"\n"
        val lists = PlaylistImport.parse("export.csv", csv)
        assertEquals(1, lists.size)
        val entries = lists[0].entries
        assertEquals(3, entries.size)
        assertEquals("Line1, Line2", entries[0].title)
        assertEquals("He said \"hi\"", entries[1].title)
        assertEquals("Multi\nline", entries[2].title)
        assertEquals(listOf("X", "Y", "Z"), entries.map { it.artist })
    }

    // ---- case 7: CSV headers that only CONTAIN the wanted words still map (contains fallback) ----
    @Test fun csvHeaderContainsFallback() {
        val csv = "My Song,My Artist,My Album,Duration\nCool Track,Some Band,Some Album,200000\n"
        val lists = PlaylistImport.parse("list.csv", csv)
        assertEquals(1, lists.size)
        val e = lists[0].entries.single()
        assertEquals("Cool Track", e.title)
        assertEquals("Some Band", e.artist)
        assertEquals("Some Album", e.album)
        assertEquals(200_000L, e.durationMs) // >9999 stays as ms
    }

    // ---- case 8: WPL/ZPL <media src="..."> with percent-encoded and entity-escaped paths ----
    @Test fun wplMediaSrcPaths() {
        val wpl = "<smil><body><seq>" +
            "<media id=\"1\" src=\"file:///C:/Music/My%20Song.mp3\"/>" +
            "<media id=\"2\" src=\"file:///D:/A&amp;B/x.mp3\"/>" +
            "</seq></body></smil>"
        val lists = PlaylistImport.parse("mix.wpl", wpl)
        assertEquals(1, lists.size)
        assertEquals("Windows Media Player", lists[0].from)
        assertEquals(listOf("/C:/Music/My Song.mp3", "/D:/A&B/x.mp3"), lists[0].entries.map { it.path })
    }

    // ---- case 9: cleanPath normalises backslashes and file: URLs (NOTE: no ../ stripping in prod) ----
    @Test fun cleanPathBackslashesAndFileUrls() {
        val m3u = "#PLAYLIST:Mix\n#EXTINF:200,Artist - Song\nC:\\Music\\Song.mp3\nfile:///C:/Other%20Track.mp3\n../relative.mp3\n"
        val lists = PlaylistImport.parse("mix.m3u", m3u)
        assertEquals(1, lists.size)
        val entries = lists[0].entries
        assertEquals(3, entries.size)
        assertEquals("C:/Music/Song.mp3", entries[0].path)
        assertEquals("Song", entries[0].title)
        assertEquals("Artist", entries[0].artist)
        assertEquals(200_000L, entries[0].durationMs)
        assertEquals("/C:/Other Track.mp3", entries[1].path)
        assertEquals("../relative.mp3", entries[2].path) // spec case 9 assumed stripping; prod keeps it
    }

    // ---- case 10: iTunes text export columns are mapped by header name, any order ----
    @Test fun itunesTextReorderedColumns() {
        val text = "Artist\tName\tAlbum\tTime\tLocation\nJane Doe\tMy Song\tMy Album\t180\tC:\\Music\\x.mp3\n"
        val lists = PlaylistImport.parse("Library.txt", text)
        assertEquals(1, lists.size)
        assertEquals("Apple Music / iTunes", lists[0].from)
        val e = lists[0].entries.single()
        assertEquals("Jane Doe", e.artist)
        assertEquals("My Song", e.title)
        assertEquals("My Album", e.album)
        assertEquals(180_000L, e.durationMs)
        assertEquals("C:/Music/x.mp3", e.path)
    }

    // ---- case 11: Leveler CUSTOM level reads the custom value; boundaries are -24..-8 LUFS ----
    @Test fun levelerCustomBoundaries() {
        val oldLevel = Leveler.level.value; val oldCustom = Leveler.custom.value
        try {
            assertEquals(-24f, Leveler.CUSTOM_MIN)
            assertEquals(-8f, Leveler.CUSTOM_MAX)
            Leveler.level.value = Leveler.CUSTOM
            Leveler.custom.value = Leveler.CUSTOM_MIN
            assertEquals(-24f, Leveler.target())
            Leveler.custom.value = Leveler.CUSTOM_MAX
            assertEquals(-8f, Leveler.target())
            Leveler.level.value = Leveler.OFF
            assertEquals(-20f, Leveler.target())
            Leveler.level.value = Leveler.SONG
            assertEquals(-18f, Leveler.target()) // levels[1] = "Quiet"
            Leveler.level.value = Leveler.ALBUM
            assertEquals(-16f, Leveler.target()) // levels[2] = "Normal"
        } finally {
            Leveler.level.value = oldLevel; Leveler.custom.value = oldCustom
        }
    }

    // ---- case 12: ReplayGain tag parsing: dB suffix, comma decimals, garbage, R128, id3 fallback ----
    @Test fun levelerTagsDbParsing() {
        val gain = Leveler.tags(listOf(Metadata(VorbisComment("REPLAYGAIN_TRACK_GAIN", "-3,5 dB"))))
        assertEquals(-3.5f, gain.track!!)
        assertNull(gain.album)
        // tag KEY case is handled (k.uppercase()); the dB suffix removal is case-sensitive, so "DB" is not stripped
        val upperKey = Leveler.tags(listOf(Metadata(VorbisComment("replaygain_track_gain", "-6 dB"))))
        assertEquals(-6f, upperKey.track!!)
        val dbSuffix = Leveler.tags(listOf(Metadata(VorbisComment("REPLAYGAIN_TRACK_GAIN", "-3.5 DB"))))
        assertNull(dbSuffix.track)
        val garbage = Leveler.tags(listOf(Metadata(VorbisComment("REPLAYGAIN_TRACK_GAIN", "loud"))))
        assertNull(garbage.track)
        val r128 = Leveler.tags(listOf(Metadata(VorbisComment("R128_TRACK_GAIN", "256"))))
        assertEquals(6f, r128.track!!) // 256/256 + 5
        // id3 branch: description null -> falls back to the frame id
        val id3 = Leveler.tags(listOf(Metadata(TextInformationFrame("REPLAYGAIN_TRACK_GAIN", null, "-8.5 dB"))))
        assertEquals(-8.5f, id3.track!!)
    }

    // ---- case 13: regression, an unknown loudness means no change ----
    @Test fun gainForNullIsZero() {
        assertEquals(0f, Leveler.gainFor(null))
    }

    // ---- case 14: PNG size sniffed from the IHDR big-endian width/height (no decoding) ----
    @Test fun imageSizePng() {
        fun be(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        val png = ByteArray(33)
        byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)
            .copyInto(png, 0)
        be(640).copyInto(png, 16)
        be(480).copyInto(png, 20)
        assertEquals(640 to 480, TagWriter.imageSize(png))
    }

    // ---- case 15: JPEG SOF markers (C0 and C2) give width/height ----
    @Test fun imageSizeJpegSof() {
        fun sof(marker: Int, h: Int, w: Int): ByteArray {
            val b = ByteArray(20)
            b[0] = 0xFF.toByte(); b[1] = 0xD8.toByte()
            b[2] = 0xFF.toByte(); b[3] = marker.toByte()
            b[6] = 8 // precision
            b[7] = (h shr 8).toByte(); b[8] = h.toByte() // height at i+5
            b[9] = (w shr 8).toByte(); b[10] = w.toByte() // width at i+7
            return b
        }
        assertEquals(640 to 48, TagWriter.imageSize(sof(0xC0, 48, 640)))
        assertEquals(1920 to 1080, TagWriter.imageSize(sof(0xC2, 1080, 1920)))
    }

    // ---- case 16: JPEG stall markers are skipped; a truncated file falls back to 500x500 ----
    @Test fun imageSizeStallMarkersAndTruncated() {
        val stall = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), // SOI
            0xFF.toByte(), 0x01.toByte(), // TEM stall
            0xFF.toByte(), 0xD0.toByte(), 0xFF.toByte(), 0xD7.toByte(), // RSTn stalls
            0x00, 0x00, 0x00, 0x00,
        )
        assertEquals(500 to 500, TagWriter.imageSize(stall)) // never finds a SOF -> fallback
        assertEquals(500 to 500, TagWriter.imageSize(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 0, 1)))
    }

    // ---- case 17: cleanTitle drops (Remix)/[Live]/ft./radio edit and keeps a plain title intact ----
    @Test fun cleanTitleStrips() {
        assertEquals("Song", SongFixer.cleanTitle("Song (Remix)"))
        assertEquals("Song", SongFixer.cleanTitle("Song [Live]"))
        assertEquals("Song", SongFixer.cleanTitle("Song ft. Somebody"))
        assertEquals("Song", SongFixer.cleanTitle("Song feat. Somebody Too"))
        assertEquals("Song", SongFixer.cleanTitle("Song Radio Edit"))
        // 'explicit' is mid-string here, so it is replaced by a space; only a
        // TRAILING " - " is stripped by cleanTitle, hence " - Version" remains.
        assertEquals("Song - Version", SongFixer.cleanTitle("Song - Explicit Version"))
        assertEquals("Song", SongFixer.cleanTitle("Song Explicit"))
        assertEquals("Plain Song Title", SongFixer.cleanTitle("Plain Song Title")) // no-op control
    }

    // ---- case 18: Lucene escaping in exact() and the Match.confident score/length gates ----
    @Test fun exactEscapesLuceneChars() {
        assertEquals(
            "recording:\"AC\\/DC\" AND artist:\"Smith \\+ Jones\"",
            SongFixer.exact("AC/DC", "Smith + Jones"),
        )
        assertEquals("recording:\"Plain Song\"", SongFixer.exact("Plain Song", "")) // blank artist -> no AND
    }

    @Test fun matchConfidentGates() {
        fun song(dur: Long) = Song(1, "t", "a", "al", 1, "", dur, 1, 0, 2020, 0, "/p.mp3")
        fun match(score: Int, len: Long) = Match("t", "a", "al", 2020, "r1", "g1", score, len)
        assertTrue(match(95, 200_000).confident(song(203_000))) // score >= 90, 3 s gap < 6 s
        assertFalse(match(85, 200_000).confident(song(203_000))) // score < 90
        assertTrue(match(95, 0).confident(song(999_999))) // unknown length passes
        assertFalse(match(95, 200_000).confident(song(206_000))) // exactly 6 s gap fails
        assertTrue(match(95, 200_000).confident(song(205_999))) // 5.999 s passes
    }

    // ---- bonus: the no-repeat shuffle bag key is order-independent and set-specific ----
    @Test fun shuffleBagKeyFor() {
        assertEquals(ShuffleBag.keyFor(listOf(3, 1, 2)), ShuffleBag.keyFor(listOf(1, 2, 3)))
        assertNotEquals(ShuffleBag.keyFor(listOf(1, 2, 3)), ShuffleBag.keyFor(listOf(1, 2, 4)))
        assertTrue(ShuffleBag.keyFor(listOf(1, 2, 3)).startsWith("bag_3_"))
        assertEquals(ShuffleBag.keyFor(emptyList()), ShuffleBag.keyFor(emptyList()))
    }

    @Test
    fun sharedFeedHelpers() {
        assertEquals("Hello & world", stripHtml("<b>Hello</b> &amp; <i>world</i>"))
        assertEquals(42_000L, parseDurationMs("42"))
        assertEquals(83_000L, parseDurationMs("1:23"))
        assertEquals(3_661_000L, parseDurationMs("1:01:01"))
        assertEquals(0L, parseDurationMs(""))
        assertEquals(0L, parseDurationMs("not-a-duration"))
        assertEquals("1h 5m", formatFeedTime(3_900_000L))
        assertEquals("5m", formatFeedTime(300_000L))
        assertEquals("42s", formatFeedTime(42_000L))
        assertEquals("", formatFeedTime(0L))
        assertEquals("", formatFeedTime(-5L))
    }
}