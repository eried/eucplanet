package com.eried.eucplanet.garmin

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Garmin Connect puts IQDevice, IQApp and IQMessage into the broadcasts it
 * sends us, written by their class names. With obfuscation on, R8 renamed them
 * (IQDevice became uc.h in 0.25.0), Android could not find the class when it
 * read the intent, and the app crashed on the first Garmin message.
 */
class GarminKeepRuleTest {
    @Test
    fun `the Connect IQ classes keep their names in release builds`() {
        val rules = File("proguard-rules.pro").readText()
        assertTrue(
            "proguard-rules.pro must keep com.garmin.android.connectiq.** by name",
            rules.lines().any { it.trim() == "-keep class com.garmin.android.connectiq.** { *; }" },
        )
    }
}
