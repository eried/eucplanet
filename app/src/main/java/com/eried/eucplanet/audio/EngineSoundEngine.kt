package com.eried.eucplanet.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.diagnostics.DiagnosticsLogger
import kotlin.concurrent.thread

/**
 * Motor sound generator. Plays a virtual engine driven by real-time
 * (speed, pwm) telemetry. Lives as a singleton; [WheelService] feeds telemetry
 * and lifecycle events.
 *
 * The motion model is [EngineDynamics] (pure Kotlin, shared with the offline
 * ride renderer) and every engine, recorded or synthesised, is rendered by
 * [EngineSynth] into one AudioTrack. This class owns the Android side:
 * settings, the AudioTrack and producer thread, the grain banks in
 * `res/raw`, audio focus.
 *
 * Threading:
 *  - Main / coroutine thread calls [applySettings], [pushTelemetry], [start], [stop],
 *    [previewProfile]. These mutate volatile state.
 *  - The audio producer thread reads the volatile params snapshot every buffer fill
 *    and writes PCM to AudioTrack. Allocations are kept off the hot path.
 */
class EngineSoundEngine(private val context: Context) {

    private val sampleRate = 44100
    private val bufferFrames = 1024     // ~23ms at 44.1k, small enough for live response
    private val channelMask = AudioFormat.CHANNEL_OUT_MONO

    private val audioManager: AudioManager =
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @Volatile private var audioTrack: AudioTrack? = null
    @Volatile private var producerThread: Thread? = null
    @Volatile private var running: Boolean = false

    @Volatile private var paramsSnapshot: EngineParams = EngineParams.SILENT
    /** The snapshot is rendered many times between two ticks; a pop must be laid once. */
    private val pops = PopHandoff()
    private val synth = EngineSynth(sampleRate) { asset -> openBank(asset) }

    // Guards the model: pushTelemetry runs on the service's worker thread (and
    // the preview thread) while the disconnect reset in setConnected runs on
    // the main thread. Never held across start()/stop().
    private val telemetryLock = Any()
    private val model = EngineDynamics()
    private val profile: EngineProfile get() = model.profile

    private var headphonesOnly: Boolean = false
    /** Tracks the previous applySettings()'s enabled flag so we only log toggle edges. */
    @Volatile private var lastAppliedEnabled: Boolean = false
    @Volatile private var connected: Boolean = false
    /** A Settings preview has the engine: the wheel's telemetry waits until it is over. */
    @Volatile private var previewing: Boolean = false

    // Audio focus
    private var focusRequest: AudioFocusRequest? = null

    /** A recorded engine's grain bank from `res/raw`, or null when the resource is missing or broken. */
    private fun openBank(asset: String): GrainBank? {
        val id = context.resources.getIdentifier(asset, "raw", context.packageName)
        if (id == 0) {
            Log.w(TAG, "No grain bank $asset, the synthesised engine stands in")
            return null
        }
        return GrainBank.load(sampleRate) { context.resources.openRawResource(id) }
    }

    /** Apply settings, called whenever AppSettings changes. */
    fun applySettings(s: AppSettings) {
        val previousProfileKey = profile.key
        val previousEnabled = lastAppliedEnabled
        synchronized(telemetryLock) {
            model.profile = EngineProfile.byKey(s.engineType)
            model.applyCurve(s.engineVolumeAutoCurve)
            model.mufflerKey = s.engineMuffler
            model.gearboxKey = s.engineGearbox
            model.idleBehavior = s.engineIdleBehavior
            model.decelChar = s.engineDecelChar
            model.engineBrakeMode = s.engineBrake
            model.duckMode = s.engineDuckOnVoice
        }
        headphonesOnly = s.engineHeadphonesOnly
        lastAppliedEnabled = s.engineSoundEnabled

        // Service-Mode log: only milestone events (engine selected, sound toggled),
        // never per-tick telemetry. DiagnosticsLogger.info() is a no-op when service
        // mode is off, so this costs nothing in normal operation.
        if (s.engineSoundEnabled && previousProfileKey != profile.key) {
            val pathKind = if (profile.grainAsset != null) "recorded" else profile.kind.name.lowercase()
            DiagnosticsLogger.info("engine: ${profile.key} ($pathKind)")
        }
        if (previousEnabled != s.engineSoundEnabled) {
            DiagnosticsLogger.info(
                if (s.engineSoundEnabled) "engine: sound enabled (${profile.key})"
                else "engine: sound disabled"
            )
        }

        if (!s.engineSoundEnabled) {
            stop()
            return
        }
        // Engine type swap while running: restart so the new engine starts clean.
        if (running && previousProfileKey != profile.key) {
            stop()
            start()
        }
        // Otherwise start() is gated on connection; called from [setConnected].
    }

    /** Wheel BLE connect/disconnect. */
    fun setConnected(isConnected: Boolean, settings: AppSettings?) {
        connected = isConnected
        if (isConnected && settings?.engineSoundEnabled == true) {
            start()
        } else if (!isConnected) {
            stop()
            // The next wheel session starts clean: across BLE sessions (maybe a
            // different wheel) PWM capability is discovered again.
            synchronized(telemetryLock) { model.resetSession() }
        }
    }

    /** Voice service hook, call when a TTS announcement starts/stops. */
    fun setVoiceActive(active: Boolean) {
        model.voiceActive = active
    }

    /**
     * Tell the engine what the wheel's top speed is so the speed→RPM map matches
     * the wheel. WheelService wires this to WheelRepository.maxSpeedCap.
     */
    fun setMaxSpeedRef(kmh: Float) {
        if (kmh > 5f) model.maxSpeedRefKmh = kmh
    }

    /**
     * Live preview while user is on the settings page (no telemetry yet).
     *
     * Optional overrides let the caller A/B-test a specific knob (muffler or
     * gearbox option) without committing the change first. When null,
     * the engine's current state (last [applySettings]) is used.
     *
     * [scenario] picks the motion fed to the engine for the preview duration:
     *  - "DEFAULT" / null, idle → mid-rev → idle sweep (engine type, muffler)
     *  - "GEARBOX": speed sweep through the full band so virtual gears shift
     *  - "DECEL": accel under load then sharp off-throttle to trigger pops
     *  - "BRAKE": sustained coast at speed so engine-brake whine engages
     */
    fun previewProfile(
        key: String,
        durationMs: Long = 2500L,
        muffler: String? = null,
        gearbox: String? = null,
        scenario: String = "DEFAULT"
    ) {
        val runner: Thread
        synchronized(previewLock) {
            // One preview at a time. A second tap while one plays used to save
            // the first preview's engine as "the rider's", and once both were
            // done the first preview's engine stayed on. Now the newer preview
            // takes over and the rider's own setup, saved once, comes back at
            // the end.
            previewThread?.interrupt()
            if (previewSaved == null) {
                previewSaved = PreviewSaved(profile, model.mufflerKey, model.gearboxKey, model.pwmEverNonZero)
            }
            model.profile = EngineProfile.byKey(key)
            if (muffler != null) model.mufflerKey = muffler
            if (gearbox != null) model.gearboxKey = gearbox
            // Scenario-driven paths use pushTelemetry which only honors pwm-based load once
            // it's seen a non-zero pwm; prime the flag so brake/decel scenarios behave.
            model.pwmEverNonZero = true
            runner = Thread {
                previewing = true
                var finished = false
                try {
                    // With a wheel connected the engine is already running the ride: it
                    // makes way, so the preview starts clean with its own engine loaded.
                    if (running) stop()
                    start()
                    val script = EngineRide.preview(scenario, durationMs, model.maxSpeedRefKmh)
                    for (step in script) {
                        if (step.direct) pushParamsDirect(step.rpmFraction, step.load)
                        else tick(step.speedKmh, step.pwmPercent)
                        Thread.sleep(step.holdMs)
                    }
                    Thread.sleep(250)
                    finished = true
                } catch (_: InterruptedException) {
                    // Superseded by a newer preview, which carries on the sound.
                } finally {
                    synchronized(previewLock) {
                        if (previewThread === Thread.currentThread()) {
                            if (finished) stop()
                            previewSaved?.let {
                                model.profile = it.profile
                                model.mufflerKey = it.muffler
                                model.gearboxKey = it.gearbox
                                model.pwmEverNonZero = it.pwmEverNonZero
                            }
                            previewSaved = null
                            previewThread = null
                            // Reset smoothing state so the next real telemetry tick doesn't carry over
                            // the scenario's rpm/load, avoids a transient when the user goes riding right after.
                            synchronized(telemetryLock) { model.resetMotion() }
                            previewing = false
                            // The ride gets its engine sound back. It used to stay silent until
                            // the wheel reconnected.
                            if (connected && lastAppliedEnabled) start()
                        }
                    }
                }
            }
            previewThread = runner
        }
        runner.start()
    }

    private class PreviewSaved(
        val profile: EngineProfile,
        val muffler: String,
        val gearbox: String,
        val pwmEverNonZero: Boolean,
    )
    private val previewLock = Any()
    private var previewThread: Thread? = null
    private var previewSaved: PreviewSaved? = null

    private fun pushParamsDirect(rpmFraction: Float, load: Float) {
        synchronized(telemetryLock) {
            val now = System.currentTimeMillis()
            paramsSnapshot = pops.post(model.direct(now, rpmFraction, load))
        }
    }

    /** Telemetry tick from WheelService (typically 5-20 Hz). */
    fun pushTelemetry(speedKmh: Float, pwmPercent: Float) {
        if (previewing) return
        tick(speedKmh, pwmPercent)
    }

    private fun tick(speedKmh: Float, pwmPercent: Float) {
        synchronized(telemetryLock) {
            val now = System.currentTimeMillis()
            paramsSnapshot = pops.post(model.tick(now, speedKmh, pwmPercent))
        }
    }

    /** Start the audio producer thread. Idempotent, and safe from any thread:
     *  a preview's thread and the main thread starting at once used to build
     *  two AudioTracks, leak one and run two producers into the other. */
    @Synchronized
    fun start() {
        if (running) return
        if (headphonesOnly && !isHeadphonesActive()) {
            Log.i(TAG, "Engine sound suppressed, headphones-only mode and no headphones routed")
            return
        }
        running = true
        // A pop from before the audio ran would go off now.
        pops.clear()
        requestAudioFocus()
        // A recorded engine's bank is read here, off the audio thread.
        synth.preload(profile)
        try {
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate, channelMask, AudioFormat.ENCODING_PCM_FLOAT
            ).coerceAtLeast(bufferFrames * 4)
            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(channelMask)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            audioTrack?.play()
            producerThread = thread(name = "EngineSoundProducer", isDaemon = true) {
                runProducer()
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to start engine audio", e)
            running = false
        }
    }

    /** Stop the audio producer thread and release resources. Idempotent. */
    @Synchronized
    fun stop() {
        running = false
        try {
            producerThread?.join(500)
        } catch (_: InterruptedException) {}
        producerThread = null
        audioTrack?.let {
            try {
                it.stop()
                it.release()
            } catch (e: Throwable) {
                Log.w(TAG, "Stop/release threw", e)
            }
        }
        audioTrack = null
        abandonAudioFocus()
        synth.reset()
        synchronized(telemetryLock) { model.resetRev() }
    }

    private fun runProducer() {
        val buffer = FloatArray(bufferFrames)
        while (running) {
            val params = pops.take(paramsSnapshot)
            synth.render(params, buffer, 0, bufferFrames)
            val written = audioTrack?.write(buffer, 0, bufferFrames, AudioTrack.WRITE_BLOCKING) ?: 0
            if (written < 0) {
                Log.w(TAG, "AudioTrack.write returned $written, stopping")
                running = false
            }
        }
    }

    private fun requestAudioFocus() {
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener { /* mix with whatever the system says */ }
                .build()
            focusRequest = req
            audioManager.requestAudioFocus(req)
        } catch (e: Throwable) {
            Log.w(TAG, "requestAudioFocus failed", e)
        }
    }

    private fun abandonAudioFocus() {
        try {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
        } catch (_: Throwable) {}
    }

    private fun isHeadphonesActive(): Boolean = AudioOutput.isExternalActive(audioManager)

    companion object {
        private const val TAG = "EngineSoundEngine"
    }
}
