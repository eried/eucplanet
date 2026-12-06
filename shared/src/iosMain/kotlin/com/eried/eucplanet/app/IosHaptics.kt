package com.eried.eucplanet.app

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AudioToolbox.AudioServicesPlaySystemSound
import platform.AudioToolbox.kSystemSoundID_Vibrate
import platform.CoreHaptics.CHHapticEngine
import platform.CoreHaptics.CHHapticEvent
import platform.CoreHaptics.CHHapticEventParameter
import platform.CoreHaptics.CHHapticEventParameterIDHapticIntensity
import platform.CoreHaptics.CHHapticEventParameterIDHapticSharpness
import platform.CoreHaptics.CHHapticEventTypeHapticContinuous
import platform.CoreHaptics.CHHapticPattern
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

/**
 * A buzz of the alarm's own length, as Android's one-shot vibration
 * (VibratorHelper). In front, Core Haptics plays one continuous event of
 * that length. iOS plays no Core Haptics in the background and the system
 * buzz has a fixed length, so there the length is made of system buzzes
 * about [SYSTEM_BUZZ_MS] apart: 500 ms (the default) stays one buzz, 2 s is
 * four.
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosHaptics {
    private const val SYSTEM_BUZZ_MS = 500L

    private val supported: Boolean by lazy {
        CHHapticEngine.capabilitiesForHardware().supportsHaptics
    }

    // Main thread only. Rebuilt after the system stops or resets it.
    private var engine: CHHapticEngine? = null

    fun buzz(durationMs: Long) {
        val ms = durationMs.coerceIn(50L, 5_000L)
        dispatch_async(dispatch_get_main_queue()) {
            if (!(IosForeground.visible.value && supported && playContinuous(ms))) systemBuzzes(ms)
        }
    }

    private fun playContinuous(ms: Long): Boolean = runCatching {
        val eng = engine ?: CHHapticEngine(andReturnError = null).also { e ->
            e.autoShutdownEnabled = true
            // Core Haptics calls these on its own queue; the field is main only.
            e.stoppedHandler = { _ -> dispatch_async(dispatch_get_main_queue()) { if (engine === e) engine = null } }
            e.resetHandler = { dispatch_async(dispatch_get_main_queue()) { if (engine === e) engine = null } }
            engine = e
        }
        if (!eng.startAndReturnError(null)) {
            engine = null
            return@runCatching false
        }
        val event = CHHapticEvent(
            eventType = CHHapticEventTypeHapticContinuous,
            parameters = listOf(
                CHHapticEventParameter(parameterID = CHHapticEventParameterIDHapticIntensity, value = 1.0f),
                CHHapticEventParameter(parameterID = CHHapticEventParameterIDHapticSharpness, value = 0.5f),
            ),
            relativeTime = 0.0,
            duration = ms / 1000.0,
        )
        val pattern = CHHapticPattern(events = listOf(event), parameters = emptyList<Any>(), error = null)
            ?: return@runCatching false
        val player = eng.createPlayerWithPattern(pattern, error = null) ?: return@runCatching false
        player.startAtTime(0.0, error = null)
    }.getOrDefault(false)

    private fun systemBuzzes(ms: Long) {
        val count = ((ms + SYSTEM_BUZZ_MS / 2) / SYSTEM_BUZZ_MS).coerceAtLeast(1L)
        for (i in 0 until count) {
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, i * SYSTEM_BUZZ_MS * 1_000_000L), dispatch_get_main_queue()) {
                AudioServicesPlaySystemSound(kSystemSoundID_Vibrate)
            }
        }
    }
}
