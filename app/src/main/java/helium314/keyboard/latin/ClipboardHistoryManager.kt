// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.latin

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.text.InputType
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.compat.ClipboardManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.isValidNumber
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.databinding.ClipboardSuggestionBinding
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.prefs
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ClipboardHistoryManager(
        private val latinIME: LatinIME
) : ClipboardManager.OnPrimaryClipChangedListener {

    private lateinit var clipboardManager: ClipboardManager
    private var clipboardSuggestionView: View? = null
    private var clipboardDao: ClipboardDao? = null
    private var tempPrimaryClip = false

    // Open Keyboard: asking Android for the clipboard is a call to another process, and it was made
    // after every word typed (to decide on the paste chip). Keep the answer until the clipboard
    // changes or the keyboard opens again.
    private var cachedClip: ClipData? = null
    private var clipCached = false
    private fun primaryClip(): ClipData? {
        if (!clipCached) {
            cachedClip = runCatching { clipboardManager.primaryClip }.getOrNull()
            clipCached = true
        }
        return cachedClip
    }
    private fun forgetCachedClip() { clipCached = false; cachedClip = null }

    /** The clip last added to the history, so opening the keyboard doesn't add (and for pictures, copy) it again. */
    private var lastFetchedStamp = Long.MIN_VALUE

    // the paste chip's picture, made small once instead of decoding the full picture on every word
    private var thumbUri: Uri? = null
    private var thumb: android.graphics.Bitmap? = null

    fun onCreate() {
        clipboardManager = latinIME.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager.addPrimaryClipChangedListener(this)
        clipboardDao = ClipboardDao.getInstance(latinIME)
        if (latinIME.mSettings.current.mClipboardHistoryEnabled)
            fetchPrimaryClip()
    }

    /**
     * Open Keyboard: Android pauses the keyboard while it's hidden, so a copy made then may never be
     * announced. Check the clipboard again whenever the keyboard or the clipboard panel opens.
     */
    fun refresh() {
        forgetCachedClip()
        if (latinIME.mSettings.current.mClipboardHistoryEnabled) runCatching { fetchPrimaryClip() }
    }

    fun onDestroy() {
        clipboardManager.removePrimaryClipChangedListener(this)
    }

    override fun onPrimaryClipChanged() {
        forgetCachedClip()
        // Make sure we read clipboard content only if history settings is set
        if (latinIME.mSettings.current.mClipboardHistoryEnabled) {
            fetchPrimaryClip()
            dontShowCurrentSuggestion = false
        }
    }

    // todo for later
    //  setting whether to store sensitive clip data?
    //  care about other clip items than first?
    private fun fetchPrimaryClip() {
        if (tempPrimaryClip) return // avoid updating history
        val clipData = primaryClip() ?: return
        if (clipData.itemCount == 0) return
        val clipItem = clipData.getItemAt(0) ?: return
        val description = clipData.description ?: return
        val timeStamp = ClipboardManagerCompat.getClipTimestamp(clipData)
        if (timeStamp == lastFetchedStamp) return // already in the history
        lastFetchedStamp = timeStamp

        if (description.hasMimeType("text/*")) {
            val content = clipItem.coerceToText(latinIME)
            if (TextUtils.isEmpty(content)) return
            // Open Keyboard: passwords copied from a password manager never go into the history
            if (ClipboardManagerCompat.getClipSensitivity(description) == true) return
            clipboardDao?.addClip(timeStamp, false, content.toString())
            // one-time codes are only useful for a few minutes, so they tidy themselves away
            if (content.length <= 12 && codeIn(content) != null) forgetLater(content.toString(), 5 * 60_000L)
        } else if (maySaveFromUri(clipItem.uri, latinIME)) {
            clipboardDao?.addClipUri(timeStamp, false, clipItem.uri, description, latinIME)
        }
    }

    private fun forgetLater(text: String, delayMs: Long) {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (clipboardDao?.forgetIfUnpinned(text) == false) forgetLater(text, 60_000L) // history open: try again soon
        }, delayMs)
    }

    fun getPrimaryClipIfText(): String? {
        if (tempPrimaryClip) return null // avoid updating history
        val clipData = primaryClip() ?: return null
        if (clipData.itemCount == 0) return null
        val clipItem = clipData.getItemAt(0) ?: return null
        return if (clipData.description?.hasMimeType("text/*") == true)
            clipItem.coerceToText(latinIME).toString().takeIf { it.isNotEmpty() }
        else null
    }

    // fallback method because in some apps there is no supported mime type and commitContend does nothing,
    // but KeyEvent.KEYCODE_PASTE for pasting from primary clip works fine
    // (actually we do change the primary clip, but (try to) revert immediately)
    fun pasteWithoutChangingClips(content: InputContentInfoCompat) {
        Log.d(TAG, "trying fallback pasting with system clipboard")
        val primaryClip = clipboardManager.primaryClip
        val tempClip = ClipData(content.description, ClipData.Item(content.contentUri))
        tempPrimaryClip = true
        clipboardManager.setPrimaryClip(tempClip)
        latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.CLIPBOARD_PASTE, 0,
            Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
        tempPrimaryClip = false
        if (primaryClip == null)
            return
        // we need to wait a little before switching back to the original primary clip
        // a. it can happen that we switch back before the pasting has started, in that case we only past the primary clip
        // b. if we switch while the clip is pasted, it might crash the app (tested with joplin and logseq)
        // todo: replacing the current primary clip is far from ideal, try finding a different way
        GlobalScope.launch {
            delay(500)
            try {
                clipboardManager.setPrimaryClip(primaryClip)
            } catch (e: Exception) {
                Log.i(TAG, "could not go back to old primary clip", e)
                // happens wen the clip was a file
                // try to find it in out clipboard entries
                val clip = clipboardDao?.getAll()?.firstOrNull { it.timeStamp == ClipboardManagerCompat.getClipTimestamp(primaryClip) }
                if (clip?.filename != null)
                    clipboardManager.setPrimaryClip(ClipData(
                        ClipDescription(clip.text, clip.mimeTypes?.toTypedArray()),
                        ClipData.Item(clip.getContentUri(latinIME))
                    ))
                else if (clip != null)
                    clipboardManager.setPrimaryClip(ClipData(
                        ClipDescription("", arrayOf("text/*")),
                        ClipData.Item(clip.text)
                    ))
            }
        }
    }

    fun toggleClipPinned(id: Long) {
        clipboardDao?.togglePinned(id)
    }

    fun clearHistory() {
        clipboardDao?.clearNonPinned()
        ClipboardManagerCompat.clearPrimaryClip(clipboardManager)
        removeClipboardSuggestion()
    }

    fun canRemove(index: Int) = clipboardDao?.isPinned(index) == false

    fun removeEntry(index: Int) {
        if (canRemove(index))
            clipboardDao?.deleteClipAt(index)
    }

    fun sortHistoryEntries() {
        clipboardDao?.sort()
    }

    // We do not want to update history while user is visualizing it, so we check retention only
    // when history is about to be shown
    fun prepareClipboardHistory() = clipboardDao?.clearOldClips(true)

    fun getHistorySize() = clipboardDao?.count() ?: 0

    fun getHistoryEntry(position: Int) = clipboardDao?.getAt(position)

    fun getHistoryEntryContent(id: Long) = clipboardDao?.get(id)

    fun setHistoryChangeListener(listener: ClipboardDao.Listener?) {
        clipboardDao?.listener = listener
    }

    private fun isClipSensitive(inputType: Int): Boolean {
        ClipboardManagerCompat.getClipSensitivity(primaryClip()?.description)?.let { return it }
        return InputTypeUtils.isPasswordInputType(inputType)
    }

    fun getClipboardSuggestionView(editorInfo: EditorInfo?, parent: ViewGroup?): View? {
        // maybe no need to create a new view
        // but a cache has to consider a few possible changes, so better don't implement without need
        clipboardSuggestionView = null
        // Open Keyboard: say in the app's log why no paste chip shows (Settings > About > Save log)
        fun no(why: String): View? {
            Log.i(TAG, "paste chip: none ($why) inputType=0x${Integer.toHexString(editorInfo?.inputType ?: 0)} pkg=${editorInfo?.packageName}")
            return null
        }

        // Open Keyboard: a just-arrived SMS code comes first
        if (parent != null) SmsCodes.recent()?.let { code -> return codeSuggestionView(code, editorInfo, parent) }

        // get the content, or return null
        if (!latinIME.mSettings.current.mSuggestClipboardContent) return no("2")
        if (dontShowCurrentSuggestion) return no("3")
        if (parent == null) return no("4")
        val clipData = primaryClip() ?: return no("5")
        if (clipData.itemCount == 0) return no("6")
        val clipItem = clipData.getItemAt(0) ?: return no("7")
        val hasText = clipData.description?.hasMimeType("text/*") == true
        val hasImage = clipData.description?.hasMimeType("image/*") == true && clipItem.uri != null
        if (!hasText && !hasImage) return no("8")
        val inputType = editorInfo?.inputType ?: InputType.TYPE_NULL
        var content: CharSequence = clipItem.coerceToText(latinIME)
        // Open Keyboard: in a number field offer just the code, even if it was copied as "123 456"
        // or inside a sentence. Codes stay on offer a bit longer, since you switch apps to get them.
        // Open Keyboard (test 219): a copied phone number, email, link or address gets a small sign on the chip, and a
        // phone / email / web address box gets just that part of what was copied. A phone number isn't a code.
        val smart = if (hasText && !isClipSensitive(inputType)) SmartClip.of(content) else null
        val code = if (hasText && smart?.kind != SmartClip.Kind.PHONE) codeIn(content) else null
        if (hasText && InputTypeUtils.isNumberInputType(inputType) && !content.isValidNumber() && code != null) content = code
        if (code == null) smart?.forField(inputType)?.let { content = it }
        val timeStamp = ClipboardManagerCompat.getClipTimestamp(clipData)
        val window = if (code != null && InputTypeUtils.isNumberInputType(inputType)) RECENT_CODE_MILLIS else RECENT_TIME_MILLIS
        if (System.currentTimeMillis() - timeStamp > window) return no("9")

        // create the view
        val binding = ClipboardSuggestionBinding.inflate(LayoutInflater.from(latinIME), parent, false)
        val textView = binding.clipboardSuggestionText
        val clipIcon = KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.PASTE.name.lowercase())
        clipIcon?.setBounds(0, 0, textView.lineHeight, textView.lineHeight) // scale the icon to the text
        textView.setCompoundDrawablesRelative(clipIcon, null, null, null)
        if (hasText) {
            if (TextUtils.isEmpty(content)) return no("10")
            if (InputTypeUtils.isNumberInputType(inputType) && !content.isValidNumber()) return no("11")
            val shortenedContent = content.take(200) // for display only
            KeyboardTypeface.applyToTextView(textView)
            textView.text = maskSensitiveClip((if (code == null) smart?.kind?.badge ?: "" else "") + shortenedContent, isClipSensitive(inputType))
        }
        val onClickListener = View.OnClickListener {
            dontShowCurrentSuggestion = true
            if (hasText) latinIME.onTextInput(content.toString())
            else latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.CLIPBOARD_PASTE, 0,
                Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            binding.root.isGone = true
        }
        textView.setOnClickListener(onClickListener)

        if (hasImage) {
            if (InputTypeUtils.isNumberInputType(inputType)) return no("12")
            val imageView = binding.clipboardSuggestionImage
            imageView.isVisible = true
            try {
                imageView.setImageBitmap(thumbnail(clipItem.uri))
            } catch (e: Exception) {
                Log.w(TAG, "error setting clipboard image", e) // happens with SecurityException: Permission Denial
                return no("13")
            }
            imageView.setOnClickListener(onClickListener)
        }

        val closeButton = binding.clipboardSuggestionClose
        closeButton.setImageDrawable(KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.CLOSE_HISTORY.name.lowercase()))
        // don't, because this makes the button harder to hit (but the size is nice)
        // closeButton.layoutParams.width = textView.lineHeight // scale the icon to the text
        // closeButton.layoutParams.height = textView.lineHeight
        // just shrink the image a little, but don't change button size
        closeButton.scaleX = 0.8f
        closeButton.scaleY = 0.8f
        closeButton.setOnClickListener { removeClipboardSuggestion() }

        val colors = latinIME.mSettings.current.mColors
        textView.setTextColor(colors.get(ColorType.KEY_TEXT))
        clipIcon?.let { colors.setColor(it, ColorType.CLIPBOARD_SUGGESTION_ICON) }
        colors.setColor(closeButton, ColorType.REMOVE_SUGGESTION_ICON)
        colors.setBackground(binding.root, ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)

        clipboardSuggestionView = binding.root
        return clipboardSuggestionView
    }

    private fun thumbnail(uri: Uri): android.graphics.Bitmap {
        if (uri == thumbUri) thumb?.let { return it }
        val max = (latinIME.resources.displayMetrics.density * 96).toInt().coerceAtLeast(64)
        val source = android.graphics.ImageDecoder.createSource(latinIME.contentResolver, uri)
        val bmp = android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width; val h = info.size.height
            val scale = maxOf(w, h).toFloat() / max
            if (scale > 1f) decoder.setTargetSize((w / scale).toInt().coerceAtLeast(1), (h / scale).toInt().coerceAtLeast(1))
        }
        thumbUri = uri; thumb = bmp
        return bmp
    }

    private fun codeSuggestionView(code: String, editorInfo: EditorInfo?, parent: ViewGroup): View? {
        val binding = ClipboardSuggestionBinding.inflate(LayoutInflater.from(latinIME), parent, false)
        val textView = binding.clipboardSuggestionText
        KeyboardTypeface.applyToTextView(textView)
        textView.text = "🔑  Code $code"
        textView.setOnClickListener {
            SmsCodes.used()
            latinIME.onTextInput(code)
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            binding.root.isGone = true
            latinIME.setNeutralSuggestionStrip()
        }
        val closeButton = binding.clipboardSuggestionClose
        closeButton.setImageDrawable(KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.CLOSE_HISTORY.name.lowercase()))
        closeButton.scaleX = 0.8f
        closeButton.scaleY = 0.8f
        closeButton.setOnClickListener {
            SmsCodes.used()
            binding.root.isGone = true
            latinIME.setNeutralSuggestionStrip()
        }
        val colors = latinIME.mSettings.current.mColors
        textView.setTextColor(colors.get(ColorType.KEY_TEXT))
        colors.setColor(closeButton, ColorType.REMOVE_SUGGESTION_ICON)
        colors.setBackground(binding.root, ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)
        clipboardSuggestionView = binding.root
        return clipboardSuggestionView
    }

    private fun removeClipboardSuggestion() {
        dontShowCurrentSuggestion = true
        val csv = clipboardSuggestionView ?: return
        if (csv.parent != null && !csv.isGone) {
            // clipboard view is shown ->
            latinIME.setNeutralSuggestionStrip()
            latinIME.mHandler.postResumeSuggestions(false)
        }
        csv.isGone = true
    }

    companion object {
        private val TAG = "ClipboardHistoryManager"

        // Open Keyboard: fixed-length mask for sensitive clips — a star-per-character mask would
        // reveal how long the copied password / code is.
        internal const val PASSWORD_CLIP_MASK = "••••"

        /** Open Keyboard: hide sensitive clip content behind a fixed-length mask; tapping still pastes the real text. */
        internal fun maskSensitiveClip(text: String, hideContent: Boolean): String = if (hideContent) PASSWORD_CLIP_MASK else text

        // avoid showing the current suggestion because it has been dismissed or pasted
        private var dontShowCurrentSuggestion: Boolean = false

        const val RECENT_CODE_MILLIS = 3 * 60 * 1000L
        private val spacedCode = Regex("""^\s*\d{2,4}(?:[ -]\d{2,4}){0,3}\s*$""")
        private val codeInText = Regex("""(?<![\d.,])\d{4,8}(?![\d.,])""")

        /** The one-time code in copied text: "123 456", "123-456", or "Your code is 123456". */
        fun codeIn(text: CharSequence): String? {
            if (text.length > 300) return null
            if (spacedCode.matches(text)) {
                val digits = text.filter { it.isDigit() }.toString()
                return digits.takeIf { it.length in 4..8 }
            }
            return codeInText.findAll(text).map { it.value }.singleOrNull()
        }
        const val RECENT_TIME_MILLIS = 60 * 1000L // Open Keyboard: 1 minute, so the paste chip doesn't hide the buttons for long

        private fun maySaveFromUri(uri: Uri?, context: Context): Boolean {
            val maxSize = context.prefs().getInt(Settings.PREF_CLIPBOARD_FILES_SIZE_LIMIT, Defaults.PREF_CLIPBOARD_FILES_SIZE_LIMIT)
            val saveUriData = context.prefs().getBoolean(Settings.PREF_CLIPBOARD_USE_FILES, Defaults.PREF_CLIPBOARD_USE_FILES)
            if (uri == null || !saveUriData) return false
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null).use {
                    if (it?.moveToFirst() != true) return false
                    val size = it.getLong(0)
                    return size <= maxSize * 1000000 // maxSize is megabytes
                }
            } catch (e: Exception) {
                Log.w(TAG, "error checking clip size", e) // happens with SecurityException: Permission Denial
                return false
            }
        }
    }
}
