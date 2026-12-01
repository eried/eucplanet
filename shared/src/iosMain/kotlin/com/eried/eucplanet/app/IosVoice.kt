package com.eried.eucplanet.app

import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.service.RideVoice
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.repository.WheelRepository
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.platform.format
import com.eried.eucplanet.resources.*
import com.eried.eucplanet.service.SpokenStrings
import com.eried.eucplanet.service.VoiceReports
import com.eried.eucplanet.ui.dashboard.DashboardVoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.cinterop.ObjCSignatureOverride
import org.jetbrains.compose.resources.StringResource
import platform.AVFAudio.AVSpeechBoundary
import platform.AVFAudio.outputVolume
import platform.AVFAudio.AVSpeechSynthesisVoice
import platform.AVFAudio.AVSpeechSynthesizer
import platform.AVFAudio.AVSpeechSynthesizerDelegateProtocol
import platform.AVFAudio.AVSpeechUtterance
import platform.AVFAudio.AVSpeechUtteranceDefaultSpeechRate
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.darwin.NSObject

/**
 * The iOS voice: the shared [VoiceReports] spoken through AVSpeechSynthesizer.
 * The counterpart of Android's VoiceService for the announcements; the
 * periodic loop and the load window's telemetry are the shared RideSession's,
 * as on Android.
 *
 * While it speaks it holds the audio session through [IosAudioSession] with
 * the rider's "While speaking" choice (voiceAudioFocus), as VoiceService asks
 * for audio focus: DUCK lowers other audio, PAUSE pauses it and lets it
 * resume, OFF leaves it alone. The hold goes once the last line is spoken.
 */
internal class IosVoice(
    private val settings: SettingsRepository,
    private val wheel: () -> WheelRepository,
) : DashboardVoice, RideVoice, com.eried.eucplanet.nav.NavVoice {
    private val speech = AVSpeechSynthesizer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var welcomed = false

    // The session hold, touched on the main thread only. [pending] counts the
    // lines queued and not yet finished or cancelled; [held] is what the hold
    // asked of the others, null when none is taken.
    private var pending = 0
    private var held: IosAudioSession.Others? = null
    private var releaseJob: Job? = null
    private var watchdog: Job? = null
    /** The on-demand report being said, as Android's triggerInFlight: one at a time, never queued. Main thread. */
    private var trigger: AVSpeechUtterance? = null

    /**
     * True while a line is being spoken, as Android's VoiceService.isSpeaking:
     * the engine sound ducks under it (engineDuckOnVoice).
     */
    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    /** Tells the hold when a line ends. Kept here: the synthesizer's delegate is weak. */
    private inner class SpeechEnd : NSObject(), AVSpeechSynthesizerDelegateProtocol {
        @ObjCSignatureOverride
        override fun speechSynthesizer(synthesizer: AVSpeechSynthesizer, didFinishSpeechUtterance: AVSpeechUtterance) {
            scope.launch { lineEnded(didFinishSpeechUtterance) }
        }

        @ObjCSignatureOverride
        override fun speechSynthesizer(synthesizer: AVSpeechSynthesizer, didCancelSpeechUtterance: AVSpeechUtterance) {
            scope.launch { lineEnded(didCancelSpeechUtterance) }
        }
    }
    private val speechEnd = SpeechEnd()

    init {
        speech.delegate = speechEnd
    }

    val reports = VoiceReports(
        fullHistory = { wheel().fullHistory.value },
        phoneBattery = { IosPhoneDevice.batteryPercent() },
    )

    /**
     * Strings in the voice's language, as Android's VoiceService reads them:
     * a Spanish voice says Spanish words whatever the phone is set to. Blank
     * (no voice picked) is the app's own language.
     */
    private val Strings = object : SpokenStrings {
        override fun text(res: StringResource, vararg args: Any): String =
            IosLanguageStrings.forTag(settings.current.value.voiceLocale).text(res, *args)

        override fun timeNow(): String = NSDateFormatter().apply {
            dateStyle = NSDateFormatterNoStyle
            timeStyle = NSDateFormatterShortStyle
        }.stringFromDate(NSDate())
    }

    /**
     * The voice picked in Settings when it speaks the voice language, else the
     * language's default voice, as Android's VoiceService.applyLocale: a name
     * left over from another language never overrides the language.
     */
    fun voiceFor(localeTag: String, voiceName: String): AVSpeechSynthesisVoice? {
        val language = localeTag.replace('_', '-')
        val named = voiceName.takeIf { it.isNotBlank() }?.let { AVSpeechSynthesisVoice.voiceWithIdentifier(it) }
        if (named != null &&
            named.language.substringBefore('-').equals(language.substringBefore('-'), ignoreCase = true)
        ) return named
        return language.takeIf { it.isNotBlank() }?.let { AVSpeechSynthesisVoice.voiceWithLanguage(it) }
    }

    fun speak(text: String, s: AppSettings? = null) {
        utter(utteranceFor(text, s), s?.voiceAudioFocus)
    }

    private fun utteranceFor(text: String, s: AppSettings?): AVSpeechUtterance {
        val utterance = AVSpeechUtterance.speechUtteranceWithString(spoken(text))
        if (s != null) {
            // Android's 1.0 is the engine's normal pace; iOS's normal is its default rate.
            utterance.rate = (AVSpeechUtteranceDefaultSpeechRate * s.voiceSpeechRate).coerceIn(0.1f, 1f)
            utterance.volume = s.voiceVolumePercent / 100f
            voiceFor(s.voiceLocale, s.voiceName)?.let { utterance.voice = it }
        }
        return utterance
    }

    /**
     * Speaks [utterance] under the session hold, taking it for the first line
     * with [focus] (voiceAudioFocus; the saved one when null).
     */
    private fun utter(utterance: AVSpeechUtterance, focus: String?) {
        scope.launch {
            val want = IosAudioSession.Others.ofVoiceFocus(focus ?: settings.currentOrLoad().voiceAudioFocus)
            releaseJob?.cancel()
            releaseJob = null
            val had = held
            if (had != want && (had == null || pending == 0)) {
                // Take the new hold before dropping the old one, so the
                // session is not let go and taken again in between.
                IosAudioSession.acquire(want)
                had?.let { IosAudioSession.release(it) }
                held = want
            }
            pending++
            _isSpeaking.value = true
            // A voice line is a sound too: the ride's warm route starts its rest over.
            IosTonePlayer.noteSound()
            speech.speakUtterance(utterance)
            watch()
        }
    }

    private fun lineEnded(utterance: AVSpeechUtterance? = null) {
        if (utterance != null && utterance === trigger) trigger = null
        pending = (pending - 1).coerceAtLeast(0)
        if (pending == 0) _isSpeaking.value = false
        if (pending == 0) scheduleRelease()
    }

    /** Lets the hold go a moment after the last line, so back-to-back lines keep it. */
    private fun scheduleRelease() {
        releaseJob?.cancel()
        releaseJob = scope.launch {
            delay(RELEASE_DELAY_MS)
            if (pending > 0 || speech.speaking) return@launch
            held?.let { IosAudioSession.release(it) }
            held = null
            watchdog?.cancel()
            watchdog = null
        }
    }

    /**
     * A backstop for the delegate: if the synthesizer has gone quiet with lines
     * still counted (a callback that never came), the hold goes anyway, so the
     * rider's music is never left lowered.
     */
    private fun watch() {
        if (watchdog?.isActive == true) return
        watchdog = scope.launch {
            while (isActive && held != null) {
                delay(WATCHDOG_MS)
                if (pending > 0 && !speech.speaking) {
                    Log.w("Voice", "speech ended without a callback; releasing the session")
                    pending = 0
                    trigger = null
                    _isSpeaking.value = false
                    scheduleRelease()
                }
            }
        }
    }

    /**
     * The live turn the status report reads for its "Navigation" row, kept up
     * to date by the navigation engine, as on Android's VoiceService.
     */
    override var currentNavCue: String?
        get() = reports.currentNavCue
        set(value) { reports.currentNavCue = value }

    override fun announceEvent(text: String) {
        // Legal Mode Lockdown silences app chatter, including anything that
        // would say "legal mode" or "recording". Alarms speak through
        // [speakAlarm] instead, so the rider's own alarms still fire.
        if (IosLockdown.controller.isEngaged()) return
        Log.i("Voice", "event: \"$text\"")
        scope.launch { speak(text, settings.currentOrLoad()) }
    }

    /** An alarm's voice text, which lockdown leaves alone (Android's VoiceService.speak). */
    fun speakAlarm(text: String) {
        scope.launch { speak(text, settings.currentOrLoad()) }
    }

    // AVSpeechSynthesizer needs no warm-up, and the periodic loop is the
    // RideSession's, started with the app.
    // The iPhone's speech engine lives as long as the app, so nobody holds it:
    // the window going leaves the voice to the ride, as Android's holders do.
    override fun acquire(who: String) = Unit

    override fun release(who: String) = Unit

    override fun recordTelemetry(data: WheelData) = reports.recordTelemetry(data)

    override fun clearTelemetryHistory() = reports.clearTelemetryHistory()

    override fun announceStatus(data: WheelData, settings: AppSettings, isRecording: Boolean) =
        announce(data, settings, periodic = true)

    /** Headphones, Bluetooth or CarPlay audio, not the phone's own speaker. */
    override fun externalOutputActive(): Boolean = IosAudioSession.externalOutputActive()

    private fun announce(data: WheelData, s: AppSettings, periodic: Boolean) {
        // Lockdown silences the periodic and on-demand reports, as on Android.
        if (IosLockdown.controller.isEngaged()) return
        val parts = reports.buildReportParts(data, s, isRecording = IosTrips.recording.value, periodic = periodic, vctx = Strings)
        if (parts.isEmpty()) return
        Log.i("Voice", "announced (${if (periodic) "periodic" else "trigger"}): \"${parts.joinToString(", ")}\"")
        speak(parts.joinToString(", "), s)
    }

    /** The settings preview: the configured announcement over the live values. */
    fun previewReport(data: WheelData, s: AppSettings, isRecording: Boolean, periodic: Boolean) {
        val parts = reports.buildReportParts(data, s, isRecording, periodic = periodic, vctx = Strings, preview = true)
        if (parts.isEmpty()) return
        Log.i("Voice", "preview (${if (periodic) "periodic" else "trigger"}): \"${parts.joinToString(", ")}\"")
        speak(parts.joinToString(", "), s)
    }

    /** A sentence already set up with its own voice and pace (the settings test). */
    fun speakNow(utterance: AVSpeechUtterance) = utter(utterance, focus = null)

    /** No welcome this run: the app was relaunched in the background mid-ride. */
    fun skipWelcome() {
        welcomed = true
    }

    override fun welcomeOnce() {
        if (welcomed) return
        welcomed = true
        scope.launch {
            val s = settings.currentOrLoad()
            if (s.announceWelcome) speak(Strings.text(Res.string.voice_welcome), s)
        }
    }

    override fun speakWelcomeNow() {
        scope.launch { speak(Strings.text(Res.string.voice_welcome), settings.currentOrLoad()) }
    }

    override fun announceTrigger(data: WheelData, settings: AppSettings, isRecording: Boolean) {
        // Lockdown silences app chatter, as on Android; alarms speak through speak().
        if (IosLockdown.controller.isEngaged()) return
        warnIfLowVolume()
        scope.launch {
            // Dropped while one is said, never queued, as VoiceService does.
            if (trigger != null) return@launch
            val parts = reports.buildReportParts(data, settings, isRecording = IosTrips.recording.value, periodic = false, vctx = Strings)
            if (parts.isEmpty()) return@launch
            Log.i("Voice", "announced (trigger): \"${parts.joinToString(", ")}\"")
            val utterance = utteranceFor(parts.joinToString(", "), settings)
            trigger = utterance
            utter(utterance, settings.voiceAudioFocus)
            // The sentence already holds the numbers, so clearing now loses
            // nothing the rider is about to hear, as on Android: the tile, a
            // Flic and a spoken command all agree.
            if (settings.voiceReports.triggerResetAfter) {
                IosMetricsResetter(IosAppGraph.wheel, IosTripMeter.meter).resetAll()
            }
        }
    }

    /** Android's warnIfLowVolume: a note when the phone's volume is at a fifth or less. */
    private fun warnIfLowVolume() {
        val volume = platform.AVFAudio.AVAudioSession.sharedInstance().outputVolume
        if (volume <= 0.20f) IosAppGraph.notices.post(IosPhoneDevice.text(Res.string.voice_volume_low_toast))
    }

    /** Stops the line being said and drops the queued ones, as for a spoken question. */
    fun stopSpeaking() {
        speech.stopSpeakingAtBoundary(AVSpeechBoundary.AVSpeechBoundaryImmediate)
    }

    /**
     * One report's sentence, or the whole on-demand report when [report] is
     * null, for a spoken question to say; null when there is nothing to say or
     * Legal Mode Lockdown is on, as Android's VoiceService.reportText.
     */
    fun reportText(report: String?, data: WheelData, s: AppSettings, isRecording: Boolean): String? {
        if (IosLockdown.controller.isEngaged()) return null
        val parts = reports.buildReportParts(data, s, isRecording, periodic = false, vctx = Strings, only = report)
        return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    override fun shutdown() = Unit

    companion object {
        private const val RELEASE_DELAY_MS = 300L
        private const val WATCHDOG_MS = 1000L
        private val EUC = Regex("\\bEUC\\b")

        /**
         * The text as the iPhone should say it. Its speech engine reads "EUC"
         * as a word ("EU Planet"); Android's spells it, so spell it here too.
         */
        fun spoken(text: String): String = text.replace(EUC, "E U C")
    }
}
