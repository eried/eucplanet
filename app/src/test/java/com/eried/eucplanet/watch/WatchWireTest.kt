package com.eried.eucplanet.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The phone's watch snapshot (shared WatchWire, sent by both phones) must use
 * the keys the Wear OS app reads (wear WatchKeys) and the commands it sends
 * (wear WatchControl), and so must the Apple Watch app, which reads the same
 * strings (iosApp/Watch/WatchWire.swift).
 */
class WatchWireTest {
    private val wearProtocol = File("../wear/src/main/java/com/eried/eucplanet/wear/bridge/WatchProtocol.kt").readText()
    private val appleWatch = File("../iosApp/Watch/WatchWire.swift").takeIf { it.exists() }?.readText()

    private fun constants(src: String, objectName: String): Map<String, String> {
        val body = src.substringAfter("object $objectName {").substringBefore("\n}")
        return Regex("""const val (\w+) = "([^"]*)"""").findAll(body).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test
    fun `every snapshot key is the Wear OS app's`() {
        val wear = constants(wearProtocol, "WatchKeys")
        val shared = WatchWire::class.java.declaredFields
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .associate { it.name to (it.get(null) as String) }
        assertTrue("no shared keys read", shared.isNotEmpty())
        for ((name, value) in shared) {
            assertEquals("WatchWire.$name differs from WatchKeys.$name", wear[name], value)
        }
    }

    @Test
    fun `every snapshot key goes out`() {
        val payload = WatchWire.statePayload(
            data = com.eried.eucplanet.data.model.WheelData(),
            connected = true,
            wheelName = "V14",
            maxSpeedKmh = 50f,
            settings = com.eried.eucplanet.data.model.AppSettings(),
            phoneBatteryPct = 80,
            accentArgb = "#FF26C6DA",
            packedTheme = "",
            nav = com.eried.eucplanet.data.model.NavState(),
            gps = null,
            diagnostics = false,
            nowMs = 1L,
        )
        val keys = WatchWire::class.java.declaredFields
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }
        assertEquals(keys.toSet(), payload.keys)
    }

    @Test
    fun `the Apple Watch app sends the same commands`() {
        val swift = appleWatch ?: return
        val commands = swift.substringAfter("enum WatchCommand {").substringBefore("\n}")
        fun value(name: String) = Regex("""static let $name = "([^"]*)"""").find(commands)?.groupValues?.get(1)
        assertEquals(WatchCommands.HORN, value("horn"))
        assertEquals(WatchCommands.LIGHT_ON, value("lightOn"))
        assertEquals(WatchCommands.LIGHT_OFF, value("lightOff"))
        assertEquals(WatchCommands.KEY, value("key"))
        assertEquals(WatchCommands.VIBRATE_KEY, value("vibrateKey"))
        assertEquals(WatchCommands.ACTION_PREFIX, value("actionPrefix"))
        assertEquals(WatchCommands.DEBUG_PREFIX, value("debugPrefix"))
    }

    @Test
    fun `the watch commands are the Wear OS app's`() {
        val wear = constants(wearProtocol, "WatchControl")
        assertEquals(wear["HORN"], WatchCommands.HORN)
        assertEquals(wear["LIGHT_ON"], WatchCommands.LIGHT_ON)
        assertEquals(wear["LIGHT_OFF"], WatchCommands.LIGHT_OFF)
        assertEquals(wear["ACTION_PREFIX"], WatchCommands.ACTION_PREFIX)
        assertEquals(wear["DEBUG_PREFIX"], WatchCommands.DEBUG_PREFIX)
    }

    @Test
    fun `the Apple Watch app reads the same keys`() {
        val swift = appleWatch ?: return
        val shared = WatchWire::class.java.declaredFields
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }
        val keys = swift.substringAfter("enum WatchWire {").substringBefore("\n}")
        val used = Regex("""static let \w+ = "([^"]*)"""").findAll(keys).map { it.groupValues[1] }.toSet()
        assertTrue("no keys read from WatchWire.swift", used.isNotEmpty())
        for (key in used) assertTrue("the watch app reads \"$key\", which the phone never sends", key in shared)
    }
}
