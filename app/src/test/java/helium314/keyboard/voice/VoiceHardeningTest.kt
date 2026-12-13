// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.voice

import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Hardening tests for the voice feature (App 4, Job 4c): HTTPS redirect enforcement,
 * the per-file download cap with optional SHA-256 verification, and the null-safe
 * incognito guard for kept recordings. Deterministic, no network or mic needed.
 */
@RunWith(RobolectricTestRunner::class)
class VoiceHardeningTest {

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun tempPart(name: String = "download.part"): File =
        File.createTempFile(name, ".tmp").apply { deleteOnExit() }

    // ---------- resolveHttpsRedirect ----------

    @Test
    fun `resolveHttpsRedirect accepts an absolute https Location`() {
        val next = resolveHttpsRedirect(URL("https://huggingface.co/a/b.bin"), "https://cdn.example.com/a/b.bin")
        assertEquals(URL("https://cdn.example.com/a/b.bin"), next)
    }

    @Test
    fun `resolveHttpsRedirect accepts a relative Location and keeps https`() {
        val next = resolveHttpsRedirect(URL("https://huggingface.co/a/b.bin"), "/cdn-path/b.bin")
        assertEquals(URL("https://huggingface.co/cdn-path/b.bin"), next)
    }

    @Test
    fun `resolveHttpsRedirect rejects http file ftp and blank locations`() {
        val current = URL("https://huggingface.co/a/b.bin")
        assertFailsWith<IllegalStateException> { resolveHttpsRedirect(current, "http://cdn.example.com/b.bin") }
        assertFailsWith<IllegalStateException> { resolveHttpsRedirect(current, "file:///data/b.bin") }
        assertFailsWith<IllegalStateException> { resolveHttpsRedirect(current, "ftp://cdn.example.com/b.bin") }
        assertFailsWith<IllegalStateException> { resolveHttpsRedirect(current, "") }
        assertFailsWith<IllegalStateException> { resolveHttpsRedirect(current, "   ") }
        assertFailsWith<IllegalStateException> { resolveHttpsRedirect(current, null) }
    }

    // ---------- copyWithCapAndHash ----------

    @Test
    fun `copyWithCapAndHash copies within the cap and verifies the hash`() = runBlocking {
        val bytes = ByteArray(5000) { (it % 251).toByte() }
        val part = tempPart()
        var seen = 0L
        val total = copyWithCapAndHash(
            input = ByteArrayInputStream(bytes),
            part = part,
            maxBytes = 1_000_000L,
            announcedBytes = bytes.size.toLong(),
            expectedSha256 = sha256(bytes),
        ) { seen += it }
        assertEquals(5000L, total)
        assertEquals(5000L, seen) // the progress callback saw every byte
        assertTrue(part.isFile)
        assertTrue(part.readBytes().contentEquals(bytes))
    }

    @Test
    fun `copyWithCapAndHash aborts and deletes the part when over the cap`() = runBlocking {
        val part = tempPart()
        assertFailsWith<IOException> {
            copyWithCapAndHash(
                input = ByteArrayInputStream(ByteArray(2048)),
                part = part,
                maxBytes = 1024L,
                announcedBytes = -1, // unknown size: only the streaming counter can catch this
            )
        }
        assertFalse(part.exists()) // the partial file must be cleaned up
    }

    @Test
    fun `copyWithCapAndHash fails fast when the announced size exceeds the cap`() = runBlocking {
        // the pre-check throws before any file is created, so start with no file at all
        val part = tempPart().apply { delete() }
        assertFailsWith<IOException> {
            copyWithCapAndHash(
                input = ByteArrayInputStream(ByteArray(10)),
                part = part,
                maxBytes = 1024L,
                announcedBytes = 4096L,
            )
        }
        assertFalse(part.exists())
    }

    @Test
    fun `copyWithCapAndHash accepts an unknown content length`() = runBlocking {
        val bytes = "hello voice".toByteArray()
        val part = tempPart()
        val total = copyWithCapAndHash(
            input = ByteArrayInputStream(bytes),
            part = part,
            maxBytes = 1_000_000L,
            announcedBytes = -1, // HttpURLConnection reports -1 when unknown
        )
        assertEquals(bytes.size.toLong(), total)
        assertTrue(part.readBytes().contentEquals(bytes))
    }

    @Test
    fun `copyWithCapAndHash fails on a SHA-256 mismatch and deletes the part`() = runBlocking {
        val bytes = "hardening".toByteArray()
        val part = tempPart()
        assertFailsWith<IOException> {
            copyWithCapAndHash(
                input = ByteArrayInputStream(bytes),
                part = part,
                maxBytes = 1_000_000L,
                expectedSha256 = sha256("something else".toByteArray()),
            )
        }
        assertFalse(part.exists())
    }

    @Test
    fun `copyWithCapAndHash skips verification when no hash is known`() = runBlocking {
        val bytes = "no hash yet".toByteArray()
        val part = tempPart()
        val total = copyWithCapAndHash(
            input = ByteArrayInputStream(bytes),
            part = part,
            maxBytes = 1_000_000L,
            expectedSha256 = null,
        )
        assertEquals(bytes.size.toLong(), total)
        assertTrue(part.readBytes().contentEquals(bytes))
    }

    // ---------- shouldKeepRecording (incognito guard) ----------

    @Test
    fun `shouldKeepRecording is true only when the preference is on and incognito is off`() {
        assertTrue(shouldKeepRecording(keepPref = true, incognito = false))
        assertFalse(shouldKeepRecording(keepPref = true, incognito = true))
        assertFalse(shouldKeepRecording(keepPref = false, incognito = false))
        assertFalse(shouldKeepRecording(keepPref = false, incognito = true))
    }

    // ---------- VoiceModel sha256 map ----------

    @Test
    fun `every model file has a verified 64-char lowercase hex sha256`() {
        for (model in VoiceModel.entries) {
            assertEquals(model.files.toSet(), model.sha256.keys)
            for (name in model.files) {
                val hash = model.sha256[name]
                assertNotNull(hash, "$name has no sha256")
                assertTrue(Regex("^[0-9a-f]{64}$").matches(hash), "$name sha256 not 64-char lowercase hex: $hash")
            }
        }
    }
}