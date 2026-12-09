// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import java.util.Random

/**
 * Test 389 (Jarrod): No-repeat shuffle bag for playlists/albums/mixes with <= 300 songs.
 * Every song in the list plays once in shuffled order before any song can repeat, persisted across
 * sessions per song-set key. Lists with > 300 songs use standard random shuffle.
 */
@UnstableApi
object ShuffleBag {
    const val MAX_BAG_SIZE = 300
    private const val PREFS = "music_shuffle_bags"
    private const val MAX_STORED_BAGS = 60

    /** test 462: one lock guards every bag mutation so concurrent callers can't interleave half-updates. */
    private val lock = Any()

    // test 462: whatever callers hand us, always keep the application context (no leaked Activity)
    @Volatile var appCtx: Context? = null
        set(value) { field = value?.applicationContext }

    @Volatile private var activeKey: String? = null
    @Volatile private var activeSize: Int = 0
    @Volatile private var lastPlayedId: Long = -1L
    @Volatile private var pendingOrder: IntArray? = null
    @Volatile private var pendingSize: Int = 0

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Stable key for any playlist/album/mix based on its sorted song IDs. */
    fun keyFor(ids: List<Long>): String {
        val sorted = ids.sorted()
        var h1 = 1125899906842597L
        var h2 = -3750763034362895579L
        for (id in sorted) {
            h1 = h1 * 31L + id
            h2 = (h2 xor id) * 1099511628211L
        }
        return "bag_${sorted.size}_${java.lang.Long.toHexString(h1)}_${java.lang.Long.toHexString(h2)}"
    }

    /**
     * Builds a no-repeat shuffle index order for [ids] (when 2 <= unique songs <= 300):
     * all unplayed songs first (shuffled), then already-played songs (shuffled).
     * Resets the bag automatically once every song has been played, avoiding a boundary repeat.
     * Returns null when the list has fewer than 2 unique songs or more than 300 entries (caller falls back to normal shuffle).
     */
    fun buildOrder(ctx: Context, ids: List<Long>, pinIndex: Int = -1): IntArray? = synchronized(lock) {
        // Keep only IDs that still exist in this playlist; test 462: size the bag by UNIQUE songs,
        // so playlists containing duplicate tracks still reset cleanly once every unique track has played.
        val idSet = ids.toHashSet()
        val uniqueCount = idSet.size
        if (uniqueCount < 2 || ids.size > MAX_BAG_SIZE) {
            activeKey = null
            activeSize = 0
            return@synchronized null
        }
        val key = keyFor(ids)
        val p = prefs(ctx)
        val stored = p.getString(key, null)?.split(',')?.mapNotNull { it.toLongOrNull() }?.toMutableSet() ?: HashSet()
        stored.retainAll(idSet)

        val pinnedId = if (pinIndex in ids.indices) ids[pinIndex] else -1L
        if (pinnedId != -1L) stored.add(pinnedId)

        var unplayedIdx = ids.indices.filter { it != pinIndex && ids[it] !in stored }.toMutableList()
        var playedIdx = ids.indices.filter { it != pinIndex && ids[it] in stored }.toMutableList()

        // Full cycle finished: reset the bag cleanly
        if (unplayedIdx.isEmpty()) {
            stored.clear()
            if (pinnedId != -1L) stored.add(pinnedId)
            p.edit().putString(key, if (pinnedId != -1L) pinnedId.toString() else "").apply()
            unplayedIdx = ids.indices.filter { it != pinIndex }.toMutableList()
            playedIdx = mutableListOf()
        }

        val rng = Random(System.nanoTime())
        unplayedIdx.shuffle(rng)
        playedIdx.shuffle(rng)

        // Avoid boundary repeat: don't immediately replay the song that just finished
        if (pinIndex == -1 && unplayedIdx.size > 1 && ids[unplayedIdx[0]] == lastPlayedId) {
            val swap = 1 + rng.nextInt(unplayedIdx.size - 1)
            val tmp = unplayedIdx[0]; unplayedIdx[0] = unplayedIdx[swap]; unplayedIdx[swap] = tmp
        }

        val order = IntArray(ids.size)
        var k = 0
        if (pinIndex in ids.indices) order[k++] = pinIndex
        for (i in unplayedIdx) order[k++] = i
        for (i in playedIdx) order[k++] = i

        activeKey = key
        activeSize = uniqueCount
        trimStoredBags(ctx, key)
        return@synchronized order
    }

    /** Prepares a no-repeat order to be installed the moment setMediaItems lands on ExoPlayer. Returns the first index to start on, or null for >300 songs. */
    fun prepare(ids: List<Long>, pinIndex: Int = -1): Int? = synchronized(lock) {
        val ctx = appCtx ?: return@synchronized null
        val order = buildOrder(ctx, ids, pinIndex) // same lock: reentrant, no deadlock
        pendingOrder = order
        pendingSize = order?.size ?: 0
        return@synchronized order?.firstOrNull()
    }

    /** Installs any prepared no-repeat ShuffleOrder onto [exo] (called from MusicService.onTimelineChanged). */
    fun applyPending(exo: ExoPlayer) = synchronized(lock) {
        val order = pendingOrder ?: return@synchronized
        if (exo.mediaItemCount != pendingSize) return@synchronized
        pendingOrder = null
        pendingSize = 0
        exo.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, System.nanoTime()))
    }

    /** Applies a no-repeat ShuffleOrder for whatever queue is currently loaded in [exo] (when <= 300 songs). */
    fun applyForCurrentQueue(ctx: Context, exo: ExoPlayer) {
        synchronized(lock) {
            val n = exo.mediaItemCount
            if (n < 2 || n > MAX_BAG_SIZE) { clearActive(); return@synchronized }
            val ids = List(n) { exo.getMediaItemAt(it).mediaId.toLongOrNull() ?: -(it.toLong() + 1L) }
            val cur = exo.currentMediaItemIndex.takeIf { it in 0 until n } ?: -1
            val order = buildOrder(ctx, ids, pinIndex = cur) ?: return@synchronized
            exo.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, System.nanoTime()))
        }
    }

    /** Called by MusicService when a song starts playing: marks it played in the active bag. */
    fun markPlayed(ctx: Context, songId: Long) {
        if (songId <= 0L) return
        synchronized(lock) {
            lastPlayedId = songId
            val key = activeKey ?: return@synchronized
            val size = activeSize
            if (size < 2 || size > MAX_BAG_SIZE) return@synchronized
            val p = prefs(ctx)
            val set = p.getString(key, null)?.split(',')?.mapNotNull { it.toLongOrNull() }?.toMutableSet() ?: HashSet()
            set.add(songId)
            if (set.size >= size) {
                // Every unique song in this <=300 playlist has now played — reset for the next cycle
                p.edit().putString(key, "").apply()
            } else {
                p.edit().putString(key, set.joinToString(",")).apply()
            }
        }
    }

    fun clearActive() {
        synchronized(lock) {
            activeKey = null
            activeSize = 0
            pendingOrder = null
            pendingSize = 0
        }
    }

    private fun trimStoredBags(ctx: Context, keepKey: String) {
        val p = prefs(ctx)
        val all = p.all
        if (all.size <= MAX_STORED_BAGS) return
        val ed = p.edit()
        var toRemove = all.size - MAX_STORED_BAGS
        for (k in all.keys) {
            if (toRemove <= 0) break
            if (k != keepKey) { ed.remove(k); toRemove-- }
        }
        ed.apply()
    }
}
