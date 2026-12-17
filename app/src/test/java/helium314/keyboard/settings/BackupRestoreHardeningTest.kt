// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.utils.ExecutorUtils
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.preferences.backupOrRestoreInFlight
import helium314.keyboard.settings.preferences.MAX_ENTRY_BYTES
import helium314.keyboard.settings.preferences.MAX_TOTAL_BYTES
import helium314.keyboard.settings.preferences.doRestore
import helium314.keyboard.settings.preferences.preserveNonBackupFiles
import helium314.keyboard.settings.preferences.writeBackupZip
import helium314.keyboard.settings.preferences.BackupProgressMode
import helium314.keyboard.settings.preferences.BackupProgressPhase
import helium314.keyboard.settings.preferences.BackupProgressState
import helium314.keyboard.settings.preferences.BackupProgressTracker
import helium314.keyboard.settings.preferences.formatBackupProgressStatus
import helium314.keyboard.latin.R
import android.widget.Toast
import org.robolectric.shadows.ShadowToast
import helium314.keyboard.settings.preferences.runBackupToUri
import helium314.keyboard.settings.preferences.BackupCrypto
import helium314.keyboard.settings.preferences.BackupScope
import helium314.keyboard.settings.preferences.estimateBackupScopeSizes
import helium314.keyboard.settings.preferences.inspectBackupZipScopes
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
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
        BackupProgressTracker.finish()
        BackupProgressTracker.onStateChangedForTests = null
        // dedicated single-thread executor so the "background" work is deterministic and
        // does not interfere with the shared KEYBOARD executor used by other tests
        testExecutor = Executors.newSingleThreadScheduledExecutor()
        ExecutorUtils.setExecutorServiceForTests(testExecutor)
    }

    @After
    fun tearDown() {
        backupOrRestoreInFlight.set(false)
        BackupProgressTracker.finish()
        BackupProgressTracker.onStateChangedForTests = null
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

    // ---- R9-1 pins: restore preserves all non-backup app data ----------------------

    @Test
    fun r91RestorePreservesAllNonBackupAppDataAndRevertsKeyboardPref() {
        val filesDir = ctx.filesDir
        fun seed(relative: String, content: String) {
            val f = File(filesDir, relative)
            f.parentFile?.mkdirs()
            f.writeText(content)
        }
        seed("books/demo.epub", "BOOK-CONTENT")
        seed("tts/kokoro/model.onnx", "KOKORO-MODEL")
        seed("voice-models/nemotron.bin", "NEMOTRON-BIN")
        seed("music/smart_playlists.json", "PLAYLIST-JSON")
        seed("chat/chats/1.json", "CHAT-JSON")
        seed("plugin-store.json", "PLUGIN-STORE")
        seed("blacklists/test.txt", "v1")
        ctx.prefs().edit().putBoolean("r91_test_key", true).commit()
        val zipFile = File(ctx.cacheDir, "r91-preserve.zip")
        zipFile.outputStream().use { writeBackupZip(ctx, it) }

        // mutate state after the backup: a clean restore must overwrite all of it
        ctx.prefs().edit().putBoolean("r91_test_key", false).commit()
        File(filesDir, "blacklists/test.txt").writeText("v2")
        File(filesDir, "blacklists/extra.txt").writeText("extra-not-in-backup")

        val errors = mutableListOf<String>()
        doRestore(ctx, Uri.fromFile(zipFile), null, { errors.add(it) })
        pumpUntil(20_000) { errors.isNotEmpty() || !backupOrRestoreInFlight.get() }
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(errors.isEmpty(), "restore must report zero errors, got: $errors")
        assertFalse(backupOrRestoreInFlight.get(), "guard must be cleared after the restore")
        assertEquals("BOOK-CONTENT", File(filesDir, "books/demo.epub").readText(), "books/ must survive the restore")
        assertEquals("KOKORO-MODEL", File(filesDir, "tts/kokoro/model.onnx").readText(), "tts/ must survive the restore")
        assertEquals("NEMOTRON-BIN", File(filesDir, "voice-models/nemotron.bin").readText(), "voice-models/ must survive the restore")
        assertEquals("PLAYLIST-JSON", File(filesDir, "music/smart_playlists.json").readText(), "music/ must survive the restore")
        assertEquals("CHAT-JSON", File(filesDir, "chat/chats/1.json").readText(), "chat/ must survive the restore")
        assertEquals("PLUGIN-STORE", File(filesDir, "plugin-store.json").readText(), "plugin-store.json must survive the restore")
        assertTrue(ctx.prefs().getBoolean("r91_test_key", false), "the backed-up pref must be restored")
        assertEquals("v1", File(filesDir, "blacklists/test.txt").readText(), "backup-managed file must be restored from the zip")
        assertFalse(File(filesDir, "blacklists/extra.txt").exists(), "post-backup backup-pattern file must not be resurrected")
    }

    @Test
    fun r91RestoreRollbackOnCorruptZipPreservesEverything() {
        val filesDir = ctx.filesDir
        fun seed(relative: String, content: String) {
            val f = File(filesDir, relative)
            f.parentFile?.mkdirs()
            f.writeText(content)
        }
        seed("books/keep.epub", "KEEP-EPUB")
        seed("blacklists/keep.txt", "KEEP-TXT")
        ctx.prefs().edit().putBoolean("r91_keep", true).commit()

        val corrupt = File(ctx.cacheDir, "r91-corrupt.zip")
        corrupt.writeText("not a valid zip")

        val errors = mutableListOf<String>()
        doRestore(ctx, Uri.fromFile(corrupt), null, { errors.add(it) })
        pumpUntil(20_000) { errors.isNotEmpty() && !backupOrRestoreInFlight.get() }
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, errors.size, "exactly one restore error expected, got: $errors")
        assertTrue(errors[0].startsWith("r"), "restore errors use the 'r' prefix, got: ${errors[0]}")
        assertFalse(backupOrRestoreInFlight.get(), "guard must be cleared after the failed restore")
        assertEquals("KEEP-EPUB", File(filesDir, "books/keep.epub").readText(), "non-backup data must survive the rollback")
        assertEquals("KEEP-TXT", File(filesDir, "blacklists/keep.txt").readText(), "backup-managed data must survive the rollback")
        assertTrue(ctx.prefs().getBoolean("r91_keep", false), "prefs must be rolled back to their pre-restore values")
    }

    @Test
    fun r91PreserveNonBackupFilesMovesOnlyNonBackupDataAndNeverOverwrites() {
        val base = File(ctx.cacheDir, "r91-preserve-unit")
        val oldDir = File(base, "old")
        val newDir = File(base, "new")
        fun seedOld(relative: String, content: String) {
            val f = File(oldDir, relative)
            f.parentFile?.mkdirs()
            f.writeText(content)
        }
        seedOld("books/demo.epub", "OLD-BOOK")
        seedOld("plain.txt", "OLD-PLAIN")
        seedOld("blacklists/b1.txt", "OLD-BLACKLIST")
        seedOld("design_background.png", "OLD-BG")
        seedOld("clipboard/c1.txt", "OLD-CLIP")
        seedOld("sticker-packs/p1/a.webp", "OLD-STICKER")
        val restoredPlain = File(newDir, "plain.txt")
        restoredPlain.parentFile?.mkdirs()
        restoredPlain.writeText("RESTORED-PLAIN")

        preserveNonBackupFiles(oldDir, newDir)

        assertEquals("OLD-BOOK", File(newDir, "books/demo.epub").readText(), "non-backup directory must be moved")
        assertEquals("RESTORED-PLAIN", File(newDir, "plain.txt").readText(), "existing restored file must not be overwritten")
        assertFalse(File(newDir, "blacklists/b1.txt").exists(), "backup-managed blacklist file must not be moved")
        assertFalse(File(newDir, "design_background.png").exists(), "backup-managed design background must not be moved")
        assertFalse(File(newDir, "clipboard/c1.txt").exists(), "backup-managed clipboard file must not be moved")
        assertFalse(File(newDir, "sticker-packs/p1/a.webp").exists(), "backup-managed sticker pack must not be moved")
    }
    // ---- R9-2 pins: live backup/restore progress dialog --------------------------------

    @Test
    fun r92BackupProgressTransitionsStartUpdateAndFinish() {
        val filesDir = ctx.filesDir
        val seedFile = File(filesDir, "blacklists" + File.separator + "p.txt")
        seedFile.parentFile?.mkdirs()
        seedFile.writeText("r92-progress")
        val recorded = mutableListOf<BackupProgressState>()
        BackupProgressTracker.onStateChangedForTests = { recorded.add(it) }
        val target = File(ctx.cacheDir, "r92-backup.zip")
        val plainFile = File(ctx.cacheDir, "r92-plain.tmp")
        val errors = mutableListOf<String>()
        runBackupToUri(ctx, Uri.fromFile(target), null, plainFile, { errors.add(it) })
        pumpUntil(20_000) { errors.isNotEmpty() || !backupOrRestoreInFlight.get() }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(errors.isEmpty(), "backup must succeed, got: $errors")
        assertTrue(recorded.any { it.active && it.mode == BackupProgressMode.BACKUP }, "an active BACKUP state must be published")
        assertTrue(recorded.any { it.active && it.phase == BackupProgressPhase.PACKING }, "a PACKING state must be published")
        assertFalse(BackupProgressTracker.current.active, "tracker must be inactive after the run")
    }

    @Test
    fun r92RestoreProgressTransitionsStartUpdateAndFinish() {
        val filesDir = ctx.filesDir
        val seedFile = File(filesDir, "blacklists" + File.separator + "r.txt")
        seedFile.parentFile?.mkdirs()
        seedFile.writeText("r92-restore")
        val zipFile = File(ctx.cacheDir, "r92-restore.zip")
        zipFile.outputStream().use { writeBackupZip(ctx, it) }
        val recorded = mutableListOf<BackupProgressState>()
        BackupProgressTracker.onStateChangedForTests = { recorded.add(it) }
        val errors = mutableListOf<String>()
        doRestore(ctx, Uri.fromFile(zipFile), null, { errors.add(it) })
        pumpUntil(20_000) { errors.isNotEmpty() || !backupOrRestoreInFlight.get() }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(errors.isEmpty(), "restore must succeed, got: $errors")
        assertTrue(recorded.any { it.active && it.mode == BackupProgressMode.RESTORE }, "an active RESTORE state must be published")
        assertTrue(recorded.any { it.active && it.phase == BackupProgressPhase.RESTORING }, "a RESTORING state must be published")
        assertFalse(BackupProgressTracker.current.active, "tracker must be inactive after the run")
    }

    @Test
    fun r92ProgressResetsToInactiveOnBackupAndRestoreErrors() {
        val errors = mutableListOf<String>()
        val bogusUri = Uri.fromFile(File(ctx.cacheDir, "r92-no-such-dir" + File.separator + "backup.zip"))
        runBackupToUri(ctx, bogusUri, null, File(ctx.cacheDir, "r92-plain.tmp"), { errors.add(it) })
        pumpUntil(10_000) { errors.isNotEmpty() && !backupOrRestoreInFlight.get() }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, errors.size, "exactly one backup error expected, got: $errors")
        assertTrue(errors[0].startsWith("b"), "backup errors use the 'b' prefix, got: ${errors[0]}")
        assertFalse(BackupProgressTracker.current.active, "tracker must be inactive after a failed backup")

        val corrupt = File(ctx.cacheDir, "r92-corrupt.zip")
        corrupt.writeText("not a valid zip")
        val restoreErrors = mutableListOf<String>()
        doRestore(ctx, Uri.fromFile(corrupt), null, { restoreErrors.add(it) })
        pumpUntil(10_000) { restoreErrors.isNotEmpty() && !backupOrRestoreInFlight.get() }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, restoreErrors.size, "exactly one restore error expected, got: $restoreErrors")
        assertTrue(restoreErrors[0].startsWith("r"), "restore errors use the 'r' prefix, got: ${restoreErrors[0]}")
        assertFalse(BackupProgressTracker.current.active, "tracker must be inactive after a failed restore")

        assertEquals(
            "Packing files: 1 / 2 (2 KB)",
            formatBackupProgressStatus(BackupProgressState(active = true, mode = BackupProgressMode.BACKUP, phase = BackupProgressPhase.PACKING, filesDone = 1, filesTotal = 2, bytesDone = 2048))
        )
        assertEquals(
            "Encrypting backup\u2026",
            formatBackupProgressStatus(BackupProgressState(active = true, mode = BackupProgressMode.BACKUP, phase = BackupProgressPhase.ENCRYPTING))
        )
        assertEquals(
            "Decrypting backup\u2026",
            formatBackupProgressStatus(BackupProgressState(active = true, mode = BackupProgressMode.RESTORE, phase = BackupProgressPhase.DECRYPTING))
        )
        assertEquals(
            "Restoring files: 3 files (1 MB)",
            formatBackupProgressStatus(BackupProgressState(active = true, mode = BackupProgressMode.RESTORE, phase = BackupProgressPhase.RESTORING, filesDone = 3, filesTotal = 0, bytesDone = 1024 * 1024))
        )
    }

    // ---- R10-1: selective backup & restore scopes ---------------------------------

    @Test
    fun r101SelectiveBackupIncludesOnlyCheckedScopesAndExcludesModels() {
        val filesDir = ctx.filesDir
        fun seed(relative: String, content: String) { val f = File(filesDir, relative); f.parentFile?.mkdirs(); f.writeText(content) }
        seed("reader/book1.epub", "BOOK-1")
        seed("chat/chats/1.json", "CHAT-1")
        seed("music/playlists.json", "PLAYLIST-1")
        seed("music/podcast_dl/ep1.mp3", "PODCAST-EP1")
        seed("image_maker_gallery/pic.png", "PIC-1")
        seed("tts-models/kokoro-v1/m.onnx", "MODEL-1")
        seed("voice-models/n.bin", "VOICE-1")
        seed("blacklists/b.txt", "BLACKLIST-1")
        val zipFile = File(ctx.cacheDir, "r101-selective-backup.zip")
        zipFile.outputStream().use { writeBackupZip(ctx, it, setOf(BackupScope.KEYBOARD, BackupScope.OPEN_READ)) }
        val present = mutableSetOf<String>()
        ZipInputStream(zipFile.inputStream()).use { zip -> var entry = zip.nextEntry; while (entry != null) { present.add(entry.name.replace('\\', '/')); entry = zip.nextEntry } }
        assertTrue("blacklists/b.txt" in present, "KEYBOARD scope file must be present")
        assertTrue("preferences.json" in present, "KEYBOARD prefs must be present")
        assertTrue("reader/book1.epub" in present, "OPEN_READ scope file must be present")
        assertFalse("chat/chats/1.json" in present, "OPEN_CHAT scope file must be excluded")
        assertFalse("music/playlists.json" in present, "OPEN_WAVES scope file must be excluded")
        assertFalse("music/podcast_dl/ep1.mp3" in present, "music/podcast_dl must be excluded")
        assertFalse("image_maker_gallery/pic.png" in present, "IMAGE_MAKER scope file must be excluded")
        assertFalse("tts-models/kokoro-v1/m.onnx" in present, "tts-models must be excluded")
        assertFalse("voice-models/n.bin" in present, "voice-models must be excluded")
    }

    @Test
    fun r101SelectiveRestoreReplacesCheckedScopesAndPreservesUncheckedScopes() {
        val filesDir = ctx.filesDir
        fun seed(relative: String, content: String) { val f = File(filesDir, relative); f.parentFile?.mkdirs(); f.writeText(content) }
        seed("reader/book1.epub", "BOOK-V1")
        seed("chat/chats/1.json", "CHAT-V1")
        seed("tts-models/kokoro-v1/m.onnx", "MODEL")
        ctx.prefs().edit().putBoolean("r101_k", true).commit()
        val zipFile = File(ctx.cacheDir, "r101-selective-restore.zip")
        zipFile.outputStream().use { writeBackupZip(ctx, it, setOf(BackupScope.KEYBOARD, BackupScope.OPEN_READ, BackupScope.OPEN_CHAT)) }
        File(filesDir, "reader/book1.epub").delete()
        File(filesDir, "chat/chats/1.json").writeText("CHAT-V2")
        ctx.prefs().edit().putBoolean("r101_k", false).commit()
        val errors = mutableListOf<String>()
        doRestore(ctx, Uri.fromFile(zipFile), null, { errors.add(it) }, setOf(BackupScope.KEYBOARD, BackupScope.OPEN_READ))
        pumpUntil(20_000) { errors.isNotEmpty() || !backupOrRestoreInFlight.get() }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(errors.isEmpty(), "restore must report zero errors, got: $errors")
        assertEquals("BOOK-V1", File(filesDir, "reader/book1.epub").readText(), "OPEN_READ scope must be restored")
        assertTrue(ctx.prefs().getBoolean("r101_k", false), "KEYBOARD prefs must be restored")
        assertEquals("CHAT-V2", File(filesDir, "chat/chats/1.json").readText(), "OPEN_CHAT scope must be preserved")
        assertEquals("MODEL", File(filesDir, "tts-models/kokoro-v1/m.onnx").readText(), "null-scope model must be preserved")
    }

    @Test
    fun r101InspectBackupZipScopesDetectsPresentScopesUnlockedAndLocked() {
        val filesDir = ctx.filesDir
        fun seed(relative: String, content: String) { val f = File(filesDir, relative); f.parentFile?.mkdirs(); f.writeText(content) }
        seed("reader/book1.epub", "BOOK-1")
        seed("blacklists/b.txt", "BLACKLIST-1")
        val zipFile = File(ctx.cacheDir, "r101-inspect.zip")
        zipFile.outputStream().use { writeBackupZip(ctx, it, setOf(BackupScope.KEYBOARD, BackupScope.OPEN_READ)) }
        val unlockedScopes = inspectBackupZipScopes({ zipFile.inputStream() }, null)
        assertEquals(setOf(BackupScope.KEYBOARD, BackupScope.OPEN_READ), unlockedScopes, "unlocked inspection must detect the scoped files")
        val lockedFile = File(ctx.cacheDir, "r101-inspect-locked.zip")
        lockedFile.outputStream().use { out -> BackupCrypto.encrypt(zipFile, out, "secret123".toCharArray()) }
        val decryptedOut = File(ctx.cacheDir, "r101-inspect-decrypted.zip")
        val lockedScopes = inspectBackupZipScopes({ lockedFile.inputStream() }, "secret123".toCharArray(), decryptedOut)
        assertEquals(setOf(BackupScope.KEYBOARD, BackupScope.OPEN_READ), lockedScopes, "locked inspection must detect the scoped files")
        assertTrue(decryptedOut.isFile, "the decrypted output file must be written")
    }

    @Test
    fun r101RestoreOnlyOpenReadSkipsMissingDbAndPreservesKeyboardPrefs() {
        val filesDir = ctx.filesDir
        fun seed(relative: String, content: String) { val f = File(filesDir, relative); f.parentFile?.mkdirs(); f.writeText(content) }
        seed("reader/only.epub", "ONLY-BOOK")
        val zipFile = File(ctx.cacheDir, "r101-openread-only.zip")
        zipFile.outputStream().use { writeBackupZip(ctx, it, setOf(BackupScope.OPEN_READ)) }
        ctx.prefs().edit().putString("r101_pref", "keep-me").commit()
        File(filesDir, "reader/only.epub").delete()
        val errors = mutableListOf<String>()
        doRestore(ctx, Uri.fromFile(zipFile), null, { errors.add(it) }, setOf(BackupScope.OPEN_READ))
        pumpUntil(20_000) { errors.isNotEmpty() || !backupOrRestoreInFlight.get() }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(errors.isEmpty(), "restore must report zero errors, got: $errors")
        assertEquals("ONLY-BOOK", File(filesDir, "reader/only.epub").readText(), "OPEN_READ file must be restored")
        assertEquals("keep-me", ctx.prefs().getString("r101_pref", null), "KEYBOARD prefs must be untouched")
    }

    @Test
    fun r102EstimateBackupScopeSizesCalculatesPerScopeBytesAndIgnoresModels() {
        // Clean files dir so sizes are deterministic (Robolectric app data may contain other files).
        val filesDir = ctx.filesDir!!
        filesDir.deleteRecursively()
        filesDir.mkdirs()
        fun seedBytes(relative: String, size: Int) {
            val f = File(filesDir, relative)
            f.parentFile?.mkdirs()
            f.writeBytes(ByteArray(size) { 'x'.code.toByte() })
        }
        seedBytes("reader/a.epub", 100)
        seedBytes("chat/c.json", 200)
        seedBytes("music/playlists.json", 300)
        seedBytes("music/podcast_dl/big.mp3", 9999)
        seedBytes("tts-models/kokoro-v1/m.onnx", 8888)
        seedBytes("image_maker_gallery/g.png", 400)
        val sizes = estimateBackupScopeSizes(ctx)
        assertEquals(100L, sizes.getValue(BackupScope.OPEN_READ))
        assertEquals(200L, sizes.getValue(BackupScope.OPEN_CHAT))
        // strict equality proves the 9999-byte podcast_dl file is excluded from OPEN_WAVES
        assertEquals(300L, sizes.getValue(BackupScope.OPEN_WAVES))
        assertEquals(400L, sizes.getValue(BackupScope.IMAGE_MAKER))
        // tts-models is not counted in any scope (no scope absorbed the 8888-byte model)
        assertFalse(sizes.values.any { it >= 8888L })
    }

    @Test
    fun r102PreDecryptedRestoreSkipsSecondDecryptAndDeletesTempFile() {
        val filesDir = ctx.filesDir!!
        filesDir.deleteRecursively()
        filesDir.mkdirs()
        // Seed the source file, then write a valid zip DIRECTLY to the inspect temp file.
        val preEpub = File(filesDir, "reader/pre.epub")
        preEpub.parentFile?.mkdirs()
        preEpub.writeText("PRE-DEC")
        val tempFile = File(ctx.cacheDir, "r102-inspect.tmp")
        tempFile.outputStream().use { writeBackupZip(ctx, it, setOf(BackupScope.OPEN_READ)) }
        val errors = mutableListOf<String>()
        // Bogus uri: doRestore must never open it because the pre-decrypted file is reused.
        doRestore(ctx, Uri.fromFile(File(ctx.cacheDir, "r102-no-such-dir/backup.zip")), null, { errors.add(it) },
            setOf(BackupScope.OPEN_READ), tempFile)
        pumpUntil(20_000) { errors.isNotEmpty() || !backupOrRestoreInFlight.get() }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(errors.isEmpty())
        assertEquals("PRE-DEC", File(filesDir, "reader/pre.epub").readText())
        // Temp file deleted in doRestore's finally block.
        assertFalse(tempFile.exists())
        assertFalse(backupOrRestoreInFlight.get())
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