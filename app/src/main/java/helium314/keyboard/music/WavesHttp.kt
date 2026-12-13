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
            throw IOException("Redirect downgrades to http: $location")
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
                throw e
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
        val target = try {
            URL(url)
        } catch (e: Exception) {
            throw IOException("Unparseable URL: $url", e)
        }
        val scheme = target.protocol.lowercase()
        if (scheme != "http" && scheme != "https") throw IOException("Disallowed scheme '$scheme://' in $url")
        if (scheme == "http" && requireHttps) throw IOException("https required, but $url is http")
        return target.toString()
    }
}