// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.AppProfiles
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.settings.preferences.AutoBackup
import helium314.keyboard.settings.preferences.BackupCrypto
import helium314.keyboard.settings.preferences.backupFilePatterns
import helium314.keyboard.settings.preferences.putAllFromMap
import helium314.keyboard.settings.preferences.restoreEntryToDir
import helium314.keyboard.settings.preferences.writeBackupZip
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.PatternSyntaxException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Deterministic JVM safety net for the settings/backup code (spec-settings-backup-tests.md).
 *
 * Covers BackupCrypto (AES-256-CBC + HMAC-SHA256 encrypt-then-MAC format), AutoBackup's
 * preference accessors and guard paths (no AndroidKeyStore file I/O beyond runCatching),
 * BackupRestorePreference's zip-restore path (nested entries, zip-slip rejection) and the
 * backupFilePatterns match/reject lists, plus AppProfiles' per-app preference wrapping.
 *
 * Job 2c (settings-backup-hardening) updated the characterised behaviours to the hardened
 * ones: zip-bomb caps, key zeroing, AutoBackup.running as AtomicBoolean, and
 * restoreEntryToDir rejecting base-dir entries and returning the copied byte count.
 */
@RunWith(RobolectricTestRunner::class)
class SettingsBackupUnitTest {

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private val password = "correct horse battery staple".toCharArray()

    private val weekMs = 7L * 24 * 60 * 60 * 1000

    /**
     * AppProfiles and AutoBackup are Kotlin objects whose state survives across Robolectric test
     * methods (the class loader is shared), so reset the persistent fields before every test.
     */
    @Before
    fun resetSingletons() {
        for (name in listOf("active", "editing", "storeCache", "wrapped", "lastUsed", "editingOwner"))
            AppProfiles::class.java.getDeclaredField(name).apply { isAccessible = true }.set(null, null)
        AutoBackup::class.java.getDeclaredField("running").apply { isAccessible = true }
            .let { (it.get(null) as AtomicBoolean).set(false) }
    }

    // ---- helpers ----

    private fun tempFile(prefix: String): File =
        File.createTempFile(prefix, ".bin").apply { deleteOnExit() }

    private fun encryptToBytes(plain: ByteArray): ByteArray {
        val f = tempFile("enc-plain").apply { writeBytes(plain) }
        val out = ByteArrayOutputStream()
        BackupCrypto.encrypt(f, out, password.copyOf())
        return out.toByteArray()
    }

    private fun decryptBytes(cipher: ByteArray): ByteArray {
        val out = tempFile("dec-plain")
        BackupCrypto.decrypt({ cipher.inputStream() }, out, password.copyOf())
        return out.readBytes()
    }

    /** Build an in-memory zip and hand back a ZipInputStream over it. */
    private fun zipOf(vararg entries: Pair<String, String>): ZipInputStream {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { z ->
            for ((name, content) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(content.toByteArray())
                z.closeEntry()
            }
        }
        return ZipInputStream(ByteArrayInputStream(baos.toByteArray()))
    }

    private fun autoBackupPrefs(): SharedPreferences =
        ctx.getSharedPreferences(AutoBackup.PREFS, Context.MODE_PRIVATE)

    // ---- BackupCrypto ----

    @Test
    fun encryptDecryptRoundTripSmallPayload() {
        val plain = "hello open keyboard".toByteArray()
        val cipher = encryptToBytes(plain)
        // magic + salt(16) + iv(16) + ciphertext + tag(32)
        assertTrue(cipher.size > plain.size + 10 + 32 + 32)
        assertContentEquals(plain, decryptBytes(cipher))
    }

    @Test
    fun encryptDecryptRoundTripEmptyPayload() {
        val cipher = encryptToBytes(ByteArray(0))
        assertContentEquals(ByteArray(0), decryptBytes(cipher))
    }

    @Test
    fun encryptDecryptRoundTripMultiBlockPayload() {
        // 200 KiB: many AES blocks, exercises the streaming copy path
        val plain = ByteArray(200 * 1024) { (it % 251).toByte() }
        val cipher = encryptToBytes(plain)
        assertContentEquals(plain, decryptBytes(cipher))
    }

    @Test
    fun twoEncryptionsOfSamePlaintextDifferFreshSaltAndIv() {
        val plain = "same input".toByteArray()
        val a = encryptToBytes(plain)
        val b = encryptToBytes(plain)
        assertFalse(a.contentEquals(b), "encrypt() must use a fresh salt and IV every time")
        // and both still decrypt to the same plaintext
        assertContentEquals(plain, decryptBytes(a))
        assertContentEquals(plain, decryptBytes(b))
    }

    @Test
    fun wrongPasswordThrowsWrongPassword() {
        val cipher = encryptToBytes("secret".toByteArray())
        val wrong = "definitely not it".toCharArray()
        assertFailsWith<BackupCrypto.WrongPassword> {
            val out = tempFile("dec-wrong")
            BackupCrypto.decrypt({ cipher.inputStream() }, out, wrong.copyOf())
        }
    }

    @Test
    fun tamperedTagThrowsWrongPassword() {
        val cipher = encryptToBytes("payload".toByteArray()).apply { this[size - 1] = (this[size - 1] + 1).toByte() }
        assertFailsWith<BackupCrypto.WrongPassword> { decryptBytes(cipher) }
    }

    @Test
    fun tamperedCiphertextThrowsWrongPasswordEncryptThenMac() {
        // flip a byte inside the encrypted body: with encrypt-then-MAC the HMAC check must fail
        // even though decryption of the body itself would "succeed"
        val bodyStart = "OKBACKUP1\n".toByteArray().size + 32 // MAGIC is private; hardcoded to match
        val cipher = encryptToBytes("0123456789".toByteArray()).apply { this[bodyStart + 3] = (this[bodyStart + 3] + 1).toByte() }
        assertFailsWith<BackupCrypto.WrongPassword> { decryptBytes(cipher) }
    }

    @Test
    fun truncatedFileThrowsWrongPassword() {
        val cipher = encryptToBytes("payload that is definitely longer than ten bytes".toByteArray())
        val truncated = cipher.copyOf(cipher.size - 10) // lose part of the 32-byte tag
        assertFailsWith<BackupCrypto.WrongPassword> { decryptBytes(truncated) }
    }

    @Test
    fun shortHeaderThrowsWrongPassword() {
        val cipher = encryptToBytes("payload".toByteArray())
        // 50 bytes: header (magic+salt+iv = 42) reads, but bodyEnd = 50 - 32 = 18 < 42
        val tooShortBody = cipher.copyOf(50)
        assertFailsWith<BackupCrypto.WrongPassword> { decryptBytes(tooShortBody) }
        // 20 bytes: not even the header fits
        val tooShortHeader = cipher.copyOf(20)
        assertFailsWith<BackupCrypto.WrongPassword> { decryptBytes(tooShortHeader) }
    }

    @Test
    fun isLockedTrueForEncryptedFile() {
        val cipher = encryptToBytes("locked".toByteArray())
        assertTrue(BackupCrypto.isLocked(cipher.inputStream()))
    }

    @Test
    fun isLockedFalseForPlainZip() {
        // Feed a plain (unencrypted) zip file's raw bytes to isLocked. Note the raw zip
        // bytes must be built directly; reading from a ZipInputStream without nextEntry()
        // yields nothing, and reading after nextEntry() yields entry CONTENTS, not the zip.
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { z ->
            z.putNextEntry(ZipEntry("a.txt"))
            z.write("hi".toByteArray())
            z.closeEntry()
        }
        val zip = baos.toByteArray()
        assertTrue(zip.size > 4)
        assertFalse(BackupCrypto.isLocked(zip.inputStream()))
    }

    @Test
    fun isLockedFalseForEmptyAndPartialHeader() {
        assertFalse(BackupCrypto.isLocked(ByteArrayInputStream(ByteArray(0))))
        val head = "OKBACKUP1\n".toByteArray().copyOfRange(0, 5) // MAGIC is private; hardcoded to match
        assertFalse(BackupCrypto.isLocked(head.inputStream()))
    }

    @Test
    fun extraPrefsExcludesKnownFilesAndIncludesOthers() {
        val sharedPrefsDir = File(ctx.filesDir.parentFile, "shared_prefs").apply { mkdirs() }
        File(sharedPrefsDir, "other_prefs.xml").writeText("<map/>")
        File(sharedPrefsDir, "WebView1.xml").writeText("<map/>")
        File(sharedPrefsDir, AutoBackup.PREFS + ".xml").writeText("<map/>")
        File(sharedPrefsDir, ctx.packageName + "_preferences.xml").writeText("<map/>")
        // device-protected side
        ctx.createDeviceProtectedStorageContext()
            .getSharedPreferences("dp_only_prefs", Context.MODE_PRIVATE)
            .edit().putInt("a", 1).commit()

        val entries = BackupCrypto.extraPrefs(ctx).map { it.first }
        assertTrue("extra_prefs/other_prefs.json" in entries, "unexpected extra_prefs entries: $entries")
        assertTrue("extra_prefs_dp/dp_only_prefs.json" in entries, "unexpected extra_prefs_dp entries: $entries")
        assertFalse(entries.any { it.contains("WebView") })
        assertFalse("extra_prefs/${AutoBackup.PREFS}.json" in entries)
        assertFalse("extra_prefs/${ctx.packageName}_preferences.json" in entries)
    }

    @Test
    fun prefsForEntryResolvesKnownPrefixesAndRejectsOthers() {
        assertNotNull(BackupCrypto.prefsForEntry(ctx, "extra_prefs/foo.json"))
        assertNotNull(BackupCrypto.prefsForEntry(ctx, "extra_prefs_dp/foo.json"))
        assertNull(BackupCrypto.prefsForEntry(ctx, "other/foo.json"))
        assertNull(BackupCrypto.prefsForEntry(ctx, "extra_prefs/.json")) // empty leaf name
        assertNull(BackupCrypto.prefsForEntry(ctx, "extra_prefs/a..b.json")) // ".." in the leaf
        // Job 2c hardening: ".." is now rejected anywhere in the entry, not just in the leaf.
        assertNull(BackupCrypto.prefsForEntry(ctx, "extra_prefs/../../x.json"))
    }

    // ---- AutoBackup ----

    @Test
    fun autoBackupAccessorsDefaultThenReflectEdits() {
        assertFalse(AutoBackup.isOn(ctx))
        assertEquals(0L, AutoBackup.lastBackup(ctx))
        assertNull(AutoBackup.lastError(ctx))
        assertNull(AutoBackup.fileName(ctx))

        autoBackupPrefs().edit()
            .putString("file", "content://dummy/backup.zip")
            .putLong("last", 123L)
            .putString("error", "boom")
            .putString("name", "f.zip")
            .commit()

        assertTrue(AutoBackup.isOn(ctx))
        assertEquals(123L, AutoBackup.lastBackup(ctx))
        assertEquals("boom", AutoBackup.lastError(ctx))
        assertEquals("f.zip", AutoBackup.fileName(ctx))
    }

    @Test
    fun runNowWithoutFileSetReturnsEarly() {
        // no "file" preference: runNow must return before spawning the backup thread
        AutoBackup.runNow(ctx)
        Thread.sleep(300)
        assertNull(AutoBackup.lastError(ctx))
        assertEquals(0L, AutoBackup.lastBackup(ctx))
    }

    @Test
    fun maybeRunGuardsOffAndRecentBackups() {
        // auto-backup off -> no-op
        AutoBackup.maybeRun(ctx)
        Thread.sleep(300)
        assertEquals(0L, AutoBackup.lastBackup(ctx))
        assertNull(AutoBackup.lastError(ctx))

        // on, but last backup was a minute ago (< WEEK) -> no-op. A run would set "last" and/or
        // "error" (the dummy URI cannot be opened), so unchanged values prove the guard worked.
        val recent = System.currentTimeMillis() - 60_000
        autoBackupPrefs().edit()
            .putString("file", "content://dummy/backup.zip")
            .putLong("last", recent)
            .commit()
        AutoBackup.maybeRun(ctx)
        Thread.sleep(500)
        assertEquals(recent, AutoBackup.lastBackup(ctx))
        assertNull(AutoBackup.lastError(ctx))
    }

    @Test
    fun maybeRunStaleTriggersBackupAttempt() {
        val stale = System.currentTimeMillis() - weekMs - 60_000
        autoBackupPrefs().edit()
            .putString("file", "content://nonexistent.invalid/backup.zip")
            .putLong("last", stale)
            .commit()

        AutoBackup.maybeRun(ctx)

        // The backup thread runs off the AndroidKeyStore password + writeBackupZip + the (broken)
        // output stream. Whether the key store works under Robolectric or not, runCatching must
        // record an outcome: poll for "error" or a changed "last".
        val deadline = System.currentTimeMillis() + 20_000
        var occurred = false
        while (System.currentTimeMillis() < deadline && !occurred) {
            Thread.sleep(200)
            occurred = AutoBackup.lastError(ctx) != null || AutoBackup.lastBackup(ctx) != stale
        }
        assertTrue(occurred, "maybeRun with a stale backup never ran or recorded a result")

        // clean up so nothing leaks into other tests
        autoBackupPrefs().edit().clear().commit()
    }

    // ---- BackupRestorePreference ----

    @Test
    fun restoreEntryToDirCreatesNestedFiles() {
        val base = tempDir()
        val name = "dicts${File.separator}a${File.separator}user.dict"
        val zip = zipOf(name to "dict-data")
        zip.nextEntry // Job 2c: restoreEntryToDir copies the CURRENT entry, like the doRestore loop does
        val copied = restoreEntryToDir(zip, base, name)
        assertEquals("dict-data".length.toLong(), copied)
        val f = File(base, name)
        assertTrue(f.isFile)
        // Job 2c fix: the entry data is now copied (it used to be an empty file — a latent bug
        // characterised in Job 2b, fixed as part of the zip-bomb-cap rework).
        assertEquals("dict-data", f.readText())
    }

    @Test
    fun restoreEntryToDirRejectsZipSlip() {
        val base = tempDir()
        // Job 2c: rejected entries now return -1L instead of false.
        assertEquals(-1L, restoreEntryToDir(zipOf("../evil.txt" to "bad"), base, "../evil.txt"))
        assertEquals(-1L, restoreEntryToDir(zipOf("a/../../evil2.txt" to "bad"), base, "a/../../evil2.txt"))
        assertFalse(File(base.parentFile, "evil.txt").exists())
        assertFalse(File(base.parentFile, "evil2.txt").exists())
    }

    @Test
    fun restoreEntryToDirRejectsBaseDirItself() {
        // Job 2c hardening: an entry naming the base dir itself (".", "") is rejected with -1L
        // instead of opening a stream on the directory (which used to throw FileNotFoundException).
        val base = tempDir()
        val zip = zipOf("." to "x")
        zip.nextEntry
        assertEquals(-1L, restoreEntryToDir(zip, base, "."))
        assertEquals(-1L, restoreEntryToDir(ZipInputStream(ByteArrayInputStream(ByteArray(0))), base, ""))
    }

    // Returns null when the pattern list fails to compile. Windows-only production bug,
    // characterised (not fixed — only two files may change): the UserHistoryDictionary
    // pattern embeds "${File.separator}" before "\\.", producing the invalid regex escape
    // "\U" on Windows (separator '\'). On Android (separator '/') the list compiles fine.
    private fun patternsOrNull(): List<Regex>? = runCatching { backupFilePatterns }.getOrNull()

    @Test
    fun backupFilePatternsMatchExpectedFiles() {
        val patterns = patternsOrNull()
        if (patterns == null) {
            assertFailsWith<PatternSyntaxException> { backupFilePatterns }
            return
        }
        val sep = File.separator
        val shouldMatch = listOf(
            "clipboard/x.txt", // note: this pattern uses a literal '/'
            "dicts${sep}a${sep}b${sep}user.dict",
            "custom_font",
            "sticker-packs${sep}s.zip",
            "design_background.png",
        )
        for (name in shouldMatch)
            assertTrue(patterns.any { it.matches(name) }, "expected pattern to match: $name")
    }

    @Test
    fun backupFilePatternsRejectUnrelatedFiles() {
        val patterns = patternsOrNull()
        if (patterns == null) {
            // Windows-only compile failure characterised above.
            assertFailsWith<PatternSyntaxException> { backupFilePatterns }
            return
        }
        val sep = File.separator
        val shouldReject = listOf(
            "notes.txt",
            "dicts${sep}a${sep}b${sep}other.dict",
            "layouts${sep}x.txt",
        )
        for (name in shouldReject)
            assertFalse(patterns.any { it.matches(name) }, "expected no pattern to match: $name")
    }

    @Test
    fun writeBackupZipContainsPrefsAndPatternedFiles() {
        val filesDir = ctx.filesDir
        val clip = File(filesDir, "clipboard").apply { mkdirs() }
        File(clip, "x.txt").writeText("hello clipboard")

        val baos = ByteArrayOutputStream()
        if (patternsOrNull() == null) {
            // Windows-only: writeBackupZip touches the pattern lazy before writing any
            // entries and does not catch, so the PatternSyntaxException propagates.
            assertFailsWith<PatternSyntaxException> { writeBackupZip(ctx, baos) }
            assertEquals(0, baos.size())
            return
        }
        writeBackupZip(ctx, baos)

        val zip = ZipInputStream(ByteArrayInputStream(baos.toByteArray()))
        val entries = HashMap<String, String>()
        zip.use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                entries[e.name] = z.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertTrue("preferences.json" in entries.keys, "entries: ${entries.keys}")
        assertTrue("protected_preferences.json" in entries.keys, "entries: ${entries.keys}")
        val sep = File.separator
        assertTrue("clipboard${sep}x.txt" in entries.keys, "entries: ${entries.keys}")
        assertEquals("hello clipboard", entries["clipboard${sep}x.txt"])
    }

    // ---- AppProfiles ----

    private fun basePrefs(): SharedPreferences =
        ctx.getSharedPreferences("test_base_prefs", Context.MODE_PRIVATE)

    private fun profileStore(): SharedPreferences =
        ctx.createDeviceProtectedStorageContext()
            .getSharedPreferences("open_keyboard_app_profiles", Context.MODE_PRIVATE)

    @Test
    fun customAppRoutesWritesToPackageKeyLeavingBaseUnmodified() {
        val pkg = "com.example.app"
        basePrefs().edit().putString("baseKey", "baseValue").commit()

        AppProfiles.setCustom(ctx, pkg, true)
        assertTrue(AppProfiles.isCustom(ctx, pkg))
        assertEquals(pkg, AppProfiles.target) // setCustom made it active

        val wrapped = AppProfiles.wrap(ctx, basePrefs())
        wrapped.edit().putInt("someKey", 5).apply()

        // routed to "<pkg>|someKey" in the app-profiles store ...
        assertEquals(5, profileStore().getInt("$pkg|someKey", 0))
        // ... and the base prefs untouched
        assertEquals(0, basePrefs().getInt("someKey", 0))
        // reads see the override first, then fall back to base
        assertEquals(5, wrapped.getInt("someKey", 0))
        assertEquals("baseValue", wrapped.getString("baseKey", null))
    }

    @Test
    fun globalKeysBypassPerAppRouting() {
        val pkg = "com.example.global"
        AppProfiles.setCustom(ctx, pkg, true)
        val wrapped = AppProfiles.wrap(ctx, basePrefs())

        wrapped.edit().putStringSet(Settings.PREF_ENABLED_SUBTYPES, hashSetOf("en_US_X")).apply()

        // global key: written to base only, never to "<pkg>|<key>"
        assertEquals(hashSetOf("en_US_X"), basePrefs().getStringSet(Settings.PREF_ENABLED_SUBTYPES, null))
        assertFalse(profileStore().contains("$pkg|${Settings.PREF_ENABLED_SUBTYPES}"))
        assertEquals(hashSetOf("en_US_X"), wrapped.getStringSet(Settings.PREF_ENABLED_SUBTYPES, null))
    }

    @Test
    fun clearRemovesOverridesAndResetsTarget() {
        val pkg = "com.example.clear"
        AppProfiles.setCustom(ctx, pkg, true)
        val wrapped = AppProfiles.wrap(ctx, basePrefs())
        wrapped.edit().putInt("someKey", 7).apply()
        assertEquals(7, wrapped.getInt("someKey", 0))

        AppProfiles.clear(ctx, pkg)

        assertFalse(profileStore().contains("$pkg|someKey"))
        assertFalse(AppProfiles.isCustom(ctx, pkg))
        assertNull(AppProfiles.target)
        // wrapper now falls back to base
        assertEquals(0, wrapped.getInt("someKey", 0))
    }

    @Test
    fun appsListsCustomAppsSorted() {
        AppProfiles.setCustom(ctx, "com.b.app", true)
        AppProfiles.setCustom(ctx, "com.a.app", true)
        assertEquals(listOf("com.a.app", "com.b.app"), AppProfiles.apps(ctx))
    }

    @Test
    fun putAllFromMapWritesAllSixValueTypes() {
        val prefs = ctx.getSharedPreferences("putAllFromMap-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val map: Map<String, Any?> = mapOf(
            "s" to "hello",
            "i" to 42,
            "l" to 1234567890123L,
            "f" to 1.5f,
            "b" to true,
            "set" to setOf("a", "b"),
            "mixedSet" to setOf("a", 2, "b") // non-String set elements are filtered out
        )
        val editor = prefs.edit()
        putAllFromMap(editor, map)
        editor.apply()

        assertEquals("hello", prefs.getString("s", null))
        assertEquals(42, prefs.getInt("i", 0))
        assertEquals(1234567890123L, prefs.getLong("l", 0))
        assertEquals(1.5f, prefs.getFloat("f", 0f))
        assertEquals(true, prefs.getBoolean("b", false))
        assertEquals(setOf("a", "b"), prefs.getStringSet("set", null))
        assertEquals(setOf("a", "b"), prefs.getStringSet("mixedSet", null))
    }

    // ---- R6-2: settings row layout pin (spec-r6-2-backup-row.md) ----

    /** Finds [relative] under src/main or app/src/main; :app:testDebugUnitTest runs with cwd = app/. */
    private fun findSourceFile(relative: String): File {
        for (base in listOf("src/main", "app/src/main")) {
            val f = File(base, relative)
            if (f.isFile) return f
        }
        throw AssertionError("Missing $relative (looked under src/main and app/src/main)")
    }

    /** Returns the body of the first function whose declaration contains [signature], braces included. */
    private fun functionBody(source: String, signature: String): String {
        val fnStart = source.indexOf(signature)
        assertTrue(fnStart >= 0, "function not found: $signature")
        val bodyStart = source.indexOf('{', fnStart)
        var depth = 0
        for (i in bodyStart until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return source.substring(bodyStart, i + 1)
            }
        }
        throw AssertionError("unbalanced braces after $signature")
    }

    @Test
    fun backupRestorePreferenceStacksBothRowsInColumn() {
        val source = findSourceFile("java/helium314/keyboard/settings/preferences/BackupRestorePreference.kt").readText()
        val body = functionBody(source, "fun BackupRestorePreference(")
        val columnStart = body.indexOf("Column {")
        assertTrue(columnStart >= 0,
            "the 'Backup and restore' and 'Weekly automatic backup' rows must be wrapped in a Column { ... } block")
        // Locate the closing brace of that Column block with simple brace matching.
        val columnOpen = body.indexOf('{', columnStart)
        var depth = 0
        var columnEnd = -1
        for (i in columnOpen until body.length) {
            when (body[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) { columnEnd = i; break }
            }
        }
        assertTrue(columnEnd > columnOpen, "could not find the end of the Column block")
        val prefIdx = body.indexOf("Preference(name = setting.title")
        val weeklyIdx = body.indexOf("WeeklyBackupPreference()")
        assertTrue(prefIdx > columnOpen, "'Backup and restore' row must be inside the Column block")
        assertTrue(weeklyIdx > prefIdx, "'Weekly automatic backup' row must follow the 'Backup and restore' row")
        assertTrue(weeklyIdx < columnEnd, "'Weekly automatic backup' row must be inside the Column block")
        // Column must be imported (or referenced fully qualified) for the file to compile.
        assertTrue(source.contains("import androidx.compose.foundation.layout.Column")
            || source.contains("androidx.compose.foundation.layout.Column {"),
            "androidx.compose.foundation.layout.Column must be imported")
    }

    private fun tempDir(): File =
        tempFile("obrt").apply { delete(); mkdirs() }
}