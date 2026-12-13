// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

/**
 * Decision 4 (d4-widget-music-process): both Open Waves app widget receivers must run in
 * the ":music" process so APK-update and boot widget refreshes never wake the main IME process.
 */
class OpenWavesWidgetManifestTest {
    /** Finds [relative] (e.g. "AndroidManifest.xml") under src/main or app/src/main.
     * :app:testDebugUnitTest runs with cwd = app/, so try both bases. */
    private fun sourceFile(relative: String): File {
        for (base in listOf("src/main", "app/src/main")) {
            val file = File(base, relative)
            if (file.isFile) return file
        }
        throw AssertionError("Missing $relative (looked under src/main and app/src/main)")
    }

    private fun parse(file: File): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement

    private fun receivers(): List<Element> {
        val nodes = parse(sourceFile("AndroidManifest.xml")).getElementsByTagName("receiver")
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun receiver(name: String): Element {
        val matches = receivers().filter { it.getAttribute("android:name") == name }
        assertEquals("Expected exactly one <receiver> for $name", 1, matches.size)
        return matches.first()
    }

    @Test
    fun playerWidgetRunsInMusicProcess() {
        assertEquals(":music", receiver("helium314.keyboard.music.PlayerWidget").getAttribute("android:process"))
    }

    @Test
    fun iconWidgetRunsInMusicProcess() {
        assertEquals(":music", receiver("helium314.keyboard.music.OpenWavesIconWidget").getAttribute("android:process"))
    }
}