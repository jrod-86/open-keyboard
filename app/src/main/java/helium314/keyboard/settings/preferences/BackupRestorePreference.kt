// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.preferences

import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.result.ActivityResult
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import helium314.keyboard.dictionarypack.DictionaryPackConstants
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.FileUtils
import helium314.keyboard.latin.database.Database
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import helium314.keyboard.latin.utils.ExecutorUtils
import helium314.keyboard.latin.utils.LayoutUtilsCustom
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.protectedPrefs
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import helium314.keyboard.settings.dialogs.InfoDialog
import helium314.keyboard.settings.filePicker
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import androidx.core.content.edit
import helium314.keyboard.latin.checkVersionUpgrade
import helium314.keyboard.latin.transferOldPinnedClips
import helium314.keyboard.latin.utils.IntentUtils

@Composable
fun BackupRestorePreference(setting: Setting) {
    var showDialog by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current
    var error: String? by rememberSaveable { mutableStateOf(null) }
    val backupLauncher = backupLauncher { error = it }
    var askBackupPassword by rememberSaveable { mutableStateOf(false) }
    var lockedRestore by rememberSaveable { mutableStateOf<String?>(null) }
    // Open Keyboard (R10-2): picker state. Plain remember — Set/Map/File are not Bundleable.
    var showBackupScopePicker by rememberSaveable { mutableStateOf(false) }
    var backupScopeSizes by remember { mutableStateOf<Map<BackupScope, Long>?>(null) }
    var restorePicker by remember { mutableStateOf<RestorePickerState?>(null) }
    val restoreLauncher = restoreLauncher(
        onLocked = { lockedRestore = it.toString() },
        onUnlocked = { uri ->
            // Open Keyboard (R10-2): inspect scopes off the main thread, then open the picker.
            inspectRestoreScopes(ctx, uri, null, { error = it }) { presentScopes, preDecrypted ->
                if (presentScopes.isEmpty()) {
                    preDecrypted?.delete()
                    error = "rnothing to restore in the given file"
                } else restorePicker = RestorePickerState(uri.toString(), presentScopes.toSet(), preDecrypted)
            }
        },
    ) { error = it }
    val progressState by BackupProgressTracker.state
    Column {
        if (progressState.active) BackupProgressDialog(progressState)
        Preference(name = setting.title, onClick = { showDialog = true })
        WeeklyBackupPreference()
    }
    if (askBackupPassword) PasswordDialog(
        title = "Lock your backup",
        text = "Pick a password. The backup is locked with it, and you'll need it to restore. Nobody else can open the file, " +
            "so don't lose it. Save the file anywhere, for example Google Drive.",
        confirm = true,
        onSkip = { askBackupPassword = false; pendingPassword = null; launchBackup(ctx, backupLauncher) },
    ) { pw -> askBackupPassword = false; pendingPassword = pw; launchBackup(ctx, backupLauncher) }
    lockedRestore?.let { uriText ->
        PasswordDialog(title = "Unlock backup", text = "This backup is locked. Enter the password you picked when you made it.", confirm = false,
            onSkip = null, onDismiss = { lockedRestore = null }) { pw ->
            lockedRestore = null
            // Open Keyboard (R10-2): decrypt ONCE into a cache temp file, inspect its scopes, then show the picker.
            // doRestore reuses the pre-decrypted file, so the archive is never decrypted twice.
            inspectRestoreScopes(ctx, android.net.Uri.parse(uriText), pw, { error = it }) { presentScopes, preDecrypted ->
                if (presentScopes.isEmpty()) {
                    preDecrypted?.delete()
                    error = "rnothing to restore in the given file"
                } else restorePicker = RestorePickerState(uriText, presentScopes.toSet(), preDecrypted)
            }
        }
    }
    if (showBackupScopePicker) BackupScopePickerDialog(
        mode = BackupProgressMode.BACKUP,
        availableScopes = BackupScope.entries,
        initialSelected = BackupScope.defaultBackupScopes(),
        sizesByScope = backupScopeSizes,
        onDismiss = { showBackupScopePicker = false },
        onConfirm = { chosen ->
            pendingBackupScopes = chosen
            showBackupScopePicker = false
            askBackupPassword = true
        },
    )
    restorePicker?.let { state ->
        BackupScopePickerDialog(
            mode = BackupProgressMode.RESTORE,
            availableScopes = BackupScope.entries.filter { it in state.presentScopes },
            initialSelected = state.presentScopes,
            onDismiss = { state.preDecrypted?.delete(); restorePicker = null },
            onConfirm = { chosen ->
                restorePicker = null
                doRestore(ctx, android.net.Uri.parse(state.uriText), null, { error = it }, chosen, state.preDecrypted)
            },
        )
    }
    if (showDialog) {
        ConfirmationDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(R.string.backup_restore_title)) },
            content = { Text(stringResource(R.string.backup_restore_message)) },
            confirmButtonText = stringResource(R.string.button_backup),
            neutralButtonText = stringResource(R.string.button_restore),
            onNeutral = {
                showDialog = false
                // locked backups aren't zip files, so allow any file
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                restoreLauncher.launch(intent)
            },
            onConfirmed = {
                showDialog = false
                // Open Keyboard (R10-2): open the scope picker right away; sizes fill in asynchronously.
                backupScopeSizes = null
                showBackupScopePicker = true
                ExecutorUtils.getBackgroundExecutor(ExecutorUtils.KEYBOARD).execute {
                    val sizes = runCatching { estimateBackupScopeSizes(ctx) }
                        .getOrDefault(BackupScope.entries.associateWith { 0L })
                    Handler(Looper.getMainLooper()).post { backupScopeSizes = sizes }
                }
            }
        )
    }
    if (error != null) {
        InfoDialog(
            if (error!!.startsWith("b"))
                stringResource(R.string.backup_error, error!!.drop(1))
            else stringResource(R.string.restore_error, error!!.drop(1))
        ) { error = null }
    }
}

@Composable
private fun backupLauncher(onError: (String) -> Unit): ManagedActivityResultLauncher<Intent, ActivityResult> {
    val ctx = LocalContext.current
    return filePicker { uri ->
        val password = pendingPassword
        pendingPassword = null
        val plainFile = File(ctx.cacheDir, "backup-plain.tmp")
        // Open Keyboard (R10-2): use the scopes chosen in the picker dialog, then reset.
        val scopes = pendingBackupScopes
        pendingBackupScopes = BackupScope.defaultBackupScopes()
        runBackupToUri(ctx, uri, password, plainFile, onError, scopes = scopes)
    }
}

/**
 * Open Keyboard (R7-1): runs the backup on the background executor WITHOUT blocking the main
 * thread (the old latch-based wait ANR'd the UI while the SAF stream was slow).
 * Errors are posted back to the main looper; the in-flight flag is always cleared when done.
 */
internal fun runBackupToUri(
    ctx: android.content.Context, uri: android.net.Uri, password: CharArray?, plainFile: File,
    onError: (String) -> Unit,
    scopes: Set<BackupScope> = BackupScope.defaultBackupScopes(),
) {
    val mainHandler = Handler(Looper.getMainLooper())
    if (!backupOrRestoreInFlight.compareAndSet(false, true)) {
        mainHandler.post { Toast.makeText(ctx, "Backup already in progress", Toast.LENGTH_SHORT).show() }
        return
    }
    BackupProgressTracker.start(BackupProgressMode.BACKUP, BackupProgressPhase.PREPARING)
    mainHandler.post { Toast.makeText(ctx, "Saving backup…", Toast.LENGTH_SHORT).show() }
    ExecutorUtils.getBackgroundExecutor(ExecutorUtils.KEYBOARD).execute {
        try {
            val target = if (password != null) plainFile.outputStream() else ctx.contentResolver.openOutputStream(uri)
            target?.use { os ->
                writeBackupZip(ctx, os, scopes) { done, total, bytes ->
                    BackupProgressTracker.update(BackupProgressPhase.PACKING, done, total, bytes)
                }
            }
            if (password != null) {
                BackupProgressTracker.update(BackupProgressPhase.ENCRYPTING, force = true)
                ctx.contentResolver.openOutputStream(uri)?.use { BackupCrypto.encrypt(plainFile, it, password) }
            }
            mainHandler.post { Toast.makeText(ctx, "Backup saved", Toast.LENGTH_LONG).show() }
        } catch (t: Throwable) {
            mainHandler.post { onError("b" + t.message) }
            Log.w("AdvancedScreen", "error during backup", t)
        } finally {
            BackupProgressTracker.finish()
            plainFile.delete()
            password?.fill(' ')
            backupOrRestoreInFlight.set(false)
        }
    }
}

@Composable
private fun restoreLauncher(
    onLocked: (android.net.Uri) -> Unit, onUnlocked: (android.net.Uri) -> Unit, onError: (String) -> Unit,
): ManagedActivityResultLauncher<Intent, ActivityResult> {
    val ctx = LocalContext.current
    return filePicker { uri ->
        val locked = runCatching { ctx.contentResolver.openInputStream(uri)!!.use { BackupCrypto.isLocked(it) } }.getOrDefault(false)
        if (locked) onLocked(uri) else onUnlocked(uri)
    }
}

/**
 * Open Keyboard (R10-2): inspects the scopes present in the chosen backup file on the background
 * executor (zero main-thread I/O). When [password] is given (locked backup), the archive is
 * decrypted ONCE into cacheDir/restore-inspect.tmp, which is returned as [preDecrypted] so
 * [doRestore] can reuse it and skip a second decrypt. The temp file is deleted on error; on
 * cancel/dismiss the caller deletes it. [doRestore]'s finally block deletes it on completion.
 */
private fun inspectRestoreScopes(
    ctx: android.content.Context, uri: android.net.Uri, password: CharArray?,
    onError: (String) -> Unit, onResult: (Set<BackupScope>, File?) -> Unit,
) {
    val mainHandler = Handler(Looper.getMainLooper())
    val tempFile = if (password != null) File(ctx.cacheDir, "restore-inspect.tmp") else null
    BackupProgressTracker.start(
        BackupProgressMode.RESTORE,
        if (password != null) BackupProgressPhase.DECRYPTING else BackupProgressPhase.PREPARING,
    )
    ExecutorUtils.getBackgroundExecutor(ExecutorUtils.KEYBOARD).execute {
        try {
            val scopes = inspectBackupZipScopes({ ctx.contentResolver.openInputStream(uri)!! }, password, tempFile)
            mainHandler.post { onResult(scopes, if (password != null) tempFile else null) }
        } catch (t: Throwable) {
            tempFile?.delete()
            mainHandler.post { onError("r" + t.message) }
            Log.w("AdvancedScreen", "error during backup inspection", t)
        } finally {
            BackupProgressTracker.finish()
            password?.fill(' ')
        }
    }
}

internal fun doRestore(
    ctx: android.content.Context, uri: android.net.Uri, password: CharArray?, onError: (String) -> Unit,
    scopes: Set<BackupScope> = BackupScope.ALL, preDecryptedPlainFile: File? = null,
) {
        val mainHandler = Handler(Looper.getMainLooper())
        if (!backupOrRestoreInFlight.compareAndSet(false, true)) {
            mainHandler.post { Toast.makeText(ctx, "Backup or restore already in progress", Toast.LENGTH_SHORT).show() }
            return
        }
        BackupProgressTracker.start(
            BackupProgressMode.RESTORE,
            if (password != null) BackupProgressPhase.DECRYPTING else BackupProgressPhase.PREPARING
        )
        mainHandler.post { Toast.makeText(ctx, "Restoring backup…", Toast.LENGTH_SHORT).show() }
        ExecutorUtils.getBackgroundExecutor(ExecutorUtils.KEYBOARD).execute {
            val restoredDb = ctx.getDatabasePath(Database.NAME + "_restored")
            var filesRestored = 0
            var bytesRestored = 0L
            val oldPrefs = ctx.prefs().all.toMap()
            val oldProtectedPrefs = ctx.protectedPrefs().all.toMap()
            val filesDir = ctx.filesDir!!
            val deviceProtectedFilesDir = DeviceProtectedUtils.getFilesDir(ctx)
            val filesDir2 = File(filesDir.absolutePath + "2")
            val deviceProtectedFilesDir2 = File(deviceProtectedFilesDir.absolutePath + "2")
            filesDir.renameTo(filesDir2)
            deviceProtectedFilesDir.renameTo(deviceProtectedFilesDir2)
            try {
                var anyMatch = false
                // Open Keyboard (R10-1): a pre-decrypted file (from zip inspection) skips the second decrypt pass.
                val usePreDecrypted = preDecryptedPlainFile != null && preDecryptedPlainFile.isFile
                val plainFile = if (usePreDecrypted) preDecryptedPlainFile!! else File(ctx.cacheDir, "restore-plain.tmp")
                if (password != null && !usePreDecrypted) {
                    BackupProgressTracker.update(BackupProgressPhase.DECRYPTING, force = true)
                    BackupCrypto.decrypt({ ctx.contentResolver.openInputStream(uri)!! }, plainFile, password)
                }
                (if (password != null || usePreDecrypted) plainFile.inputStream() else ctx.contentResolver.openInputStream(uri))?.use { inputStream ->
                    ZipInputStream(inputStream).use { zip ->
                        var entry: ZipEntry? = zip.nextEntry
                        var remainingTotal = MAX_TOTAL_BYTES
                        LayoutUtilsCustom.onLayoutFileChanged()
                        Settings.getInstance().stopListener()
                        BackupProgressTracker.update(BackupProgressPhase.RESTORING, filesDone = 0, bytesDone = 0L, force = true)
                        while (entry != null) {
                            if (entry.name.startsWith("unprotected${File.separator}")) {
                                val adjustedName = entry.name.substringAfter("unprotected${File.separator}")
                                val scope = scopeForRelativePath(adjustedName)
                                if (scope != null && scope in scopes) {
                                    // Open Keyboard (Job 2c): per-entry cap against the remaining total budget
                                    val copied = restoreEntryToDir(zip, deviceProtectedFilesDir, adjustedName, minOf(remainingTotal, MAX_ENTRY_BYTES))
                                    if (copied < 0)
                                        Log.w("AdvancedScreen", "skipping unsafe backup entry $adjustedName")
                                    else {
                                        remainingTotal -= copied
                                        filesRestored++
                                        bytesRestored += copied
                                        BackupProgressTracker.update(BackupProgressPhase.RESTORING, filesDone = filesRestored, bytesDone = bytesRestored)
                                        anyMatch = true
                                    }
                                }
                            } else if (entry.name == Database.NAME) {
                                if (BackupScope.KEYBOARD in scopes) {
                                    anyMatch = true
                                    restoredDb.parentFile?.let { if (!it.exists() && !it.mkdirs()) throw IOException("could not create parent folder") }
                                    val dbCopied = restoredDb.outputStream().use { out ->
                                        copyStreamCapped(zip, out, minOf(remainingTotal, MAX_ENTRY_BYTES))
                                    }
                                    remainingTotal -= dbCopied
                                    filesRestored++
                                    bytesRestored += dbCopied
                                    BackupProgressTracker.update(BackupProgressPhase.RESTORING, filesDone = filesRestored, bytesDone = bytesRestored)
                                }
                            } else if (entry.name == PREFS_FILE_NAME) {
                                if (BackupScope.KEYBOARD in scopes) {
                                    val bytes = readBytesCapped(zip, minOf(remainingTotal, MAX_PREFS_BYTES))
                                    remainingTotal -= bytes.size
                                    val prefLines = String(bytes).split("\n")
                                    val prefs = ctx.prefs()
                                    prefs.edit(commit = true) { clear() }
                                    anyMatch = true
                                    readJsonLinesToSettings(prefLines, prefs)
                                }
                            } else if (entry.name.startsWith("extra_prefs")) {
                                if (BackupScope.KEYBOARD in scopes) {
                                    BackupCrypto.prefsForEntry(ctx, entry.name)?.let { sp ->
                                        val bytes = readBytesCapped(zip, minOf(remainingTotal, MAX_PREFS_BYTES))
                                        remainingTotal -= bytes.size
                                        val lines = String(bytes).split("\n")
                                        sp.edit().clear().commit()
                                        readJsonLinesToSettings(lines, sp)
                                    }
                                }
                            } else if (entry.name == PROTECTED_PREFS_FILE_NAME) {
                                if (BackupScope.KEYBOARD in scopes) {
                                    val bytes = readBytesCapped(zip, minOf(remainingTotal, MAX_PREFS_BYTES))
                                    remainingTotal -= bytes.size
                                    val prefLines = String(bytes).split("\n")
                                    val protectedPrefs = ctx.protectedPrefs()
                                    protectedPrefs.edit(commit = true) { clear() }
                                    readJsonLinesToSettings(prefLines, protectedPrefs)
                                    anyMatch = true
                                }
                            } else {
                                // Open Keyboard (R10-1): restore remaining files only when their scope was selected.
                                val scope = scopeForRelativePath(entry.name)
                                if (scope != null && scope in scopes) {
                                    val copied = restoreEntryToDir(zip, filesDir, entry.name, minOf(remainingTotal, MAX_ENTRY_BYTES))
                                    if (copied < 0)
                                        Log.w("AdvancedScreen", "skipping unsafe backup entry ${entry.name}")
                                    else {
                                        remainingTotal -= copied
                                        filesRestored++
                                        bytesRestored += copied
                                        BackupProgressTracker.update(BackupProgressPhase.RESTORING, filesDone = filesRestored, bytesDone = bytesRestored)
                                        anyMatch = true
                                    }
                                }
                            }
                            zip.closeEntry()
                            entry = zip.nextEntry
                        }
                    }
                }
                plainFile.delete()
                if (!anyMatch)
                    throw Exception("nothing to restore in the given file")

                BackupProgressTracker.update(BackupProgressPhase.FINALIZING, filesDone = filesRestored, bytesDone = bytesRestored, force = true)
                // Open Keyboard (R10-1): only swap in the restored database when KEYBOARD was part of the restore.
                if (BackupScope.KEYBOARD in scopes && restoredDb.exists())
                    Database.copyFromDb(restoredDb, ctx)
                // Open Keyboard (R10-1): move back files NOT managed by the restored scopes (e.g. books/, tts/,
                // plugin-store.json, unchecked-scope dirs) from the old dir into the restored dir.
                preserveNonBackupFiles(filesDir2, filesDir, scopes)
                preserveNonBackupFiles(deviceProtectedFilesDir2, deviceProtectedFilesDir, scopes)
                filesDir2.deleteRecursively()
                deviceProtectedFilesDir2.deleteRecursively()
                mainHandler.post {
                    Toast.makeText(ctx, ctx.getString(R.string.backup_restored), Toast.LENGTH_LONG).show()
                }
            } catch (t: Throwable) {
                filesDir.deleteRecursively()
                filesDir2.renameTo(filesDir)
                deviceProtectedFilesDir.deleteRecursively()
                deviceProtectedFilesDir2.renameTo(deviceProtectedFilesDir)
                // Open Keyboard (R10-1): only roll back settings when the KEYBOARD scope was being restored.
                if (BackupScope.KEYBOARD in scopes) {
                    ctx.prefs().edit(commit = true) {
                        clear()
                        putAllFromMap(this, oldPrefs)
                    }
                    ctx.protectedPrefs().edit(commit = true) {
                        clear()
                        putAllFromMap(this, oldProtectedPrefs)
                    }
                }
                mainHandler.post { onError("r" + t.message) }
                Log.w("AdvancedScreen", "error during restore", t)
            } finally {
                BackupProgressTracker.finish()
                password?.fill(' ')
                preDecryptedPlainFile?.delete()
                backupOrRestoreInFlight.set(false)
            }
            // Post-restore reload: always run it (as before), but on the main thread.
            mainHandler.post {
                checkVersionUpgrade(ctx)
                transferOldPinnedClips(ctx)
                Settings.getInstance().startListener()
                Settings.getInstance().onSharedPreferenceChanged(ctx.prefs(), null)
                SubtypeSettings.reloadEnabledSubtypes(ctx)
                val newDictBroadcast = Intent(DictionaryPackConstants.NEW_DICTIONARY_INTENT_ACTION)
                ctx.sendBroadcast(newDictBroadcast)
                LayoutUtilsCustom.onLayoutFileChanged()
                LayoutUtilsCustom.removeMissingLayouts(ctx)
                (ctx.getActivity() as? SettingsActivity)?.prefChanged()
                SupportedEmojis.load(ctx)
                KeyboardSwitcher.getInstance().setThemeNeedsReload()
            }
        }
    }

@Suppress("UNCHECKED_CAST") // it is checked... but whatever (except string set, because can't check for that))
private fun settingsToJsonStream(settings: Map<String?, Any?>, out: OutputStream) {
    val booleans = settings.filter { it.key is String && it.value is Boolean } as Map<String, Boolean>
    val ints = settings.filter { it.key is String && it.value is Int } as Map<String, Int>
    val longs = settings.filter { it.key is String && it.value is Long } as Map<String, Long>
    val floats = settings.filter { it.key is String && it.value is Float } as Map<String, Float>
    val strings = settings.filter { it.key is String && it.value is String } as Map<String, String>
    val stringSets = settings.filter { it.key is String && it.value is Set<*> } as Map<String, Set<String>>
    // now write
    out.write("boolean settings\n".toByteArray())
    out.write(Json.encodeToString(booleans).toByteArray())
    out.write("\nint settings\n".toByteArray())
    out.write(Json.encodeToString(ints).toByteArray())
    out.write("\nlong settings\n".toByteArray())
    out.write(Json.encodeToString(longs).toByteArray())
    out.write("\nfloat settings\n".toByteArray())
    out.write(Json.encodeToString(floats).toByteArray())
    out.write("\nstring settings\n".toByteArray())
    out.write(Json.encodeToString(strings).toByteArray())
    out.write("\nstring set settings\n".toByteArray())
    out.write(Json.encodeToString(stringSets).toByteArray())
}

private fun readJsonLinesToSettings(list: List<String>, prefs: SharedPreferences): Boolean {
    val i = list.iterator()
    val e = prefs.edit()
    try {
        while (i.hasNext()) {
            when (i.next()) {
                "boolean settings" -> Json.decodeFromString<Map<String, Boolean>>(i.next()).forEach { e.putBoolean(it.key, it.value) }
                "int settings" -> Json.decodeFromString<Map<String, Int>>(i.next()).forEach { e.putInt(it.key, it.value) }
                "long settings" -> Json.decodeFromString<Map<String, Long>>(i.next()).forEach { e.putLong(it.key, it.value) }
                "float settings" -> Json.decodeFromString<Map<String, Float>>(i.next()).forEach { e.putFloat(it.key, it.value) }
                "string settings" -> Json.decodeFromString<Map<String, String>>(i.next()).forEach { e.putString(it.key, it.value) }
                "string set settings" -> Json.decodeFromString<Map<String, Set<String>>>(i.next()).forEach { e.putStringSet(it.key, it.value) }
            }
        }
        e.commit()
        return true
    } catch (e: Exception) {
        return false
    }
}

/**
 * Open Keyboard (Part 2 refactor): writes every entry of [map] into [editor] with the typed put
 * method matching each value's runtime type (String set keeps only its String elements).
 * Used by the [doRestore] rollback to put the old SharedPreferences values back.
 */
internal fun putAllFromMap(editor: SharedPreferences.Editor, map: Map<String, Any?>) {
    map.forEach { (key, value) ->
        when (value) {
            is String -> editor.putString(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
        }
    }
}

/** Open Keyboard (Job 2c): zip-bomb caps for restore — per-entry and total decompressed limits. */
internal const val MAX_ENTRY_BYTES = 256L * 1024 * 1024
// R8-1: total restore cap raised to 4 GB (was 1 GB). Per-entry cap stays 256 MB, prefs stay 16 MB.
internal const val MAX_TOTAL_BYTES = 4L * 1024 * 1024 * 1024
private const val MAX_PREFS_BYTES = 16L * 1024 * 1024

/**
 * Copies [input] to [output] and throws [IOException] as soon as more than [maxBytes] has been read,
 * so a zip bomb cannot exhaust memory or disk. Returns the number of bytes copied.
 */
internal fun copyStreamCapped(input: InputStream, output: OutputStream, maxBytes: Long): Long {
    val buf = ByteArray(16384)
    var total = 0L
    while (true) {
        val n = input.read(buf, 0, buf.size)
        if (n < 0) break
        total += n
        if (total > maxBytes) throw IOException("backup entry is too large (limit $maxBytes bytes)")
        output.write(buf, 0, n)
    }
    return total
}

/** Reads at most [maxBytes] bytes from [input], throwing [IOException] if the entry exceeds that. */
internal fun readBytesCapped(input: InputStream, maxBytes: Long): ByteArray {
    val buf = ByteArray(16384)
    val out = java.io.ByteArrayOutputStream()
    var total = 0L
    while (true) {
        val n = input.read(buf, 0, buf.size)
        if (n < 0) break
        total += n
        if (total > maxBytes) throw IOException("backup entry is too large (limit $maxBytes bytes)")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/**
 * Copies the current entry of [zip] to [baseDir]/[entryName], rejecting any entry that resolves to the
 * base directory itself or escapes it (zip-slip), and anything larger than [maxBytes] decompressed.
 * Returns the number of bytes copied, or -1L if the entry was rejected. The caller must have already
 * called [ZipInputStream.nextEntry] for [entryName].
 */
internal fun restoreEntryToDir(zip: ZipInputStream, baseDir: File, entryName: String, maxBytes: Long = MAX_ENTRY_BYTES): Long {
    val file = File(baseDir, entryName)
    val canonicalBase = baseDir.canonicalFile
    val canonicalTarget = file.canonicalFile
    if (canonicalTarget.path == canonicalBase.path
        || !canonicalTarget.path.startsWith(canonicalBase.path + File.separator)
    ) return -1L
    val parent = file.parentFile
    if (parent != null && !parent.exists() && !parent.mkdirs())
        throw IOException("could not create parent folder")
    file.outputStream().use { out ->
        return copyStreamCapped(zip, out, maxBytes)
    }
}

private const val PREFS_FILE_NAME = "preferences.json"
private const val PROTECTED_PREFS_FILE_NAME = "protected_preferences.json"

internal val backupFilePatterns by lazy {
    // R8-1: File.separator must be regex-escaped. On Windows it is '\', which produced an
    // invalid escape sequence (PatternSyntaxException) when the lazy compiled. Regex.escape
    // makes it a literal on both platforms (Android '/' unchanged; Windows '\' becomes escaped).
    val sep = Regex.escape(File.separator)
    listOf(
        "blacklists${sep}.*\\.txt".toRegex(),
        "layouts${sep}.*${LayoutUtilsCustom.CUSTOM_LAYOUT_PREFIX}+\\..{0,4}".toRegex(), // can't expect a period at the end, as this would break restoring older backups
        "dicts${sep}.*${sep}.*user\\.dict".toRegex(),
        "UserHistoryDictionary.*${sep}UserHistoryDictionary.*\\.(body|header)".toRegex(),
        "custom_background_image.*".toRegex(),
        "custom_font".toRegex(),
        "custom_emoji_font".toRegex(),
        // clipboard: separator-agnostic so both '/' (Android) and '\' (Windows) names match
        "clipboard[/\\\\].*".toRegex(),
        // Open Keyboard: design picture and installed sticker packs
        "design_background\\.png".toRegex(),
        "sticker-packs${sep}.*".toRegex(),
    ) }

// ---- Open Keyboard: password-locked backups ----

private var pendingPassword: CharArray? = null

// Open Keyboard (R10-2): scopes chosen in the backup scope picker, consumed and reset by backupLauncher.
private var pendingBackupScopes: Set<BackupScope> = BackupScope.defaultBackupScopes()

/** Open Keyboard (R10-2): data passed from the backup inspection result to the restore scope picker dialog. */
private class RestorePickerState(val uriText: String, val presentScopes: Set<BackupScope>, val preDecrypted: File?)

/** Open Keyboard (R7-1): guards against two backup/restore runs overlapping each other. */
internal val backupOrRestoreInFlight = AtomicBoolean(false)

private fun launchBackup(ctx: android.content.Context, launcher: ManagedActivityResultLauncher<Intent, ActivityResult>) {
    val currentDate = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Calendar.getInstance().time)
    val locked = pendingPassword != null
    val name = ctx.getString(R.string.english_ime_name).replace(" ", "_") + "_backup_$currentDate" + if (locked) ".okbackup" else ".zip"
    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        .setType(if (locked) "application/octet-stream" else "application/zip")
        .putExtra(Intent.EXTRA_TITLE, name)
    runCatching { launcher.launch(intent) }
        .onFailure { Log.w("AdvancedScreen", "could not open the backup file picker", it) }
}

@Composable
private fun PasswordDialog(
    title: String, text: String, confirm: Boolean,
    onSkip: (() -> Unit)?, onDismiss: () -> Unit = {}, onPassword: (CharArray) -> Unit,
) {
    var pw by rememberSaveable { mutableStateOf("") }
    var pw2 by rememberSaveable { mutableStateOf("") }
    var show by rememberSaveable { mutableStateOf(false) }
    val ok = pw.length >= 6 && (!confirm || pw == pw2)
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                Text(text)
                val vt = if (show) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation()
                androidx.compose.material3.OutlinedTextField(pw, { pw = it }, label = { Text("Password (6 or more characters)") },
                    singleLine = true, visualTransformation = vt)
                if (confirm) androidx.compose.material3.OutlinedTextField(pw2, { pw2 = it }, label = { Text("Type it again") },
                    singleLine = true, visualTransformation = vt, isError = pw2.isNotEmpty() && pw2 != pw)
                androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(show, { show = it })
                    Text("Show password")
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(enabled = ok, onClick = { onPassword(pw.toCharArray()); pw = ""; pw2 = "" }) { Text("OK") } },
        dismissButton = {
            if (onSkip != null) androidx.compose.material3.TextButton(onClick = onSkip) { Text("No password") }
            else androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

/** Open Keyboard (Job 2c): true when the device-protected files dir canonicalizes to the same directory. */
internal fun deviceProtectedWalkIsDuplicate(filesDir: File, protectedFilesDir: File): Boolean =
    runCatching { filesDir.canonicalFile == protectedFilesDir.canonicalFile }.getOrDefault(false)

/**
 * Open Keyboard (R10-1): after a backup restore, move every file that was NOT part of the restored
 * scopes back from the old files dir ([oldDir]) into the restored dir ([newDir]), so restoring a
 * keyboard backup no longer deletes the rest of the app's data. Files whose scope was replaced
 * (scope is non-null and included in [replacedScopes]) stay behind in [oldDir] and are deleted by
 * the caller's deleteRecursively().
 */
internal fun preserveNonBackupFiles(oldDir: File, newDir: File, replacedScopes: Set<BackupScope> = BackupScope.ALL) {
    if (!oldDir.exists() || !oldDir.isDirectory) return
    if (deviceProtectedWalkIsDuplicate(oldDir, newDir)) return
    newDir.mkdirs()
    preserveNonBackupChildren(oldDir, oldDir, newDir, replacedScopes)
}

private fun preserveNonBackupChildren(oldRoot: File, dir: File, newRoot: File, replacedScopes: Set<BackupScope>) {
    val children = dir.listFiles() ?: return
    for (child in children) {
        val rel = child.relativeTo(oldRoot).path
        if (child.isDirectory) {
            val target = File(newRoot, rel)
            val hasReplacedFilesInside = child.walkTopDown().any {
                f -> f.isFile && scopeForRelativePath(f.relativeTo(oldRoot).path)?.let { it in replacedScopes } == true
            }
            if (!target.exists() && !hasReplacedFilesInside) {
                // Fast path: move the whole directory (O(1) rename within the same volume).
                target.parentFile?.mkdirs()
                if (!child.renameTo(target)) {
                    if (child.copyRecursively(target, overwrite = false)) {
                        child.deleteRecursively()
                    }
                }
            } else {
                preserveNonBackupChildren(oldRoot, child, newRoot, replacedScopes)
            }
        } else {
            if (scopeForRelativePath(rel)?.let { it in replacedScopes } == true) continue // scope replaced by the restore, left for deleteRecursively
            val target = File(newRoot, rel)
            if (!target.exists()) {
                target.parentFile?.mkdirs()
                if (!child.renameTo(target)) {
                    child.copyTo(target, overwrite = false)
                    child.delete()
                }
            }
        }
    }
}

/** Open Keyboard: the backup zip itself, used by the Backup button and the weekly automatic backup. */
internal fun writeBackupZip(
    ctx: android.content.Context, os: OutputStream,
    scopes: Set<BackupScope> = BackupScope.defaultBackupScopes(),
    onProgress: ((filesDone: Int, filesTotal: Int, bytesDone: Long) -> Unit)? = null,
) {
    // zip all files matching the backup patterns
    val filesDir = ctx.filesDir ?: return
    val filesPath = filesDir.path + File.separator
    val files = filesDir.walk().filter { it.isFile && scopeForRelativePath(it.path.replace(filesPath, ""))?.let { scope -> scope in scopes } == true }.toList()
    val protectedFilesDir = DeviceProtectedUtils.getFilesDir(ctx)
    // Open Keyboard (Job 2c): when the two files dirs are the same directory (no separate
    // device-protected storage), walking it twice would add every entry twice under two names.
    // Skip the second walk; restore still accepts bare AND "unprotected/" entries, so old
    // backups remain readable.
    val protectedFiles = if (deviceProtectedWalkIsDuplicate(filesDir, protectedFilesDir)) emptyList()
    else {
        val protectedFilesPath = protectedFilesDir.path + File.separator
        protectedFilesDir.walk().filter { it.isFile && scopeForRelativePath(it.path.replace(protectedFilesPath, ""))?.let { scope -> scope in scopes } == true }.toList()
    }
    // Open Keyboard (R9-2): live progress for the backup dialog; report per-file counts.
    val totalFiles = files.size + protectedFiles.size
    onProgress?.invoke(0, totalFiles, 0L)
    var filesDone = 0
    var bytesDone = 0L
    // write files to zip
    val zipStream = ZipOutputStream(os)
    files.forEach {
        val fileStream = FileInputStream(it).buffered()
        zipStream.putNextEntry(ZipEntry(it.path.replace(filesPath, "")))
        fileStream.copyTo(zipStream, 1024)
        fileStream.close()
        zipStream.closeEntry()
        filesDone++
        bytesDone += it.length()
        onProgress?.invoke(filesDone, totalFiles, bytesDone)
    }
    protectedFiles.forEach {
        val fileStream = FileInputStream(it).buffered()
        zipStream.putNextEntry(ZipEntry(it.path.replace(protectedFilesDir.path, "unprotected")))
        fileStream.copyTo(zipStream, 1024)
        fileStream.close()
        zipStream.closeEntry()
        filesDone++
        bytesDone += it.length()
        onProgress?.invoke(filesDone, totalFiles, bytesDone)
    }
    val dbFile = ctx.getDatabasePath(Database.NAME)
    if (BackupScope.KEYBOARD in scopes && dbFile.exists()) {
        val fileStream = FileInputStream(dbFile).buffered()
        zipStream.putNextEntry(ZipEntry(Database.NAME))
        fileStream.copyTo(zipStream, 1024)
        fileStream.close()
        zipStream.closeEntry()
    }
    // Open Keyboard (R10-1): prefs + extra settings files only when KEYBOARD is backed up.
    if (BackupScope.KEYBOARD in scopes) {
        zipStream.putNextEntry(ZipEntry(PREFS_FILE_NAME))
        settingsToJsonStream(ctx.prefs().all, zipStream)
        zipStream.closeEntry()
        zipStream.putNextEntry(ZipEntry(PROTECTED_PREFS_FILE_NAME))
        settingsToJsonStream(ctx.protectedPrefs().all, zipStream)
        zipStream.closeEntry()
    // Open Keyboard: our other settings files (per-app settings, stickers, translate, voice…)
    BackupCrypto.extraPrefs(ctx).forEach { (name, sp) ->
        zipStream.putNextEntry(ZipEntry(name))
        settingsToJsonStream(sp.all, zipStream)
        zipStream.closeEntry()
    }
    }
    zipStream.close()
}

@Composable
private fun WeeklyBackupPreference() {
    val ctx = LocalContext.current
    var tick by rememberSaveable { mutableStateOf(0) }
    var pickedFile by rememberSaveable { mutableStateOf<String?>(null) }
    var manage by rememberSaveable { mutableStateOf(false) }
    val on = remember(tick) { AutoBackup.isOn(ctx) }
    val picker = filePicker { uri -> pickedFile = uri.toString() }
    val desc = remember(tick) {
        if (!on) "Off. Turn on to save a locked backup about once a week, for example to Google Drive."
        else {
            val last = AutoBackup.lastBackup(ctx)
            val whenText = if (last <= 0) "not yet" else java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(last))
            "On: " + (AutoBackup.fileName(ctx) ?: "your backup file") + ". Last backup: " + whenText +
                (AutoBackup.lastError(ctx)?.let { ". Last try failed: $it" } ?: "")
        }
    }
    Preference(name = "Weekly automatic backup", description = desc, onClick = {
        if (on) manage = true
        else {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "OBoard_weekly_backup.okbackup")
            picker.launch(intent)
        }
    })
    pickedFile?.let { uriText ->
        PasswordDialog(title = "Lock your weekly backup",
            text = "Pick a password for the weekly backup. You'll need it to restore. It stays on this phone only, so the keyboard can make backups without asking.",
            confirm = true, onSkip = null, onDismiss = { pickedFile = null }) { pw ->
            pickedFile = null
            val uri = android.net.Uri.parse(uriText)
            val name = runCatching { ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } }.getOrNull()
            AutoBackup.turnOn(ctx, uri, name, pw)
            Toast.makeText(ctx, "Weekly backup on. Making the first one now…", Toast.LENGTH_SHORT).show()
            tick++
        }
    }
    if (manage) ConfirmationDialog(
        onDismissRequest = { manage = false },
        title = { Text("Weekly automatic backup") },
        content = { Text(desc) },
        confirmButtonText = "Back up now",
        onConfirmed = {
            manage = false
            AutoBackup.runNow(ctx) { ok -> Toast.makeText(ctx, if (ok) "Backup saved" else "Backup failed", Toast.LENGTH_SHORT).show(); tick++ }
        },
        neutralButtonText = "Turn off",
        onNeutral = { manage = false; AutoBackup.turnOff(ctx); tick++ },
    )
}
