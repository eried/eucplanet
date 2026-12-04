package com.eried.eucplanet.ui.navigation

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The app shell is written twice until one shared navigation graph lands:
 * Android's NavGraph and the iPhone's MainViewController. A navigation
 * callback a shared screen takes with a default ({}) compiles when a shell
 * forgets it, and the tap just does nothing on that phone (the dashboard's
 * Flic indicator and TRIP tile were dead on the iPhone that way). Every such
 * callback is passed by both shells.
 */
class ScreenCallbacksWiredTest {

    private val navGraph = File("src/main/java/com/eried/eucplanet/ui/navigation/NavGraph.kt").readText()
    private val iosShell = File("../shared/src/iosMain/kotlin/com/eried/eucplanet/MainViewController.kt").readText()

    /** The onNavigate / onOpen parameters a shared screen's function declares. */
    private fun callbacks(screenFile: String, function: String): List<String> {
        val src = File("../shared/src/commonMain/kotlin/com/eried/eucplanet/$screenFile").readText()
        val start = src.indexOf("fun $function(")
        check(start >= 0) { "$function not found in $screenFile" }
        val params = src.substring(start, src.indexOf(") {", start))
        return Regex("""\b(on(?:Navigate|Open)\w*)\s*:""").findAll(params).map { it.groupValues[1] }.distinct().toList()
    }

    private fun assertBothPass(screenFile: String, function: String) {
        val names = callbacks(screenFile, function)
        assertTrue("no callbacks read from $function", names.isNotEmpty())
        for (name in names) {
            assertTrue("NavGraph does not pass $function's $name", Regex("""\b$name\s*=""").containsMatchIn(navGraph))
            assertTrue("MainViewController does not pass $function's $name", Regex("""\b$name\s*=""").containsMatchIn(iosShell))
        }
    }

    @Test
    fun `both phones wire every dashboard navigation`() =
        assertBothPass("ui/dashboard/DashboardScreen.kt", "DashboardScreen")

    @Test
    fun `both phones wire every trip list navigation`() =
        assertBothPass("ui/recording/RecordingScreen.kt", "RecordingScreen")
}
