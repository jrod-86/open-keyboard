// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.os.Looper
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for [ExternalAnswerCache], the shared ask/cache helper behind [McpServers.ask] and
 * [CommandPlugins.answer]: caching, the 5,000-char answer cap, max-entries eviction,
 * in-flight deduplication and [ExternalAnswerCache.clear].
 *
 * Fetches run on background threads, so every assertion waits for the cache to settle instead of
 * sleeping on a fixed delay.
 */
@RunWith(RobolectricTestRunner::class)
class ExternalAnswerCacheTest {

    /** Waits until [predicate] is true, up to [timeoutMs]. Fails the test if it never becomes true. */
    private fun awaitUntil(timeoutMs: Long = 5_000, what: String = "condition", predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue(false, "timed out waiting for: $what")
    }

    /** Asks [key] and waits until the answer is cached. */
    private fun askAndWait(cache: ExternalAnswerCache, key: String, answer: String) {
        cache.ask(key, {}) { answer }
        awaitUntil { cache.answer(key) != null }
    }

    @Test fun `caches the fetched answer and serves it back`() {
        val cache = ExternalAnswerCache(maxEntries = 30)
        assertNull(cache.answer("k1"))
        assertFalse(cache.isAsking("k1"))
        askAndWait(cache, "k1", "the answer")
        assertEquals("the answer", cache.answer("k1"))
        assertFalse(cache.isAsking("k1"))
        // a different key is untouched
        assertNull(cache.answer("k2"))
    }

    @Test fun `posts onAnswer to the main thread when the answer arrives`() {
        val cache = ExternalAnswerCache(maxEntries = 30)
        val fired = AtomicBoolean(false)
        cache.ask("k", { fired.set(true) }) { "done" }
        awaitUntil { cache.answer("k") != null }
        // the callback is posted, not run inline; let the main looper drain it
        Thread.sleep(100)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(fired.get(), "onAnswer should have been posted to the main thread")
    }

    @Test fun `trims answers longer than 5000 characters`() {
        val cache = ExternalAnswerCache(maxEntries = 30)
        askAndWait(cache, "long", "x".repeat(6_000))
        assertEquals(ExternalAnswerCache.MAX_CHARS, cache.answer("long")?.length)
        assertEquals("x".repeat(ExternalAnswerCache.MAX_CHARS), cache.answer("long"))
        // an answer of exactly the cap is kept whole
        askAndWait(cache, "exact", "y".repeat(ExternalAnswerCache.MAX_CHARS))
        assertEquals(ExternalAnswerCache.MAX_CHARS, cache.answer("exact")?.length)
    }

    @Test fun `stores null as empty string`() {
        val cache = ExternalAnswerCache(maxEntries = 30)
        cache.ask("none", {}) { null }
        awaitUntil { cache.answer("none") != null }
        assertEquals("", cache.answer("none"))
    }

    @Test fun `evicts the whole cache once it grows past maxEntries`() {
        val cache = ExternalAnswerCache(maxEntries = 2)
        askAndWait(cache, "a", "A")
        askAndWait(cache, "b", "B")
        askAndWait(cache, "c", "C") // still under the limit: nothing dropped yet
        assertEquals("A", cache.answer("a"))
        assertEquals("B", cache.answer("b"))
        assertEquals("C", cache.answer("c"))
        // the next store sees size > maxEntries and clears everything first
        askAndWait(cache, "d", "D")
        assertNull(cache.answer("a"))
        assertNull(cache.answer("b"))
        assertNull(cache.answer("c"))
        assertEquals("D", cache.answer("d"))
    }

    @Test fun `two concurrent asks for the same key only fetch once`() {
        val cache = ExternalAnswerCache(maxEntries = 30)
        val fetches = AtomicInteger(0)
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        cache.ask("dup", {}) {
            fetches.incrementAndGet()
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            "first"
        }
        awaitUntil { cache.isAsking("dup") }
        started.await(5, TimeUnit.SECONDS)
        // second ask while the first fetch is still in flight: must not fetch again
        cache.ask("dup", {}) { fetches.incrementAndGet(); "second" }
        assertTrue(cache.isAsking("dup"))
        release.countDown()
        awaitUntil { cache.answer("dup") != null }
        assertEquals(1, fetches.get(), "fetch should have run exactly once")
        assertEquals("first", cache.answer("dup"))
        assertFalse(cache.isAsking("dup"))
        // once the first fetch is done, asking again fetches anew (matching the old behaviour)
        cache.ask("dup", {}) { fetches.incrementAndGet(); "third" }
        awaitUntil { cache.answer("dup") == "third" }
        assertEquals(2, fetches.get())
    }

    @Test fun `clear forgets cached answers and in-flight asks`() {
        val cache = ExternalAnswerCache(maxEntries = 30)
        askAndWait(cache, "k", "answer")
        val release = CountDownLatch(1)
        cache.ask("busy", {}) { release.await(5, TimeUnit.SECONDS); "late" }
        awaitUntil { cache.isAsking("busy") }
        cache.clear()
        assertNull(cache.answer("k"))
        assertFalse(cache.isAsking("busy"))
        release.countDown() // let the blocked fetch thread finish
    }

    @Test fun `different keys are cached independently`() {
        val cache = ExternalAnswerCache(maxEntries = 30)
        askAndWait(cache, "one", "1")
        askAndWait(cache, "two", "2")
        assertEquals("1", cache.answer("one"))
        assertEquals("2", cache.answer("two"))
    }
}