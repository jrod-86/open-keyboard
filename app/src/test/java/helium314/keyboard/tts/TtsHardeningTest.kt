// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL
import java.security.MessageDigest

/**
 * Hardening tests for the TTS download guards added in Job 5c:
 * - [checkedHttpsRedirect] must keep every redirect hop on https
 * - [checkNotOversized] must abort a download as soon as it exceeds the expected byte count
 * - [sha256Hex] must finalise a digest as the same lowercase 64-char hex as the inline formatting it replaced
 */
class TtsHardeningTest {

    private val base = URL("https://huggingface.co/some/model/resolve/abc123/file.bin")

    // ---- checkedHttpsRedirect: accepted ----

    @Test
    fun acceptsAbsoluteHttpsRedirect() {
        val next = checkedHttpsRedirect(base, "https://cdn.example.com/models/file.bin")
        assertEquals("https", next.protocol)
        assertEquals("https://cdn.example.com/models/file.bin", next.toString())
    }

    @Test
    fun acceptsRootRelativeRedirect() {
        val next = checkedHttpsRedirect(base, "/cdn/file.bin")
        assertEquals("https://huggingface.co/cdn/file.bin", next.toString())
    }

    @Test
    fun acceptsPathRelativeRedirect() {
        val next = checkedHttpsRedirect(base, "other.bin")
        assertEquals("https://huggingface.co/some/model/resolve/abc123/other.bin", next.toString())
    }

    @Test
    fun acceptsUppercaseScheme() {
        val next = checkedHttpsRedirect(base, "HTTPS://cdn.example.com/file.bin")
        assertEquals("https", next.protocol)
    }

    @Test
    fun acceptsRedirectWithSurroundingWhitespace() {
        val next = checkedHttpsRedirect(base, "  https://cdn.example.com/file.bin  ")
        assertEquals("https", next.protocol)
    }

    // ---- checkedHttpsRedirect: rejected ----

    @Test
    fun rejectsHttpRedirect() {
        val e = assertThrows(IllegalStateException::class.java) {
            checkedHttpsRedirect(base, "http://cdn.example.com/file.bin")
        }
        assertTrue(e.message!!.contains("went to http:"))
    }

    @Test
    fun rejectsFileRedirect() {
        val e = assertThrows(IllegalStateException::class.java) {
            checkedHttpsRedirect(base, "file:///etc/passwd")
        }
        assertTrue(e.message!!.contains("went to file:"))
    }

    @Test
    fun rejectsFtpRedirect() {
        assertThrows(IllegalStateException::class.java) {
            checkedHttpsRedirect(base, "ftp://example.com/file.bin")
        }
    }

    @Test
    fun rejectsNullLocation() {
        val e = assertThrows(IllegalStateException::class.java) {
            checkedHttpsRedirect(base, null)
        }
        assertTrue(e.message!!.contains("no Location header"))
    }

    @Test
    fun rejectsEmptyLocation() {
        assertThrows(IllegalStateException::class.java) {
            checkedHttpsRedirect(base, "")
        }
    }

    @Test
    fun rejectsBlankLocation() {
        assertThrows(IllegalStateException::class.java) {
            checkedHttpsRedirect(base, "   ")
        }
    }

    // ---- checkNotOversized ----

    @Test
    fun allowsDownloadAtOrBelowExpectedSize() {
        checkNotOversized(100, 100, "model.bin") // exactly at the cap
        checkNotOversized(99, 100, "model.bin") // below the cap
        checkNotOversized(0, 0, "model.bin") // zero-byte boundary
    }

    @Test
    fun abortsWhenOverExpectedSize() {
        val e = assertThrows(IllegalStateException::class.java) {
            checkNotOversized(101, 100, "model.bin")
        }
        assertTrue(e.message!!.contains("model.bin"))
        assertTrue(e.message!!.contains("oversized"))
    }

    // ---- sha256Hex ----

    @Test
    fun sha256HexMatchesKnownVectors() {
        val digest = MessageDigest.getInstance("SHA-256")
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256Hex(digest))
        digest.update("abc".toByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex(digest))
    }
}
