// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.torrent

import android.content.Context
import android.os.Build
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * User-configured Torznab (Jackett / Prowlarr) or RSS search source.
 */
data class CustomSearchSource(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val url: String,
    val apiKey: String = "",
    val enabled: Boolean = true,
)

/**
 * All settings for Open Torrent, matching the requested Power/Privacy, General, Bandwidth,
 * Search Sources, and Autostart options.
 */
data class TorrentSettings(
    // Power & Privacy
    val powerSaver: Boolean = true,
    val autoShutdown: Boolean = true,
    val sequentialDefault: Boolean = true,
    val vpnOnly: Boolean = false,
    val hideIdentity: Boolean = false,
    // General
    val accentIndex: Int = 0,
    val progressStyleCircle: Boolean = true,
    // Advanced
    val maxDownloadKbps: Int = 0, // 0 = unlimited
    val maxUploadKbps: Int = 0,   // 0 = unlimited
    val maxActiveDownloads: Int = 3,
    val dhtEnabled: Boolean = true,
    // Bandwidth
    val wifiOnly: Boolean = false,
    val speedUnitsMbps: Boolean = true, // true = Mbps, false = MB/s
    // Others
    val autostart: Boolean = false,
    // Built-in open catalogs
    val enableInternetArchive: Boolean = true,
    val enableLibriVox: Boolean = true,
    val enableGutenberg: Boolean = true,
    val enableStandardEbooks: Boolean = true,
    val enableDoab: Boolean = true,
    val enableOpenStax: Boolean = true,
    val enableArxiv: Boolean = true,
    val enableLiveMusicArchive: Boolean = true,
    val enableAcademicTorrents: Boolean = true,
    val enableFossTorrents: Boolean = true,
    val enableLinuxTracker: Boolean = true,
    // User-added Torznab / RSS sources
    val customSources: List<CustomSearchSource> = emptyList(),
)

object TorrentPrefs {
    private const val FILE = "open_torrent_prefs"

    val ACCENT_COLORS = longArrayOf(
        0xFF38BDF8L, // Sky Cyan (default, matches Open Read)
        0xFF6366F1L, // Indigo
        0xFF10B981L, // Emerald
        0xFFF59E0BL, // Amber
        0xFFF43F5EL, // Rose
        0xFFA855F7L, // Violet
    )

    val ACCENT_NAMES = listOf("Cyan", "Indigo", "Emerald", "Amber", "Rose", "Violet")

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(ctx: Context): TorrentSettings {
        val p = sp(ctx)
        return TorrentSettings(
            powerSaver = p.getBoolean("power_saver", true),
            autoShutdown = p.getBoolean("auto_shutdown", true),
            sequentialDefault = p.getBoolean("sequential_default", true),
            vpnOnly = p.getBoolean("vpn_only", false),
            hideIdentity = p.getBoolean("hide_identity", false),
            accentIndex = p.getInt("accent_index", 0).coerceIn(0, ACCENT_COLORS.lastIndex),
            progressStyleCircle = p.getBoolean("progress_circle", true),
            maxDownloadKbps = p.getInt("max_dl_kbps", 0).coerceAtLeast(0),
            maxUploadKbps = p.getInt("max_ul_kbps", 0).coerceAtLeast(0),
            maxActiveDownloads = p.getInt("max_active", 3).coerceIn(1, 10),
            dhtEnabled = p.getBoolean("dht_enabled", true),
            wifiOnly = p.getBoolean("wifi_only", false),
            speedUnitsMbps = p.getBoolean("speed_mbps", true),
            autostart = p.getBoolean("autostart", false),
            enableInternetArchive = p.getBoolean("src_archive", true),
            enableLibriVox = p.getBoolean("src_librivox", true),
            enableGutenberg = p.getBoolean("src_gutenberg", true),
            enableStandardEbooks = p.getBoolean("src_standard_ebooks", true),
            enableDoab = p.getBoolean("src_doab", true),
            enableOpenStax = p.getBoolean("src_openstax", true),
            enableArxiv = p.getBoolean("src_arxiv", true),
            enableLiveMusicArchive = p.getBoolean("src_etree", true),
            enableAcademicTorrents = p.getBoolean("src_academic", true),
            enableFossTorrents = p.getBoolean("src_fosstorrents", true),
            enableLinuxTracker = p.getBoolean("src_linuxtracker", true),
            customSources = decodeSources(p.getString("custom_sources", null)),
        )
    }

    fun save(ctx: Context, s: TorrentSettings) {
        sp(ctx).edit()
            .putBoolean("power_saver", s.powerSaver)
            .putBoolean("auto_shutdown", s.autoShutdown)
            .putBoolean("sequential_default", s.sequentialDefault)
            .putBoolean("vpn_only", s.vpnOnly)
            .putBoolean("hide_identity", s.hideIdentity)
            .putInt("accent_index", s.accentIndex)
            .putBoolean("progress_circle", s.progressStyleCircle)
            .putInt("max_dl_kbps", s.maxDownloadKbps)
            .putInt("max_ul_kbps", s.maxUploadKbps)
            .putInt("max_active", s.maxActiveDownloads)
            .putBoolean("dht_enabled", s.dhtEnabled)
            .putBoolean("wifi_only", s.wifiOnly)
            .putBoolean("speed_mbps", s.speedUnitsMbps)
            .putBoolean("autostart", s.autostart)
            .putBoolean("src_archive", s.enableInternetArchive)
            .putBoolean("src_librivox", s.enableLibriVox)
            .putBoolean("src_gutenberg", s.enableGutenberg)
            .putBoolean("src_standard_ebooks", s.enableStandardEbooks)
            .putBoolean("src_doab", s.enableDoab)
            .putBoolean("src_openstax", s.enableOpenStax)
            .putBoolean("src_arxiv", s.enableArxiv)
            .putBoolean("src_etree", s.enableLiveMusicArchive)
            .putBoolean("src_academic", s.enableAcademicTorrents)
            .putBoolean("src_fosstorrents", s.enableFossTorrents)
            .putBoolean("src_linuxtracker", s.enableLinuxTracker)
            .putString("custom_sources", encodeSources(s.customSources))
            .apply()
    }

    fun downloadDir(ctx: Context): File {
        // Prefer public Downloads/OpenTorrent when full storage access is available; otherwise app-scoped Downloads
        val publicOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
        val base = if (publicOk) {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        } else {
            ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(ctx.filesDir, "downloads")
        }
        return File(base, "OpenTorrent").apply { mkdirs() }
    }

    /**
     * Allow-list for custom Torznab/RSS source URLs (R12-3 hardening).
     *
     * Allowed: `https://...` (non-empty host), and cleartext loopback
     * `http://127.0.0.1...` / `http://localhost...` for local Jackett/Prowlarr
     * (matches `network_security_config.xml`). Rejected: `file://`, `javascript:`,
     * `content://`, and remote cleartext `http://`.
     */
    internal fun isAllowedCustomSourceUrl(url: String): Boolean {
        val parsed = runCatching { java.net.URL(url.trim()) }.getOrNull() ?: return false
        val scheme = parsed.protocol.lowercase()
        val host = parsed.host.lowercase()
        if (host.isBlank()) return false
        return when (scheme) {
            "https" -> true
            "http" -> host == "127.0.0.1" || host == "localhost"
            else -> false
        }
    }

    private fun encodeSources(list: List<CustomSearchSource>): String {
        val arr = JSONArray()
        for (src in list) {
            arr.put(JSONObject().apply {
                put("id", src.id)
                put("name", src.name)
                put("url", src.url)
                put("apiKey", src.apiKey)
                put("enabled", src.enabled)
            })
        }
        return arr.toString()
    }

    private fun decodeSources(raw: String?): List<CustomSearchSource> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val name = o.optString("name").trim()
                val url = o.optString("url").trim()
                if (name.isEmpty() || url.isEmpty()) return@mapNotNull null
                if (!isAllowedCustomSourceUrl(url)) return@mapNotNull null
                CustomSearchSource(
                    id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                    name = name,
                    url = url,
                    apiKey = o.optString("apiKey"),
                    enabled = o.optBoolean("enabled", true),
                )
            }
        }.getOrDefault(emptyList())
    }
}
