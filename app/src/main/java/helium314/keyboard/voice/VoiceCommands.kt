// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.voice

/** Gboard-style spoken punctuation for voice typing. */
object VoiceCommands {

    // longest phrases first so "exclamation mark" wins over a shorter match
    private val marks = listOf(
        "new paragraph" to "\n\n", "next paragraph" to "\n\n", "new lines" to "\n", "new line" to "\n", "next line" to "\n",
        // what the speech models sometimes hear instead of "new line"
        "near line" to "\n", "knew line" to "\n", "newline" to "\n",
        "exclamation mark" to "!", "exclamation point" to "!", "question mark" to "?",
        "full stop" to ".", "comma" to ",", "semicolon" to ";", "semi colon" to ";",
        "colon" to ":", "ellipsis" to "…", "dot dot dot" to "…",
        "open bracket" to "(", "close bracket" to ")", "open quote" to "\"", "close quote" to "\"",
        "hyphen" to "-", "dash" to " –", "ampersand" to "&", "at sign" to "@", "hashtag" to "#",
    )
    private val markRegex = marks.map { (spoken, symbol) ->
        Regex("[ ,.]*\\b${spoken.replace(" ", "[ -]")}\\b[,.]?", RegexOption.IGNORE_CASE) to symbol
    }

    // Open Keyboard (test 217): made once, not on every live word update (10 times a second while talking)
    private val spacedNewLine = Regex(" *\n *")
    private val openBracketSpace = Regex("\\( +")
    private val tagSpace = Regex("([@#]) +")
    private val doubleSpace = Regex(" {2,}")
    private val spaceBeforeMark = Regex(" +([,.!?;:…)])")
    private val sentenceStart = Regex("([.!?…]\\s+|\n)([a-z])")

    /** Turns spoken punctuation ("comma", "new line") into symbols and fixes capitals after them.
     *  Always on while voice typing — no plugin switch needed (R6.6). */
    fun punctuate(text: String): String {
        var t = text
        for ((regex, symbol) in markRegex) {
            t = regex.replace(t) { m ->
                val opening = symbol == "(" || (symbol == "\"" && m.value.contains("open", true))
                when {
                    opening -> " $symbol"
                    symbol.startsWith("\n") -> symbol
                    symbol == " –" || symbol == "&" || symbol == "@" || symbol == "#" -> " ${symbol.trim()} "
                    else -> symbol
                }
            }
        }
        // tidy spaces
        t = t.replace(spacedNewLine, "\n").replace(openBracketSpace, "(").replace(tagSpace, "$1")
            .replace(doubleSpace, " ").replace(spaceBeforeMark, "$1")
        // capital letter after a sentence end or a new line
        t = sentenceStart.replace(t) { it.groupValues[1] + it.groupValues[2].uppercase() }
        return t.trimStart(' ')
    }
}