package com.eried.eucplanet.service

import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.WheelData
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.concurrent.Volatile

/**
 * The rules around the spoken reports, the same on both phones: what Legal
 * Mode Lockdown silences, one on-demand report at a time, the reset after one,
 * the welcome once per run and the low-volume note. Android's VoiceService and
 * the iPhone's IosVoice each keep only their speech engine, behind [Port].
 * VoiceAnnouncerTest pins the rules.
 *
 * @param reports what each report says, built by the platform with its own
 *   history and phone battery.
 * @param previewAsTrigger the settings preview takes the on-demand slot: on
 *   Android it is dropped while a trigger is said and holds off the next one;
 *   the iPhone's preview has always spoken as a plain line.
 */
class VoiceAnnouncer(
    private val reports: VoiceReports,
    private val port: Port,
    private val previewAsTrigger: Boolean,
) {
    /** What the announcer needs from the platform's voice. */
    interface Port {
        /** Strings in the language the voice speaks for [settings]. */
        fun spokenStrings(settings: AppSettings): SpokenStrings

        /**
         * Speaks a report line with the pace, voice and focus in [settings].
         * A trigger line must be reported to [triggerEnded] once it is done,
         * cancelled or failed. False when the line was swallowed and will not
         * be reported.
         */
        fun speakReport(text: String, settings: AppSettings, isTrigger: Boolean): Boolean

        /** An app event ("recording started"), with the saved voice settings. */
        fun speakEvent(text: String)

        /** A line lockdown leaves alone (alarms, navigation, answers), with the saved voice settings. */
        fun speakLine(text: String)

        /** Says the welcome when the engine can, if the rider has it on. */
        fun speakWelcome()

        fun lockdownEngaged(): Boolean

        /** Clears the trip metrics, off the caller's thread. */
        fun resetMetrics()

        /** The output volume as a fraction for [settings]' channel, null when unknown. */
        fun outputVolume(settings: AppSettings): Float?

        /** Tells the rider the volume is low. */
        fun warnLowVolume()

        /** One line for the log. */
        fun log(line: String)

        /** One line for the diagnostics panel. */
        fun note(line: String)
    }

    private val lock = SynchronizedObject()

    // At most one trigger line queued or playing. Presses while one is in
    // flight are dropped, never queued. Other lines ignore it.
    @Volatile private var triggerInFlight = false
    @Volatile private var welcomed = false

    val isTriggerInFlight: Boolean get() = triggerInFlight

    /** Takes the on-demand slot; false when a trigger is already in flight. */
    fun claimTrigger(): Boolean = synchronized(lock) {
        if (triggerInFlight) false else {
            triggerInFlight = true
            true
        }
    }

    /** The trigger line ended (done, cancelled, failed) or speech was stopped. */
    fun triggerEnded() {
        synchronized(lock) { triggerInFlight = false }
    }

    private fun parts(
        data: WheelData, settings: AppSettings, isRecording: Boolean, periodic: Boolean,
        only: String? = null, preview: Boolean = false,
    ): List<String> = reports.buildReportParts(
        data, settings, isRecording, periodic, port.spokenStrings(settings), only, preview,
    )

    private fun kind(periodic: Boolean) = if (periodic) "periodic" else "trigger"

    /** One line per announcement, for the log and the diagnostics panel. */
    private fun announced(periodic: Boolean, text: String) {
        port.log("announced (${kind(periodic)}): \"$text\"")
        port.note("Voice: announced (${kind(periodic)}) \"$text\"")
    }

    /** The periodic report. Quiet under lockdown, which leaves alarms to [speak]. */
    fun announceStatus(data: WheelData, settings: AppSettings, isRecording: Boolean) {
        if (port.lockdownEngaged()) return
        val parts = parts(data, settings, isRecording, periodic = true)
        if (parts.isEmpty()) return
        val text = parts.joinToString(", ")
        announced(periodic = true, text)
        port.speakReport(text, settings, isTrigger = false)
    }

    /**
     * The on-demand report (the tile, a Flic, a headset, the volume keys).
     * Quiet under lockdown, dropped while one is in flight, and clears the
     * metrics after when the rider asked for that.
     */
    fun announceTrigger(data: WheelData, settings: AppSettings, isRecording: Boolean) {
        if (port.lockdownEngaged()) return
        warnIfLowVolume(port.outputVolume(settings))
        if (!claimTrigger()) return
        // A report that throws must not hold the slot for good.
        val parts = try {
            parts(data, settings, isRecording, periodic = false)
        } catch (e: Throwable) {
            triggerEnded()
            throw e
        }
        if (parts.isEmpty()) {
            triggerEnded()
            return
        }
        val text = parts.joinToString(", ")
        announced(periodic = false, text)
        if (!port.speakReport(text, settings, isTrigger = true)) triggerEnded()
        // The sentence already holds the numbers, so clearing now loses
        // nothing the rider is about to hear.
        if (settings.voiceReports.triggerResetAfter) port.resetMetrics()
    }

    /**
     * The announcement as the rider configured it, for the settings Play
     * button (rule 10). Not gated by lockdown, as before on both phones.
     */
    fun previewReport(data: WheelData, settings: AppSettings, isRecording: Boolean, periodic: Boolean) {
        val parts = parts(data, settings, isRecording, periodic, preview = true)
        if (parts.isEmpty()) return
        val text = parts.joinToString(", ")
        port.log("preview (${kind(periodic)}): \"$text\"")
        if (previewAsTrigger) {
            if (!claimTrigger()) return
            if (!port.speakReport(text, settings, isTrigger = true)) triggerEnded()
        } else {
            port.speakReport(text, settings, isTrigger = false)
        }
    }

    /**
     * One report's sentence, or the whole on-demand report when [report] is
     * null, for a spoken question. Null when there is nothing to say or
     * lockdown is on.
     */
    fun reportText(report: String?, data: WheelData, settings: AppSettings, isRecording: Boolean): String? {
        if (port.lockdownEngaged()) return null
        val parts = parts(data, settings, isRecording, periodic = false, only = report)
        return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    /** App chatter, quiet under lockdown. */
    fun announceEvent(text: String) {
        if (port.lockdownEngaged()) return
        port.speakEvent(text)
    }

    /** A line lockdown leaves alone, so the rider's own alarms still fire. */
    fun speak(text: String) = port.speakLine(text)

    /** Once per run; the platform decides when the engine can say it. */
    fun welcomeOnce() {
        val first = synchronized(lock) {
            if (welcomed) false else {
                welcomed = true
                true
            }
        }
        if (first) port.speakWelcome()
    }

    /** No welcome this run. */
    fun skipWelcome() {
        synchronized(lock) { welcomed = true }
    }

    /** The low-volume note when [volume] is at a fifth or less. */
    fun warnIfLowVolume(volume: Float?) {
        if (volume != null && volume <= LOW_VOLUME) port.warnLowVolume()
    }

    companion object {
        const val LOW_VOLUME = 0.20f
    }
}
