package com.eried.eucplanet.app

import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.service.MediaAutomation
import com.eried.eucplanet.service.MediaControlPolicy
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.math.absoluteValue

/**
 * Android's AndroidMediaAutomation on the iPhone: the shared
 * [MediaControlPolicy] pauses the rider's music when they slow down and
 * resumes it when they are fast again, through [IosMedia] (holding the audio
 * session pauses the other app, letting it go resumes it). Media volume by
 * speed stays off: no iPhone app may set the media volume.
 */
internal object IosMediaAutomation : MediaAutomation {
    private const val TAG = "AutomationManager"

    // Replaces @Synchronized, which does nothing on the iPhone: the frames
    // arrive on one thread, the resets on another.
    private val lock = SynchronizedObject()
    private var state = MediaControlPolicy.State()

    override suspend fun evaluateVolume(settings: AppSettings) = Unit
    override fun restoreBaselineVolume() = Unit

    override fun evaluateMediaControl(settings: AppSettings) = synchronized(lock) {
        val wheel = IosAppGraph.wheel
        if (wheel.connectionState.value != ConnectionState.CONNECTED) {
            state = state.copy(pauseSince = 0L, resumeSince = 0L)
            return@synchronized
        }
        val mc = settings.mediaControl
        val step = MediaControlPolicy.step(
            state = state,
            speedKmh = wheel.wheelData.value.speed.absoluteValue,
            nowMs = System.currentTimeMillis(),
            pauseEnabled = mc.pauseEnabled,
            pauseBelowKmh = mc.pauseBelowKmh,
            resumeEnabled = mc.resumeEnabled,
            resumeAboveKmh = mc.resumeAboveKmh,
            externalOk = !mc.requireExternalOutput ||
                (state.autoPaused && IosAudioSession.externalOutputActive()),
            connected = true,
        )
        state = step.state
        when (step.action) {
            MediaControlPolicy.Action.PAUSE -> {
                IosMedia.pause()
                Log.i(TAG, "Media control: paused (<= ${mc.pauseBelowKmh} km/h)")
            }
            MediaControlPolicy.Action.PLAY -> {
                // Only what this paused: music the rider started again meanwhile stays on.
                IosMedia.resumeIfHeld()
                Log.i(TAG, "Media control: resumed")
            }
            MediaControlPolicy.Action.NONE -> {}
        }
    }

    // Forget the pause / resume state without resuming, as on Android.
    override fun resetMediaControl() = synchronized(lock) {
        state = MediaControlPolicy.State()
    }
}
