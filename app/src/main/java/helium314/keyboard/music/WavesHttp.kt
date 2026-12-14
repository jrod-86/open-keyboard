// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Job 9c (App 9): one small hardened HTTP helper shared by Open Waves' opt-in network code
 * (Podcasts, Audiobooks, SongFixer cover downloads) and the backup-zip reader in Extras311b.
 *
 * Everything here is defensive on purpose:
 *  - redirects are re-resolved by hand (instanceFollowRedirects = false) so we can reject
 *    `file://`/`ftp://`/`javascript:` targets and https -> http downgrades,
 *  - response bodies are always size-capped (readBounded) so a hostile or broken server
 *    cannot exhaust memory,
 *  - a known Content-Length above the cap is rejected before reading; chunked responses
 *    (contentLengthLong == -1) fall through to readBounded, which still enforces the cap.
 *
 * Decision 1 (d1-cleartext-http): cleartext HTTP is blocked app-wide by
 * network_security_config.xml, so [normalizeUrl] upgrades bare and non-loopback `http://`
 * URLs to `https://` before we connect; only localhost/127.0.0.1 keep plain http.
 */
internal object WavesHttp {

    private const val CHUNK = 8192

    /**
     * Resolves a redirect [location] against [currentUrl] and validates it:
     *  - blank/null locations are rejected,
     *  - only `http`/`https` targets are allowed (no `file://`, `ftp://`, `javascript:` ...),
     *  - an `https://` origin never downgrades to `http://` (also when [requireHttps] is set,
     *    which keeps plain-http feeds/hosts from sliding back to cleartext mid-redirect).
     * Throws [IOException] on anything invalid or disallowed.
     */
    internal fun resolveRedirect(currentUrl: String, location: String?, requireHttps: Boolean): String {
        val loc = location?.trim()
        if (loc.isNullOrEmpty()) throw IOException("Empty redirect Location from $currentUrl")
        val target = try {
            URL(URL(currentUrl), loc)
        } catch (e: Exception) {
            throw IOException("Unparseable redirect Location '$location' from $currentUrl", e)
        }
        val scheme = target.protocol.lowercase()
        if (scheme != "http" && scheme != "https")
            throw IOException("Redirect to disallowed scheme '$scheme://': $location")
        val startedSecure = currentUrl.startsWith("https://", ignoreCase = true)
        if (scheme == "http" && (startedSecure || requireHttps))
            throw IOException("Redirect downgrades to http (HTTPS required): $location")
        return target.toString()
    }

    /** Reads [input] in 8 KB chunks, throwing [IOException] once more than [maxBytes] bytes arrive. */
    internal fun readBounded(input: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(CHUNK)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("Response exceeds the $maxBytes-byte cap")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * Normalizes a user-supplied or saved URL for Decision 1 (d1-cleartext-http):
     *  - trims whitespace and rejects blank input,
     *  - upgrades bare domains ("example.com", "example.com:8080/feed") to `https://`,
     *  - upgrades non-loopback `http://` to `https://` (cleartext is blocked app-wide by
     *    network_security_config.xml),
     *  - keeps `http://localhost` and `http://127.0.0.1` on http — the MCP server and the
     *    ZonosTts local server still speak cleartext loopback, which the network security
     *    config permits for exactly these two hosts,
     *  - rejects anything that is not http(s) (file://, ftp://, javascript: ...). The colon
     *    heuristic matches helium314.keyboard.tts.BookReaderStore.normalizeImportUrl: a colon
     *    only counts as a port when followed by a digit, so "example.com:8080/feed" passes
     *    while "javascript:alert(1)" is rejected.
     */
    internal fun normalizeUrl(raw: String): String {
        val url = raw.trim()
        if (url.isEmpty()) throw IOException("Empty URL")
        var normalized = url
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            if ("://" in url) throw IOException("Disallowed scheme in $url")
            // Reject scheme-like prefixes such as "javascript:alert(1)" (a colon that is not a :port).
            val colon = url.indexOf(':')
            if (colon >= 0) {
                val afterColon = url.substring(colon + 1)
                if (afterColon.isEmpty() || !afterColon[0].isDigit())
                    throw IOException("Disallowed scheme in $url")
            }
            normalized = "https://$url"
        }
        val target = try {
            URL(normalized)
        } catch (e: Exception) {
            throw IOException("Unparseable URL: $url", e)
        }
        val scheme = target.protocol.lowercase()
        if (scheme != "http" && scheme != "https") throw IOException("Disallowed scheme '$scheme://' in $url")
        val host = target.host.lowercase()
        if (scheme == "http" && host != "localhost" && host != "127.0.0.1")
            return "https://" + normalized.substring(normalized.indexOf(':') + 3)
        return target.toString()
    }

    /**
     * Wraps transport failures that mean "this host has no usable HTTPS" — a TLS handshake
     * failure ([javax.net.ssl.SSLException]) or Android's network-security-config CLEARTEXT
     * block — into one clear, user-facing [IOException]; other IOExceptions pass through.
     */
    private fun noHttpsIfInsecure(e: IOException, attempted: String, requested: String): IOException {
        val insecure = e is javax.net.ssl.SSLException || e.message.orEmpty().contains("CLEARTEXT", ignoreCase = true)
        if (!insecure) return e
        return IOException(
            "This site does not support HTTPS (insecure HTTP links are not supported): $requested (tried $attempted)",
            e,
        )
    }

    /**
     * Opens [url] following redirects manually (up to [maxHops] hops), validating every hop with
     * [resolveRedirect]. Returns a connected HttpURLConnection whose response code is 200;
     * anything else (including too many hops or a disallowed redirect) throws.
     */
    internal fun openFollowRedirects(
        url: String,
        userAgent: String,
        connectMs: Int = 10_000,
        readMs: Int = 15_000,
        maxHops: Int = 6,
        requireHttps: Boolean = false,
    ): HttpURLConnection {
        var current = validateInitialUrl(url, requireHttps)
        var hops = 0
        while (true) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = connectMs
                readTimeout = readMs
                setRequestProperty("User-Agent", userAgent)
            }
            val code = try {
                conn.responseCode
            } catch (e: IOException) {
                conn.disconnect()
                throw noHttpsIfInsecure(e, current, url)
            }
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (hops >= maxHops) throw IOException("Too many redirects (more than $maxHops) for $url")
                current = resolveRedirect(current, loc, requireHttps)
                hops++
                continue
            }
            if (code != 200) {
                conn.disconnect()
                throw IllegalStateException("HTTP $code")
            }
            return conn
        }
    }

    /**
     * GETs [url] as text, following redirects via [openFollowRedirects] and capping the body at
     * [maxBytes] (default 10 MiB). A declared Content-Length above the cap is rejected outright;
     * chunked responses (-1) are caught by [readBounded] while reading.
     * Throws on transport errors, disallowed redirects, non-200 responses and cap breaches.
     */
    internal fun httpGetText(
        url: String,
        userAgent: String,
        maxBytes: Long = 10L * 1024 * 1024,
        requireHttps: Boolean = false,
    ): String? {
        val conn = openFollowRedirects(url, userAgent, requireHttps = requireHttps)
        try {
            val declared = conn.contentLengthLong
            if (declared > maxBytes) throw IOException("Response of $declared bytes exceeds the $maxBytes-byte cap")
            val bytes = conn.inputStream.use { readBounded(it, maxBytes) }
            return String(bytes, Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun validateInitialUrl(url: String, requireHttps: Boolean): String {
        val target = normalizeUrl(url)
        if (requireHttps && target.startsWith("http://", ignoreCase = true))
            throw IOException("https required, but $url is http")
        return target
    }
}

// -----------------------------------------------------------------------------
// Part 2 refactor (App 9): feed helpers that were byte-identical copies in
// Podcasts.kt and Audiobooks.kt, moved here verbatim as internal top-level
// declarations so both stores share one copy. Zero behaviour change.
// -----------------------------------------------------------------------------

internal const val NET_AGENT = "OpenWaves/1.0 (OpenKeyboard; GPL-3.0)"

/** Strips HTML tags and decodes the few entities that turn up in feed descriptions. */
internal fun stripHtml(s: String): String = s
    .replace(Regex("<[^>]+>"), " ")
    .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
    .replace(Regex("\\s+"), " ").trim()

/** Parses an iTunes-style duration (plain seconds, mm:ss or h:mm:ss) into milliseconds. */
internal fun parseDurationMs(raw: String): Long {
    val t = raw.trim()
    if (t.isEmpty()) return 0L
    t.toLongOrNull()?.let { return it * 1000L }
    val p = t.split(':').mapNotNull { it.trim().toLongOrNull() }
    return when (p.size) {
        3 -> (p[0] * 3600 + p[1] * 60 + p[2]) * 1000L
        2 -> (p[0] * 60 + p[1]) * 1000L
        else -> 0L
    }
}

/** Human duration for feeds ("1h 5m", "5m", "42s"); empty string for zero or negative. */
internal fun formatFeedTime(ms: Long): String {
    if (ms <= 0L) return ""
    val s = ms / 1000L
    val h = s / 3600L; val m = (s % 3600L) / 60L; val sec = s % 60L
    return if (h > 0) "${h}h ${m}m" else if (m > 0) "${m}m" else "${sec}s"
}