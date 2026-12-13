// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.media

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.UriMatcher
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.utils.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/**
 * Official WhatsApp Android Sticker ContentProvider.
 * Serves staged WhatsApp-spec animated packs (512x512 WebP <= 500 KB, 3-30 stickers per pack,
 * 96x96 tray.png) from `filesDir/whatsapp_packs/<packId>/`.
 */
class WhatsAppStickerProvider : ContentProvider() {

    companion object {
        private const val TAG = "WhatsAppStickerProvider"
        private const val METADATA_CODE = 1
        private const val METADATA_CODE_FOR_SINGLE_PACK = 2
        private const val STICKERS_CODE = 3
        private const val STICKERS_ASSET_CODE = 4

        const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.whatsapp_stickers"
        const val MAX_PER_PACK = 25

        private val METADATA_COLUMNS = arrayOf(
            "sticker_pack_identifier",
            "sticker_pack_name",
            "sticker_pack_publisher",
            "sticker_pack_icon",
            "android_play_store_link",
            "ios_app_download_link",
            "sticker_pack_publisher_email",
            "sticker_pack_publisher_website",
            "sticker_pack_privacy_policy_website",
            "sticker_pack_license_agreement_website",
            "image_data_version",
            "whatsapp_will_not_cache_stickers",
            "animated_sticker_pack",
        )
        private val STICKER_COLUMNS = arrayOf("sticker_file_name", "sticker_emoji")

        fun packsRoot(ctx: Context): File = File(ctx.filesDir, "whatsapp_packs").apply { mkdirs() }
    }

    private val matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(AUTHORITY, "metadata", METADATA_CODE)
        addURI(AUTHORITY, "metadata/*", METADATA_CODE_FOR_SINGLE_PACK)
        addURI(AUTHORITY, "stickers/*", STICKERS_CODE)
        addURI(AUTHORITY, "stickers_asset/*/*", STICKERS_ASSET_CODE)
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val ctx = context ?: return null
        return when (matcher.match(uri)) {
            METADATA_CODE -> {
                val cursor = MatrixCursor(METADATA_COLUMNS)
                packsRoot(ctx).listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { dir ->
                    addMetaRow(cursor, dir)
                }
                cursor
            }
            METADATA_CODE_FOR_SINGLE_PACK -> {
                val id = uri.lastPathSegment?.takeIf { safePathSegment(it) } ?: return null
                val dir = File(packsRoot(ctx), id)
                val cursor = MatrixCursor(METADATA_COLUMNS)
                if (dir.isDirectory) addMetaRow(cursor, dir)
                cursor
            }
            STICKERS_CODE -> {
                val id = uri.lastPathSegment?.takeIf { safePathSegment(it) } ?: return null
                val metaFile = File(File(packsRoot(ctx), id), "meta.json")
                val cursor = MatrixCursor(STICKER_COLUMNS)
                if (metaFile.exists()) {
                    runCatching {
                        val arr = JSONObject(metaFile.readText()).optJSONArray("stickers") ?: JSONArray()
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            cursor.addRow(arrayOf(o.getString("file"), o.optString("emoji", "😊")))
                        }
                    }
                }
                cursor
            }
            else -> null
        }
    }

    private fun addMetaRow(cursor: MatrixCursor, dir: File) {
        val metaFile = File(dir, "meta.json")
        if (!metaFile.exists()) return
        runCatching {
            val j = JSONObject(metaFile.readText())
            cursor.addRow(
                arrayOf(
                    j.getString("id"),
                    j.getString("name"),
                    j.optString("publisher", "Open Hub"),
                    j.optString("tray", "tray.png"),
                    "",
                    "",
                    "",
                    "https://github.com/jrod-86/open-keyboard",
                    "",
                    "",
                    j.optString("version", "1"),
                    1,
                    1,
                )
            )
        }.onFailure { Log.w(TAG, "Bad meta.json in ${dir.name}", it) }
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
        if (matcher.match(uri) != STICKERS_ASSET_CODE) return null
        val ctx = context ?: return null
        val segs = uri.pathSegments
        if (segs.size < 3) return null
        val packId = segs[segs.size - 2]
        val fileName = segs[segs.size - 1]
        if (!safePathSegment(packId) || !safePathSegment(fileName)) return null
        val file = File(File(packsRoot(ctx), packId), fileName)
        if (!file.exists()) return null
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    override fun getType(uri: Uri): String? = when (matcher.match(uri)) {
        METADATA_CODE -> "vnd.android.cursor.dir/vnd.$AUTHORITY.metadata"
        METADATA_CODE_FOR_SINGLE_PACK -> "vnd.android.cursor.item/vnd.$AUTHORITY.metadata"
        STICKERS_CODE -> "vnd.android.cursor.dir/vnd.$AUTHORITY.stickers"
        STICKERS_ASSET_CODE -> if (uri.lastPathSegment?.endsWith(".png") == true) "image/png" else "image/webp"
        else -> null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

/** True when [seg] is a single safe path segment: non-blank, no "..", no path separators. */
internal fun safePathSegment(seg: String?): Boolean =
    !seg.isNullOrBlank() && !seg.contains("..") && !seg.contains('/') && !seg.contains('\\')

/** Downloads a WhatsApp-spec animated WebP ZIP, splits it into <=30-sticker chunks, and launches WhatsApp import. */
object WhatsAppStickerBridge {
    private const val ACTION_ENABLE_PACK = "com.whatsapp.intent.action.ENABLE_STICKER_PACK"
    private const val PACK_VERSION = "2"

    fun isWhatsAppInstalled(ctx: Context): Boolean {
        val pm = ctx.packageManager
        return listOf("com.whatsapp", "com.whatsapp.w4b").any { pkg ->
            runCatching { pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0)) }.isSuccess
        }
    }

    fun chunkCount(totalStickers: Int): Int =
        ((totalStickers + WhatsAppStickerProvider.MAX_PER_PACK - 1) / WhatsAppStickerProvider.MAX_PER_PACK).coerceAtLeast(1)

    /**
     * Stages all <=30-sticker chunks for `pack` from `pack.whatsappUrl` into `filesDir/whatsapp_packs/`
     * and returns the `(waPackId, waPackName)` pair for `chunkIndex` (0-based).
     */
    fun stageChunk(ctx: Context, pack: StorePack, chunkIndex: Int): Pair<String, String> {
        val waUrl = pack.whatsappUrl ?: error("No WhatsApp pack URL available for ${pack.name}")
        val totalChunks = chunkCount(pack.count)
        val safeBase = pack.id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val targetId = if (totalChunks == 1) safeBase else "${safeBase}_p${chunkIndex + 1}"
        val targetName = if (totalChunks == 1) pack.name else "${pack.name} (${chunkIndex + 1}/$totalChunks)"
        val targetDir = File(WhatsAppStickerProvider.packsRoot(ctx), targetId)

        // Reuse already-staged chunk ONLY if it matches the current PACK_VERSION (25-sticker split)
        val existingMeta = File(targetDir, "meta.json")
        if (existingMeta.exists() && File(targetDir, "tray.png").exists()) {
            val ver = runCatching { JSONObject(existingMeta.readText()).optString("version") }.getOrNull()
            if (ver == PACK_VERSION) return targetId to targetName
        }

        // Download WhatsApp-spec ZIP(s) (512x512 WebP <= 500 KB each) and split into 25-sticker chunks
        val waUrls = listOf(waUrl) + pack.extraWhatsappUrls
        val entriesByName = linkedMapOf<String, ByteArray>()
        for (url in waUrls) {
            val zipBytes = Klipy.download(url)
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    if (!e.isDirectory && e.name.endsWith(".webp", ignoreCase = true)) {
                        entriesByName[e.name.substringAfterLast('/')] = zis.readBytes()
                    }
                    e = zis.nextEntry
                }
            }
        }
        val entries = entriesByName.entries.map { it.key to it.value }.sortedBy { it.first }
        require(entries.size >= 3) { "WhatsApp packs require at least 3 stickers" }

        // Fallback 96x96 PNG tray icon from the pack cover icon
        val iconBytes = Klipy.download(pack.iconUrl)
        val fallbackBmp = BitmapFactory.decodeByteArray(iconBytes, 0, iconBytes.size)
            ?: error("Couldn't decode tray icon")

        val chunks = entries.chunked(WhatsAppStickerProvider.MAX_PER_PACK)
        chunks.forEachIndexed { idx, slice ->
            if (slice.size < 3) return@forEachIndexed
            val cid = if (chunks.size == 1) safeBase else "${safeBase}_p${idx + 1}"
            val cname = if (chunks.size == 1) pack.name else "${pack.name} (${idx + 1}/${chunks.size})"
            val dir = File(WhatsAppStickerProvider.packsRoot(ctx), cid).apply {
                if (exists()) deleteRecursively()
                mkdirs()
            }

            // Use the first sticker of this part as its unique tray icon so parts look distinct in WhatsApp!
            val partRaw = runCatching { BitmapFactory.decodeByteArray(slice[0].second, 0, slice[0].second.size) }.getOrNull()
            val trayBmp = Bitmap.createScaledBitmap(partRaw ?: fallbackBmp, 96, 96, true)
            FileOutputStream(File(dir, "tray.png")).use { trayBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            trayBmp.recycle()
            if (partRaw != null && partRaw !== fallbackBmp) partRaw.recycle()

            val stickersArr = JSONArray()
            slice.forEach { (fname, bytes) ->
                File(dir, fname).writeBytes(bytes)
                stickersArr.put(JSONObject().put("file", fname).put("emoji", "😊"))
            }
            val meta = JSONObject()
                .put("id", cid)
                .put("name", cname)
                .put("publisher", "Open Hub")
                .put("tray", "tray.png")
                .put("version", PACK_VERSION)
                .put("stickers", stickersArr)
            File(dir, "meta.json").writeText(meta.toString())
        }
        fallbackBmp.recycle()

        return targetId to targetName
    }

    fun buildEnablePackIntent(waPackId: String, waPackName: String): Intent =
        Intent(ACTION_ENABLE_PACK).apply {
            putExtra("sticker_pack_id", waPackId)
            putExtra("sticker_pack_authority", WhatsAppStickerProvider.AUTHORITY)
            putExtra("sticker_pack_name", waPackName)
        }
}
