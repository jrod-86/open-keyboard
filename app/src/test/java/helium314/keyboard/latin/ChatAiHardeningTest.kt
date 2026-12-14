// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import helium314.keyboard.convert.ConvertProblem
import helium314.keyboard.convert.unzip
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Hardening tests (chat-ai-hardening job):
 *  - AC1: unzip() enforces per-entry and total size caps (zip-bomb protection).
 *  - AC2: PaddleOcr.resolveHttpsRedirect() only follows https targets.
 */
class ChatAiHardeningTest {

    private fun buildZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    // ---- AC1: unzip() caps (convert/Readers.kt) ----

    @Test
    fun unzipRefusesSingleEntryOverPerEntryCap() {
        val zip = buildZip("big.bin" to ByteArray(1024))
        val e = assertFailsWith<ConvertProblem> { unzip(zip, perEntryCapBytes = 512, totalCapBytes = 100_000) }
        assertTrue(e.message!!.contains("too big"), "unexpected message: ${e.message}")
    }

    @Test
    fun unzipRefusesEntriesOverTotalCap() {
        // each entry fits the per-entry cap, but together they exceed the total cap
        val zip = buildZip("a.bin" to ByteArray(600), "b.bin" to ByteArray(600))
        val e = assertFailsWith<ConvertProblem> { unzip(zip, perEntryCapBytes = 100_000, totalCapBytes = 1000) }
        assertTrue(e.message!!.contains("too big"), "unexpected message: ${e.message}")
    }

    @Test
    fun unzipAcceptsEntriesExactlyAtCaps() {
        val zip = buildZip("a.bin" to ByteArray(500), "b.bin" to ByteArray(500))
        val out = unzip(zip, perEntryCapBytes = 500, totalCapBytes = 1000)
        assertEquals(setOf("a.bin", "b.bin"), out.keys)
        assertEquals(500, out["a.bin"]!!.size)
        assertEquals(500, out["b.bin"]!!.size)
    }

    // ---- AC2: resolveHttpsRedirect (latin/PaddleOcr.kt) ----

    @Test
    fun resolveHttpsRedirectAcceptsAbsoluteHttpsTarget() {
        val r = PaddleOcr.resolveHttpsRedirect("https://example.com/models/a.onnx", "https://cdn.example.com/b.onnx")
        assertEquals("https://cdn.example.com/b.onnx", r)
    }

    @Test
    fun resolveHttpsRedirectAcceptsRelativeTarget() {
        val r = PaddleOcr.resolveHttpsRedirect("https://example.com/models/a.onnx", "b.onnx")
        assertEquals("https://example.com/models/b.onnx", r)
    }

    @Test
    fun resolveHttpsRedirectRefusesHttpDowngrade() {
        assertFailsWith<IOException> {
            PaddleOcr.resolveHttpsRedirect("https://example.com/a.onnx", "http://example.com/b.onnx")
        }
    }

    @Test
    fun resolveHttpsRedirectRefusesFileUrl() {
        assertFailsWith<IOException> {
            PaddleOcr.resolveHttpsRedirect("https://example.com/a.onnx", "file:///android_asset/x.onnx")
        }
    }

    @Test
    fun resolveHttpsRedirectRefusesBlankOrNullLocation() {
        assertFailsWith<IOException> { PaddleOcr.resolveHttpsRedirect("https://example.com/a.onnx", "") }
        assertFailsWith<IOException> { PaddleOcr.resolveHttpsRedirect("https://example.com/a.onnx", "   ") }
        assertFailsWith<IOException> { PaddleOcr.resolveHttpsRedirect("https://example.com/a.onnx", null) }
    }

    // ---- sha256Hex helper (latin/PaddleOcr.kt) ----

    @Test
    fun sha256HexMatchesKnownVectors() {
        val md = MessageDigest.getInstance("SHA-256")
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256Hex(md))
        md.update("abc".toByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex(md))
    }
}