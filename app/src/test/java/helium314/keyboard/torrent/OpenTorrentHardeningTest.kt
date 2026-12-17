// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.torrent

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * R12-3 hardening regression tests for Open Torrent.
 *
 * TorrentEngine.ensureStarted() is NEVER called here, so `session` stays null and the
 * libtorrent native library is never loaded (no JNI in these tests). All tests are pure
 * JVM / file-system checks; no network access.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenTorrentHardeningTest {

    // ---- 1. Guard reason matrix ------------------------------------------------------

    @Test
    fun guardReasonMatrix() {
        // VPN-only blocks when no VPN is up, allows when a VPN is present.
        val vpnOnly = TorrentSettings(vpnOnly = true, powerSaver = false)
        assertEquals(
            "Paused \u2014 VPN Only (connect VPN to resume)",
            TorrentEngine.computeGuardBlockReason(vpnOnly, hasVpn = false, hasWifi = true, batteryPct = 80, isCharging = true),
        )
        assertNull(
            TorrentEngine.computeGuardBlockReason(vpnOnly, hasVpn = true, hasWifi = true, batteryPct = 80, isCharging = true),
        )

        // Wi-Fi-only blocks when off Wi-Fi, allows on Wi-Fi.
        val wifiOnly = TorrentSettings(wifiOnly = true, powerSaver = false)
        assertEquals(
            "Paused \u2014 Wi-Fi Only (connect Wi-Fi to resume)",
            TorrentEngine.computeGuardBlockReason(wifiOnly, hasVpn = true, hasWifi = false, batteryPct = 80, isCharging = true),
        )
        assertNull(
            TorrentEngine.computeGuardBlockReason(wifiOnly, hasVpn = true, hasWifi = true, batteryPct = 80, isCharging = true),
        )

        // Power saver blocks at <= 15% unless charging; allows charging or > 15%.
        val saver = TorrentSettings(powerSaver = true)
        assertEquals(
            "Paused \u2014 Power Saver (15% battery)",
            TorrentEngine.computeGuardBlockReason(saver, hasVpn = true, hasWifi = true, batteryPct = 15, isCharging = false),
        )
        assertNull(
            TorrentEngine.computeGuardBlockReason(saver, hasVpn = true, hasWifi = true, batteryPct = 15, isCharging = true),
        )
        assertNull(
            TorrentEngine.computeGuardBlockReason(saver, hasVpn = true, hasWifi = true, batteryPct = 16, isCharging = false),
        )

        // Priority: VPN reason wins over Wi-Fi and power-saver reasons.
        val all = TorrentSettings(vpnOnly = true, wifiOnly = true, powerSaver = true)
        assertEquals(
            "Paused \u2014 VPN Only (connect VPN to resume)",
            TorrentEngine.computeGuardBlockReason(all, hasVpn = false, hasWifi = false, batteryPct = 5, isCharging = false),
        )
        assertEquals(
            "Paused \u2014 Wi-Fi Only (connect Wi-Fi to resume)",
            TorrentEngine.computeGuardBlockReason(all, hasVpn = true, hasWifi = false, batteryPct = 5, isCharging = false),
        )
    }

    // ---- 2. SHA-1 hex validation -----------------------------------------------------

    @Test
    fun sha1HexValidation() {
        val valid = "0123456789abcdef0123456789abcdef01234567"
        assertEquals(valid, TorrentEngine.parseValidSha1Hex(valid))
        assertEquals(valid, TorrentEngine.parseValidSha1Hex(valid.uppercase()))
        assertEquals(valid, TorrentEngine.parseValidSha1Hex("  $valid  "))

        // Malformed input returns null instead of throwing.
        assertNull(TorrentEngine.parseValidSha1Hex(""))
        assertNull(TorrentEngine.parseValidSha1Hex(valid.substring(0, 39)))
        assertNull(TorrentEngine.parseValidSha1Hex(valid + "0"))
        assertNull(TorrentEngine.parseValidSha1Hex("0123456789abcdef0123456789abcdef0123456g"))
        assertNull(TorrentEngine.parseValidSha1Hex("0123456789abcdef0123456789abcdef012345 6"))

        // sha1FromHex short-circuits to null before touching JNI for bad input.
        assertNull(TorrentEngine.sha1FromHex("not-a-sha1"))
        assertNull(TorrentEngine.sha1FromHex(""))
    }

    // ---- 3. Atomic persistence -------------------------------------------------------

    @Test
    fun atomicWriteTextIsAtomic() {
        val dir = File(System.getProperty("java.io.tmpdir"), "r12-3-atomic-" + System.nanoTime())
        val target = File(dir, "state.json")
        try {
            TorrentEngine.atomicWriteText(target, "{\"a\":1}")
            assertEquals("{\"a\":1}", target.readText())
            assertFalse(File(dir, "state.json.tmp").exists(), "temp sibling must be gone after write")

            // Overwrite exercises the delete-and-rename fallback (Windows rename fails over existing files).
            TorrentEngine.atomicWriteText(target, "{\"a\":2}")
            assertEquals("{\"a\":2}", target.readText())
            assertFalse(File(dir, "state.json.tmp").exists(), "temp sibling must be gone after overwrite")
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- 4. Bounded stream reads -----------------------------------------------------

    @Test
    fun readBoundedBytesEnforcesLimit() {
        val exact = ByteArray(1024) { (it % 251).toByte() }
        val out = TorrentEngine.readBoundedBytes(ByteArrayInputStream(exact), 1024)
        assertEquals(1024, out.size)
        assertEquals(exact.toList(), out.toList())

        val ex = assertFailsWith<IllegalStateException> {
            TorrentEngine.readBoundedBytes(ByteArrayInputStream(ByteArray(1025)), 1024)
        }
        assertTrue(ex.message!!.contains("Stream exceeds limit of 1024 bytes"), "unexpected message: ${ex.message}")
    }

    // ---- 5. Log URL sanitization -----------------------------------------------------

    @Test
    fun sanitizeUrlForLogStripsSecrets() {
        assertEquals(
            "https://api.example.com/search",
            TorrentEngine.sanitizeUrlForLog("https://api.example.com/search?q=book&apikey=secret123#top"),
        )
        assertFalse(TorrentEngine.sanitizeUrlForLog("https://api.example.com/search?apikey=secret123").contains("secret123"))
        assertEquals("https://api.example.com", TorrentEngine.sanitizeUrlForLog("https://api.example.com#frag"))
    }

    // ---- 6. Download filename sanitization ------------------------------------------

    @Test
    fun sanitizeDownloadFileNameStripsTraversal() {
        assertEquals("etcpasswd.epub", TorrentEngine.sanitizeDownloadFileName("../../etc/passwd", "epub"))
        assertEquals("book.epub", TorrentEngine.sanitizeDownloadFileName("..", "epub"))
        assertEquals("book.epub", TorrentEngine.sanitizeDownloadFileName(".", "epub"))

        for (title in listOf("../../etc/passwd", "..", ".", "a\u0000b", "x".repeat(200), "  ..hidden..  ", "C:\\books\\book")) {
            val name = TorrentEngine.sanitizeDownloadFileName(title, "epub")
            assertTrue(name.isNotEmpty(), "empty name for '$title'")
            assertFalse(name.contains("/"), "'/' leaked into '$name'")
            assertFalse(name.contains("\\"), "'\\' leaked into '$name'")
            assertFalse(name.contains(".."), "'..' leaked into '$name'")
            assertFalse(name.startsWith("."), "leading dot in '$name'")
            assertTrue(name.endsWith(".epub"), "missing extension in '$name'")
            assertTrue(name.length <= 64 + ".epub".length, "overlong name '$name'")
        }
    }

    // ---- 7. Direct-item hash ---------------------------------------------------------

    @Test
    fun directItemHashIsStableSha256() {
        val a = TorrentEngine.directItemHash("https://example.com/book.epub")
        val b = TorrentEngine.directItemHash("https://example.com/book.epub")
        val c = TorrentEngine.directItemHash("https://example.com/other.epub")
        assertEquals(a, b, "hash must be deterministic")
        assertNotEquals(a, c, "different URLs must hash differently")
        assertTrue(Regex("direct_[0-9a-f]{16}").matches(a), "unexpected shape: $a")
    }

    // ---- 8. Custom source URL allow-list --------------------------------------------

    @Test
    fun customSourceUrlAllowList() {
        assertTrue(TorrentPrefs.isAllowedCustomSourceUrl("https://jackett.example/api"))
        assertTrue(TorrentPrefs.isAllowedCustomSourceUrl("http://127.0.0.1:9117/api"))
        assertTrue(TorrentPrefs.isAllowedCustomSourceUrl("http://localhost:9696/api"))
        assertFalse(TorrentPrefs.isAllowedCustomSourceUrl("http://evil.example/api"), "remote cleartext http must be rejected")
        assertFalse(TorrentPrefs.isAllowedCustomSourceUrl("file:///etc/passwd"))
        assertFalse(TorrentPrefs.isAllowedCustomSourceUrl("javascript:alert(1)"))
        assertFalse(TorrentPrefs.isAllowedCustomSourceUrl("content://media/x"))
        assertFalse(TorrentPrefs.isAllowedCustomSourceUrl(""))
        assertFalse(TorrentPrefs.isAllowedCustomSourceUrl("https://"))
    }

    // ---- 9. XXE pin in feed parsing --------------------------------------------------

    @Test
    fun xxeEntityNotExpandedInFeed() {
        val canary = File.createTempFile("r12-3-xxe", ".txt")
        try {
            canary.writeText("SECRET-XXE-CANARY")
            val xml = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE foo [ <!ENTITY xxe SYSTEM "${canary.toURI()}"> ]>
<rss version="2.0"><channel>
<item><title>Plain Book</title><link>magnet:?xt=urn:btih:aaaa</link></item>
<item><title>&xxe;</title><link>magnet:?xt=urn:btih:bbbb</link></item>
</channel></rss>"""
            val results = TorrentSearchEngine.parseRssOrTorznab(xml, "Canary", SearchCategory.BOOKS, "q")
            assertTrue(results.any { it.title == "Plain Book" }, "the plain item must still parse")
            assertTrue(
                results.none { it.title.contains("SECRET-XXE-CANARY") },
                "external entity must not be expanded into titles",
            )
        } finally {
            canary.delete()
        }
    }

    // ---- 10. Widget process isolation (manifest pin) ---------------------------------

    @Test
    fun widgetRunsInTorrentProcess() {
        val manifest = manifestText()
        val receiver = blockText(manifest, "helium314.keyboard.torrent.OpenTorrentIconWidget", "</receiver>")
        assertTrue(
            receiver.contains("android:process=\":torrent\""),
            "OpenTorrentIconWidget must declare android:process=\":torrent\"",
        )
    }

    /** Finds [relative] under src/main or app/src/main; :app:testDebugUnitTest runs with cwd = app/. */
    private fun findSourceFile(relative: String): File {
        for (base in listOf("src/main", "app/src/main")) {
            val f = File(base, relative)
            if (f.isFile) return f
        }
        throw AssertionError("Missing $relative (looked under src/main and app/src/main)")
    }

    private fun manifestText(): String = findSourceFile("AndroidManifest.xml").readText()

    /** Extracts the opening tag that declares android:name="$androidName". */
    private fun openingTag(manifest: String, androidName: String): String {
        val idx = manifest.indexOf("android:name=\"$androidName\"")
        assertTrue(idx >= 0, "no android:name=\"$androidName\" in manifest")
        val start = manifest.lastIndexOf('<', idx)
        val end = manifest.indexOf('>', idx)
        assertTrue(start >= 0 && end > start, "malformed tag around $androidName")
        return manifest.substring(start, end + 1)
    }

    /** Extracts the full <tag ...>...</tag> block for a component with children. */
    private fun blockText(manifest: String, androidName: String, endTag: String): String {
        val startTag = openingTag(manifest, androidName)
        val start = manifest.indexOf(startTag)
        val end = manifest.indexOf(endTag, start)
        assertTrue(end > start, "no $endTag closing $androidName")
        return manifest.substring(start, end + endTag.length)
    }
}