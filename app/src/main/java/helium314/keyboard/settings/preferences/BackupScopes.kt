// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.preferences

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.database.Database
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import helium314.keyboard.latin.utils.LayoutUtilsCustom
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Open Keyboard (R10-1): selective backup scopes.
 *
 * Each scope groups the app data owned by one feature (keyboard settings, stickers,
 * Open Read books, Open Chat, Open Waves, Image Maker). Backup & restore and the
 * settings UI use these scopes so users can back up / restore only what they choose.
 */
internal enum class BackupScope(val title: String, val subtitle: String, val defaultChecked: Boolean) {
    KEYBOARD("Keyboard & settings", "Settings, dictionaries, layouts, clipboard & theme", true),
    STICKERS("Sticker packs", "Installed sticker packs", true),
    OPEN_READ("Open Read", "Saved books & reading progress", true),
    OPEN_CHAT("Open Chat", "Conversations & characters", true),
    OPEN_WAVES("Open Waves", "Playlists, lyrics, cover art & settings", true),
    IMAGE_MAKER("Image Maker gallery", "Saved generated images", false),
    ;
    companion object {
        val ALL: Set<BackupScope> = entries.toSet()
        fun defaultBackupScopes(): Set<BackupScope> = entries.filter { it.defaultChecked }.toSet()
    }
}

/**
 * Pure, separator-agnostic classifier mapping a relative file path (as found under
 * filesDir or the device-protected files dir, or as a zip entry name) to a scope.
 * Returns null when the file is never backed up (models, plugin store, podcasts &
 * audiobooks) — those are always preserved untouched on restore.
 */
internal fun scopeForRelativePath(relPath: String): BackupScope? {
    val norm = relPath.replace('\\', '/').trimStart('/')
    when {
        norm.startsWith("sticker-packs/") -> return BackupScope.STICKERS
        norm.startsWith("reader/") -> return BackupScope.OPEN_READ
        norm.startsWith("chat/") -> return BackupScope.OPEN_CHAT
        norm.startsWith("music/") ->
            return if (norm.startsWith("music/podcast_dl/") || norm.startsWith("music/book_dl/")) null
            else BackupScope.OPEN_WAVES
        norm.startsWith("image_maker_gallery/") -> return BackupScope.IMAGE_MAKER
    }
    return if (keyboardBackupPatterns.any { norm.matches(it) }) BackupScope.KEYBOARD else null
}

private val keyboardBackupPatterns: List<Regex> = listOf(
    "blacklists/.*\\.txt".toRegex(),
    "layouts/.*${LayoutUtilsCustom.CUSTOM_LAYOUT_PREFIX}+\\..{0,4}".toRegex(),
    "dicts/.*/.*user\\.dict".toRegex(),
    "UserHistoryDictionary.*/UserHistoryDictionary.*\\.(body|header)".toRegex(),
    "custom_background_image.*".toRegex(),
    "custom_font".toRegex(),
    "custom_emoji_font".toRegex(),
    "clipboard/.*".toRegex(),
    "design_background\\.png".toRegex(),
)

/**
 * Pure, separator-agnostic classifier for zip entry names, handling the
 * "unprotected/" prefix and the named keyboard data entries.
 */
internal fun scopeForZipEntry(entryName: String): BackupScope? {
    val norm = entryName.replace('\\', '/')
    if (norm == Database.NAME || norm == "preferences.json" || norm == "protected_preferences.json" ||
        norm.startsWith("extra_prefs")) return BackupScope.KEYBOARD
    if (norm.startsWith("unprotected/")) return scopeForRelativePath(norm.removePrefix("unprotected/"))
    return scopeForRelativePath(norm)
}

/**
 * Estimates on-device size (bytes) per backup scope by walking the files dir and the
 * (non-duplicate) device-protected files dir. Used by the scope picker UI (R10-2).
 */
internal fun estimateBackupScopeSizes(ctx: Context): Map<BackupScope, Long> {
    val result = BackupScope.entries.associateWith { 0L }.toMutableMap()
    fun addBytes(scope: BackupScope?, size: Long) {
        if (scope != null) result[scope] = result.getValue(scope) + size
    }
    val filesDir = ctx.filesDir
    if (filesDir != null && filesDir.isDirectory)
        filesDir.walkTopDown().filter { it.isFile }.forEach {
            addBytes(scopeForRelativePath(it.relativeTo(filesDir).path), it.length())
        }
    val protectedFilesDir = DeviceProtectedUtils.getFilesDir(ctx)
    if (filesDir != null && protectedFilesDir != null && protectedFilesDir.isDirectory &&
        !deviceProtectedWalkIsDuplicate(filesDir, protectedFilesDir))
        protectedFilesDir.walkTopDown().filter { it.isFile }.forEach {
            addBytes(scopeForRelativePath(it.relativeTo(protectedFilesDir).path), it.length())
        }
    val dbFile = ctx.getDatabasePath(Database.NAME)
    addBytes(BackupScope.KEYBOARD, dbFile.takeIf { it.isFile }?.length() ?: 0L)
    return result
}

/**
 * Inspects a backup zip and returns the set of scopes present in it.
 * Only entry headers are read (no file bodies extracted). If [password] is given the
 * archive is decrypted first — into [decryptedOutFile] when provided (left in place),
 * otherwise into a temp file that is deleted afterwards.
 */
internal fun inspectBackupZipScopes(open: () -> InputStream, password: CharArray?, decryptedOutFile: File? = null): Set<BackupScope> {
    val scopes = mutableSetOf<BackupScope>()
    var tempFile: File? = null
    try {
        if (password != null) {
            val target = decryptedOutFile ?: File.createTempFile("obk-inspect", ".tmp").also { tempFile = it }
            BackupCrypto.decrypt(open, target, password)
            target.inputStream().use { collectScopesFromZip(it, scopes) }
        } else collectScopesFromZip(open(), scopes)
    } finally {
        tempFile?.delete()
    }
    return scopes
}

/**
 * Open Keyboard (R10-2): checkbox picker used by both the backup and restore flows to let the
 * user choose which scopes to back up / restore. Sizes are shown when [sizesByScope] is given
 * (backup estimate); restore shows no sizes. Confirm is disabled until at least one scope is
 * checked. Plain remember — Set/Map/File are not Bundleable.
 */
@Composable
internal fun BackupScopePickerDialog(
    mode: BackupProgressMode,
    availableScopes: List<BackupScope>,
    initialSelected: Set<BackupScope>,
    sizesByScope: Map<BackupScope, Long>? = null,
    onDismiss: () -> Unit,
    onConfirm: (Set<BackupScope>) -> Unit,
) {
    var selected by remember { mutableStateOf(initialSelected) }
    fun toggle(scope: BackupScope) {
        selected = if (scope in selected) selected - scope else selected + scope
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (mode == BackupProgressMode.BACKUP) "Choose what to back up" else "Choose what to restore")
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                availableScopes.forEach { scope ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { toggle(scope) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = scope in selected, onCheckedChange = { toggle(scope) })
                        Column(Modifier.weight(1f)) {
                            val size = if (sizesByScope != null) sizesByScope[scope] ?: 0L else null
                            val sizeNote = when {
                                size == null -> ""
                                size > 0L -> " (${formatBackupBytes(size)})"
                                else -> " (empty)"
                            }
                            Text(scope.title + sizeNote)
                            Text(scope.subtitle, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    if (mode == BackupProgressMode.BACKUP)
                        "Downloaded voice, TTS, AI, stem & search models aren't included \u2014 they stay untouched on your phone and can be re-downloaded anytime."
                    else
                        "Anything left unchecked stays untouched on your phone. Downloaded voice, TTS, AI, stem & search models are never wiped.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = selected.isNotEmpty(), onClick = { onConfirm(selected) }) {
                Text(if (mode == BackupProgressMode.BACKUP) "Continue" else "Restore")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

private fun collectScopesFromZip(input: InputStream, scopes: MutableSet<BackupScope>) {
    input.use { zipIn ->
        ZipInputStream(zipIn).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) scopeForZipEntry(entry.name)?.let { scopes.add(it) }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    }
}