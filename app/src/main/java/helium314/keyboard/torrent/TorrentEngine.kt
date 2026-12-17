// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.torrent

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import org.libtorrent4j.alerts.TorrentFinishedAlert
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

data class TorrentItem(
    val hash: String,
    val name: String,
    val savePath: String,
    val progress: Float, // 0f..1f
    val downloadRateBps: Long,
    val uploadRateBps: Long,
    val totalDoneBytes: Long,
    val totalWantedBytes: Long,
    val seeds: Int,
    val peers: Int,
    val stateLabel: String,
    val isPaused: Boolean,
    val isFinished: Boolean,
    val isSequential: Boolean,
    val error: String = "",
) {
    val etaSeconds: Long
        get() {
            if (isFinished || isPaused || downloadRateBps <= 0L) return -1L
            val rem = (totalWantedBytes - totalDoneBytes).coerceAtLeast(0L)
            return rem / downloadRateBps
        }
}

data class EngineStatus(
    val running: Boolean = false,
    val guardPauseReason: String? = null,
    val totalDownloadBps: Long = 0L,
    val totalUploadBps: Long = 0L,
    val activeCount: Int = 0,
    val hasVpn: Boolean = false,
    val hasWifi: Boolean = false,
    val batteryPct: Int = 100,
    val isCharging: Boolean = false,
    val lastError: String? = null,
)

/**
 * Native BitTorrent session manager powered by libtorrent4j (MIT/BSD).
 * Runs inside the dedicated `:torrent` process so O-Board keyboard stays completely isolated.
 */
object TorrentEngine {
    private const val TAG = "TorrentEngine"
    private const val UA = "OpenTorrent/1.0 (Android; OpenKeyboard)"

    internal const val MAX_TORRENT_BYTES = 8L * 1024 * 1024
    internal const val MAX_IA_METADATA_BYTES = 16L * 1024 * 1024
    internal const val MAX_DIRECT_DOWNLOAD_BYTES = 4L * 1024 * 1024 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var appCtx: Context? = null
    private var session: SessionManager? = null
    // Store pure value Sha1Hash keys — NEVER cache Alert.handle() because libtorrent frees the alert buffer when alert() returns!
    private val trackedHashes = ConcurrentHashMap<String, Sha1Hash>()
    private val directItems = ConcurrentHashMap<String, TorrentItem>()
    private val pendingSequential = ConcurrentHashMap.newKeySet<String>()
    private val titleHints = ConcurrentHashMap<String, String>()
    private val errorsByHash = ConcurrentHashMap<String, String>()
    @Volatile
    private var started = false
    @Volatile
    private var sessionPausedByGuard = false
    @Volatile var uiInForeground: Boolean = false

    private val _torrents = MutableStateFlow<List<TorrentItem>>(emptyList())
    val torrents: StateFlow<List<TorrentItem>> = _torrents.asStateFlow()

    private val _status = MutableStateFlow(EngineStatus())
    val status: StateFlow<EngineStatus> = _status.asStateFlow()

    /** Validate a 40-char hex SHA-1 info-hash string. Returns the trimmed lowercase hex, or null if malformed. */
    internal fun parseValidSha1Hex(hex: String): String? {
        val clean = hex.trim()
        if (clean.length != 40) return null
        for (c in clean) {
            if (c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F') continue
            return null
        }
        return clean.lowercase()
    }

    /** Returns null (instead of throwing) when [hex] is not a valid 40-char hex SHA-1. */
    internal fun sha1FromHex(hex: String): Sha1Hash? {
        val clean = parseValidSha1Hex(hex) ?: return null
        val out = ByteArray(20)
        for (i in 0 until 20) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return Sha1Hash.fromBytes(out)
    }

    @Synchronized
    fun ensureStarted(ctx: Context) {
        if (started) return
        val app = ctx.applicationContext
        appCtx = app
        started = true
        val settings = TorrentPrefs.load(app)

        try {
            val sm = SessionManager()
            sm.addListener(object : AlertListener {
                override fun types(): IntArray = intArrayOf(
                    AlertType.ADD_TORRENT.swig(),
                    AlertType.METADATA_RECEIVED.swig(),
                    AlertType.TORRENT_FINISHED.swig(),
                    AlertType.TORRENT_REMOVED.swig(),
                    AlertType.TORRENT_ERROR.swig(),
                )

                override fun alert(alert: Alert<*>) {
                    when (alert.type()) {
                        AlertType.ADD_TORRENT -> {
                            val a = alert as? AddTorrentAlert ?: return
                            val th = a.handle() ?: return
                            if (!th.isValid) return
                            val hash = th.infoHash().toHex().lowercase()
                            sha1FromHex(hash)?.let { trackedHashes[hash] = it }
                            if (pendingSequential.remove(hash) || TorrentPrefs.load(app).sequentialDefault) {
                                runCatching { th.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD) }
                            }
                            if (!sessionPausedByGuard) {
                                runCatching { th.resume() }
                                runCatching { th.forceReannounce() }
                            }
                            Log.w(TAG, "ADD_TORRENT active: hash=$hash name=${th.name}")
                        }
                        AlertType.METADATA_RECEIVED -> {
                            val a = alert as? MetadataReceivedAlert ?: return
                            val th = a.handle() ?: return
                            if (th.isValid) {
                                val hash = th.infoHash().toHex().lowercase()
                                sha1FromHex(hash)?.let { trackedHashes[hash] = it }
                            }
                        }
                        AlertType.TORRENT_FINISHED -> {
                            val a = alert as? TorrentFinishedAlert ?: return
                            val th = a.handle()
                            if (th != null && th.isValid) {
                                val hash = th.infoHash().toHex().lowercase()
                                sha1FromHex(hash)?.let { trackedHashes[hash] = it }
                            }
                            scope.launch {
                                refreshSnapshot()
                                checkAutoShutdown()
                            }
                        }
                        AlertType.TORRENT_REMOVED -> {
                            val a = alert as? TorrentAlert<*> ?: return
                            val th = a.handle()
                            if (th != null) {
                                runCatching { trackedHashes.remove(th.infoHash().toHex().lowercase()) }
                            }
                        }
                        AlertType.TORRENT_ERROR -> {
                            val a = alert as? TorrentErrorAlert ?: return
                            val th = a.handle() ?: return
                            runCatching {
                                val hash = th.infoHash().toHex().lowercase()
                                errorsByHash[hash] = a.message() ?: "Torrent error"
                            }
                        }
                        else -> Unit
                    }
                }
            })

            val pack = buildSettingsPack(settings)
            sm.start(SessionParams(pack))
            session = sm
            restoreSavedTorrents(app)
            restoreDirectHistory(app)
            refreshSnapshot()
            startTicker()
            Log.i(TAG, "libtorrent4j session started")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start libtorrent4j session", t)
            _status.value = _status.value.copy(running = false, lastError = t.message ?: "Engine failed to start")
            started = false
        }
    }

    fun applySettings(ctx: Context, settings: TorrentSettings) {
        TorrentPrefs.save(ctx, settings)
        val sm = session ?: return
        runCatching {
            sm.applySettings(buildSettingsPack(settings))
        }.onFailure { Log.w(TAG, "applySettings failed: ${it.message}") }
        evaluateGuards(ctx, settings)
        refreshSnapshot()
    }

    private fun buildSettingsPack(s: TorrentSettings): SettingsPack {
        return SettingsPack().apply {
            anonymousMode(s.hideIdentity)
            setBoolean(settings_pack.bool_types.enable_dht.swigValue(), s.dhtEnabled)
            setBoolean(settings_pack.bool_types.enable_lsd.swigValue(), !s.hideIdentity)
            setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), !s.hideIdentity)
            setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), !s.hideIdentity)
            setString(
                settings_pack.string_types.dht_bootstrap_nodes.swigValue(),
                "router.bittorrent.com:6881,router.utorrent.com:6881,dht.transmissionbt.com:6881,dht.aelitis.com:6881",
            )
            downloadRateLimit(if (s.maxDownloadKbps > 0) s.maxDownloadKbps * 1024 else 0)
            uploadRateLimit(if (s.maxUploadKbps > 0) s.maxUploadKbps * 1024 else 0)
            activeDownloads(s.maxActiveDownloads)
        }
    }

    /** Add either a `magnet:` link or an `http(s)://...torrent` URL. */
    fun addLink(ctx: Context, link: String, titleHint: String = "", onResult: (Result<String>) -> Unit = {}) {
        val app = ctx.applicationContext
        ensureStarted(app)
        TorrentService.start(app)
        Log.w(TAG, "addLink: url=${sanitizeUrlForLog(link)} title=$titleHint")
        scope.launch {
            val res = runCatching {
                val trimmed = link.trim()
                val saveDir = TorrentPrefs.downloadDir(app)
                val sm = session ?: error("Torrent engine not ready")
                val settings = TorrentPrefs.load(app)
                val guardBlock = currentGuardBlockReason(app, settings)

                if (trimmed.startsWith("magnet:", ignoreCase = true)) {
                    val flags = if (settings.sequentialDefault) {
                        TorrentFlags.SEQUENTIAL_DOWNLOAD
                    } else {
                        TorrentFlags.AUTO_MANAGED
                    }
                    extractMagnetHash(trimmed)?.let { h ->
                        if (titleHint.isNotBlank()) titleHints[h] = titleHint
                        if (settings.sequentialDefault) pendingSequential.add(h)
                    }
                    sm.download(trimmed, saveDir, flags)
                    persistEntry(app, kind = "magnet", value = trimmed, title = titleHint)
                    "Added magnet download"
                } else if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                    guardBlock?.let { error(it) }
                    // For Internet Archive items, fetch metadata first and grab the clean direct EPUB/PDF/MP3/MP4
                    // (archive.org torrents often have 0 BT seeders + 50MB of extra XML/DjVu metadata).
                    val iaId = extractInternetArchiveId(trimmed)
                    if (iaId != null) {
                        val directUrl = resolveInternetArchiveBestFile(app, iaId)
                        if (directUrl != null) {
                            downloadDirectFile(app, directUrl, titleHint)
                        } else {
                            val bytes = downloadBytes(app, trimmed) ?: error("Could not download .torrent file")
                            addTorrentBytesInternal(app, bytes, titleHint)
                        }
                    } else {
                        val isTorrentUrl = trimmed.substringBefore("?").endsWith(".torrent", ignoreCase = true)
                        if (isTorrentUrl) {
                            val bytes = downloadBytes(app, trimmed) ?: error("Could not download .torrent file")
                            addTorrentBytesInternal(app, bytes, titleHint)
                        } else {
                            downloadDirectFile(app, trimmed, titleHint)
                        }
                    }
                } else {
                    error("Unsupported link — paste a magnet: link or .torrent URL")
                }
            }.onFailure { Log.w(TAG, "addLink failed (${sanitizeUrlForLog(link)}): ${it.message}", it) }
            refreshSnapshot()
            onResult(res)
        }
    }

    /** Add a local `.torrent` file (from file picker or intent). */
    fun addTorrentBytes(ctx: Context, bytes: ByteArray, titleHint: String = "", onResult: (Result<String>) -> Unit = {}) {
        val app = ctx.applicationContext
        ensureStarted(app)
        TorrentService.start(app)
        scope.launch {
            val res = runCatching { addTorrentBytesInternal(app, bytes, titleHint) }
            refreshSnapshot()
            onResult(res)
        }
    }

    private fun addTorrentBytesInternal(app: Context, bytes: ByteArray, titleHint: String): String {
        val sm = session ?: error("Torrent engine not ready")
        val saveDir = TorrentPrefs.downloadDir(app)
        val ti = TorrentInfo(bytes)
        val hash = ti.infoHash().toHex().lowercase()
        if (titleHint.isNotBlank()) titleHints[hash] = titleHint
        if (TorrentPrefs.load(app).sequentialDefault) pendingSequential.add(hash)
        val cacheDir = File(app.filesDir, "torrent_files").apply { mkdirs() }
        val cachedFile = File(cacheDir, "$hash.torrent")
        cachedFile.writeBytes(bytes)
        sha1FromHex(hash)?.let { trackedHashes[hash] = it }
        sm.download(ti, saveDir)
        persistEntry(app, kind = "file", value = cachedFile.absolutePath, title = ti.name().ifBlank { titleHint }, hash = hash)
        return "Added ${ti.name().ifBlank { titleHint.ifBlank { "torrent" } }}"
    }

    private fun findHandle(hash: String): TorrentHandle? {
        val sha1 = trackedHashes[hash.lowercase()] ?: return null
        return runCatching { session?.find(sha1)?.takeIf { it.isValid } }.getOrNull()
    }

    fun togglePause(hash: String) {
        val th = findHandle(hash) ?: return
        runCatching {
            val paused = th.status().flags().and_(TorrentFlags.PAUSED).non_zero()
            if (paused) {
                th.unsetFlags(TorrentFlags.AUTO_MANAGED)
                th.resume()
            } else {
                th.unsetFlags(TorrentFlags.AUTO_MANAGED)
                th.pause()
            }
        }
        refreshSnapshot()
    }

    fun pauseAll() {
        trackedHashes.keys.forEach { hash ->
            findHandle(hash)?.let { th ->
                runCatching {
                    th.unsetFlags(TorrentFlags.AUTO_MANAGED)
                    th.pause()
                }
            }
        }
        refreshSnapshot()
    }

    fun resumeAll() {
        trackedHashes.keys.forEach { hash ->
            findHandle(hash)?.let { th ->
                runCatching { th.resume() }
            }
        }
        refreshSnapshot()
    }

    fun toggleSequential(hash: String) {
        val th = findHandle(hash) ?: return
        runCatching {
            val isSeq = th.status().flags().and_(TorrentFlags.SEQUENTIAL_DOWNLOAD).non_zero()
            if (isSeq) th.unsetFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
            else th.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        }
        refreshSnapshot()
    }

    fun remove(ctx: Context, hash: String, deleteFiles: Boolean) {
        val key = hash.lowercase()
        val direct = directItems.remove(key)
        if (direct != null) {
            persistDirectHistory(ctx.applicationContext)
            if (deleteFiles) {
                scope.launch { runCatching { File(direct.savePath, direct.name).deleteRecursively() } }
            } else {
                markDismissedFile(ctx.applicationContext, direct.name)
            }
            refreshSnapshot()
            return
        }
        val th = findHandle(key)
        trackedHashes.remove(key)
        val name: String? = runCatching { th?.name }.getOrNull()
        val savePath: String? = runCatching { th?.savePath() }.getOrNull()
        if (th != null && th.isValid) {
            runCatching { session?.remove(th) }
        }
        errorsByHash.remove(key)
        titleHints.remove(key)
        removePersistedEntry(ctx.applicationContext, key)
        if (deleteFiles && !savePath.isNullOrBlank() && !name.isNullOrBlank()) {
            scope.launch {
                runCatching { File(savePath, name).deleteRecursively() }
            }
        }
        refreshSnapshot()
    }

    fun shutdown() {
        val sm = session
        session = null
        started = false
        sessionPausedByGuard = false
        trackedHashes.clear()
        directItems.clear()
        errorsByHash.clear()
        titleHints.clear()
        pendingSequential.clear()
        runCatching { sm?.stop() }
        _status.value = _status.value.copy(
            running = false,
            totalDownloadBps = 0L,
            totalUploadBps = 0L,
            activeCount = 0,
            guardPauseReason = null,
        )
    }

    private fun startTicker() {
        scope.launch {
            while (isActive && started) {
                val app = appCtx
                if (app != null) {
                    val settings = TorrentPrefs.load(app)
                    evaluateGuards(app, settings)
                }
                refreshSnapshot()
                delay(1000L)
            }
        }
    }

    internal fun computeGuardBlockReason(
        settings: TorrentSettings,
        hasVpn: Boolean,
        hasWifi: Boolean,
        batteryPct: Int,
        isCharging: Boolean,
    ): String? = when {
        settings.vpnOnly && !hasVpn -> "Paused \u2014 VPN Only (connect VPN to resume)"
        settings.wifiOnly && !hasWifi -> "Paused \u2014 Wi-Fi Only (connect Wi-Fi to resume)"
        settings.powerSaver && batteryPct <= 15 && !isCharging -> "Paused \u2014 Power Saver ($batteryPct% battery)"
        else -> null
    }

    internal fun currentGuardBlockReason(ctx: Context, settings: TorrentSettings = TorrentPrefs.load(ctx)): String? {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val hasVpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val batIntent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) ?: 100
        val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        val pct = (level * 100 / scale).coerceIn(0, 100)
        val batStatus = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = batStatus == BatteryManager.BATTERY_STATUS_CHARGING ||
            batStatus == BatteryManager.BATTERY_STATUS_FULL
        return computeGuardBlockReason(settings, hasVpn, hasWifi, pct, charging)
    }

    private fun evaluateGuards(ctx: Context, settings: TorrentSettings) {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val hasVpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

        val batIntent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) ?: 100
        val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        val pct = (level * 100 / scale).coerceIn(0, 100)
        val batStatus = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = batStatus == BatteryManager.BATTERY_STATUS_CHARGING || batStatus == BatteryManager.BATTERY_STATUS_FULL

        val reason = computeGuardBlockReason(settings, hasVpn, hasWifi, pct, charging)

        val sm = session
        if (sm != null) {
            if (reason != null && !sessionPausedByGuard) {
                runCatching { sm.pause() }
                sessionPausedByGuard = true
            } else if (reason == null && sessionPausedByGuard) {
                runCatching { sm.resume() }
                sessionPausedByGuard = false
            }
        }

        _status.value = _status.value.copy(
            running = started && sm != null,
            guardPauseReason = reason,
            hasVpn = hasVpn,
            hasWifi = hasWifi,
            batteryPct = pct,
            isCharging = charging,
        )
    }

    internal fun refreshSnapshot() {
        val sm = session
        val list = ArrayList<TorrentItem>(trackedHashes.size + directItems.size)
        var totalDl = 0L
        var totalUl = 0L
        var active = 0

        if (sm != null) {
            for ((hash, sha1) in trackedHashes) {
                val th = runCatching { sm.find(sha1) }.getOrNull()
                if (th == null || !th.isValid) continue
                runCatching {
                    val st: TorrentStatus = th.status()
                    val dl = st.downloadPayloadRate().toLong().coerceAtLeast(0L)
                    val ul = st.uploadPayloadRate().toLong().coerceAtLeast(0L)
                    val paused = st.flags().and_(TorrentFlags.PAUSED).non_zero() || sessionPausedByGuard
                    val seq = st.flags().and_(TorrentFlags.SEQUENTIAL_DOWNLOAD).non_zero()
                    val finished = st.isFinished || st.isSeeding || st.progress() >= 0.9999f
                    val name = th.name?.takeIf { it.isNotBlank() } ?: titleHints[hash] ?: "Fetching metadata…"
                    if (!paused && !finished) active++
                    totalDl += dl
                    totalUl += ul

                    val label = when {
                        sessionPausedByGuard -> "Paused"
                        paused -> "Paused"
                        finished -> if (ul > 0) "Seeding" else "Completed"
                        st.state() == TorrentStatus.State.DOWNLOADING_METADATA -> "Fetching metadata"
                        st.state() == TorrentStatus.State.CHECKING_FILES -> "Checking files"
                        else -> "Downloading"
                    }

                    list += TorrentItem(
                        hash = hash,
                        name = name,
                        savePath = th.savePath(),
                        progress = st.progress().coerceIn(0f, 1f),
                        downloadRateBps = dl,
                        uploadRateBps = ul,
                        totalDoneBytes = st.totalDone(),
                        totalWantedBytes = st.totalWanted(),
                        seeds = st.numSeeds(),
                        peers = st.numPeers(),
                        stateLabel = label,
                        isPaused = paused,
                        isFinished = finished,
                        isSequential = seq,
                        error = errorsByHash[hash].orEmpty(),
                    )
                }
            }
        }
        for (d in directItems.values) {
            list += d
            if (!d.isFinished && !d.isPaused) active++
            totalDl += d.downloadRateBps
        }
        list.sortWith(compareBy<TorrentItem> { it.isFinished }.thenBy { it.name.lowercase() })
        _torrents.value = list
        _status.value = _status.value.copy(
            totalDownloadBps = totalDl,
            totalUploadBps = totalUl,
            activeCount = active,
        )
    }

    private fun checkAutoShutdown() {
        val app = appCtx ?: return
        val settings = TorrentPrefs.load(app)
        if (!settings.autoShutdown || uiInForeground) return
        val allDone = _torrents.value.isNotEmpty() && _torrents.value.all { it.isFinished || it.isPaused }
        if (allDone) {
            Log.i(TAG, "Auto Shutdown triggered — all downloads complete in background")
            TorrentService.stop(app)
            shutdown()
        }
    }

    // ---- Persistence so active torrents & completed direct downloads survive restarts (test 446, Jarrod) ----
    private fun storeFile(ctx: Context) = File(ctx.filesDir, "open_torrent_queue.json")
    private fun directHistoryFile(ctx: Context) = File(ctx.filesDir, "open_torrent_direct_history.json")
    private fun dismissedFilesFile(ctx: Context) = File(ctx.filesDir, "open_torrent_dismissed.json")

    internal fun loadDismissedFiles(ctx: Context): MutableSet<String> {
        val out = HashSet<String>()
        runCatching {
            val f = dismissedFilesFile(ctx)
            if (f.exists()) {
                val arr = JSONArray(f.readText())
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { out.add(it.lowercase()) }
                }
            }
        }
        return out
    }

    internal fun markDismissedFile(ctx: Context, name: String) {
        if (name.isBlank()) return
        runCatching {
            val set = loadDismissedFiles(ctx)
            set.add(name.lowercase())
            val arr = JSONArray()
            set.forEach { arr.put(it) }
            atomicWriteText(dismissedFilesFile(ctx), arr.toString())
        }
    }

    internal fun unmarkDismissedFile(ctx: Context, name: String) {
        if (name.isBlank()) return
        runCatching {
            val set = loadDismissedFiles(ctx)
            if (set.remove(name.lowercase())) {
                val arr = JSONArray()
                set.forEach { arr.put(it) }
                atomicWriteText(dismissedFilesFile(ctx), arr.toString())
            }
        }
    }

    @Synchronized
    internal fun persistDirectHistory(ctx: Context) {
        runCatching {
            val arr = JSONArray()
            for (item in directItems.values) {
                if (!item.isFinished) continue
                arr.put(JSONObject().apply {
                    put("hash", item.hash)
                    put("name", item.name)
                    put("savePath", item.savePath)
                    put("size", item.totalDoneBytes)
                })
            }
            atomicWriteText(directHistoryFile(ctx), arr.toString())
        }
    }

    internal fun restoreDirectHistory(ctx: Context) {
        val knownNames = HashSet<String>()
        // 1. Restore saved direct downloads whose files still exist on disk
        runCatching {
            val f = directHistoryFile(ctx)
            if (f.exists()) {
                val arr = JSONArray(f.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val hash = o.optString("hash").lowercase()
                    val name = o.optString("name")
                    val savePath = o.optString("savePath")
                    if (hash.isEmpty() || name.isEmpty() || savePath.isEmpty()) continue
                    val target = File(savePath, name)
                    if (!target.exists()) continue
                    val size = if (target.isFile) target.length() else o.optLong("size", 0L)
                    directItems[hash] = TorrentItem(
                        hash = hash,
                        name = name,
                        savePath = savePath,
                        progress = 1f,
                        downloadRateBps = 0L,
                        uploadRateBps = 0L,
                        totalDoneBytes = size,
                        totalWantedBytes = size,
                        seeds = 1,
                        peers = 1,
                        stateLabel = "Completed",
                        isPaused = false,
                        isFinished = true,
                        isSequential = false,
                    )
                    knownNames.add(name.lowercase())
                }
            }
        }
        // 2. Also surface any previously downloaded files sitting in Downloads/OpenTorrent/ unless user removed them
        runCatching {
            val saveDir = TorrentPrefs.downloadDir(ctx)
            val dismissed = loadDismissedFiles(ctx)
            val torrentNames = HashSet<String>()
            val sm = session
            if (sm != null) {
                for (sha1 in trackedHashes.values) {
                    runCatching { sm.find(sha1)?.name?.lowercase() }?.getOrNull()?.let { torrentNames.add(it) }
                }
            }
            saveDir.listFiles()?.forEach { file ->
                val lname = file.name.lowercase()
                if (file.name.startsWith(".")) return@forEach
                if (lname in knownNames || lname in dismissed || lname in torrentNames) return@forEach
                val size = if (file.isFile) file.length() else file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                if (size <= 0L) return@forEach
                val hash = "disk_${file.absolutePath.hashCode().toUInt().toString(16)}"
                directItems[hash] = TorrentItem(
                    hash = hash,
                    name = file.name,
                    savePath = saveDir.absolutePath,
                    progress = 1f,
                    downloadRateBps = 0L,
                    uploadRateBps = 0L,
                    totalDoneBytes = size,
                    totalWantedBytes = size,
                    seeds = 1,
                    peers = 1,
                    stateLabel = "Completed",
                    isPaused = false,
                    isFinished = true,
                    isSequential = false,
                )
                knownNames.add(lname)
            }
            if (directItems.isNotEmpty()) persistDirectHistory(ctx)
        }
    }

    internal fun persistEntry(ctx: Context, kind: String, value: String, title: String, hash: String = "") {
        runCatching {
            val f = storeFile(ctx)
            val arr = if (f.exists()) JSONArray(f.readText()) else JSONArray()
            val normHash = hash.lowercase().ifBlank { extractMagnetHash(value).orEmpty() }
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("value") == value || (normHash.isNotEmpty() && o.optString("hash") == normHash)) {
                    return
                }
            }
            arr.put(JSONObject().apply {
                put("kind", kind)
                put("value", value)
                put("title", title)
                put("hash", normHash)
            })
            atomicWriteText(f, arr.toString())
        }
    }

    internal fun removePersistedEntry(ctx: Context, hash: String) {
        runCatching {
            val f = storeFile(ctx)
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            val out = JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val h = o.optString("hash").lowercase()
                val v = o.optString("value").lowercase()
                if (h == hash || (hash.isNotEmpty() && hash in v)) continue
                out.put(o)
            }
            atomicWriteText(f, out.toString())
            File(File(ctx.filesDir, "torrent_files"), "$hash.torrent").delete()
        }
    }

    private fun restoreSavedTorrents(ctx: Context) {
        val f = storeFile(ctx)
        if (!f.exists()) return
        val sm = session ?: return
        val saveDir = TorrentPrefs.downloadDir(ctx)
        val settings = TorrentPrefs.load(ctx)
        runCatching {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val kind = o.optString("kind")
                val value = o.optString("value")
                val title = o.optString("title")
                val hash = o.optString("hash").lowercase()
                if (hash.isNotEmpty() && title.isNotBlank()) titleHints[hash] = title
                if (settings.sequentialDefault && hash.isNotEmpty()) pendingSequential.add(hash)
                when (kind) {
                    "magnet" -> if (value.startsWith("magnet:", true)) {
                        val flags = if (settings.sequentialDefault) TorrentFlags.SEQUENTIAL_DOWNLOAD else TorrentFlags.AUTO_MANAGED
                        runCatching { sm.download(value, saveDir, flags) }
                    }
                    "file" -> {
                        val tf = File(value)
                        if (tf.exists()) {
                            runCatching { sm.download(TorrentInfo(tf), saveDir) }
                        }
                    }
                }
            }
        }
    }

    internal fun extractMagnetHash(uri: String): String? {
        val m = Regex("xt=urn:btih:([A-Fa-f0-9]{40})", RegexOption.IGNORE_CASE).find(uri)
        return m?.groupValues?.getOrNull(1)?.lowercase()
    }

    internal fun extractInternetArchiveId(url: String): String? {
        val m = Regex("https?://archive\\.org/download/([^/]+)/[^/]+_archive\\.torrent", RegexOption.IGNORE_CASE).find(url)
        return m?.groupValues?.getOrNull(1)
    }

    /**
     * Writes [content] to [target] atomically: temp sibling file -> flush -> fsync -> rename,
     * with a delete-and-rename fallback, so a crash mid-write can never leave half-written JSON.
     */
    internal fun atomicWriteText(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) target.delete()
                check(tmp.renameTo(target)) { "Atomic rename failed for ${target.absolutePath}" }
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    /** Reads [inp] in bounded 8 KiB chunks and fails instead of buffering an unbounded stream. */
    internal fun readBoundedBytes(inp: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = inp.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) throw IllegalStateException("Stream exceeds limit of $maxBytes bytes")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Drops query and fragment so API keys and tokens never reach logcat. */
    internal fun sanitizeUrlForLog(url: String): String = url.substringBefore('?').substringBefore('#')

    /** Strips path separators and unsafe characters from a download title so it cannot escape the save directory. */
    internal fun sanitizeDownloadFileName(titleHint: String, ext: String): String {
        val base = titleHint
            .replace(Regex("[^A-Za-z0-9 ._-]"), "")
            .replace("..", "")
            .trim()
            .trimStart('.')
            .take(64)
            .trim()
            .ifBlank { "book" }
        return if (base.endsWith(".$ext", true)) base else "$base.$ext"
    }

    /** Stable SHA-256-derived key for direct downloads; avoids 32-bit hashCode collisions. */
    internal fun directItemHash(urlStr: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(urlStr.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "direct_${hex.substring(0, 16)}"
    }

    /**
     * Queries archive.org/metadata/<id> to pick the cleanest direct file (EPUB -> PDF -> M4B -> MP3 -> MP4 -> TXT)
     * so books/audiobooks download in seconds over HTTPS instead of stalling on 0-seeder archive.org trackers.
     */
    private fun resolveInternetArchiveBestFile(app: Context, id: String): String? {
        currentGuardBlockReason(app)?.let { error(it) }
        return runCatching {
            val conn = (URL("https://archive.org/metadata/$id").openConnection() as HttpURLConnection).apply {
                connectTimeout = 9000
                readTimeout = 12000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return@runCatching null
            }
            val body = String(conn.inputStream.use { readBoundedBytes(it, MAX_IA_METADATA_BYTES) }, Charsets.UTF_8)
            conn.disconnect()
            val files = JSONObject(body).optJSONArray("files") ?: return@runCatching null
            val candidates = ArrayList<Pair<String, Int>>()
            for (i in 0 until files.length()) {
                val f = files.optJSONObject(i) ?: continue
                val name = f.optString("name").trim()
                if (name.isEmpty()) continue
                val lower = name.lowercase()
                val prio = when {
                    lower.endsWith(".epub") -> 1
                    lower.endsWith(".pdf") && !lower.endsWith("_text.pdf") -> 2
                    lower.endsWith(".pdf") -> 3
                    lower.endsWith(".m4b") -> 4
                    lower.endsWith(".mp3") -> 5
                    lower.endsWith(".mp4") -> 6
                    lower.endsWith("_djvu.txt") || lower.endsWith(".txt") -> 7
                    else -> continue
                }
                candidates += name to prio
            }
            val best = candidates.minByOrNull { it.second }?.first ?: return@runCatching null
            val encodedPath = best.split("/").joinToString("/") { seg ->
                java.net.URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
            }
            "https://archive.org/download/$id/$encodedPath"
        }.onFailure { Log.w(TAG, "resolveInternetArchiveBestFile($id) failed: ${it.message}") }.getOrNull()
    }

    private fun downloadDirectFile(app: Context, urlStr: String, titleHint: String): String {
        currentGuardBlockReason(app)?.let { error(it) }
        val saveDir = TorrentPrefs.downloadDir(app)
        val hash = directItemHash(urlStr)
        val urlPath = urlStr.substringBefore("?").lowercase()
        val ext = when {
            ".epub" in urlPath -> "epub"
            ".pdf" in urlPath -> "pdf"
            ".m4b" in urlPath -> "m4b"
            ".mp3" in urlPath -> "mp3"
            ".mp4" in urlPath -> "mp4"
            ".txt" in urlPath -> "txt"
            else -> "epub"
        }
        val fileName = sanitizeDownloadFileName(titleHint, ext)
        val outFile = File(saveDir, fileName)
        if (outFile.canonicalFile.parentFile != saveDir.canonicalFile) error("Unsafe file path escaped save directory")

        directItems[hash] = TorrentItem(
            hash = hash,
            name = fileName,
            savePath = saveDir.absolutePath,
            progress = 0f,
            downloadRateBps = 0L,
            uploadRateBps = 0L,
            totalDoneBytes = 0L,
            totalWantedBytes = 0L,
            seeds = 1,
            peers = 1,
            stateLabel = "Downloading",
            isPaused = false,
            isFinished = false,
            isSequential = true,
        )
        refreshSnapshot()

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
        }
        try {
            if (conn.responseCode !in 200..299) {
                directItems[hash] = directItems[hash]!!.copy(stateLabel = "Failed", error = "HTTP ${conn.responseCode}")
                refreshSnapshot()
                error("Download failed (HTTP ${conn.responseCode})")
            }
            val total = conn.contentLengthLong.coerceAtLeast(0L)
            var done = 0L
            var lastTick = System.currentTimeMillis()
            var lastBytes = 0L
            conn.inputStream.use { inp ->
                outFile.outputStream().use { out ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done > MAX_DIRECT_DOWNLOAD_BYTES) {
                            outFile.delete()
                            throw IllegalStateException("Download exceeds limit of $MAX_DIRECT_DOWNLOAD_BYTES bytes")
                        }
                        val now = System.currentTimeMillis()
                        val dt = now - lastTick
                        if (dt >= 400L) {
                            val bps = ((done - lastBytes) * 1000L / dt.coerceAtLeast(1L)).coerceAtLeast(0L)
                            lastTick = now
                            lastBytes = done
                            val prog = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 0.99f) else 0.5f
                            directItems[hash] = directItems[hash]!!.copy(
                                progress = prog,
                                downloadRateBps = bps,
                                totalDoneBytes = done,
                                totalWantedBytes = if (total > 0L) total else done,
                            )
                            refreshSnapshot()
                        }
                    }
                }
            }
            directItems[hash] = directItems[hash]!!.copy(
                progress = 1f,
                downloadRateBps = 0L,
                totalDoneBytes = done,
                totalWantedBytes = done,
                stateLabel = "Completed",
                isFinished = true,
            )
            unmarkDismissedFile(app, fileName)
            persistDirectHistory(app)
            refreshSnapshot()
            return "Downloaded $fileName"
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadBytes(app: Context, urlStr: String, maxBytes: Long = MAX_TORRENT_BYTES): ByteArray? {
        currentGuardBlockReason(app)?.let { error(it) }
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 20000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return null
            }
            conn.inputStream.use { readBoundedBytes(it, maxBytes) }.also { conn.disconnect() }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed downloading .torrent (${sanitizeUrlForLog(urlStr)}): ${t.message}")
            null
        }
    }

    fun formatSpeed(bps: Long, mbps: Boolean): String {
        return if (mbps) {
            val bits = bps * 8.0
            when {
                bits >= 1_000_000.0 -> String.format("%.1f Mbps", bits / 1_000_000.0)
                bits >= 1_000.0 -> String.format("%.0f Kbps", bits / 1_000.0)
                else -> "0 Kbps"
            }
        } else {
            val b = bps.toDouble()
            when {
                b >= 1_048_576.0 -> String.format("%.2f MB/s", b / 1_048_576.0)
                b >= 1024.0 -> String.format("%.0f KB/s", b / 1024.0)
                else -> "0 KB/s"
            }
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "—"
        val b = bytes.toDouble()
        return when {
            b >= 1_073_741_824.0 -> String.format("%.2f GB", b / 1_073_741_824.0)
            b >= 1_048_576.0 -> String.format("%.1f MB", b / 1_048_576.0)
            b >= 1024.0 -> String.format("%.0f KB", b / 1024.0)
            else -> "$bytes B"
        }
    }

    fun formatEta(sec: Long): String {
        if (sec < 0L) return ""
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return when {
            h > 0 -> "${h}h ${m}m"
            m > 0 -> "${m}m ${s}s"
            else -> "${s}s"
        }
    }
}
