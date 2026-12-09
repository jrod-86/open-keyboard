// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package helium314.keyboard.music

import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenWavesPlaybackHardeningTest {

    private var oldDuck = 1f
    private var oldLevel = 1

    @Before
    fun setup() {
        oldDuck = Eq.duck
        oldLevel = Leveler.level.value
        Eq.duck = 1f
    }

    @After
    fun teardown() {
        // test 462: leave the global equaliser / leveler / shuffle state exactly as we found it
        Eq.duck = 1f
        Eq.set(EqSet(), null)
        Leveler.level.value = oldLevel
        ShuffleBag.appCtx = null
        ShuffleBag.clearActive()
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("music_shuffle_bags", android.content.Context.MODE_PRIVATE).edit().clear().apply()
    }

    // ---- Crossfader pure helpers ----

    @Test
    fun `isNonMusicMediaId matches podcasts audiobooks and radio only`() {
        assertTrue(Crossfader.isNonMusicMediaId("pod:123"))
        assertTrue(Crossfader.isNonMusicMediaId("book:456"))
        assertTrue(Crossfader.isNonMusicMediaId("book:1:0"))
        assertTrue(Crossfader.isNonMusicMediaId("radio:789"))
        assertFalse(Crossfader.isNonMusicMediaId("12345"))
        assertFalse(Crossfader.isNonMusicMediaId(null))
        assertFalse(Crossfader.isNonMusicMediaId("note:1"))
    }

    @Test
    fun `shouldSkipBlend skips non-music and gapless same-album tracks`() {
        val album = Song(1L, "A", "X", "Beatles", 7L, "ra", 200000L, 1, 1, 2024, 0L, "/p")
        val next = Song(2L, "B", "X", "Beatles", 7L, "ra", 200000L, 2, 1, 2024, 0L, "/p")
        val otherAlbum = Song(3L, "C", "X", "Other", 8L, "ra", 200000L, 1, 1, 2024, 0L, "/p")

        // podcasts / audiobooks / radio always skip, even with no song objects
        assertTrue(Crossfader.shouldSkipBlend("pod:1", "2", null, null))
        assertTrue(Crossfader.shouldSkipBlend("book:1:0", "2", null, null))
        assertTrue(Crossfader.shouldSkipBlend("1", "radio:1", null, null))
        // two plain music ids with no song objects: the same-album rule can't fire, so blend
        assertFalse(Crossfader.shouldSkipBlend("1", "2", null, null))
        // same album, consecutive track, known album name -> gapless skip
        assertTrue(Crossfader.shouldSkipBlend("1", "2", album, next))
        // different album -> blend
        assertFalse(Crossfader.shouldSkipBlend("1", "2", album, otherAlbum))
        // non-consecutive track (not cur+1) -> blend
        assertFalse(Crossfader.shouldSkipBlend("1", "2", album, album.copy(track = 5)))
        // "Unknown album" always blends
        val unknown = Song(1L, "A", "X", "Unknown album", 7L, "ra", 200000L, 1, 1, 2024, 0L, "/p")
        val unknownNext = Song(2L, "B", "X", "Unknown album", 7L, "ra", 200000L, 2, 1, 2024, 0L, "/p")
        assertFalse(Crossfader.shouldSkipBlend("1", "2", unknown, unknownNext))
    }

    @Test
    fun `resolveSwapIndex finds the exact slot even with duplicate ids`() {
        // nextIndex in range and matches -> use nextIndex
        assertEquals(2, Crossfader.resolveSwapIndex(listOf("a", "b", "c", "d"), 2, "c"))
        // duplicate ids: nextIndex=4 points at the SECOND "c" -> must return 4, not the first index 2
        assertEquals(4, Crossfader.resolveSwapIndex(listOf("a", "b", "c", "d", "c"), 4, "c"))
        // nextIndex out of range -> falls back to indexOf
        assertEquals(1, Crossfader.resolveSwapIndex(listOf("a", "b", "c"), 5, "b"))
        // nextIndex in range but points at a different id -> indexOf wins (first "c" is at 2)
        assertEquals(2, Crossfader.resolveSwapIndex(listOf("a", "b", "c", "d", "c"), 1, "c"))
        // empty list -> 0
        assertEquals(0, Crossfader.resolveSwapIndex(listOf(), 0, "x"))
        // unknown id and nextIndex past the end -> clamped into range
        assertEquals(2, Crossfader.resolveSwapIndex(listOf("a", "b", "c"), 9, "z"))
    }

    // ---- Leveler ----

    @Test
    fun `leveler tags parses mixed case separators and later entries win`() {
        val list = listOf(
            Metadata(listOf(VorbisComment("REPLAYGAIN_TRACK_GAIN", "-6.5 dB"), VorbisComment("REPLAYGAIN_ALBUM_GAIN", "-7 db"))),
            Metadata(listOf(TextInformationFrame("REPLAYGAIN_TRACK_GAIN", null, "-3,5 DB")))
        )
        val tags = Leveler.tags(list)
        assertNotNull(tags)
        // the later track tag ("-3,5 DB" -> -3.5) overwrites the earlier -6.5; album keeps -7
        assertEquals(-3.5f, tags.track!!, 0.01f)
        assertEquals(-7.0f, tags.album!!, 0.01f)
    }

    @Test
    fun `leveler tags parses R128 opus gains`() {
        val tags = Leveler.tags(listOf(
            Metadata(listOf(VorbisComment("R128_TRACK_GAIN", "256"), VorbisComment("R128_ALBUM_GAIN", "128")))
        ))
        assertEquals(1f + 5f, tags.track!!, 0.01f) // 256/256 + 5
        assertEquals(0.5f + 5f, tags.album!!, 0.01f) // 128/256 + 5
    }

    @Test
    fun `leveler tags rejects NaN and Infinity`() {
        val tags = Leveler.tags(listOf(Metadata(listOf(VorbisComment("REPLAYGAIN_TRACK_GAIN", "NaN dB")))))
        assertNull(tags.track)
        val tags2 = Leveler.tags(listOf(Metadata(listOf(VorbisComment("REPLAYGAIN_TRACK_GAIN", "Infinity dB")))))
        assertNull(tags2.track)
    }

    @Test
    fun `gainFor`() {
        assertEquals(0f, Leveler.gainFor(null), 0.001f)
        assertEquals(0f, Leveler.gainFor(Float.NaN), 0.001f)
        assertEquals(0f, Leveler.gainFor(Float.POSITIVE_INFINITY), 0.001f)
        assertEquals(0f, Leveler.gainFor(Float.NEGATIVE_INFINITY), 0.001f)
        Leveler.level.value = 0 // Quietest, target -20 LUFS
        val g = Leveler.gainFor(-18f)
        assertEquals(-2f, g, 0.01f) // (target - lufs) = -20 - (-18) = -2, inside the -20..6 window
    }

    @Test
    fun `sanitizeHz clamps to a sane tuning range`() {
        assertEquals(440f, Tuning.sanitizeHz(Float.NaN), 0.01f)
        assertEquals(440f, Tuning.sanitizeHz(Float.POSITIVE_INFINITY), 0.01f)
        assertEquals(440f, Tuning.sanitizeHz(Float.NEGATIVE_INFINITY), 0.01f)
        assertEquals(400f, Tuning.sanitizeHz(0f), 0.01f)
        assertEquals(400f, Tuning.sanitizeHz(-10f), 0.01f)
        assertEquals(480f, Tuning.sanitizeHz(999f), 0.01f)
        assertEquals(440f, Tuning.sanitizeHz(440f), 0.01f)
    }

    @Test
    fun `safePlaybackParameters clamps speed and pitch`() {
        val pp = Tuning.safePlaybackParameters(Float.NaN, Float.NaN)
        assertEquals(1f, pp.speed, 0.01f)
        assertEquals(1f, pp.pitch, 0.01f) // sanitizeHz(NaN) = 440 -> 440/440 = 1
        val pp2 = Tuning.safePlaybackParameters(0f, 120f)
        assertEquals(0.25f, pp2.speed, 0.01f) // 0 clamped up to 0.25
        assertEquals(400f / 440f, pp2.pitch, 0.01f) // sanitizeHz(120) = 400 -> 400/440
        val pp3 = Tuning.safePlaybackParameters(5f, 440f)
        assertEquals(4f, pp3.speed, 0.01f) // 5 clamped down to 4
        assertEquals(1f, pp3.pitch, 0.01f)
        val pp4 = Tuning.safePlaybackParameters(1f, 400f)
        assertEquals(400f / 440f, pp4.pitch, 0.01f)
    }

    // ---- Equaliser ----

    @Test
    fun `EqSet sanitized clamps and pads to ten bands`() {
        val s = EqSet(gains = listOf(Float.NaN, Float.POSITIVE_INFINITY, -20f, 20f, 2f, 2f, 2f, 2f, 2f, 2f), bass = 5f, width = -1f)
        val sn = s.sanitized()
        assertEquals(0f, sn.gains[0], 0.01f) // NaN is non-finite -> 0
        assertEquals(0f, sn.gains[1], 0.01f) // +Infinity is non-finite -> 0 (NOT clamped to 12)
        assertEquals(-12f, sn.gains[2], 0.01f) // -20 clamped to -12
        assertEquals(12f, sn.gains[3], 0.01f) // 20 clamped to 12
        assertEquals(1f, sn.bass, 0.01f) // 5 clamped to 1
        assertEquals(0f, sn.width, 0.01f) // -1 clamped to 0
        assertEquals(10, sn.gains.size)

        // a short list is padded with zeros up to ten bands
        val short = EqSet(gains = listOf(3f, -4f, 5f)).sanitized()
        assertEquals(10, short.gains.size)
        assertEquals(3f, short.gains[0], 0.01f)
        assertEquals(-4f, short.gains[1], 0.01f)
        assertEquals(5f, short.gains[2], 0.01f)
        assertEquals(0f, short.gains[3], 0.01f)
        assertEquals(0f, short.gains[9], 0.01f)

        // a long list is trimmed back to ten bands
        val long = EqSet(gains = List(15) { it.toFloat() }).sanitized()
        assertEquals(10, long.gains.size)
        assertEquals(0f, long.gains[0], 0.01f)
        assertEquals(9f, long.gains[9], 0.01f)
    }

    @Test
    fun `EqSet from json is sanitized`() {
        val from = EqSet.from(org.json.JSONObject().put("on", true).put("b", 0.5).put("w", 1.2))
        assertTrue(from.on)
        assertEquals(0.5f, from.bass, 0.01f)
        assertEquals(1.2f, from.width, 0.01f)
        assertEquals(10, from.gains.size)
    }

    @Test
    fun `Eq response stays finite across boosts`() {
        for (f in listOf(20f, 50f, 200f, 1000f, 10000f, 20000f)) {
            val r = Eq.response(EqSet(true, listOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f), 0.5f, 1.5f), f)
            assertTrue("response at $f Hz must be finite", r.isFinite())
        }
        val flat = Eq.response(EqSet(true), 1000f)
        assertTrue(flat.isFinite())
        assertEquals(0f, flat, 0.5f) // flat setting + flat preamp ~= 0 dB
    }

    @Test
    fun `EqProcessor configure rejects invalid formats with NOT_SET`() {
        val proc = EqProcessor()
        // sampleRate = 0 -> NOT_SET
        assertSame(AudioProcessor.AudioFormat.NOT_SET, proc.configure(AudioProcessor.AudioFormat(0, 2, C.ENCODING_PCM_16BIT)))
        // channelCount = 0 -> NOT_SET
        assertSame(AudioProcessor.AudioFormat.NOT_SET, proc.configure(AudioProcessor.AudioFormat(44100, 0, C.ENCODING_PCM_16BIT)))
        // a valid 44.1 kHz stereo 16-bit format is accepted and echoed back
        val good = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
        val out = proc.configure(good)
        assertSame(good, out)
        assertEquals(44100, out.sampleRate)
        assertEquals(2, out.channelCount)
    }

    @Test
    fun `EqProcessor processes a real sine into finite non-zero output`() {
        val proc = EqProcessor()
        proc.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        proc.flush()
        Eq.set(EqSet(true, listOf(3f, 2f, 1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), 0.3f, 1.2f), null)
        Eq.duck = 1f

        val rate = 44100
        val frames = 4410 // 0.1 s
        // a direct, little-endian buffer holding a real non-zero 1 kHz stereo sine
        val inputBuf = ByteBuffer.allocateDirect(frames * 2 * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val t = i.toDouble() / rate
            val sample = (0.8 * 32767.0 * sin(2.0 * PI * 1000.0 * t)).toInt().toShort()
            inputBuf.putShort(sample)
            inputBuf.putShort(sample)
        }
        inputBuf.flip()

        proc.queueInput(inputBuf)
        val out = proc.getOutput()
        assertTrue("expected processed output", out.remaining() > 0)

        val shorts = out.asShortBuffer()
        var nonZero = 0
        while (shorts.hasRemaining()) {
            val v = shorts.get()
            assertTrue("sample must be finite", v.toFloat().isFinite())
            if (v.toInt() != 0) nonZero++
        }
        assertTrue("expected some non-zero samples", nonZero > 0)
    }

    @Test
    fun `Eq duck reduces output amplitude`() {
        val rate = 44100
        val frames = 44100 // 1 s, long enough for the duck glide to settle
        fun peakOfLastQuarter(duck: Float): Float {
            Eq.set(EqSet(true, List(10) { 0f }, 0f, 1f), null) // flat: filters are pass-through
            Eq.duck = duck
            val proc = EqProcessor()
            proc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
            val inputBuf = ByteBuffer.allocateDirect(frames * 2 * 2).order(ByteOrder.nativeOrder())
            for (i in 0 until frames) {
                val t = i.toDouble() / rate
                val sample = (0.8 * 32767.0 * sin(2.0 * PI * 1000.0 * t)).toInt().toShort()
                inputBuf.putShort(sample)
                inputBuf.putShort(sample)
            }
            inputBuf.flip()
            proc.queueInput(inputBuf)
            val shorts = proc.getOutput().asShortBuffer()
            repeat(shorts.capacity() / 4) { shorts.get() } // skip the glide-in quarter
            var peak = 0f
            while (shorts.hasRemaining()) {
                val v = abs(shorts.get().toFloat())
                if (v > peak) peak = v
            }
            return peak
        }
        val noDuck = peakOfLastQuarter(1f)
        val ducked = peakOfLastQuarter(0.25f)
        assertTrue("unducked peak must be non-zero", noDuck > 0f)
        assertTrue("duck=0.25 must reduce the amplitude ($ducked >= $noDuck)", ducked < noDuck * 0.5f)
    }

    @Test
    fun `EqProcessor reset is clean and it reconfigures`() {
        val proc = EqProcessor()
        proc.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        Eq.set(EqSet(true, listOf(4f, 3f, 2f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), 0.2f, 1f), null)
        proc.reset()
        // after a reset the processor accepts a fresh format and still processes audio
        val out = proc.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        assertEquals(48000, out.sampleRate)
        proc.flush()
        val inputBuf = ByteBuffer.allocateDirect(4410 * 2 * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until 4410) {
            val sample = (0.7 * 32767.0 * sin(2.0 * PI * 1000.0 * i / 48000.0)).toInt().toShort()
            inputBuf.putShort(sample)
            inputBuf.putShort(sample)
        }
        inputBuf.flip()
        proc.queueInput(inputBuf)
        val produced = proc.getOutput()
        assertTrue(produced.remaining() > 0)
    }

    // ---- ShuffleBag ----

    @Test
    fun `ShuffleBag appCtx stores the application context`() {
        val ctx = RuntimeEnvironment.getApplication()
        ShuffleBag.appCtx = ctx
        assertSame(ctx.applicationContext, ShuffleBag.appCtx)
        // handing it any context still keeps the application context, never an Activity
        ShuffleBag.appCtx = ctx
        assertSame(ctx.applicationContext, ShuffleBag.appCtx)
    }

    @Test
    fun `ShuffleBag no-repeat cycle avoids replaying the last song first`() {
        val ctx = RuntimeEnvironment.getApplication()
        ShuffleBag.appCtx = ctx
        ShuffleBag.clearActive()

        val ids = listOf(10L, 20L, 30L, 40L, 50L)
        val order = ShuffleBag.buildOrder(ctx, ids, pinIndex = -1)
        assertNotNull(order)
        assertEquals(5, order!!.size)
        assertEquals(setOf(0, 1, 2, 3, 4), order.toSet())

        // play the whole bag through, last song being 50
        ids.forEach { ShuffleBag.markPlayed(ctx, it) }

        // a fresh cycle must not open with the song that just finished (50)
        val order2 = ShuffleBag.buildOrder(ctx, ids, pinIndex = -1)
        assertNotNull(order2)
        assertEquals(5, order2!!.size)
        assertNotEquals(50L, ids[order2[0]])
    }

    @Test
    fun `ShuffleBag duplicate tracks reset the stored bag once all unique songs played`() {
        val ctx = RuntimeEnvironment.getApplication()
        ShuffleBag.appCtx = ctx
        ShuffleBag.clearActive()

        val ids = listOf(10L, 20L, 10L, 30L) // 10 is duplicated
        val order = ShuffleBag.buildOrder(ctx, ids, pinIndex = -1)
        assertNotNull(order)
        assertEquals(4, order!!.size) // one slot per queue entry, duplicates included
        val uniqueInOrder = order.toSet().map { ids[it] }.toSet()
        assertEquals(setOf(10L, 20L, 30L), uniqueInOrder)

        // mark every UNIQUE song played; the bag is sized by unique count (3), so it must reset
        setOf(10L, 20L, 30L).forEach { ShuffleBag.markPlayed(ctx, it) }

        val key = ShuffleBag.keyFor(ids)
        val stored = ctx.getSharedPreferences("music_shuffle_bags", android.content.Context.MODE_PRIVATE).getString(key, null)
        assertEquals("", stored) // cleanly reset, ready for the next cycle
    }

    @Test
    fun `ShuffleBag single unique track returns null`() {
        val ctx = RuntimeEnvironment.getApplication()
        ShuffleBag.appCtx = ctx
        ShuffleBag.clearActive()
        val order = ShuffleBag.buildOrder(ctx, listOf(10L, 10L), pinIndex = -1)
        assertNull(order) // only one unique song -> no bag
    }

    @Test
    fun `ShuffleBag more than the max bag size returns null`() {
        val ctx = RuntimeEnvironment.getApplication()
        ShuffleBag.appCtx = ctx
        ShuffleBag.clearActive()
        val ids = (1..301).map { it.toLong() }
        val order = ShuffleBag.buildOrder(ctx, ids, pinIndex = -1)
        assertNull(order) // 301 > MAX_BAG_SIZE (300) -> caller falls back to plain shuffle
    }

    // ---- Integration ----

    @Test
    fun `Eq set increments version and sets live`() {
        val v0 = Eq.version
        Eq.set(EqSet(true, listOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f, 9f, 10f), 0.5f, 1.5f, "Test"), null)
        assertTrue(Eq.version > v0)
        assertEquals(EqSet(true, listOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f, 9f, 10f), 0.5f, 1.5f, "Test"), Eq.live)
    }

    @Test
    fun `Eq duck is settable and defaults restore`() {
        Eq.duck = 0.5f
        assertEquals(0.5f, Eq.duck, 0.01f)
        Eq.duck = 1f
        assertEquals(1f, Eq.duck, 0.01f)
    }
}