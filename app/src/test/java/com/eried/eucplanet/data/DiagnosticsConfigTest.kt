package com.eried.eucplanet.data

import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.diagnostics.diagnosticsConfigText
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.reflect.KParameter
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor

/**
 * A Service mode log ends up in public issues, so the settings it can carry
 * must not hold anything private. Every field whose name sounds private gets a
 * marker here, nested groups included: a new one that nobody thought of fails.
 */
class DiagnosticsConfigTest {

    private val marker = "MARKER"
    private val number = 918273

    private val private = Regex(
        "token|secret|password|unlockcode|pin$|apikey|home|work|accountlabel|address|devicename|sessionname|customtiles|syncfolderuri",
        RegexOption.IGNORE_CASE,
    )
    /** Sound private, are not. */
    private val fine = setOf("dropboxAccessTokenExpiresAt")

    private val marked = mutableListOf<String>()

    /** [value] again, with a marker in every private-sounding text and number, all the way down. */
    private fun <T : Any> plant(value: T): T {
        val type = value::class
        val make = type.primaryConstructor!!
        val now = type.memberProperties.associate { it.name to it.getter.call(value) }
        val args = HashMap<KParameter, Any?>()
        for (p in make.parameters) {
            val name = p.name!!
            val old = now[name]
            val sounds = private.containsMatchIn(name) && name !in fine
            args[p] = when {
                p.type.classifier == String::class && sounds -> marker.also { marked += name }
                p.type.classifier == Int::class && sounds -> number.also { marked += name }
                old != null && old::class.isData && old::class.qualifiedName!!.startsWith("com.eried.eucplanet") -> plant(old)
                else -> old
            }
        }
        return make.callBy(args)
    }

    @Test fun `nothing private reaches a log`() {
        val text = diagnosticsConfigText(plant(AppSettings()))
        assertTrue("the test plants what it is about", marked.containsAll(
            listOf("dropboxAccessToken", "dropboxRefreshToken", "navHomeJson", "navWorkJson", "navOcmApiKey",
                "deviceSecret", "kingsongPassword", "kingsongUnlockCode", "inmotionV1Pin", "dashboardCustomTiles")))
        assertFalse(text, text.contains(marker))
        assertFalse(text, text.contains(number.toString()))
    }

    @Test fun `the settings a bug report needs are still there`() {
        val text = diagnosticsConfigText(AppSettings(tiltbackSpeedKmh = 47f, navHomeJson = "{}"))
        assertTrue(text.contains("tiltbackSpeedKmh=47.0"))
        assertTrue("that home is set, not where", text.contains("navHomeJson=(hidden)"))
    }
}
