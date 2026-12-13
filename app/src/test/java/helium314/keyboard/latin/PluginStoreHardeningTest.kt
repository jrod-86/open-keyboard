// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Hardening tests for Job 1c (open-hub-sha256-caps): [PluginStore] sha256 parsing/validation, the bounded
 * 1 MB store-list read, and the https:// guard on the last-resort ACTION_VIEW fallback.
 */
@RunWith(RobolectricTestRunner::class)
class PluginStoreHardeningTest {

    private fun entryJson(extra: String) = """{"plugins":[{"package":"com.example.app","name":"App"$extra}]}"""

    // ---------- sha256 parsing and validation ----------

    @Test fun `parse keeps a valid 64-hex sha256`() {
        val sha = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
        val item = PluginStore.parse(entryJson(""","sha256":"$sha""""))[0]
        assertEquals(sha, item.sha256)
    }

    @Test fun `parse normalizes sha256 whitespace and uppercase`() {
        val sha = "A1B2C3D4E5F60718293A4B5C6D7E8F90A1B2C3D4E5F60718293A4B5C6D7E8F90"
        val item = PluginStore.parse(entryJson(""","sha256":"  $sha  """"))[0]
        assertEquals(sha.lowercase(), item.sha256)
    }

    @Test fun `parse drops a malformed sha256`() {
        assertEquals("", PluginStore.parse(entryJson(""","sha256":"not-a-hash""""))[0].sha256)
        assertEquals("", PluginStore.parse(entryJson(""","sha256":"a1b2c3""""))[0].sha256) // too short
        assertEquals("", PluginStore.parse(entryJson(""","sha256":"${"z".repeat(64)}""""))[0].sha256) // right length, wrong charset
        assertEquals("", PluginStore.parse(entryJson(",\"sha256\":\"\""))[0].sha256) // empty
        assertEquals("", PluginStore.parse(entryJson(""","sha256":"   """"))[0].sha256) // whitespace only
    }

    @Test fun `parse defaults sha256 to empty when the entry omits it`() {
        // backwards compatibility: existing plugin-store.json entries have no sha256 at all
        val item = PluginStore.parse(entryJson(""))[0]
        assertEquals("", item.sha256)
    }

    // ---------- bounded 1 MB read ----------

    @Test fun `readBoundedText accepts input up to and including 1 MB`() {
        val exact = "x".repeat(PluginStore.MAX_JSON_BYTES)
        assertEquals(exact, PluginStore.readBoundedText(ByteArrayInputStream(exact.toByteArray())))
        assertEquals("", PluginStore.readBoundedText(ByteArrayInputStream(ByteArray(0))))
        assertEquals("hello", PluginStore.readBoundedText(ByteArrayInputStream("hello".toByteArray())))
    }

    @Test fun `readBoundedText rejects input over 1 MB`() {
        val over = "x".repeat(PluginStore.MAX_JSON_BYTES + 1)
        assertFailsWith<IOException> { PluginStore.readBoundedText(ByteArrayInputStream(over.toByteArray())) }
        // even when the stream would otherwise be fine, the cap is strict
        assertFailsWith<IOException> {
            PluginStore.readBoundedText(ByteArrayInputStream(ByteArray(2 * 1024 * 1024)), maxBytes = 1024)
        }
    }

    @Test fun `readBoundedText honours a custom max`() {
        assertEquals("abcdef", PluginStore.readBoundedText(ByteArrayInputStream("abcdef".toByteArray()), maxBytes = 6))
        assertFailsWith<IOException> { PluginStore.readBoundedText(ByteArrayInputStream("abcdef".toByteArray()), maxBytes = 5) }
    }

    // ---------- last-resort https:// scheme guard ----------

    @Test fun `fallbackUrl accepts https URLs`() {
        assertEquals("https://example.com/a.apk", PluginStore.fallbackUrl("https://example.com/a.apk"))
    }

    @Test fun `fallbackUrl rejects http file and other schemes`() {
        assertNull(PluginStore.fallbackUrl("http://example.com/a.apk"))
        assertNull(PluginStore.fallbackUrl("file:///sdcard/a.apk"))
        assertNull(PluginStore.fallbackUrl("javascript:alert(1)"))
        assertNull(PluginStore.fallbackUrl("ftp://example.com/a.apk"))
        assertNull(PluginStore.fallbackUrl(""))
        assertNull(PluginStore.fallbackUrl(null))
    }
}