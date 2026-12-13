// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Shared answer cache for remote "/" commands (MCP tools via [McpServers] and plugin apps via
 * [CommandPlugins]). It remembers answers by key, trims over-long answers, drops the whole cache
 * when it grows past [maxEntries], makes sure two concurrent asks for the same key only fetch once,
 * and posts the caller's callback on the main thread when the answer is back.
 */
class ExternalAnswerCache(private val maxEntries: Int) {
    companion object {
        /** Answers longer than this are trimmed to this many characters before being cached. */
        const val MAX_CHARS = 5_000
    }

    private val answers = ConcurrentHashMap<String, String>()
    private val asking = ConcurrentHashMap.newKeySet<String>()
    private val main = Handler(Looper.getMainLooper())

    /** The cached answer for [key], or null if nothing was cached for it. */
    fun answer(key: String): String? = answers[key]

    /** True while a fetch for [key] is still in flight. */
    fun isAsking(key: String): Boolean = key in asking

    /**
     * Fetches the answer for [key] unless one is already in flight. [fetch] runs on a background
     * thread; its result (null stored as "") is trimmed to [MAX_CHARS] and cached, then [onAnswer]
     * is posted to the main thread. A second call for the same key while the first fetch is running
     * does nothing, so concurrent asks only fetch once.
     */
    fun ask(key: String, onAnswer: () -> Unit, fetch: () -> String?) {
        if (!asking.add(key)) return
        thread(name = "external-answer") {
            val text = fetch()
            if (answers.size > maxEntries) answers.clear()
            answers[key] = text?.take(MAX_CHARS).orEmpty()
            asking.remove(key)
            main.post(onAnswer)
        }
    }

    /** Forgets every cached answer and every in-flight ask. */
    fun clear() {
        answers.clear()
        asking.clear()
    }
}