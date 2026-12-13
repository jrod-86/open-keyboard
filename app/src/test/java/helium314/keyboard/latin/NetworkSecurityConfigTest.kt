// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

/**
 * Decision 1 (d1-cleartext-http): the network security config blocks cleartext HTTP app-wide
 * and permits plain http only for the loopback hosts (KeyboardMcpServer, the ZonosTts local
 * server and JVM unit-test HTTP servers). These tests parse the real XML files shipped in the
 * app module, so a bad edit fails here instead of at runtime on the S24.
 */
class NetworkSecurityConfigTest {

    private fun parse(path: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path)).documentElement

    private fun nsc() = parse("src/main/res/xml/network_security_config.xml")

    private fun manifest() = parse("src/main/AndroidManifest.xml")

    @Test
    fun baseConfigBlocksCleartext() {
        val base = nsc().getElementsByTagName("base-config").item(0) as Element
        assertEquals("false", base.getAttribute("cleartextTrafficPermitted"))
    }

    @Test
    fun onlyLoopbackDomainsMayUseCleartext() {
        val configs = nsc().getElementsByTagName("domain-config")
        assertEquals(1, configs.length)
        val cfg = configs.item(0) as Element
        assertEquals("true", cfg.getAttribute("cleartextTrafficPermitted"))
        val domains = cfg.getElementsByTagName("domain")
        val names = (0 until domains.length).map { (domains.item(it) as Element).textContent.trim() }
        assertEquals(setOf("localhost", "127.0.0.1"), names.toSet())
        for (i in 0 until domains.length)
            assertEquals("false", (domains.item(i) as Element).getAttribute("includeSubdomains"))
    }

    @Test
    fun manifestWiresCleartextSettings() {
        val app = manifest().getElementsByTagName("application").item(0) as Element
        assertEquals("false", app.getAttribute("android:usesCleartextTraffic"))
        assertEquals("@xml/network_security_config", app.getAttribute("android:networkSecurityConfig"))
    }
}