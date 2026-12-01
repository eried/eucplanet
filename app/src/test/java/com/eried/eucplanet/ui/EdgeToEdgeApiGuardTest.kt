package com.eried.eucplanet.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Play flags release builds that use the window APIs Android 15 deprecated for
 * edge-to-edge. Our own code has to stay off them; the androidx EdgeToEdge
 * helper still calls them for old Android versions and is not ours to change.
 */
class EdgeToEdgeApiGuardTest {
    private val sources = File("src/main/java").walkTopDown()
        .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
        .toList()

    private val deprecated = listOf(
        Regex("LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES"),
        Regex("""\.statusBarColor\s*="""),
        Regex("""\.navigationBarColor\s*="""),
        Regex("""\bsetStatusBarColor\("""),
    )

    @Test
    fun `no deprecated edge-to-edge window APIs in our code`() {
        assertTrue("no sources found, wrong working directory", sources.isNotEmpty())
        val hits = sources.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                if (deprecated.any { it.containsMatchIn(line) }) "${f.path}:${i + 1}: ${line.trim()}" else null
            }
        }
        assertTrue("deprecated edge-to-edge APIs:\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    @Test
    fun `the fullscreen trip map still draws into the display cutout`() {
        val trip = File("src/main/java/com/eried/eucplanet/ui/recording/TripDetailScreen.kt").readText()
        assertTrue(trip.contains("LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS"))
    }
}
