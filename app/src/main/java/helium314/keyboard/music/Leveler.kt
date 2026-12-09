// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import android.content.Context
import android.media.audiofx.LoudnessEnhancer
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.pow

/**
 * Open Keyboard Music (test 236, Jarrod): "Even out volume", like Apple's Sound Check.
 * Every song is brought to the same loudness (about -14 LUFS, what Spotify and YouTube use).
 * Loud songs are turned down with the player's volume; quiet songs are turned up (at most +6 dB) with Android's
 * loudness enhancer, which has a built-in limiter so nothing distorts.
 * Loudness comes from ReplayGain tags when the file has them, otherwise Music measures the song itself (once).
 */
object Leveler {
    const val OFF = 0
    const val SONG = 1
    const val ALBUM = 2
    /** Loudness levels you can pick (Jarrod: "if it's too quiet overall you can bump it up a notch") */
    // test 315 (Jarrod): five levels, the standard one in the middle, each with its normalisation level shown
    val levels = listOf("Quietest" to -20f, "Quiet" to -18f, "Normal" to -16f, "Loud" to -14f, "Louder" to -11f)
    val levelNotes = listOf("Very gentle", "Soft", "Standard · Apple Music", "Spotify · YouTube", "Extra punch")
    /** test 316 (Jarrod): a 6th "Custom" box with a slider, from −24 (very quiet) to −8 LUFS (as loud as it can go cleanly) */
    const val CUSTOM = 5
    const val CUSTOM_MIN = -24f
    const val CUSTOM_MAX = -8f
    val custom = MutableStateFlow(-16f)
    fun target(): Float = if (level.value == CUSTOM) custom.value else levels[level.value.coerceIn(0, levels.size - 1)].second
    fun setCustom(ctx: Context, v: Float) {
        custom.value = (Math.round(v * 2) / 2f).coerceIn(CUSTOM_MIN, CUSTOM_MAX)
        level.value = CUSTOM
        prefs(ctx).edit().putFloat("level_custom", custom.value).putInt("level_target2", CUSTOM).apply()
    }
    private const val REPLAYGAIN_REF = -18f // ReplayGain 2 reference loudness

    val mode = MutableStateFlow(SONG)
    val level = MutableStateFlow(1)
    /** what the player is doing right now, for the settings screen: song loudness, change in dB */
    val now = MutableStateFlow<Pair<Float, Float>?>(null)
    /** "Measure all my music": done / total, null when not running */
    val scan = MutableStateFlow<Pair<Int, Int>?>(null)
    private var scanJob: Job? = null
    /** test 462: songs whose loudness analysis is already running, mapped to the callbacks waiting on them, so rapid skipping never spawns duplicate parallel decoders and never drops a caller's callback. */
    private val inFlight = HashMap<Long, MutableList<() -> Unit>>()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("music", Context.MODE_PRIVATE)
    fun load(ctx: Context) { mode.value = prefs(ctx).getInt("level_mode", SONG); level.value = prefs(ctx).run {
        if (contains("level_target2")) getInt("level_target2", 2)
        // the old four (Quiet -18, Normal -14, Loud -11, Louder -8) moved to the nearest new one
        else when (getInt("level_target", 1)) { 0 -> 1; 1 -> 3; else -> 4 }
    }.coerceIn(0, CUSTOM); custom.value = prefs(ctx).getFloat("level_custom", -16f).coerceIn(CUSTOM_MIN, CUSTOM_MAX) }
    fun setMode(ctx: Context, m: Int) { mode.value = m; prefs(ctx).edit().putInt("level_mode", m).apply() }
    fun setLevel(ctx: Context, l: Int) { level.value = l; prefs(ctx).edit().putInt("level_target2", l).apply() }

    /** Tags from the file: track and album ReplayGain in dB, if present. */
    data class Tags(val track: Float?, val album: Float?)

    fun tags(list: List<Metadata>): Tags {
        var t: Float? = null; var a: Float? = null
        // test 462: strip "dB"/"DB"/"Db" case-insensitively and reject NaN/Infinity tags
        fun db(v: String) = v.trim().replace(Regex("(?i)db$"), "").trim().replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() }
        for (md in list) for (i in 0 until md.length()) {
            val e = md[i]
            val (k, v) = when (e) {
                is VorbisComment -> e.key to e.value
                is TextInformationFrame -> (e.description ?: e.id) to (e.values.firstOrNull() ?: "")
                else -> continue
            }
            when (k.uppercase()) {
                "REPLAYGAIN_TRACK_GAIN" -> t = db(v) ?: t
                "REPLAYGAIN_ALBUM_GAIN" -> a = db(v) ?: a
                // Opus: R128 gains are in 1/256 dB, relative to -23 LUFS
                "R128_TRACK_GAIN" -> v.trim().toIntOrNull()?.let { t = it / 256f + 5f }
                "R128_ALBUM_GAIN" -> v.trim().toIntOrNull()?.let { a = it / 256f + 5f }
            }
        }
        return Tags(t, a)
    }

    /** The song's loudness in LUFS, if known (tags first, then our own measurement). */
    fun loudness(ctx: Context, song: Song?, tags: Tags?, album: Boolean): Float? {
        if (album) tags?.album?.let { return REPLAYGAIN_REF - it }
        tags?.track?.let { return REPLAYGAIN_REF - it }
        if (song == null) return null
        if (album) {
            // average of the album's songs we've measured
            val lib = Library.cached
            val same = lib?.songs?.filter { it.albumId == song.albumId }.orEmpty()
            val measured = same.mapNotNull { BeatMap.cached(ctx, it.id)?.lufs?.takeIf { l -> !l.isNaN() } }
            if (measured.size >= (same.size + 1) / 2 && measured.isNotEmpty()) return measured.average().toFloat()
        }
        return BeatMap.cached(ctx, song.id)?.lufs?.takeIf { !it.isNaN() }
    }

    /** Turn down as much as needed; turn up at most 6 dB (9 dB for the louder levels), the limiter keeps it clean. */
    fun gainFor(lufs: Float?): Float {
        // test 462: a missing or corrupt measurement must never poison the volume math
        if (lufs == null || !lufs.isFinite()) return 0f
        val target = target()
        // louder targets need more room to turn quiet songs up; the limiter keeps it clean
        return (target - lufs).coerceIn(-20f, if (target >= -10f) 12f else if (target >= -14f) 9f else 6f)
    }

    /** Works out the song's loudness if we don't know it yet (a second or two), in the background. */
    fun measure(ctx: Context, song: Song, then: () -> Unit) {
        // test 462: one analysis per song at a time - rapid skips queue their callbacks onto the running analysis
        val launching = synchronized(inFlight) {
            val queued = inFlight[song.id]
            if (queued != null) {
                queued.add(then)
                false
            } else {
                inFlight[song.id] = mutableListOf(then)
                true
            }
        }
        if (!launching) return
        scope.launch {
            try {
                BeatMap.analyze(ctx, song)
            } finally {
                val callbacks = synchronized(inFlight) { inFlight.remove(song.id) }
                withContext(Dispatchers.Main) { callbacks?.forEach { cb -> runCatching { cb() } } }
            }
        }
    }

    /** Test 315: "Measure all now" is the same first listen Moods uses: in the background, keeps the phone awake, and carries on where it stopped. */
    fun measureAll(ctx: Context) {
        val lib = Library.cached
        if (lib != null && lib.songs.all { BeatMap.has(ctx, it.id) }) {
            android.widget.Toast.makeText(ctx, "All ${lib.songs.size} songs are already measured", android.widget.Toast.LENGTH_SHORT).show(); return
        }
        MoodScan.start(ctx, measureOnly = true)
    }
    /** how many songs are measured: done to total */
    suspend fun measured(ctx: Context): Pair<Int, Int> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val lib = Library.load(ctx); lib.songs.count { BeatMap.has(ctx, it.id) } to lib.songs.size
    }
    fun stopMeasuring(ctx: Context) { MoodScan.pause(ctx) }
}

/**
 * Tuning (test 237, Jarrod): music is tuned to A = 440 Hz; some people prefer 432 Hz (or 444 Hz).
 * Shifts the pitch only; the speed stays the same.
 */
object Tuning {
    val choices = listOf(440f, 432f, 444f)
    val hz = MutableStateFlow(440f)
    /** test 462: corrupted prefs can hold NaN/Infinity/garbage — always hand ExoPlayer a sane pitch. */
    internal fun sanitizeHz(v: Float): Float = if (v.isFinite()) v.coerceIn(400f, 480f) else 440f
    /** test 462: clamp speed to 0.25..4 (fallback 1) and pitch to sanitizedHz/440, so ExoPlayer can never throw. */
    internal fun safePlaybackParameters(speed: Float, hz: Float): androidx.media3.common.PlaybackParameters {
        val s = if (speed.isFinite()) speed.coerceIn(0.25f, 4f) else 1f
        return androidx.media3.common.PlaybackParameters(s, sanitizeHz(hz) / 440f)
    }
    fun load(ctx: Context) { hz.value = sanitizeHz(ctx.getSharedPreferences("music", Context.MODE_PRIVATE).getFloat("tuning_hz", 440f)) }
    fun set(ctx: Context, v: Float) { hz.value = sanitizeHz(v); ctx.getSharedPreferences("music", Context.MODE_PRIVATE).edit().putFloat("tuning_hz", hz.value).apply() }
    fun apply(player: Player) { player.playbackParameters = safePlaybackParameters(Playback.speed.value, hz.value) }
}

/** Applies the volume change to the player. Lives in the music service. */
class LevelApplier(private val ctx: Context, private var player: ExoPlayer) {
    private var enhancer: LoudnessEnhancer? = null
    private var session = 0
    @Volatile private var released = false // test 462: after release() nothing may touch the player or enhancer again
    var tags: Leveler.Tags? = null
    /** the volume the leveler wants for this song, before song blending (test 299) fades it */
    private var wanted = 1f
    /** test 299: song blending turns this down at the end of a song and up at the start of the next */
    var fade = 1f
        set(v) { if (released) return; field = v.coerceIn(0f, 1f); player.volume = wanted * field }

    /** test 356: switch to the newly active crossfade deck without interrupting its audio */
    fun swapPlayer(newPlayer: ExoPlayer) {
        if (released || player === newPlayer) return
        player.removeListener(listener)
        runCatching { enhancer?.release() }; enhancer = null; session = 0
        player = newPlayer
        player.addListener(listener)
        tags = null
        fade = 1f
        apply()
        prepareNext()
    }

    /** The player volume the leveler would use for [song] (for the blend's second player). */
    fun volumeFor(song: Song?): Float {
        if (Leveler.mode.value == Leveler.OFF || song == null) return 1f
        val db = Leveler.gainFor(Leveler.loudness(ctx, song, null, Leveler.mode.value == Leveler.ALBUM))
        return if (db < 0) 10f.pow(db / 20f) else 1f
    }

    fun apply() {
        if (released) return
        val mode = Leveler.mode.value
        val id = player.currentMediaItem?.mediaId?.toLongOrNull()
        val song = id?.let { Library.cached?.byId?.get(it) }
        if (mode == Leveler.OFF || id == null) { set(0f); Leveler.now.value = null; return }
        val lufs = Leveler.loudness(ctx, song, tags, mode == Leveler.ALBUM)
        if (lufs == null && song != null && tags?.track == null) {
            // not measured yet: measure now, then set the level (keep the current one meanwhile)
            Leveler.measure(ctx, song) { if (!released && player.currentMediaItem?.mediaId == id.toString()) apply() }
            return
        }
        val g = Leveler.gainFor(lufs)
        set(g)
        Leveler.now.value = (lufs ?: Float.NaN) to g
    }

    /** Measure the next song in the queue ahead of time, so it starts at the right level. */
    fun prepareNext() {
        if (released) return
        if (Leveler.mode.value == Leveler.OFF) return
        val i = player.nextMediaItemIndex
        if (i == androidx.media3.common.C.INDEX_UNSET) return
        val s = player.getMediaItemAt(i).mediaId.toLongOrNull()?.let { Library.cached?.byId?.get(it) } ?: return
        if (BeatMap.cached(ctx, s.id) == null) Leveler.measure(ctx, s) {}
    }

    private fun set(db: Float) {
        wanted = if (db < 0) 10f.pow(db / 20f) else 1f
        player.volume = wanted * fade
        val boost = if (db > 0) (db * 100).toInt() else 0
        runCatching {
            val sid = player.audioSessionId
            if (enhancer == null || sid != session) {
                enhancer?.release(); enhancer = null
                if (boost == 0) return@runCatching
                enhancer = LoudnessEnhancer(sid); session = sid
            }
            enhancer?.setTargetGain(boost)
            enhancer?.enabled = boost > 0
        }
    }

    fun release() {
        released = true
        runCatching { player.removeListener(listener) }
        runCatching { enhancer?.release() }; enhancer = null; session = 0
    }

    val listener = object : Player.Listener {
        // test 462: a late session-id callback after release() must never recreate the enhancer
        override fun onAudioSessionIdChanged(audioSessionId: Int) { if (released) return; runCatching { enhancer?.release() }; enhancer = null; apply() }
    }
}
