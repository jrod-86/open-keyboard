// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Decision 2 (d2-auto-backup): verifies Android Auto Backup is fully disabled and both
 * rule files exclude everything, parsed straight from the real source XML (plain JUnit4,
 * same style as [NetworkSecurityConfigTest]).
 *
 * :app:testDebugUnitTest runs with cwd = app/, so source paths are resolved by trying
 * both "src/main/..." and "app/src/main/..." (Gate 2 clarification 3).
 */
class BackupManifestPolicyTest {

    private val excludedDomains = listOf("root", "file", "database", "sharedpref", "external")

    /** Finds [relative] (e.g. "AndroidManifest.xml") under src/main or app/src/main. */
    private fun sourceFile(relative: String): File {
        for (base in listOf("src/main", "app/src/main")) {
            val file = File(base, relative)
            if (file.isFile) return file
        }
        throw AssertionError("Missing $relative (looked under src/main and app/src/main)")
    }

    private fun parse(file: File): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement

    private fun childrenOf(parent: Element, tag: String): List<Element> {
        val nodes = parent.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun assertExcludesEverything(parent: Element) {
        val excludes = childrenOf(parent, "exclude")
        assertEquals(
            "expected exactly ${excludedDomains.size} <exclude> tags",
            excludedDomains.size, excludes.size)
        for (domain in excludedDomains) {
            val covered = excludes.any { it.getAttribute("domain") == domain && it.getAttribute("path") == "." }
            assertTrue("missing <exclude domain=\"$domain\" path=\".\"/>", covered)
        }
        assertEquals("no <include> tags allowed", 0, childrenOf(parent, "include").size)
    }

    private fun manifestAppElement(): Element {
        val apps = parse(sourceFile("AndroidManifest.xml")).getElementsByTagName("application")
        assertEquals(1, apps.length)
        return apps.item(0) as Element
    }

    @Test
    fun manifestDisablesAutoBackupAndWiresRules() {
        val app = manifestAppElement()
        assertEquals("false", app.getAttribute("android:allowBackup"))
        assertEquals("@xml/backup_rules", app.getAttribute("android:fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", app.getAttribute("android:dataExtractionRules"))
    }

    @Test
    fun dataExtractionRulesExcludeEverythingForBackupAndTransfer() {
        val root = parse(sourceFile("res/xml/data_extraction_rules.xml"))
        assertEquals("data-extraction-rules", root.tagName)
        for (section in listOf("cloud-backup", "device-transfer")) {
            val sections = childrenOf(root, section)
            assertEquals("expected exactly one <$section> section", 1, sections.size)
            assertExcludesEverything(sections[0])
        }
    }

    @Test
    fun legacyBackupRulesExcludeEverything() {
        val root = parse(sourceFile("res/xml/backup_rules.xml"))
        assertEquals("full-backup-content", root.tagName)
        assertExcludesEverything(root)
    }
}