package com.eried.eucplanet.ui.navigation

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A navigation callback a shared screen takes with a default ({}) compiles
 * when the graph forgets it, and the tap just does nothing (the dashboard's
 * Flic indicator and TRIP tile were dead on the iPhone that way, when each
 * phone had its own shell). Both phones now share one graph, AppNavGraph:
 * it passes every such callback, and neither phone builds screens of its own.
 */
class ScreenCallbacksWiredTest {

    private val graph = File("../shared/src/commonMain/kotlin/com/eried/eucplanet/ui/navigation/AppNavGraph.kt").readText()
    private val androidShell = File("src/main/java/com/eried/eucplanet/ui/navigation/NavGraph.kt").readText()
    private val iosShell = File("../shared/src/iosMain/kotlin/com/eried/eucplanet/MainViewController.kt").readText()

    /** The onNavigate / onOpen parameters a shared screen's function declares. */
    private fun callbacks(screenFile: String, function: String): List<String> {
        val src = File("../shared/src/commonMain/kotlin/com/eried/eucplanet/$screenFile").readText()
        val start = src.indexOf("fun $function(")
        check(start >= 0) { "$function not found in $screenFile" }
        val params = src.substring(start, src.indexOf(") {", start))
        return Regex("""\b(on(?:Navigate|Open)\w*)\s*:""").findAll(params).map { it.groupValues[1] }.distinct().toList()
    }

    private fun assertGraphPasses(screenFile: String, function: String) {
        val names = callbacks(screenFile, function)
        assertTrue("no callbacks read from $function", names.isNotEmpty())
        for (name in names) {
            assertTrue("AppNavGraph does not pass $function's $name", Regex("""\b$name\s*=""").containsMatchIn(graph))
        }
    }

    @Test
    fun `the shared graph wires every dashboard navigation`() =
        assertGraphPasses("ui/dashboard/DashboardScreen.kt", "DashboardScreen")

    @Test
    fun `the shared graph wires every trip list navigation`() =
        assertGraphPasses("ui/recording/RecordingScreen.kt", "RecordingScreen")

    @Test
    fun `both phones use the shared graph and draw no screens of their own`() {
        assertTrue("Android does not use AppNavGraph", androidShell.contains("AppNavGraph("))
        assertTrue("the iPhone does not use AppNavGraph", iosShell.contains("AppNavGraph("))
        for (screen in listOf("DashboardScreen(", "RecordingScreen(", "SettingsScreen(", "TripDetailScreen(", "ChargingMonitorScreen(")) {
            assertTrue("NavGraph.kt draws $screen itself", !androidShell.contains(screen))
            assertTrue("MainViewController draws $screen itself", !iosShell.contains(screen))
        }
    }
}
