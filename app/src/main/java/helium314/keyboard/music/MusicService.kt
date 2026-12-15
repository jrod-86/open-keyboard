// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.MediaLibraryService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Things the player screen and the service share. Both run in the ":music" process. */
object MusicState {
    /** song id to lyrics found inside the music file */
    val embeddedLyrics = MutableStateFlow<Pair<Long, String>?>(null)
    /** when the sleep timer stops the music (System.currentTimeMillis), 0 = off; -1 = at the end of this song */
    val sleepAt = MutableStateFlow(0L)
    /** the player's audio session, for the phone's equaliser */
    @Volatile var audioSession = 0
    /** Open Waves is on screen (the floating player hides then; animations pause at 0% CPU/GPU when false) */
    val visibleState = androidx.compose.runtime.mutableStateOf(false)
    var appVisible: Boolean
        get() = visibleState.value
        set(v) { visibleState.value = v }
    /** Now Playing sheet is covering the main screen (pauses the underlying ThemeBackground so we never draw 2 at once) */
    val nowPlayingOpen = androidx.compose.runtime.mutableStateOf(false)
    /** the floating player was dragged away to close it; it comes back next time Open Waves is opened */
    @Volatile var floatClosed = false
}

// ---- r6.4 (Open Waves Shuffle DJ): pure, unit-testable shuffle/repeat rules shared by the service,
// the notification/Android Auto buttons (SessionLook.kt) and the app UI (MusicActivity.kt) ----

/** A shuffle + repeat mode pair. [repeat] is one of Player.REPEAT_MODE_OFF / REPEAT_MODE_ALL / REPEAT_MODE_ONE. */
internal data class ShuffleRepeatModes(val shuffle: Boolean, val repeat: Int)

/**
 * DJ rule: shuffle and repeat are mutually exclusive. Turning shuffle ON turns repeat OFF;
 * turning shuffle OFF leaves repeat exactly as it was.
 */
internal fun applyShuffleToggle(currentShuffle: Boolean, currentRepeat: Int): ShuffleRepeatModes =
    if (!currentShuffle) ShuffleRepeatModes(shuffle = true, repeat = Player.REPEAT_MODE_OFF)
    else ShuffleRepeatModes(shuffle = false, repeat = currentRepeat)

/**
 * DJ rule: repeat cycles OFF -> ALL -> ONE -> OFF. Any repeat that is ON forces shuffle OFF.
 */
internal fun applyRepeatCycle(currentShuffle: Boolean, currentRepeat: Int): ShuffleRepeatModes =
    when (currentRepeat) {
        Player.REPEAT_MODE_OFF -> ShuffleRepeatModes(shuffle = false, repeat = Player.REPEAT_MODE_ALL)
        Player.REPEAT_MODE_ALL -> ShuffleRepeatModes(shuffle = false, repeat = Player.REPEAT_MODE_ONE)
        else -> ShuffleRepeatModes(shuffle = currentShuffle, repeat = Player.REPEAT_MODE_OFF)
    }

/**
 * DJ rule for restore(): if a saved state somehow has BOTH shuffle and repeat ON, break the tie
 * deterministically - shuffle wins and repeat goes OFF (pinned in ShuffleRepeatDjRuleTest).
 */
internal fun reconcileSavedModes(savedShuffle: Boolean, savedRepeat: Int): ShuffleRepeatModes =
    if (savedShuffle && savedRepeat != Player.REPEAT_MODE_OFF) ShuffleRepeatModes(shuffle = true, repeat = Player.REPEAT_MODE_OFF)
    else ShuffleRepeatModes(shuffle = savedShuffle, repeat = savedRepeat)

/**
 * DJ announcer rule: only an automatic end-of-song transition announces the next song.
 * Skips (SEEK), repeats (REPEAT) and playlist changes never trigger the announcement.
 */
internal fun shouldAnnounceOnTransition(reason: Int): Boolean = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO

/**
 * Spec R7-3: mirror rule - every non-AUTO transition (SEEK, REPEAT, PLAYLIST_CHANGED)
 * must discard any pending DJ announcement instead of speaking it later as a
 * "late-ready intro" once the new song is already playing.
 */
internal fun shouldCancelPendingAnnouncement(reason: Int): Boolean = !shouldAnnounceOnTransition(reason)

/**
 * Open Keyboard Music (test 229): plays music in the background, with lock screen, notification,
 * headphone and Bluetooth controls (Media3). Lives in its own ":music" process so it never slows typing.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MusicService : MediaLibraryService() {
    private var session: MediaLibraryService.MediaLibrarySession? = null
    private var activeDeck: ExoPlayer? = null
    private var standbyDeck: ExoPlayer? = null
    private var leveler: LevelApplier? = null
    private var floating: FloatingPlayer? = null
    private var blender: Crossfader? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var destroyed = false // test 462: set in onDestroy so delayed callbacks never touch released decks
    private val saveTick = object : Runnable {
        // test 355: save every 60 s only while playing (already saves on pause/transition/destroy)
        override fun run() { if (session?.player?.isPlaying == true) save(); handler.postDelayed(this, 60_000) }
    }
    private val sleepTick = object : Runnable {
        override fun run() {
            // test 311: ListenBrainz scrobbling counts listening time
            session?.player?.let { p -> p.currentMediaItem?.mediaId?.toLongOrNull()?.let { id -> Scrobble.tick(this@MusicService, id, p.isPlaying, p.duration) } }
            session?.player?.let { p -> runCatching { Announcer.tick(this@MusicService, p) } }
            val at = MusicState.sleepAt.value
            if (at > 0 && System.currentTimeMillis() >= at) {
                blender?.cancelBlend() // test 462: stop any in-progress crossfade before the sleep pause
                session?.player?.pause(); MusicState.sleepAt.value = 0
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Eq.load(this)
        val musicAttrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        fun buildDeck(handleFocus: Boolean): ExoPlayer = ExoPlayer.Builder(this, Eq.renderers(this))
            .setAudioAttributes(musicAttrs, handleFocus)
            .setHandleAudioBecomingNoisy(true) // headphones unplugged: pause
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        val deckA = buildDeck(true)
        val deckB = buildDeck(false)
        activeDeck = deckA
        standbyDeck = deckB
        MusicState.audioSession = deckA.audioSessionId
        runCatching { (getSystemService(AUDIO_SERVICE) as android.media.AudioManager).registerAudioDeviceCallback(devices, handler) }
        var counted = -1L
        // Most played / Recently played (test 238): count a song once each time it starts playing
        fun count(p: ExoPlayer) {
            val id = p.currentMediaItem?.mediaId?.toLongOrNull() ?: return
            if (p.isPlaying && id != counted) { counted = id; PlayStats.record(this, id) }
        }
        fun applyTracks(p: ExoPlayer, tracks: Tracks) {
            val id = p.currentMediaItem?.mediaId?.toLongOrNull() ?: return
            val metas = tracks.groups.flatMap { g -> (0 until g.length).mapNotNull { g.getTrackFormat(it).metadata } }
            Lyrics.fromMetadata(metas)?.let { MusicState.embeddedLyrics.value = id to it }
            leveler?.let { it.tags = Leveler.tags(metas); it.apply() }
        }
        fun attachListener(p: ExoPlayer) {
            p.addListener(object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) { if (p === activeDeck) MusicState.audioSession = audioSessionId }
                override fun onTracksChanged(tracks: Tracks) { if (p === activeDeck) applyTracks(p, tracks) }
                override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                    if (p === activeDeck && reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                        ShuffleBag.applyPending(p)
                    }
                }
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    if (p !== activeDeck) return
                    if (p.shuffleModeEnabled) {
                        mediaItem?.mediaId?.toLongOrNull()?.let { ShuffleBag.markPlayed(this@MusicService, it) }
                    }
                    if (MusicState.sleepAt.value == -1L && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                        p.pause(); MusicState.sleepAt.value = 0
                    }
                    save()
                    leveler?.let { it.tags = null; it.apply(); it.prepareNext() }
                    counted = -1L; count(p)
                    Radio.topUp(this@MusicService, p)
                    PlayerWidget.update(this@MusicService)
                    // test 314: stem mode on: get this song and the next one split, and play the split versions
                    handler.post { runCatching { Stems.songChanged(this@MusicService) } }
                    if (shouldAnnounceOnTransition(reason)) {
                        Announcer.songStarted(this@MusicService, mediaItem?.mediaId?.toLongOrNull())
                    } else if (shouldCancelPendingAnnouncement(reason)) {
                        Announcer.cancelPending() // spec R7-3: manual skip / repeat / playlist change stay 100% silent
                    }
                    // test 311: long tracks carry on from where you stopped
                    if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                        val id = mediaItem?.mediaId?.toLongOrNull()
                        val spot = id?.let { Playback.spotOf(this@MusicService, it) } ?: 0L
                        if (spot > 0 && p.currentPosition < 5_000) p.seekTo(spot)
                    }
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (p !== activeDeck) return
                    if (!isPlaying) {
                        android.util.Log.w("OpenWaves", "player paused/stopped: playWhenReady=${p.playWhenReady} state=${p.playbackState} suppress=${p.playbackSuppressionReason} item=${p.currentMediaItem?.mediaMetadata?.title}")
                        // test 459 (Jarrod): only hush the DJ if playback was genuinely paused or the queue ended, never on transient idle/buffering
                        save(); if (!p.playWhenReady || p.playbackState == Player.STATE_ENDED) Announcer.hush()
                    } else count(p)
                    PlayerWidget.update(this@MusicService)
                }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    if (p === activeDeck) android.util.Log.w("OpenWaves", "player error: ${error.errorCodeName} ${error.message}", error)
                }
                // shuffle or repeat changed in the app: enforce the DJ rule (mutually exclusive)
                // and update the buttons on the phone's player too
                override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                    if (p === activeDeck) {
                        if (shuffleModeEnabled) {
                            ShuffleBag.applyForCurrentQueue(this@MusicService, p)
                            // r6.4 DJ rule: shuffle ON turns repeat OFF (guarded so this never fires twice)
                            if (p.repeatMode != Player.REPEAT_MODE_OFF) p.repeatMode = Player.REPEAT_MODE_OFF
                        }
                        session?.setMediaButtonPreferences(SessionButtons.buttons(p))
                    }
                }
                override fun onRepeatModeChanged(repeatMode: Int) {
                    if (p === activeDeck) {
                        // r6.4 DJ rule: repeat ON turns shuffle OFF (guarded so this never fires twice)
                        if (repeatMode != Player.REPEAT_MODE_OFF && p.shuffleModeEnabled) p.shuffleModeEnabled = false
                        session?.setMediaButtonPreferences(SessionButtons.buttons(p))
                    }
                }
            })
        }
        attachListener(deckA)
        attachListener(deckB)
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MusicActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // test 266: real covers and shuffle/repeat buttons for the phone's own pop-up player (see SessionLook.kt)
        // test 311: a library session, so Android Auto and the car can browse your music
        val s = MediaLibraryService.MediaLibrarySession.Builder(this, deckA, CarLibrary.callback(this)).setSessionActivity(open)
            .setBitmapLoader(androidx.media3.session.CacheBitmapLoader(CoverBitmapLoader(this)))
            .setMediaButtonPreferences(SessionButtons.buttons(deckA))
            .build()
        session = s
        PlayerWidget.player = deckA; PlayerWidget.update(this)
        Stems.load(this)
        Leveler.load(this)
        leveler = LevelApplier(this, deckA).also { deckA.addListener(it.listener) }
        Tuning.load(this)
        // test 462: tuning and speed changes reach the standby deck too while a crossfade is running
        scope.launch { Tuning.hz.collect { activeDeck?.let { Tuning.apply(it) }; if (blender?.isBlending() == true) standbyDeck?.let { Tuning.apply(it) } } }
        Playback.load(this)
        scope.launch { Playback.speed.collect { activeDeck?.let { Tuning.apply(it) }; if (blender?.isBlending() == true) standbyDeck?.let { Tuning.apply(it) } } }
        scope.launch { Library.load(this@MusicService); handler.post { runCatching { Stems.songChanged(this@MusicService) } }; kotlinx.coroutines.flow.combine(Leveler.mode, Leveler.level, Leveler.custom) { a, b, c -> Triple(a, b, c) }.collect { leveler?.apply() } }
        restore(deckA)
        MusicSettings.load(this)
        floating = FloatingPlayer(this) { activeDeck ?: deckA }.also { it.start() }
        // test 356 (Jarrod): true dual-deck A/B crossfade — standby becomes active directly with zero mid-song seek or glitch
        blender = Crossfader(
            activeProvider = { activeDeck ?: deckA },
            standbyProvider = { standbyDeck ?: deckB },
            musicAttrs = musicAttrs,
            leveler = { leveler },
            onSwap = { newActive, oldActive ->
                activeDeck = newActive
                standbyDeck = oldActive
                MusicState.audioSession = newActive.audioSessionId
                // test 462: a crossfaded song still counts as played for the no-repeat ShuffleBag
                if (newActive.shuffleModeEnabled) newActive.currentMediaItem?.mediaId?.toLongOrNull()?.let { ShuffleBag.markPlayed(this@MusicService, it) }
                leveler?.swapPlayer(newActive)
                applyTracks(newActive, newActive.currentTracks)
                PlayerWidget.player = newActive
                session?.setPlayer(newActive)
                session?.setMediaButtonPreferences(SessionButtons.buttons(newActive))
                save()
                counted = -1L; count(newActive)
                Radio.topUp(this@MusicService, newActive)
                PlayerWidget.update(this@MusicService)
                handler.post { runCatching { Stems.songChanged(this@MusicService) } }
                Announcer.songStarted(this@MusicService, newActive.currentMediaItem?.mediaId?.toLongOrNull())
            },
        ).also { it.start() }
        handler.postDelayed(saveTick, 60_000)
        handler.post(sleepTick)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibraryService.MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // swiped away from recents while paused: stop completely; while playing: keep playing like Apple Music
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) { save(); stopSelf() }
    }

    private val startedAt = System.currentTimeMillis()
    // test 311: the equaliser follows you from speaker to headphones to the car
    private val devices = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) {
            Eq.deviceChanged(this@MusicService)
            // test 311: headphones, earbuds or the car just connected (the first call is only the list of what's already there)
            if (System.currentTimeMillis() - startedAt < 3000 || !Playback.autoPlay(this@MusicService)) return
            val heard = added.orEmpty().any { it.type in listOf(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_USB_HEADSET) || (android.os.Build.VERSION.SDK_INT >= 31 && it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET) }
            val p = session?.player ?: return
            if (heard && !p.isPlaying && p.mediaItemCount > 0) handler.postDelayed({
                // test 462: re-read the live player: the deck may have swapped or the service may be destroyed by now
                if (destroyed) return@postDelayed
                val cur = session?.player ?: return@postDelayed
                if (!cur.isPlaying) { cur.prepare(); cur.play() }
            }, 1500)
        }
        override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) { Eq.deviceChanged(this@MusicService) }
    }

    override fun onDestroy() {
        destroyed = true
        runCatching { (getSystemService(AUDIO_SERVICE) as android.media.AudioManager).unregisterAudioDeviceCallback(devices) }
        // test 462: hush the DJ before the decks are torn down underneath it
        runCatching { Announcer.hush() }
        save()
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        floating?.stop(); floating = null
        blender?.release(); blender = null
        leveler?.release(); leveler = null
        PlayerWidget.player = null; PlayerWidget.update(this)
        session?.release()
        session = null
        activeDeck?.release(); activeDeck = null
        standbyDeck?.release(); standbyDeck = null
        super.onDestroy()
    }

    private fun prefs() = getSharedPreferences("music", Context.MODE_PRIVATE)

    private fun save() {
        val p = session?.player ?: return
        val mid = p.currentMediaItem?.mediaId ?: ""
        if (mid.startsWith("pod:")) {
            PodcastStore.savePos(this, mid.removePrefix("pod:"), p.currentPosition, p.duration)
            return
        }
        if (mid.startsWith("book:")) {
            val rest = mid.removePrefix("book:")
            val sep = rest.lastIndexOf(':')
            if (sep > 0) {
                val bookId = rest.substring(0, sep)
                val chIdx = rest.substring(sep + 1).toIntOrNull() ?: 0
                AudiobookStore.savePos(this, bookId, chIdx, p.currentPosition, p.duration)
            }
            return
        }
        mid.toLongOrNull()?.let { if (p.duration > 0) Playback.saveSpot(this, it, p.currentPosition, p.duration) }
        if (p.mediaItemCount == 0) return
        val ids = (0 until p.mediaItemCount).joinToString(",") { p.getMediaItemAt(it).mediaId }
        prefs().edit()
            .putString("queue", ids)
            .putInt("index", p.currentMediaItemIndex)
            .putLong("pos", p.currentPosition)
            .putBoolean("shuffle", p.shuffleModeEnabled)
            .putInt("repeat", p.repeatMode)
            .apply()
    }

    /** Puts back the last queue and spot in the song (paused), so Play carries on where you were. */
    private fun restore(player: ExoPlayer) {
        val p = prefs()
        val ids = p.getString("queue", null)?.split(',')?.mapNotNull { it.toLongOrNull() } ?: return
        if (ids.isEmpty()) return
        scope.launch {
            val lib = Library.load(this@MusicService)
            if (player.mediaItemCount > 0) return@launch // something else started playing meanwhile
            val items = ids.mapNotNull { lib.byId[it]?.toMediaItem() }
            if (items.isEmpty()) return@launch
            val index = p.getInt("index", 0).coerceIn(0, items.size - 1)
            // test 462: a negative/corrupted saved position must never crash setMediaItems
            player.setMediaItems(items, index, p.getLong("pos", 0).coerceAtLeast(0L))
            // r6.4 DJ rule: shuffle and repeat are mutually exclusive; if both were saved ON, shuffle wins
            val modes = reconcileSavedModes(p.getBoolean("shuffle", false), p.getInt("repeat", Player.REPEAT_MODE_OFF))
            player.repeatMode = modes.repeat
            player.shuffleModeEnabled = modes.shuffle
            player.prepare()
        }
    }
}
