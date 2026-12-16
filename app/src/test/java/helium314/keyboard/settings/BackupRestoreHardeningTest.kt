// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.utils.ExecutorUtils
import helium314.keyboard.settings.preferences.backupOrRestoreInFlight
import helium314.keyboard.settings.preferences.MAX_ENTRY_BYTES
import helium314.keyboard.settings.preferences.MAX_TOTAL_BYTES
import helium314.keyboard.settings.preferences.doRestore
import helium314.keyboard.settings.preferences.writeBackupZip
import helium314.keyboard.latin.R
import android.widget.Toast
import org.robolectric.shadows.ShadowToast
import helium314.keyboard.settings.preferences.runBackupToUri
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Open Keyboard (R7-1): pins for the backup crash / duplicate-settings fix.
 * - source-inspection pins: the duplicate top-level "Backup and restore" entry is gone from
 *   MainSettingsScreen, and BackupRestorePreference no longer blocks the main thread waiting
 *   for the background backup/restore work, plus the fixed device-protected renameTo.
 * - behavioural pins: the AtomicBoolean in-flight guard rejects an overlapping run, and
 *   runBackupToUri reports failures via the main looper and always clears the guard.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRestoreHardeningTest {

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private var testExecutor: ScheduledExecutorService? = null

    @Before
    fun setUp() {
        backupOrRestoreInFlight.set(false)
        // dedicated single-thread executor so the "background" work is deterministic and
        // does not interfere with the shared KEYBOARD executor used by other tests
        testExecutor = Executors.newSingleThreadScheduledExecutor()
        ExecutorUtils.setExecutorServiceForTests(testExecutor)
    }

    @After
    fun tearDown() {
        backupOrRestoreInFlight.set(false)
        ExecutorUtils.setExecutorServiceForTests(null)
        testExecutor?.shutdownNow()
        testExecutor = null
    }

    // ---- source-inspection pins -------------------------------------------------

    @Test
    fun mainSettingsScreenDropsDuplicateBackupEntry() {
        val source = findSourceFile(
            "java/helium314/keyboard/settings/screens/MainSettingsScreen.kt"
        ).readText()
        assertFalse(source.contains("Backup and restore"), "the duplicate top-level entry should be gone")
        assertTrue(source.contains("settings_screen_advanced"), "the Advanced entry must remain")
    }

    @Test
    fun backupRestorePreferenceNoLongerBlocksMainThread() {
        val source = findSourceFile(
            "java/helium314/keyboard/settings/preferences/BackupRestorePreference.kt"
        ).readText()
        assertFalse(source.contains("CountDownLatch"), "no latch should remain")
        assertFalse(source.contains(".await()"), "no main-thread await should remain")
        assertTrue(
            source.contains("deviceProtectedFilesDir.renameTo(deviceProtectedFilesDir2)"),
            "the device-protected renameTo typo fix must be present"
        )
        assertTrue(source.contains("backupOrRestoreInFlight"), "in-flight guard must be present")
        assertTrue(source.contains("Handler(Looper.getMainLooper())"), "UI callbacks must be posted to the main looper")
    }

    // ---- behavioural pins -------------------------------------------------------

    @Test
    fun inFlightGuardRejectsOverlappingRun() {
        backupOrRestoreInFlight.set(true) // simulate a backup/restore already running
        val errors = mutableListOf<String>()
        val bogusUri = Uri.fromFile(File(ctx.cacheDir, "r71-no-such-dir/backup.zip"))
        val start = System.currentTimeMillis()
        runBackupToUri(ctx, bogusUri, null, File(ctx.cacheDir, "r71-plain.tmp"), { errors.add(it) })
        val elapsed = System.currentTimeMillis() - start
        assertTrue(elapsed < 2_000, "guard path must return immediately, took ${elapsed}ms")
        pumpUntil(500) { errors.isNotEmpty() }
        assertTrue(errors.isEmpty(), "blocked run must not start work or report errors: $errors")
        assertTrue(backupOrRestoreInFlight.get(), "guard must stay set while a run is in flight")
    }

    @Test
    fun runBackupToUriReportsErrorViaMainLooperAndClearsGuard() {
        val errors = mutableListOf<String>()
        // a file:// URI whose parent directory does not exist -> openOutputStream throws
        val bogusUri = Uri.fromFile(File(ctx.cacheDir, "r71-no-such-dir/backup.zip"))
        runBackupToUri(ctx, bogusUri, null, File(ctx.cacheDir, "r71-plain.tmp"), { errors.add(it) })
        pumpUntil(10_000) { errors.isNotEmpty() }
        assertEquals(1, errors.size, "exactly one error expected, got: $errors")
        assertTrue(errors[0].startsWith("b"), "backup errors use the 'b' prefix, got: ${errors[0]}")
        assertFalse(backupOrRestoreInFlight.get(), "guard must be cleared when the run finishes")
    }

    // ---- R8-1 pins: 4 GB total cap + lifecycle toasts ---------------------------

    @Test
    fun r81CapConstantsPinned() {
        assertTrue(
            MAX_TOTAL_BYTES >= 4L * 1024 * 1024 * 1024,
            "MAX_TOTAL_BYTES must be at least 4 GB, got $MAX_TOTAL_BYTES"
        )
        assertEquals(256L * 1024 * 1024, MAX_ENTRY_BYTES, "MAX_ENTRY_BYTES must remain 256 MB")
    }

    @Test
    fun r81RoundTripWriteBackupZipToRestore() {
        val zipFile = File(ctx.cacheDir, "r81-roundtrip.zip")
        zipFile.outputStream().use { writeBackupZip(ctx, it) }
        ShadowToast.reset()
        val errors = mutableListOf<String>()
        doRestore(ctx, Uri.fromFile(zipFile), null, { errors.add(it) })
        pumpUntil(20_000) { errors.isNotEmpty() || !backupOrRestoreInFlight.get() }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(errors.isEmpty(), "round-trip must report zero errors, got: $errors")
        assertFalse(backupOrRestoreInFlight.get(), "guard must be cleared after the round-trip")
        assertTrue(
            ShadowToast.showedToast("Restoring backup\u2026"),
            "expected the 'Restoring backup...' lifecycle toast"
        )
        assertTrue(
            ShadowToast.showedToast(ctx.getString(R.string.backup_restored)),
            "expected the restore-success toast"
        )
    }

    @Test
    fun r81BackupToUriLifecycleToasts() {
        val target = File(ctx.cacheDir, "r81-backup.zip")
        val plainFile = File(ctx.cacheDir, "r81-plain.tmp")
        ShadowToast.reset()
        val errors = mutableListOf<String>()
        runBackupToUri(ctx, Uri.fromFile(target), null, plainFile, { errors.add(it) })
        pumpUntil(20_000) { errors.isNotEmpty() || !backupOrRestoreInFlight.get() }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(errors.isEmpty(), "backup must succeed, got: $errors")
        assertTrue(ShadowToast.showedToast("Saving backup\u2026"), "expected the 'Saving backup...' toast")
        assertTrue(ShadowToast.showedToast("Backup saved"), "expected the 'Backup saved' toast")
        assertEquals("Backup saved", ShadowToast.getTextOfLatestToast())
        assertEquals(Toast.LENGTH_LONG, ShadowToast.getLatestToast()?.getDuration())
    }

    @Test
    fun r81OverlappingGuardToasts() {
        backupOrRestoreInFlight.set(true) // simulate an in-flight run
        ShadowToast.reset()
        val errors = mutableListOf<String>()
        val bogusUri = Uri.fromFile(File(ctx.cacheDir, "r81-no-such-dir/backup.zip"))
        runBackupToUri(ctx, bogusUri, null, File(ctx.cacheDir, "r81-no-such.tmp"), { errors.add(it) })
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(
            ShadowToast.showedToast("Backup already in progress"),
            "blocked backup must toast 'Backup already in progress'"
        )
        assertEquals(Toast.LENGTH_SHORT, ShadowToast.getLatestToast()?.getDuration())
        doRestore(ctx, bogusUri, null, { errors.add(it) })
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(
            ShadowToast.showedToast("Backup or restore already in progress"),
            "blocked restore must toast 'Backup or restore already in progress'"
        )
        assertTrue(errors.isEmpty(), "blocked runs must not report errors: $errors")
        assertTrue(backupOrRestoreInFlight.get(), "guard must stay set while a run is in flight")
    }
    // ---- helpers -------------------------------------------------------------------

    /** Idle the Robolectric main looper repeatedly until [condition] holds or [timeoutMs] passes. */
    private fun pumpUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun findSourceFile(relative: String): File {
        for (base in listOf("src/main", "app/src/main")) {
            val f = File(base, relative)
            if (f.isFile) return f
        }
        throw AssertionError("Missing $relative (looked under src/main and app/src/main)")
    }
}