// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import helium314.keyboard.settings.preferences.AutoBackup
import helium314.keyboard.settings.preferences.BackupCrypto
import helium314.keyboard.settings.preferences.backupFilePatterns
import helium314.keyboard.settings.preferences.copyStreamCapped
import helium314.keyboard.settings.preferences.deviceProtectedWalkIsDuplicate
import helium314.keyboard.settings.preferences.readBytesCapped
import helium314.keyboard.settings.preferences.restoreEntryToDir
import helium314.keyboard.settings.preferences.writeBackupZip
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Open Keyboard (Job 2c, settings-backup-hardening): tests for the new hardening guards only.
 * Characterised pre-existing behaviour lives in SettingsBackupUnitTest; this file covers the
 * zip-bomb caps (copyStreamCapped/readBytesCapped/per-entry cap), base-dir rejection,
 * prefsForEntry ".." hardening, the duplicate device-protected dir-walk fix, the AtomicBoolean
 * guard in AutoBackup.runNow, and the zeroing path in BackupCrypto.keys().
 */
@RunWith(RobolectricTestRunner::class)
class SettingsBackupHardeningTest {

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun resetAutoBackupRunning() {
        // AutoBackup is an object whose state survives across Robolectric test methods.
        AutoBackup::class.java.getDeclaredField("running").apply { isAccessible = true }
            .let { (it.get(null) as AtomicBoolean).set(false) }
    }

    // ---- helpers ----

    private fun tempFile(prefix: String): File =
        File.createTempFile(prefix, ".bin").apply { deleteOnExit() }

    private fun tempDir(): File =
        tempFile("obrh").apply { delete(); mkdirs() }

    /** Build an in-memory zip and hand back a ZipInputStream over it. */
    private fun zipOf(vararg entries: Pair<String, ByteArray>): ZipInputStream {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { z ->
            for ((name, content) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(content)
                z.closeEntry()
            }
        }
        return ZipInputStream(ByteArrayInputStream(baos.toByteArray()))
    }

    private fun autoBackupPrefs(): android.content.SharedPreferences =
        ctx.getSharedPreferences(AutoBackup.PREFS, Context.MODE_PRIVATE)

    // ---- zip-bomb caps: copyStreamCapped ----

    @Test
    fun copyStreamCappedSucceedsUnderAndExactlyAtCap() {
        val data = ByteArray(1000) { (it % 251).toByte() }
        val out = ByteArrayOutputStream()
        assertEquals(1000L, copyStreamCapped(ByteArrayInputStream(data), out, 1000)) // exactly at cap
        assertContentEquals(data, out.toByteArray())
        val small = data.copyOf(500)
        val out2 = ByteArrayOutputStream()
        assertEquals(500L, copyStreamCapped(ByteArrayInputStream(small), out2, 1000)) // under cap
        assertContentEquals(small, out2.toByteArray())
    }

    @Test
    fun copyStreamCappedThrowsOverCap() {
        val data = ByteArray(1001)
        val ex = assertFailsWith<IOException> {
            copyStreamCapped(ByteArrayInputStream(data), ByteArrayOutputStream(), 1000)
        }
        assertTrue(ex.message!!.contains("too large"), "unexpected message: ${ex.message}")
    }

    // ---- zip-bomb caps: readBytesCapped (MINOR-1, prefs JSON reads) ----

    @Test
    fun readBytesCappedReturnsAllUnderCap() {
        val data = ByteArray(2048) { (it % 199).toByte() }
        val bytes = readBytesCapped(ByteArrayInputStream(data), 4096)
        assertContentEquals(data, bytes)
        val exact = readBytesCapped(ByteArrayInputStream(data), 2048)
        assertContentEquals(data, exact)
    }

    @Test
    fun readBytesCappedThrowsOverCap() {
        assertFailsWith<IOException> { readBytesCapped(ByteArrayInputStream(ByteArray(2048)), 1024) }
    }

    // ---- restoreEntryToDir: per-entry cap + copy count + base-dir rejection ----

    @Test
    fun restoreEntryToDirEnforcesPerEntryCap() {
        val base = tempDir()
        val data = ByteArray(2000)
        val name = "dicts${File.separator}big${File.separator}user.dict"

        // over cap -> IOException from copyStreamCapped
        val zip1 = zipOf(name to data)
        zip1.nextEntry
        assertFailsWith<IOException> { restoreEntryToDir(zip1, base, name, maxBytes = 1000) }

        // under cap -> copies the entry and reports the byte count
        val zip2 = zipOf(name to data)
        zip2.nextEntry
        assertEquals(2000L, restoreEntryToDir(zip2, base, name, maxBytes = 4000))
        assertContentEquals(data, File(base, name).readBytes())
    }

    @Test
    fun restoreEntryToDirRejectsBaseDirItselfAndReportsCopiedCount() {
        val base = tempDir()
        val zip = zipOf("." to "x".toByteArray())
        zip.nextEntry
        assertEquals(-1L, restoreEntryToDir(zip, base, "."))
        assertEquals(-1L, restoreEntryToDir(ZipInputStream(ByteArrayInputStream(ByteArray(0))), base, ""))
    }

    // ---- prefsForEntry: ".." rejected anywhere ----

    @Test
    fun prefsForEntryRejectsDotDotAnywhere() {
        assertNull(BackupCrypto.prefsForEntry(ctx, "extra_prefs/../../x.json"))
        assertNull(BackupCrypto.prefsForEntry(ctx, "extra_prefs_dp/../..//x.json"))
        assertNull(BackupCrypto.prefsForEntry(ctx, "other/.."))
        // valid entries still resolve
        assertNotNull(BackupCrypto.prefsForEntry(ctx, "extra_prefs/foo.json"))
        assertNotNull(BackupCrypto.prefsForEntry(ctx, "extra_prefs_dp/foo.json"))
    }

    // ---- duplicate dir-walk fix ----

    @Test
    fun deviceProtectedWalkIsDuplicateDetectsSameDir() {
        val a = tempDir()
        val b = tempDir()
        assertTrue(deviceProtectedWalkIsDuplicate(a, a))
        assertTrue(deviceProtectedWalkIsDuplicate(a, File(a.absolutePath))) // same path, different File
        assertFalse(deviceProtectedWalkIsDuplicate(a, b))
        assertFalse(deviceProtectedWalkIsDuplicate(File(a.absolutePath, "sub"), b))
    }

    @Test
    fun writeBackupZipHasNoDuplicateEntryNames() {
        if (runCatching { backupFilePatterns }.getOrNull() == null) {
            // Windows-only pattern bug (characterised in SettingsBackupUnitTest); skip here.
            return
        }
        val baos = ByteArrayOutputStream()
        writeBackupZip(ctx, baos)
        val names = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(baos.toByteArray())).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                names += e.name
                z.readBytes()
            }
        }
        assertTrue(names.isNotEmpty(), "backup zip should contain at least the two prefs files")
        assertEquals(names.size, names.distinct().size, "duplicate entry names in backup zip: $names")
        // When the two files dirs coincide, the unprotected/ walk must be skipped entirely.
        if (deviceProtectedWalkIsDuplicate(ctx.filesDir, DeviceProtectedUtils.getFilesDir(ctx))) {
            assertTrue(names.none { it.startsWith("unprotected${File.separator}") },
                "unprotected/ entries present despite duplicate dirs: $names")
        }
    }

    // ---- AutoBackup: AtomicBoolean guard ----

    @Test
    fun autoBackupRunNowSkippedWhenRunningFlagHeld() {
        autoBackupPrefs().edit()
            .putString("file", "content://dummy/backup.zip")
            .putLong("last", 0L)
            .commit()
        val running = AutoBackup::class.java.getDeclaredField("running").apply { isAccessible = true }
            .get(null) as AtomicBoolean
        assertTrue(running.compareAndSet(false, true), "precondition: running should be false")
        // Simulate an in-flight backup: runNow's CAS must fail and return without a thread,
        // without touching "last"/"error" and without resetting the flag we hold.
        AutoBackup.runNow(ctx)
        Thread.sleep(300)
        assertEquals(0L, AutoBackup.lastBackup(ctx))
        assertNull(AutoBackup.lastError(ctx))
        assertTrue(running.get(), "runNow must not clear a flag it did not acquire")
        running.set(false)
        autoBackupPrefs().edit().clear().commit()
    }

    // ---- BackupCrypto.keys(): zeroing path produces working keys ----

    @Test
    fun backupCryptoKeysProducesAesAndHmacKeys() {
        val m = BackupCrypto::class.java.getDeclaredMethod("keys", CharArray::class.java, ByteArray::class.java)
        m.isAccessible = true
        val result = m.invoke(BackupCrypto, "pw".toCharArray(), ByteArray(16))
        @Suppress("UNCHECKED_CAST")
        val pair = result as Pair<SecretKeySpec, SecretKeySpec>
        assertEquals("AES", pair.first.algorithm)
        assertEquals("HmacSHA256", pair.second.algorithm)
        // PBKDF2 is deterministic: repeated calls (each zeroing its own buffer) agree.
        val again = m.invoke(BackupCrypto, "pw".toCharArray(), ByteArray(16)) as Pair<*, *>
        assertContentEquals(pair.first.encoded, (again.first as SecretKeySpec).encoded)
        assertContentEquals(pair.second.encoded, (again.second as SecretKeySpec).encoded)
    }

}