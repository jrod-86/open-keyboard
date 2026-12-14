// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Shared HTTP + file helpers for Open Waves (network hardening, Slice 2).
 *
 * Everything here is deliberately dependency-free and pure-JVM so it can be
 * exercised by plain unit tests against a loopback HTTP server.
 */
internal object WavesNet {
    /** Cap for plain-text responses (API JSON, lyrics). */
    const val MAX_TEXT_BYTES = 4 * 1024 * 1024

    /** Cap for binary responses (cover art). */
    const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

    private const val CHUNK = 16 * 1024

    /** Read [input] fully but refuse responses larger than [maxBytes]. */
    fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(CHUNK)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > maxBytes) throw IllegalStateException("Response exceeded $maxBytes byte limit")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** [readBoundedBytes] decoded as UTF-8 text. */
    fun readBoundedText(input: InputStream, maxBytes: Int = MAX_TEXT_BYTES): String =
        readBoundedBytes(input, maxBytes).toString(Charsets.UTF_8)

    /**
     * Open [rawUrl] following redirects manually (instanceFollowRedirects is off),
     * validating each hop, and return the still-open connection for the final 200.
     * Only http/https are accepted. On any failure the connection is disconnected.
     */
    fun openFollowingRedirects(
        rawUrl: String,
        connectMs: Int = 10_000,
        readMs: Int = 15_000,
        userAgent: String = "OpenWaves/1.0 (OpenKeyboard; GPL-3.0)",
        maxRedirects: Int = 6,
        accept: String? = null,
    ): HttpURLConnection {
        var url = URL(rawUrl)
        var redirects = 0
        while (true) {
            // Validate the scheme on every hop, case-insensitively: a 302 could point
            // anywhere, including non-http schemes like file://.
            val proto = url.protocol.lowercase()
            require(proto == "http" || proto == "https") { "Only http/https URLs are supported" }
            val c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = connectMs
            c.readTimeout = readMs
            c.setRequestProperty("User-Agent", userAgent)
            if (accept != null) c.setRequestProperty("Accept", accept)
            val code = try {
                c.responseCode
            } catch (t: Throwable) {
                runCatching { c.disconnect() }
                throw t
            }
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                runCatching { c.disconnect() }
                if (redirects >= maxRedirects) throw IllegalStateException("Too many redirects for $rawUrl")
                if (loc.isNullOrBlank()) throw IllegalStateException("Empty redirect location for $rawUrl")
                url = URL(url, loc)
                redirects++
                continue
            }
            if (code != 200) {
                runCatching { c.disconnect() }
                throw IllegalStateException("HTTP $code")
            }
            return c
        }
    }

    /** One-shot bounded GET returning the response body as text. */
    fun httpGetText(
        rawUrl: String,
        maxBytes: Int = MAX_TEXT_BYTES,
        connectMs: Int = 10_000,
        readMs: Int = 15_000,
        userAgent: String = "OpenWaves/1.0 (OpenKeyboard; GPL-3.0)",
        accept: String? = null,
    ): String {
        val conn = openFollowingRedirects(rawUrl, connectMs, readMs, userAgent, accept = accept)
        try {
            return conn.inputStream.use { readBoundedText(it, maxBytes) }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Move [part] onto [target] as safely as we can: the existing target (if any)
     * is first preserved as `<target>.bak`, and restored if the replacement fails.
     * Returns true when [target] now holds the part file's contents; returns false
     * (leaving any existing [target] untouched) when [part] does not exist.
     */
    fun replaceFileSafely(part: File, target: File): Boolean {
        if (!part.exists()) return false
        val bak = File(target.absolutePath + ".bak")
        runCatching { bak.delete() }
        val hadTarget = target.exists()
        if (hadTarget && !target.renameTo(bak)) return false
        if (part.renameTo(target)) {
            runCatching { bak.delete() }
            return true
        }
        // rename can fail across stores — fall back to a stream copy
        return try {
            part.inputStream().use { inp ->
                target.outputStream().use { out ->
                    val buf = ByteArray(CHUNK)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            runCatching { part.delete() }
            runCatching { bak.delete() }
            true
        } catch (_: Throwable) {
            runCatching { target.delete() }
            if (hadTarget) runCatching { bak.renameTo(target) }
            false
        }
    }

    /** Write [text] to [target] via a `.tmp` sibling so readers never see half a file. */
    fun writeTextAtomically(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.absolutePath + ".tmp")
        try {
            tmp.writeText(text)
            if (!replaceFileSafely(tmp, target)) throw IllegalStateException("Could not save ${target.name}")
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    /** Skip exactly [bytes] bytes (or less at EOF); returns how many were skipped. */
    fun skipFully(input: InputStream, bytes: Long): Long {
        var remaining = bytes
        var total = 0L
        while (remaining > 0) {
            val s = input.skip(remaining)
            if (s > 0) {
                total += s
                remaining -= s
            } else {
                val b = input.read()
                if (b < 0) break
                total++
                remaining--
            }
        }
        return total
    }
}