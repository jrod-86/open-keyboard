// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.media

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Hardening tests (Job 6c): https-only redirect resolution, bounded reads, safe path segments,
 * and an oversized zip entry that importZips must skip without OOM.
 */
class MediaHardeningTest {

    // ---------- resolveHttpsRedirect ----------

    @Test
    fun resolveRelativePathAgainstCurrent() {
        assertEquals("https://a.com/y", resolveHttpsRedirect("https://a.com/x", "/y"))
    }

    @Test
    fun resolveRelativeSegmentAgainstCurrent() {
        assertEquals("https://a.com/dir/y", resolveHttpsRedirect("https://a.com/dir/x", "y"))
    }

    @Test
    fun absoluteHttpsLocationPassesThrough() {
        assertEquals("https://cdn.b.com/y", resolveHttpsRedirect("https://a.com/x", "https://cdn.b.com/y"))
    }

    @Test
    fun httpLocationRejected() {
        assertFailsWith<IllegalStateException> { resolveHttpsRedirect("https://a.com/x", "http://b.com/y") }
    }

    @Test
    fun fileLocationRejected() {
        assertFailsWith<IllegalStateException> { resolveHttpsRedirect("https://a.com/x", "file:///etc/passwd") }
    }

    @Test
    fun blankLocationRejected() {
        assertFailsWith<IllegalStateException> { resolveHttpsRedirect("https://a.com/x", "") }
    }

    @Test
    fun nullLocationRejected() {
        assertFailsWith<IllegalStateException> { resolveHttpsRedirect("https://a.com/x", null) }
    }

    // ---------- readBounded ----------

    @Test
    fun readBoundedExactCapReturnsAllBytes() {
        assertEquals(1024, readBounded(ByteArrayInputStream(ByteArray(1024)), 1024).size)
    }

    @Test
    fun readBoundedUnderCapReturnsAllBytes() {
        assertEquals(10, readBounded(ByteArrayInputStream(ByteArray(10)), 1024).size)
    }

    @Test
    fun readBoundedOverCapThrows() {
        assertFailsWith<IOException> { readBounded(ByteArrayInputStream(ByteArray(1025)), 1024) }
    }

    @Test
    fun readBoundedEmptyStreamReturnsEmpty() {
        assertEquals(0, readBounded(ByteArrayInputStream(ByteArray(0)), 1024).size)
    }

    // ---------- safePathSegment ----------

    @Test
    fun safePathSegmentRejectsUnsafeSegments() {
        assertFalse(safePathSegment(null))
        assertFalse(safePathSegment(""))
        assertFalse(safePathSegment("   "))
        assertFalse(safePathSegment(".."))
        assertFalse(safePathSegment("../x"))
        assertFalse(safePathSegment("a..b"))
        assertFalse(safePathSegment("a/b"))
        assertFalse(safePathSegment("a\\b"))
    }

    @Test
    fun safePathSegmentAcceptsNormalSegments() {
        assertTrue(safePathSegment("pack_1"))
        assertTrue(safePathSegment("sticker.webp"))
    }
}

/** importZips must skip an entry larger than MAX_STICKER_ENTRY_BYTES and keep the rest. */
@RunWith(RobolectricTestRunner::class)
class StickerPacksHardeningTest {

    private val ctx: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(java.util.zip.ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun importZipsSkipsOversizedEntryAndKeepsSmallOnes() {
        val oversized = ByteArray(StickerPacks.MAX_STICKER_ENTRY_BYTES + 1)
        val zipBytes = zip(
            "big.png" to oversized,
            "small.gif" to "GIF89aAAA".toByteArray(),
        )
        val added = StickerPacks.importZips(ctx, "hard", listOf(ByteArrayInputStream(zipBytes)), null)
        assertEquals(1, added)
        val dir = File(StickerPacks.root(ctx), "hard")
        val files = dir.listFiles()?.filter { it.isFile } ?: emptyList()
        assertEquals(listOf("000.gif"), files.map { it.name })
    }
}