package com.eried.eucplanet.app

import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.data.repository.GpsFix
import com.eried.eucplanet.data.repository.PhoneDevice
import com.eried.eucplanet.data.repository.PhoneLocation
import com.eried.eucplanet.data.repository.RideRecording
import com.eried.eucplanet.data.repository.RouteKeepAlive
import com.eried.eucplanet.platform.format
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import platform.AudioToolbox.AudioServicesPlaySystemSound
import platform.AudioToolbox.kSystemSoundID_Vibrate
import platform.UIKit.UIDevice

// The iOS side of WheelRepositoryPorts: what the shared WheelRepository takes
// from the rest of the app. docs/IOS_PARITY.md tracks what is still missing.

/**
 * The audio output held awake through a ride, as Android's silent track
 * does, so the first beep is not clipped by a sleeping Bluetooth output:
 * IosTonePlayer keeps its engine running until the ride has been quiet for
 * [quietMs].
 */
internal object IosRouteKeepAlive : RouteKeepAlive {
    override fun startRouteKeepAlive(quietMs: Long) = IosTonePlayer.startRouteKeepAlive(quietMs)
    override fun stopRouteKeepAlive() = IosTonePlayer.stopRouteKeepAlive()
}

/**
 * The trip recorder as WheelRepository reads it: whether a trip records
 * (the phone's acceleration is held for it) and the phone's fix for the GPS
 * metric histories, in the units Android's TripRepository gives.
 */
internal object IosRideRecording : RideRecording {
    override val recording: StateFlow<Boolean> get() = IosTrips.recording
    override fun currentFix(): GpsFix? = IosLocation.fix.value?.let { gpsFix(it) }

    internal fun gpsFix(loc: PhoneLocation) = GpsFix(
        speedKmh = if (loc.hasSpeed()) loc.speed * 3.6f else null,
        altitudeM = if (loc.hasAltitude()) loc.altitude.toFloat() else null,
        accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
    )
}


internal object IosPhoneDevice : PhoneDevice {
    override fun batteryPercent(): Int {
        val device = UIDevice.currentDevice
        device.batteryMonitoringEnabled = true
        val level = device.batteryLevel
        return if (level < 0f) -1 else (level * 100f).toInt()
    }

    /**
     * A short beep and a buzz, as Android's ToneGenerator beep and vibration:
     * not a real horn, but the rider knows the tap registered. The beep is
     * the app's own tone synth, so it plays through the same output as the alarms.
     */
    override fun hornFallback() {
        AudioServicesPlaySystemSound(kSystemSoundID_Vibrate)
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            runCatching {
                com.eried.eucplanet.service.ToneSynth.renderNotes(
                    listOf(HORN_BEEP_HZ to HORN_BEEP_MS), gapMs = 0, leadPadMs = 20, volumePct = 100, minFrames = 0,
                )?.let { IosTonePlayer.play(it) }
            }
        }
    }

    private const val HORN_BEEP_HZ = 880
    private const val HORN_BEEP_MS = 400

    // WheelRepository calls this from its background scope, never the main
    // thread, so waiting for the resource read here is fine.
    override fun text(res: StringResource, vararg args: Any): String {
        val raw = runBlocking { getString(res) }
        return if (args.isEmpty()) raw else raw.format(*args)
    }
}
