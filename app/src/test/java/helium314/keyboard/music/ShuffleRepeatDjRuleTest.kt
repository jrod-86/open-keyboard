// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package helium314.keyboard.music

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * r6.4 (Open Waves Shuffle DJ): pins the shuffle/repeat DJ rules -
 * mutual exclusion (shuffle ON turns repeat OFF and vice versa), the deterministic
 * restore() tie-break when both were saved ON, the announcer transition rule and
 * the REPEAT_MODE_ALL / REPEAT_MODE_ONE next-track behaviour the crossfader relies on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShuffleRepeatDjRuleTest {

    // ---- shouldAnnounceOnTransition: only automatic transitions announce ----

    @Test
    fun onlyAutomaticTransitionsAnnounce() {
        assertTrue(shouldAnnounceOnTransition(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO))
        assertFalse(shouldAnnounceOnTransition(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK))
        assertFalse(shouldAnnounceOnTransition(Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT))
        assertFalse(shouldAnnounceOnTransition(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED))
    }

    // ---- applyShuffleToggle: shuffle ON turns repeat OFF; OFF leaves repeat alone ----

    @Test
    fun shuffleOnTurnsRepeatOff() {
        assertEquals(ShuffleRepeatModes(true, Player.REPEAT_MODE_OFF), applyShuffleToggle(false, Player.REPEAT_MODE_OFF))
        assertEquals(ShuffleRepeatModes(true, Player.REPEAT_MODE_OFF), applyShuffleToggle(false, Player.REPEAT_MODE_ALL))
        assertEquals(ShuffleRepeatModes(true, Player.REPEAT_MODE_OFF), applyShuffleToggle(false, Player.REPEAT_MODE_ONE))
    }

    @Test
    fun shuffleOffLeavesRepeatAlone() {
        assertEquals(ShuffleRepeatModes(false, Player.REPEAT_MODE_OFF), applyShuffleToggle(true, Player.REPEAT_MODE_OFF))
        assertEquals(ShuffleRepeatModes(false, Player.REPEAT_MODE_ALL), applyShuffleToggle(true, Player.REPEAT_MODE_ALL))
        assertEquals(ShuffleRepeatModes(false, Player.REPEAT_MODE_ONE), applyShuffleToggle(true, Player.REPEAT_MODE_ONE))
    }

    // ---- applyRepeatCycle: OFF -> ALL -> ONE -> OFF; any repeat ON forces shuffle OFF ----

    @Test
    fun repeatCycleIsOffAllOneOff() {
        assertEquals(ShuffleRepeatModes(false, Player.REPEAT_MODE_ALL), applyRepeatCycle(false, Player.REPEAT_MODE_OFF))
        assertEquals(ShuffleRepeatModes(false, Player.REPEAT_MODE_ONE), applyRepeatCycle(false, Player.REPEAT_MODE_ALL))
        assertEquals(ShuffleRepeatModes(false, Player.REPEAT_MODE_OFF), applyRepeatCycle(false, Player.REPEAT_MODE_ONE))
        // shuffle ON is forced OFF when repeat turns ON, but stays as-is when repeat goes OFF
        assertEquals(ShuffleRepeatModes(false, Player.REPEAT_MODE_ALL), applyRepeatCycle(true, Player.REPEAT_MODE_OFF))
        assertEquals(ShuffleRepeatModes(false, Player.REPEAT_MODE_ONE), applyRepeatCycle(true, Player.REPEAT_MODE_ALL))
        assertEquals(ShuffleRepeatModes(true, Player.REPEAT_MODE_OFF), applyRepeatCycle(true, Player.REPEAT_MODE_ONE))
    }

    // ---- mutual exclusion invariant: no helper output ever has both ON ----

    @Test
    fun noHelperResultHasBothModesOn() {
        val repeats = intArrayOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE)
        for (shuffle in listOf(false, true)) {
            for (repeat in repeats) {
                val s = applyShuffleToggle(shuffle, repeat)
                val r = applyRepeatCycle(shuffle, repeat)
                val m = reconcileSavedModes(shuffle, repeat)
                for (t in listOf(s, r, m)) {
                    assertFalse("shuffle must not stay ON while repeat is ON: $t", t.shuffle && t.repeat != Player.REPEAT_MODE_OFF)
                }
            }
        }
    }

    // ---- SessionButtons-style custom commands (notification / Android Auto) ----

    @Test
    fun sessionCommandTargetsEnforceMutualExclusion() {
        // notification shuffle button while repeat ALL is on -> shuffle ON, repeat OFF
        assertEquals(ShuffleRepeatModes(true, Player.REPEAT_MODE_OFF), applyShuffleToggle(false, Player.REPEAT_MODE_ALL))
        // notification repeat button while shuffle is on -> repeat ALL, shuffle OFF
        assertEquals(ShuffleRepeatModes(false, Player.REPEAT_MODE_ALL), applyRepeatCycle(true, Player.REPEAT_MODE_OFF))
    }

    // ---- restore(): deterministic tie-break when both saved ON (shuffle wins) ----

    @Test
    fun savedBothOnTieBreaksToShuffle() {
        assertEquals(ShuffleRepeatModes(true, Player.REPEAT_MODE_OFF), reconcileSavedModes(true, Player.REPEAT_MODE_ALL))
        assertEquals(ShuffleRepeatModes(true, Player.REPEAT_MODE_OFF), reconcileSavedModes(true, Player.REPEAT_MODE_ONE))
    }

    @Test
    fun savedConsistentStatesPassThroughUnchanged() {
        assertEquals(ShuffleRepeatModes(false, Player.REPEAT_MODE_OFF), reconcileSavedModes(false, Player.REPEAT_MODE_OFF))
        assertEquals(ShuffleRepeatModes(true, Player.REPEAT_MODE_OFF), reconcileSavedModes(true, Player.REPEAT_MODE_OFF))
        assertEquals(ShuffleRepeatModes(false, Player.REPEAT_MODE_ALL), reconcileSavedModes(false, Player.REPEAT_MODE_ALL))
        assertEquals(ShuffleRepeatModes(false, Player.REPEAT_MODE_ONE), reconcileSavedModes(false, Player.REPEAT_MODE_ONE))
    }

    // ---- real ExoPlayer timeline: what the crossfader relies on for REPEAT ALL / ONE ----

    private fun newPlayerWithThreeSongs(): ExoPlayer {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        player.setMediaItems(
            listOf(
                MediaItem.Builder().setUri(android.net.Uri.parse("file:///song0.mp3")).setMediaId("0").build(),
                MediaItem.Builder().setUri(android.net.Uri.parse("file:///song1.mp3")).setMediaId("1").build(),
                MediaItem.Builder().setUri(android.net.Uri.parse("file:///song2.mp3")).setMediaId("2").build()
            )
        )
        player.shuffleModeEnabled = false
        return player
    }

    @Test
    fun repeatAllWrapsFromLastSongBackToFirst() {
        val player = newPlayerWithThreeSongs()
        try {
            player.repeatMode = Player.REPEAT_MODE_ALL
            player.seekTo(2, 0)
            assertEquals(2, player.currentMediaItemIndex)
            assertTrue(player.hasNextMediaItem())
            // the crossfader's next-track lookup must wrap back to the first song
            assertEquals(0, player.nextMediaItemIndex)
            assertEquals(0, player.currentTimeline.getNextWindowIndex(2, Player.REPEAT_MODE_ALL, false))
        } finally {
            player.release()
        }
    }

    @Test
    fun repeatOneKeepsTheSameSong() {
        val player = newPlayerWithThreeSongs()
        try {
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.seekTo(2, 0)
            // media3 1.8.0 maps REPEAT_MODE_ONE to REPEAT_MODE_OFF for player-level navigation
            // (BasePlayer.getRepeatModeForNavigation), so the last item reports "no next".
            // The repeat itself happens inside ExoPlayerImpl, which re-seeks the same item
            // with a REPEAT transition reason when playback ends.
            assertFalse(player.hasNextMediaItem())
            assertEquals(-1, player.nextMediaItemIndex)
            // The Timeline helper that Crossfader and the music code use keeps ONE on the same window
            assertEquals(2, player.currentTimeline.getNextWindowIndex(2, Player.REPEAT_MODE_ONE, false))
        } finally {
            player.release()
        }
    }

    // ---- spec R7-3: non-AUTO transitions must cancel any pending DJ announcement ----

    @Test
    fun onlyAutomaticTransitionsAnnounceCancelPendingMirrorRule() {
        assertTrue(shouldCancelPendingAnnouncement(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK))
        assertTrue(shouldCancelPendingAnnouncement(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED))
        assertTrue(shouldCancelPendingAnnouncement(Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT))
        assertFalse(shouldCancelPendingAnnouncement(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO))
        // mirror invariant with the announce rule for every known transition reason
        for (reason in listOf(
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
        )) {
            assertEquals(!shouldAnnounceOnTransition(reason), shouldCancelPendingAnnouncement(reason))
        }
    }

    @Test
    fun cancelPendingClearsPreBuiltIntroSoLateReadyIntroCannotFire() {
        // seed the pre-built song B intro that tick() would otherwise fire after a manual skip
        Announcer.setReadyForTest(42L, floatArrayOf(0.1f, 0.2f, 0.3f), 24000)
        assertTrue(Announcer.hasReadyForTest())
        Announcer.cancelPending()
        assertFalse("cancelPending() must drop the pre-built ready clip", Announcer.hasReadyForTest())
    }
}