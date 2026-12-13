// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import android.content.Context
import android.os.Bundle
import android.os.Process
import androidx.media3.common.Player
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionResult
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Decision 3 (d3-music-service-caller): MusicService stays exported so Android Auto, Bluetooth and the lock-screen
 * media controls can reach it, but only trusted callers (O-Board itself, the system, System UI / Samsung media
 * output, Bluetooth, car projection and assistants) get library browsing, search and the shuffle/repeat commands.
 * Covers the [CarLibrary.isFullAccessCaller] classifier, the restricted player command set, and the real
 * [CarLibrary.callback] guards, driven through Media3 1.8.0 ControllerInfo.createTestOnlyControllerInfo.
 */
@RunWith(RobolectricTestRunner::class)
class MusicServiceCallerTest {

    private val ctx: Context
        get() = ApplicationProvider.getApplicationContext()

    private val ownPackage: String
        get() = ctx.packageName

    private fun controller(pkg: String, uid: Int): MediaSession.ControllerInfo =
        MediaSession.ControllerInfo.createTestOnlyControllerInfo(pkg, uid, 4242, 0, 0, false, Bundle.EMPTY)

    private fun mockSession(player: Player? = null): MediaLibraryService.MediaLibrarySession {
        val s = Mockito.mock(MediaLibraryService.MediaLibrarySession::class.java)
        if (player != null) Mockito.`when`(s.player).thenReturn(player)
        return s
    }

    // ---------- classifier: trusted callers ----------

    @Test
    fun classifier_trustedPackages() {
        val trusted = listOf(
            // system / lock screen / Samsung media output
            "android", "com.android.systemui", "com.samsung.android.mdx.quickboard",
            // bluetooth media controls
            "com.android.bluetooth", "com.google.android.bluetooth", "com.samsung.android.bluetooth",
            // car projection (Android Auto) and voice assistants
            "com.google.android.projection.gearhead", "com.google.android.autosimulator",
            "com.android.car.media", "com.google.android.googlequicksearchbox", "com.google.android.gms",
        )
        for (pkg in trusted)
            assertTrue(CarLibrary.isFullAccessCaller(ownPackage, pkg, 10234, 10123), pkg)
    }

    @Test
    fun classifier_ownPackageOrOwnUid() {
        // our own package even under a foreign uid, and any package under our own uid
        assertTrue(CarLibrary.isFullAccessCaller(ownPackage, ownPackage, 10234, 10123))
        assertTrue(CarLibrary.isFullAccessCaller(ownPackage, "com.other.app", 10123, 10123))
    }

    @Test
    fun classifier_systemAndBluetoothUids() {
        assertTrue(CarLibrary.isFullAccessCaller(ownPackage, "com.anything", Process.SYSTEM_UID, 10123))
        assertTrue(CarLibrary.isFullAccessCaller(ownPackage, null, Process.SYSTEM_UID, 10123))
        assertTrue(CarLibrary.isFullAccessCaller(ownPackage, "com.anything", Process.BLUETOOTH_UID, 10123))
        assertTrue(CarLibrary.isFullAccessCaller(ownPackage, null, Process.BLUETOOTH_UID, 10123))
    }

    // ---------- classifier: untrusted callers ----------

    @Test
    fun classifier_untrustedPackages() {
        for (pkg in listOf("com.example.snooper", "com.evil.app", "org.mozilla.firefox", null, "", "   "))
            assertFalse(CarLibrary.isFullAccessCaller(ownPackage, pkg, 10234, 10123), pkg.toString())
    }

    @Test
    fun classifier_defaultMyUidParameter() {
        // myUid defaults to android.os.Process.myUid(): our own uid is always trusted...
        assertTrue(CarLibrary.isFullAccessCaller(ownPackage, null, Process.myUid()))
        // ...and a random unrelated uid is not.
        assertFalse(CarLibrary.isFullAccessCaller(ownPackage, "com.example.snooper", Process.myUid() + 10_000))
    }

    // ---------- restricted player commands ----------

    @Test
    fun restrictedPlayerCommands_allowsPlayPauseAndSkipOnly() {
        val cmds = CarLibrary.restrictedPlayerCommands()
        for (c in listOf(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
            assertTrue(cmds.contains(c))
        assertEquals(5, cmds.size())
    }

    @Test
    fun restrictedPlayerCommands_deniesLibraryAndPlaybackExtras() {
        val cmds = CarLibrary.restrictedPlayerCommands()
        for (c in listOf(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_CHANGE_MEDIA_ITEMS,
            Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_PREPARE, Player.COMMAND_RELEASE))
            assertFalse(cmds.contains(c), c.toString())
    }

    // ---------- real callback: untrusted callers are rejected ----------

    @Test
    fun callbacks_rejectUntrustedLibraryBrowsing() {
        val cb = CarLibrary.callback(ctx)
        val s = mockSession()
        val bad = controller("com.example.snooper", 10234)
        assertEquals(LibraryResult.RESULT_ERROR_PERMISSION_DENIED, cb.onGetLibraryRoot(s, bad, null).get().resultCode)
        assertEquals(LibraryResult.RESULT_ERROR_PERMISSION_DENIED, cb.onGetChildren(s, bad, "root", 0, 20, null).get().resultCode)
        assertEquals(LibraryResult.RESULT_ERROR_PERMISSION_DENIED, cb.onGetItem(s, bad, "123").get().resultCode)
        assertEquals(LibraryResult.RESULT_ERROR_PERMISSION_DENIED, cb.onSearch(s, bad, "love", null).get().resultCode)
        assertEquals(LibraryResult.RESULT_ERROR_PERMISSION_DENIED, cb.onGetSearchResult(s, bad, "love", 0, 20, null).get().resultCode)
    }

    @Test
    fun onCustomCommand_rejectsUntrustedCaller() {
        val cb = CarLibrary.callback(ctx)
        val s = mockSession()
        val bad = controller("com.example.snooper", 10234)
        val res = cb.onCustomCommand(s, bad, SessionButtons.SHUFFLE, Bundle.EMPTY).get()
        assertEquals(SessionResult.RESULT_ERROR_PERMISSION_DENIED, res.resultCode)
    }

    @Test
    fun onCustomCommand_trustedCallerTogglesShuffle() {
        val player = Mockito.mock(Player::class.java)
        Mockito.`when`(player.shuffleModeEnabled).thenReturn(false)
        val cb = CarLibrary.callback(ctx)
        val good = controller("com.google.android.projection.gearhead", 10234)
        val res = cb.onCustomCommand(mockSession(player), good, SessionButtons.SHUFFLE, Bundle.EMPTY).get()
        assertEquals(SessionResult.RESULT_SUCCESS, res.resultCode)
        Mockito.verify(player).setShuffleModeEnabled(true)
    }

    // ---------- onConnect: trusted vs restricted ----------

    @Test
    fun onConnect_trustedCallerGetsFullAccess() {
        val player = Mockito.mock(Player::class.java)
        val cb = CarLibrary.callback(ctx)
        val result = cb.onConnect(mockSession(player), controller("com.google.android.projection.gearhead", 10234))
        assertTrue(result.isAccepted)
        val sessionCmds = result.availableSessionCommands
        assertTrue(sessionCmds.contains(SessionButtons.SHUFFLE))
        assertTrue(sessionCmds.contains(SessionButtons.REPEAT))
        assertTrue(sessionCmds.commands.containsAll(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.commands))
        assertTrue(result.availablePlayerCommands.contains(Player.COMMAND_SEEK_TO_NEXT))
        assertEquals(2, result.mediaButtonPreferences!!.size) // shuffle + repeat buttons
    }

    @Test
    fun onConnect_untrustedCallerGetsRestrictedAccess() {
        val cb = CarLibrary.callback(ctx)
        val result = cb.onConnect(mockSession(), controller("com.example.snooper", 10234))
        assertTrue(result.isAccepted)
        assertEquals(SessionCommands.EMPTY, result.availableSessionCommands)
        val playerCmds = result.availablePlayerCommands
        for (c in listOf(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
            assertTrue(playerCmds.contains(c))
        for (c in listOf(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_CHANGE_MEDIA_ITEMS,
            Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_PREPARE))
            assertFalse(playerCmds.contains(c))
        assertTrue(result.mediaButtonPreferences!!.isEmpty())
    }
}