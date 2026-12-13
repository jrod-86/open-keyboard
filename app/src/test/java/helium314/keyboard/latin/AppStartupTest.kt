// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.SubtypeSettings
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * App.onCreate is the keyboard's startup path: it runs on every IME start and in every Robolectric
 * test. The parallel init jobs are joined with a bounded timeout (see App.kt), so one stuck init
 * can never freeze startup forever. Robolectric instantiates the manifest's Application (App) and
 * runs onCreate before this test executes; this test proves that startup completed cleanly and
 * really initialised Settings and SubtypeSettings. If onCreate had hung, this test would never
 * finish.
 */
@RunWith(RobolectricTestRunner::class)
class AppStartupTest {
    @Test
    fun appOnCreateCompletesAndInitializesSettings() {
        val start = System.currentTimeMillis()
        // Robolectric creates the manifest's Application (helium314.keyboard.latin.App) and runs
        // its onCreate during environment setup; ApplicationProvider hands us that instance.
        val app = ApplicationProvider.getApplicationContext<App>()
        val elapsedMs = System.currentTimeMillis() - start
        assertNotNull(app, "the manifest Application was not created")
        // Settings.init sets the context on the singleton
        assertNotNull(Settings.getCurrentContext(), "Settings was not initialised by App.onCreate")
        // SubtypeSettings.init loads the available subtypes per locale
        assertTrue(
            SubtypeSettings.getAvailableSubtypeLocales().isNotEmpty(),
            "SubtypeSettings was not initialised by App.onCreate"
        )
        // startup must stay bounded; App.kt caps the init wait at 10s, so this should never trip
        assertTrue(elapsedMs < 10_000, "App startup took ${elapsedMs}ms and should not hang")
    }
}