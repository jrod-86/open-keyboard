// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class LoudnessTest {
    private fun measure(amp: Double, rate: Int): Float {
        val k = KWeight(rate, 1)
        val slices = ArrayList<Double>(); var sum = 0.0; var n = 0
        for (i in 0 until rate * 5) {
            val y = k.step(0, (amp * sin(2 * PI * 1000 * i / rate)).toFloat())
            sum += y * y
            if (++n >= rate / 10) { slices += sum / n; sum = 0.0; n = 0 }
        }
        return BeatMap.integrated(slices)
    }

    // ITU-R BS.1770: a full-scale 1 kHz sine in one channel reads -3.01 LUFS
    @Test fun sine() {
        assertEquals(-3.01f, measure(1.0, 48000), 0.15f)
        assertEquals(-9.03f, measure(0.5, 44100), 0.15f)
    }

    @Test fun gain() {
        // test 315: five levels, the standard one in the middle, plus the 6th "Custom" level
        assertEquals(5, Leveler.levels.size)
        assertEquals("Quietest" to -20f, Leveler.levels[0])
        assertEquals("Quiet" to -18f, Leveler.levels[1])
        assertEquals("Normal" to -16f, Leveler.levels[2])
        assertEquals("Loud" to -14f, Leveler.levels[3])
        assertEquals("Louder" to -11f, Leveler.levels[4])
        // every level targets the LUFS value shown next to its name
        Leveler.levels.forEachIndexed { i, (_, lufs) ->
            Leveler.level.value = i
            assertEquals(lufs, Leveler.target(), 0.01f)
        }
        // level 2 = Normal (-16 LUFS): a -8 LUFS song is turned down by 8 dB
        Leveler.level.value = 2
        assertEquals(-8f, Leveler.gainFor(-8f), 0.01f)
        // quiet songs: turned up at most +6 dB at the Quietest/Quiet/Normal levels
        assertEquals(6f, Leveler.gainFor(-25f), 0.01f)
        // level 3 = Loud (-14 LUFS): the louder levels get +9 dB of boost room for quiet songs
        Leveler.level.value = 3
        assertEquals(-14f, Leveler.target(), 0.01f)
        assertEquals(9f, Leveler.gainFor(-25f), 0.01f)
        // level 4 = Louder (-11 LUFS): also +9 dB
        Leveler.level.value = 4
        assertEquals(-11f, Leveler.target(), 0.01f)
        assertEquals(9f, Leveler.gainFor(-25f), 0.01f)
        // level 5 = Custom: follows the custom slider value (defaults to -16 LUFS, like Normal)
        Leveler.level.value = Leveler.CUSTOM
        assertEquals(Leveler.custom.value, Leveler.target(), 0.01f)
        assertEquals(-8f, Leveler.gainFor(-8f), 0.01f)
        assertEquals(6f, Leveler.gainFor(-25f), 0.01f) // -16 LUFS target: at most +6 dB
        // very loud songs are turned down as much as needed (capped at -20 dB); unknown loudness: no change
        Leveler.level.value = 2
        assertEquals(-20f, Leveler.gainFor(20f), 0.01f)
        assertEquals(0f, Leveler.gainFor(null), 0.01f)
        Leveler.level.value = 1 // restore the default level
    }
}