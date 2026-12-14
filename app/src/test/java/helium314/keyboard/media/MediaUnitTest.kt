// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.media

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests (JVM + Robolectric) for the media code that the image-maker and sticker-store hardening (Job 6c)
 * builds on: prompt filtering, picture shapes, zip-pack importing, and the WhatsApp sticker pack math.
 */
@RunWith(RobolectricTestRunner::class)
class MediaUnitTest {

    private val ctx: Context
        get() = ApplicationProvider.getApplicationContext()

    // ---------- fixtures ----------

    private fun gif(tag: String): ByteArray = ("GIF89a" + tag).toByteArray()

    /** A minimal 46-byte animated WebP: RIFF/WEBP container, VP8X extended format, animation flag set. */
    private fun animatedWebp(): ByteArray {
        val b = ByteArray(46)
        "RIFF".toByteArray(Charsets.ISO_8859_1).copyInto(b, 0)
        "WEBP".toByteArray(Charsets.ISO_8859_1).copyInto(b, 8)
        "VP8X".toByteArray(Charsets.ISO_8859_1).copyInto(b, 12)
        b[20] = 0x02 // animation flag bit
        return b
    }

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

    private fun packDir(name: String) = File(StickerPacks.root(ctx), StickerPacks.safeName(name))

    // ---------- SafePrompt ----------

    @Test
    fun safePromptCleanPasses() {
        assertNull(SafePrompt.check("a cozy cottage in the woods"))
        assertNull(SafePrompt.check("a friendly dragon reading a book"))
    }

    @Test
    fun safePromptBlocksCaseInsensitiveWholeWords() {
        assertNotNull(SafePrompt.check("NUDE"))
        assertNotNull(SafePrompt.check("Topless beach"))
        assertNotNull(SafePrompt.check("A NSFW cyberpunk city"))
    }

    @Test
    fun safePromptSubstringFalsePositivesPass() {
        assertNull(SafePrompt.check("an Essex landscape"))
        assertNull(SafePrompt.check("a sexton sweeping the floor"))
        assertNull(SafePrompt.check("classic architecture"))
    }

    @Test
    fun safePromptLeetspeakBlocked() {
        assertNotNull(SafePrompt.check("nud3"))
        assertNotNull(SafePrompt.check("s3x party"))
        assertNotNull(SafePrompt.check("n4ked"))
    }

    @Test
    fun safePromptSpacedDottedAndMultiWordBlocked() {
        assertNotNull(SafePrompt.check("n u d e"))
        assertNotNull(SafePrompt.check("n.u.d.e"))
        assertNotNull(SafePrompt.check("a portrait about self harm"))
    }

    // ---------- ImageShapes ----------

    @Test
    fun imageShapesSquareIs512() {
        assertEquals(512 to 512, ImageShapes.size(1, 1))
    }

    @Test
    fun imageShapesPresetsAre64MultiplesWithinRange() {
        for (shape in ImageShapes.PRESETS) {
            val (w, h) = ImageShapes.size(shape.wr, shape.hr)
            assertTrue(w % 64 == 0, "preset ${shape.name} width $w not a multiple of 64")
            assertTrue(h % 64 == 0, "preset ${shape.name} height $h not a multiple of 64")
            assertTrue(w in 256..1024, "preset ${shape.name} width $w out of range")
            assertTrue(h in 256..1024, "preset ${shape.name} height $h out of range")
        }
    }

    @Test
    fun imageShapesPhoneAndWideRatios() {
        assertEquals(384 to 704, ImageShapes.size(9, 16))
        assertEquals(704 to 384, ImageShapes.size(16, 9))
    }

    @Test
    fun imageShapesExtremeRatiosClamp() {
        assertEquals(256 to 1024, ImageShapes.size(1, 100))
        assertEquals(1024 to 256, ImageShapes.size(100, 1))
    }

    // ---------- StickerPacks.importZips ----------

    @Test
    fun importZipsThreeGifsAndStoreId() {
        val z = zip("a.gif" to gif("AAA"), "b.gif" to gif("BBB"), "c.gif" to gif("CCC"))
        val count = StickerPacks.importZips(ctx, "Unit Pack", listOf(z.inputStream()), "store-42")
        assertEquals(3, count)
        val dir = packDir("Unit Pack")
        assertEquals(setOf("000.gif", "001.gif", "002.gif", ".store_id"),
            dir.listFiles()!!.map { it.name }.toSet())
        assertArrayEquals(gif("AAA"), File(dir, "000.gif").readBytes())
        assertArrayEquals(gif("BBB"), File(dir, "001.gif").readBytes())
        assertArrayEquals(gif("CCC"), File(dir, "002.gif").readBytes())
        assertEquals("store-42", StickerPacks.storeId(dir))
    }

    @Test
    fun importZipsZipSlipEntriesStayInsidePackDir() {
        val z = zip("../../evil.gif" to gif("EVIL"), "a/b/nested.gif" to gif("NESTED"))
        val count = StickerPacks.importZips(ctx, "Slip Pack", listOf(z.inputStream()), null)
        assertEquals(2, count)
        val dir = packDir("Slip Pack")
        // entry names are never used as paths: only regenerated 000/001 files exist inside the pack dir
        assertEquals(setOf("000.gif", "001.gif"), dir.listFiles()!!.map { it.name }.toSet())
        // nothing escaped above the pack dir
        assertEquals(listOf("Slip Pack"), StickerPacks.root(ctx).listFiles()!!.map { it.name })
        assertTrue(File(dir, "000.gif").readBytes().contentEquals(gif("EVIL")) ||
            File(dir, "000.gif").readBytes().contentEquals(gif("NESTED")))
    }

    @Test
    fun importZipsSkipsNonImageAndJunkEntries() {
        val z = zip(
            "real.gif" to gif("REAL"),
            "photo.bmp" to "BM".toByteArray(),
            "notes.txt" to "hello".toByteArray(),
            "__MACOSX/._x.gif" to gif("JUNK"),
        )
        val count = StickerPacks.importZips(ctx, "Junk Pack", listOf(z.inputStream()), null)
        assertEquals(1, count)
        val dir = packDir("Junk Pack")
        assertEquals(listOf("000.gif"), dir.listFiles()!!.map { it.name })
        assertArrayEquals(gif("REAL"), File(dir, "000.gif").readBytes())
    }

    @Test
    fun importZipsCapsAt200() {
        val entries = (0 until 250).map { i -> "g%03d.gif".format(i) to gif("G$i") }
        val count = StickerPacks.importZips(ctx, "Big Pack", listOf(zip(*entries.toTypedArray()).inputStream()), null)
        assertEquals(200, count)
        val dir = packDir("Big Pack")
        val files = dir.listFiles()!!.map { it.name }
        assertEquals(200, files.size)
        assertTrue(File(dir, "199.gif").isFile)
        assertFalse(File(dir, "200.gif").exists())
    }

    @Test
    fun importZipsAnimatedWebpPassthroughAndDedupeKeepsLast() {
        // "dupe" appears twice (gif then animated webp); the last entry wins. The animated WebP must be
        // written verbatim (a fake/undecodable WebP would fail the decode path and be skipped entirely).
        val webp = animatedWebp()
        val z = zip(
            "keep.gif" to gif("KEEP"),
            "dupe.gif" to gif("DUPE"),
            "dupe.webp" to webp,
        )
        val count = StickerPacks.importZips(ctx, "Anim Pack", listOf(z.inputStream()), null)
        assertEquals(2, count)
        val dir = packDir("Anim Pack")
        assertEquals(setOf("000.webp", "001.gif"), dir.listFiles()!!.map { it.name }.toSet())
        assertArrayEquals(webp, File(dir, "000.webp").readBytes()) // sorted: dupe < keep, dedupe keeps webp
        assertArrayEquals(gif("KEEP"), File(dir, "001.gif").readBytes())
    }

    // ---------- StickerPacks.safeName ----------

    @Test
    fun safeNameStripsUnsafeCharacters() {
        // the removed star leaves its surrounding spaces behind (only the ends are trimmed)
        assertEquals("Jarrods  Stickers", StickerPacks.safeName("Jarrod's \u2605 Stickers!!"))
        assertEquals("My Pack 2", StickerPacks.safeName("My/ Pack: 2?"))
    }

    @Test
    fun safeNameFallsBackAndTruncates() {
        assertEquals("My pack", StickerPacks.safeName(""))
        assertEquals("My pack", StickerPacks.safeName("!!!"))
        val long = StickerPacks.safeName("x".repeat(50))
        assertEquals(40, long.length)
        assertTrue(long.all { it == 'x' })
    }

    // ---------- WhatsAppStickerBridge ----------

    @Test
    fun chunkCountBoundaries() {
        assertEquals(1, WhatsAppStickerBridge.chunkCount(0))
        assertEquals(1, WhatsAppStickerBridge.chunkCount(1))
        assertEquals(1, WhatsAppStickerBridge.chunkCount(25))
        assertEquals(2, WhatsAppStickerBridge.chunkCount(26))
        assertEquals(2, WhatsAppStickerBridge.chunkCount(50))
        assertEquals(3, WhatsAppStickerBridge.chunkCount(51))
    }
    // ---------- writeAtomically ----------

    @Test
    fun writeAtomicallyCreatesParentDirsWritesBytesAndLeavesNoTempFile() {
        val root = java.nio.file.Files.createTempDirectory("writeAtomically").toFile()
        val dest = File(File(root, "alt"), "000.gif")
        val bytes = gif("ATOM")
        writeAtomically(dest, bytes, ".part42")
        assertArrayEquals(bytes, dest.readBytes())
        assertEquals(listOf("alt"), root.listFiles()!!.map { it.name })
        assertEquals(setOf("000.gif"), dest.parentFile!!.listFiles()!!.map { it.name }.toSet())
    }
}