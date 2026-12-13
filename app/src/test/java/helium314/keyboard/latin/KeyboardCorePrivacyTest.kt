// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.utils.prefs
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Deterministic safety-net tests for the privacy-sensitive keyboard core:
 * TextShortcuts, FancyText, MyInfo, SlashCommands, SmsCodes and ClipboardHistoryManager.codeIn.
 * All run under Robolectric; no network, no real UI.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KeyboardCorePrivacyTest {

    private lateinit var ctx: Context

    private fun resetTextShortcutsCache() {
        val f = TextShortcuts::class.java.getDeclaredField("cache")
        f.isAccessible = true
        f.set(TextShortcuts, null)
    }

    private fun resetState() {
        ctx.prefs().edit().remove(TextShortcuts.PREF).apply()
        resetTextShortcutsCache()
        TextShortcuts.forget()
        FancyText.style = null
        SmsCodes.used()
        SmsCodes.onNewCode = null
    }

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        resetState()
    }

    @After
    fun tearDown() {
        resetState()
    }

    private fun mockIc(): InputConnection = Mockito.mock(InputConnection::class.java)

    private fun styleNamed(name: String): FancyText.Style = FancyText.styles.first { it.name == name }

    private fun boldA(): String = String(Character.toChars(0x1D41A)) // 'a' in Mathetical Bold Small? -> Bold small a

    // ---------- TextShortcuts ----------

    @Test
    fun textShortcutsLoadReturnsBuiltInExamplesWhenNothingSaved() {
        val list = TextShortcuts.load(ctx)
        assertEquals(listOf(TextShortcuts.Shortcut("omw", "On my way!"), TextShortcuts.Shortcut("brb", "Be right back")), list)
    }

    @Test
    fun textShortcutsSaveLoadRoundTrip() {
        val mine = listOf(TextShortcuts.Shortcut("haha", "ha ha ha"), TextShortcuts.Shortcut("gg", "good game"))
        TextShortcuts.save(ctx, mine)
        resetTextShortcutsCache()
        assertEquals(mine, TextShortcuts.load(ctx))
    }

    @Test
    fun textShortcutsCorruptJsonFallsBackToExamples() {
        ctx.prefs().edit().putString(TextShortcuts.PREF, "{not json at all").apply()
        resetTextShortcutsCache()
        assertEquals(listOf(TextShortcuts.Shortcut("omw", "On my way!"), TextShortcuts.Shortcut("brb", "Be right back")), TextShortcuts.load(ctx))
    }

    @Test
    fun textShortcutsExpandOnSpaceReplacesShortcut() {
        val ic = mockIc()
        Mockito.`when`(ic.getTextBeforeCursor(64, 0)).thenReturn("omw")
        assertTrue(TextShortcuts.expandOnSpace(ctx, ic, {}, { _, _ -> }))
        Mockito.verify(ic).deleteSurroundingText(3, 0)
        Mockito.verify(ic).commitText("On my way! ", 1)
    }

    @Test
    fun textShortcutsExpandOnSpaceIsCaseInsensitive() {
        val ic = mockIc()
        Mockito.`when`(ic.getTextBeforeCursor(64, 0)).thenReturn("OMW")
        assertTrue(TextShortcuts.expandOnSpace(ctx, ic, {}, { _, _ -> }))
        Mockito.verify(ic).commitText("On my way! ", 1)
    }

    @Test
    fun textShortcutsExpandOnSpaceWithoutMatchDoesNothing() {
        val ic = mockIc()
        Mockito.`when`(ic.getTextBeforeCursor(64, 0)).thenReturn("hello")
        assertFalse(TextShortcuts.expandOnSpace(ctx, ic, {}, { _, _ -> }))
        Mockito.verify(ic, Mockito.never()).commitText(Mockito.anyString(), Mockito.anyInt())
    }

    @Test
    fun textShortcutsExpandOnSpaceWithEmptyShortcutListDoesNothing() {
        TextShortcuts.save(ctx, emptyList())
        val ic = mockIc()
        Mockito.`when`(ic.getTextBeforeCursor(64, 0)).thenReturn("omw")
        assertFalse(TextShortcuts.expandOnSpace(ctx, ic, {}, { _, _ -> }))
        Mockito.verify(ic, Mockito.never()).commitText(Mockito.anyString(), Mockito.anyInt())
    }

    @Test
    fun textShortcutsUndoOnDeletePutsShortcutBack() {
        val ic = mockIc()
        Mockito.`when`(ic.getTextBeforeCursor(64, 0)).thenReturn("omw")
        assertTrue(TextShortcuts.expandOnSpace(ctx, ic, {}, { _, _ -> }))
        Mockito.`when`(ic.getTextBeforeCursor(11, 0)).thenReturn("On my way! ")
        assertTrue(TextShortcuts.undoOnDelete(ic, { _, _ -> }))
        Mockito.verify(ic).deleteSurroundingText(11, 0)
        Mockito.verify(ic).commitText("omw", 1)
    }

    @Test
    fun textShortcutsForgetClearsUndo() {
        val ic = mockIc()
        Mockito.`when`(ic.getTextBeforeCursor(64, 0)).thenReturn("omw")
        assertTrue(TextShortcuts.expandOnSpace(ctx, ic, {}, { _, _ -> }))
        TextShortcuts.forget()
        assertFalse(TextShortcuts.undoOnDelete(ic, { _, _ -> }))
    }

    // ---------- FancyText ----------

    @Test
    fun fancyTextStyledBoldMapsLetters() {
        assertEquals(boldA(), FancyText.styled(styleNamed("Bold"), "a"))
    }

    @Test
    fun fancyTextHandleWithoutStyleReturnsFalse() {
        val ic = mockIc()
        assertFalse(FancyText.handle(ic, 'a'.code, false, {}, { _, _ -> }))
        Mockito.verify(ic, Mockito.never()).commitText(Mockito.anyString(), Mockito.anyInt())
    }

    @Test
    fun fancyTextHandleTypesStyledLetter() {
        FancyText.style = styleNamed("Bold")
        assertTrue(FancyText.handle(mockIc(), 'a'.code, false, {}, { _, _ -> }))
        val ic = Mockito.mock(InputConnection::class.java)
        FancyText.style = styleNamed("Bold")
        assertTrue(FancyText.handle(ic, 'a'.code, false, {}, { _, _ -> }))
        Mockito.verify(ic).commitText(boldA(), 1)
    }

    @Test
    fun fancyTextHandleSpaceTypedNormally() {
        FancyText.style = styleNamed("Bold")
        val ic = mockIc()
        assertFalse(FancyText.handle(ic, ' '.code, false, {}, { _, _ -> }))
        Mockito.verify(ic, Mockito.never()).commitText(Mockito.anyString(), Mockito.anyInt())
    }

    @Test
    fun fancyTextHandleDeleteRemovesStruckLetterWithMarks() {
        FancyText.style = styleNamed("Strike")
        val ic = mockIc()
        Mockito.`when`(ic.getTextBeforeCursor(16, 0)).thenReturn("a\u0336")
        assertTrue(FancyText.handle(ic, 0, true, {}, { _, _ -> }))
        Mockito.verify(ic).deleteSurroundingText(2, 0)
    }

    @Test
    fun fancyTextHandleDeletePlainLetterUnderBoldStyleReturnsFalse() {
        FancyText.style = styleNamed("Bold")
        val ic = mockIc()
        Mockito.`when`(ic.getTextBeforeCursor(16, 0)).thenReturn("x")
        assertFalse(FancyText.handle(ic, 0, true, {}, { _, _ -> }))
        Mockito.verify(ic, Mockito.never()).deleteSurroundingText(Mockito.anyInt(), Mockito.anyInt())
    }

    @Test
    fun fancyTextOnStartInputClearsStyleInOtherApp() {
        FancyText.style = styleNamed("Bold")
        FancyText.onStartInput("com.some.other.app")
        assertNull(FancyText.style)
    }

    @Test
    fun fancyTextOnStartInputWithNullKeepsStyle() {
        FancyText.style = styleNamed("Bold")
        FancyText.onStartInput(null)
        assertNotNull(FancyText.style)
    }

    // ---------- MyInfo ----------

    private fun editorInfo(inputType: Int, hint: String? = null) = EditorInfo().apply {
        this.inputType = inputType
        hintText = hint
    }

    @Test
    fun myInfoKindOfNullEditorInfoIsNull() {
        assertNull(MyInfo.kindOf(null))
    }

    @Test
    fun myInfoKindOfEmailVariationsAgree() {
        val email = MyInfo.kindOf(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertNotNull(email)
        assertEquals(email, MyInfo.kindOf(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)))
    }

    @Test
    fun myInfoKindOfPasswordBoxesIsNull() {
        assertNull(MyInfo.kindOf(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)))
        assertNull(MyInfo.kindOf(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)))
        assertNull(MyInfo.kindOf(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)))
    }

    @Test
    fun myInfoKindOfPhoneClassAndHintAgree() {
        val phone = MyInfo.kindOf(editorInfo(InputType.TYPE_CLASS_PHONE))
        assertNotNull(phone)
        assertEquals(phone, MyInfo.kindOf(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL, "Mobile number")))
    }

    @Test
    fun myInfoIsPasswordDetectsAllPasswordTypes() {
        assertTrue(MyInfo.isPassword(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)))
        assertTrue(MyInfo.isPassword(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)))
        assertTrue(MyInfo.isPassword(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)))
        assertTrue(MyInfo.isPassword(editorInfo(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)))
    }

    @Test
    fun myInfoIsPasswordFalseForNormalBoxes() {
        assertFalse(MyInfo.isPassword(null))
        assertFalse(MyInfo.isPassword(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL)))
        assertFalse(MyInfo.isPassword(editorInfo(InputType.TYPE_CLASS_PHONE)))
    }

    @Test
    fun myInfoCompletionFindsSavedTextFromThreeLetters() {
        TextShortcuts.save(ctx, listOf(TextShortcuts.Shortcut("saved", "Hello world")))
        assertEquals("hel" to "Hello world", MyInfo.completion(ctx, "hel"))
        assertEquals("HEL" to "Hello world", MyInfo.completion(ctx, "  HEL"))
    }

    @Test
    fun myInfoCompletionShortTokenIsNull() {
        TextShortcuts.save(ctx, listOf(TextShortcuts.Shortcut("saved", "Hello world")))
        assertNull(MyInfo.completion(ctx, "he"))
    }

    @Test
    fun myInfoCompletionNoMatchIsNull() {
        TextShortcuts.save(ctx, listOf(TextShortcuts.Shortcut("saved", "Hello world")))
        assertNull(MyInfo.completion(ctx, "zzz"))
    }

    @Test
    fun myInfoMatchEmailFromSavedShortcut() {
        TextShortcuts.save(ctx, listOf(TextShortcuts.Shortcut("my email", "me@example.com")))
        val kind = MyInfo.kindOf(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))!!
        assertEquals("me@example.com", MyInfo.match(ctx, kind))
    }

    @Test
    fun myInfoMatchPhoneNeedsEnoughDigits() {
        TextShortcuts.save(ctx, listOf(TextShortcuts.Shortcut("my phone", "+61 400 123 456")))
        val kind = MyInfo.kindOf(editorInfo(InputType.TYPE_CLASS_PHONE))!!
        assertEquals("+61 400 123 456", MyInfo.match(ctx, kind))
        TextShortcuts.save(ctx, listOf(TextShortcuts.Shortcut("my phone", "abc def")))
        assertNull(MyInfo.match(ctx, kind))
    }

    @Test
    fun myInfoMatchAddressAndNameFromTriggers() {
        TextShortcuts.save(ctx, listOf(
            TextShortcuts.Shortcut("home address", "1 Main Street"),
            TextShortcuts.Shortcut("my name", "Jane Doe"),
        ))
        val address = MyInfo.kindOf(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS))!!
        assertEquals("1 Main Street", MyInfo.match(ctx, address))
        val name = MyInfo.kindOf(editorInfo(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME))!!
        assertEquals("Jane Doe", MyInfo.match(ctx, name))
    }

    // ---------- SlashCommands ----------

    @Test
    fun slashCommandsCalcBasics() {
        assertEquals(84.0, SlashCommands.calc("12*7"))
        assertEquals(1024.0, SlashCommands.calc("2^10"))
        assertEquals(9.0, SlashCommands.calc("(1+2)*3"))
    }

    @Test
    fun slashCommandsCalcPercentAndCommaDecimals() {
        assertEquals(0.5, SlashCommands.calc("50%"))
        assertEquals(2.0, SlashCommands.calc("1,5+0,5"))
    }

    @Test
    fun slashCommandsCalcGarbageIsNull() {
        assertNull(SlashCommands.calc("hello"))
        assertNull(SlashCommands.calc(""))
    }

    @Test
    fun slashCommandsConvertUnits() {
        assertEquals("3.107 mi", SlashCommands.convert("5 km to mi"))
        assertEquals("22.05 lb", SlashCommands.convert("10 kg to lb"))
        assertEquals("212 \u00b0F", SlashCommands.convert("100 c to f"))
    }

    @Test
    fun slashCommandsConvertUnknownIsNull() {
        assertNull(SlashCommands.convert("5 mm to kg"))
        assertNull(SlashCommands.convert("5 pizza to g"))
    }

    @Test
    fun slashCommandsMatchCalcAndEquals() {
        val calc = SlashCommands.match("/calc 12*7")
        assertNotNull(calc)
        // slash regex captures the whole command "/calc 12*7" (10 chars) as replaceLength
        assertEquals(10, calc.replaceLength)
        assertEquals("84", calc.shown)
        assertEquals("84", calc.insert)
        val eq = SlashCommands.match("= 2+2")
        assertNotNull(eq)
        assertEquals(5, eq.replaceLength)
        assertEquals("= 4", eq.shown)
        assertEquals("4", eq.insert)
    }

    @Test
    fun slashCommandsMatchUnknownCommandIsNull() {
        assertNull(SlashCommands.match("/xyz"))
    }

    @Test
    fun slashCommandsInCommand() {
        assertTrue(SlashCommands.inCommand("/calc 12*7"))
        assertTrue(SlashCommands.inCommand("= 2+2"))
        assertFalse(SlashCommands.inCommand("hello world"))
        assertFalse(SlashCommands.inCommand(null))
    }

    // ---------- SmsCodes ----------

    @Test
    fun smsCodesFindParsesCodes() {
        assertEquals("123456", SmsCodes.find("Your code is G-123456"))
        assertEquals("987654", SmsCodes.find("Verification code: 987654"))
        assertEquals("1234", SmsCodes.find("Born in 2003, code 1234"))
    }

    @Test
    fun smsCodesFindWithoutKeywordIsNull() {
        assertNull(SmsCodes.find("Call me on 555 1234"))
        assertNull(SmsCodes.find("Hello there"))
    }

    @Test
    fun smsCodesRecentExpiresAfterThreeMinutes() {
        SmsCodes.offer("4321")
        assertEquals("4321", SmsCodes.recent())
        // advance the clock past the 3-minute validity window (VALID_MS = 180000)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(181_000))
        assertNull(SmsCodes.recent())
    }

    @Test
    fun smsCodesUsedClearsRecent() {
        SmsCodes.offer("4321")
        assertEquals("4321", SmsCodes.recent())
        SmsCodes.used()
        assertNull(SmsCodes.recent())
    }

    // ---------- ClipboardHistoryManager.codeIn ----------

    @Test
    fun codeInFindsSpacedAndPlainCodes() {
        assertEquals("123456", ClipboardHistoryManager.codeIn("123456"))
        assertEquals("123456", ClipboardHistoryManager.codeIn("123 456"))
        assertEquals("123456", ClipboardHistoryManager.codeIn("123-456"))
        assertEquals("12345678", ClipboardHistoryManager.codeIn("12 34 56 78"))
    }

    @Test
    fun codeInFindsCodeInsideText() {
        assertEquals("123456", ClipboardHistoryManager.codeIn("Your code is 123456"))
    }

    @Test
    fun codeInRejectsAmbiguousAndLongText() {
        assertNull(ClipboardHistoryManager.codeIn("Hello there"))
        assertNull(ClipboardHistoryManager.codeIn("1234567890"))
        assertNull(ClipboardHistoryManager.codeIn("123456 and 789012"))
        assertNull(ClipboardHistoryManager.codeIn("a".repeat(301)))
    }
    // ---------- Incognito privacy gates (Job 3c) ----------

    @Test
    fun textShortcutsExpandOnSpaceIncognitoRefusesToExpand() {
        val ic = mockIc()
        Mockito.`when`(ic.getTextBeforeCursor(64, 0)).thenReturn("omw")
        assertFalse(TextShortcuts.expandOnSpace(ctx, ic, {}, { _, _ -> }, incognito = true))
        Mockito.verify(ic, Mockito.never()).commitText(Mockito.anyString(), Mockito.anyInt())
        Mockito.verify(ic, Mockito.never()).deleteSurroundingText(Mockito.anyInt(), Mockito.anyInt())
    }

    @Test
    fun textShortcutsExpandOnSpaceNotIncognitoStillExpands() {
        val ic = mockIc()
        Mockito.`when`(ic.getTextBeforeCursor(64, 0)).thenReturn("omw")
        assertTrue(TextShortcuts.expandOnSpace(ctx, ic, {}, { _, _ -> }, incognito = false))
        Mockito.verify(ic).commitText("On my way! ", 1)
    }

    @Test
    fun fancyTextHandleIncognitoRefusesEvenWithStyleActive() {
        FancyText.style = styleNamed("Bold")
        val ic = mockIc()
        assertFalse(FancyText.handle(ic, 'a'.code, false, {}, { _, _ -> }, incognito = true))
        Mockito.verify(ic, Mockito.never()).commitText(Mockito.anyString(), Mockito.anyInt())
        // the style itself is left alone — onStartInput still decides when it resets
        assertNotNull(FancyText.style)
    }

    @Test
    fun myInfoChipAllowedFalseWhenIncognitoOrPassword() {
        assertTrue(MyInfo.chipAllowed(false, false))
        assertFalse(MyInfo.chipAllowed(true, false))
        assertFalse(MyInfo.chipAllowed(false, true))
        assertFalse(MyInfo.chipAllowed(true, true))
    }

    @Test
    fun slashCommandsChipAllowedFalseWhenIncognito() {
        assertTrue(SlashCommands.chipAllowed(false))
        assertFalse(SlashCommands.chipAllowed(true))
    }

    // ---------- Fixed-length password clip mask (Job 3c) ----------

    @Test
    fun passwordClipMaskIsFixedLengthAndHidesContent() {
        assertEquals(ClipboardHistoryManager.PASSWORD_CLIP_MASK, ClipboardHistoryManager.maskSensitiveClip("ab", true))
        assertEquals(ClipboardHistoryManager.PASSWORD_CLIP_MASK, ClipboardHistoryManager.maskSensitiveClip("a".repeat(200), true))
        assertEquals(ClipboardHistoryManager.maskSensitiveClip("ab", true), ClipboardHistoryManager.maskSensitiveClip("a".repeat(200), true))
        assertEquals("hello world", ClipboardHistoryManager.maskSensitiveClip("hello world", false))
    }
}
