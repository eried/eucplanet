package com.eried.eucplanet.app

import com.eried.eucplanet.service.ToneSynth
import com.eried.eucplanet.service.AlarmOutputs

/**
 * What an alarm does on iOS: the shared tones through IosTonePlayer, the
 * voice through AVSpeechSynthesizer, a buzz, and the Apple Watch's buzz
 * (IosWatchBridge). No car display on iOS.
 */
internal object IosAlarmOutputs : AlarmOutputs {
    override suspend fun playBeep(
        frequencyHz: Int, durationMs: Int, count: Int, gapMs: Int, volumePct: Int,
        transitionMs: Int, waveform: Int, effect: Int,
    ) {
        if (count <= 0 || durationMs <= 0) return
        val r = ToneSynth.renderBeep(
            frequencyHz, durationMs, count, gapMs, volumePct, transitionMs,
            waveform, effect, glideToHz = 0, leadPadMs = 30, minFrames = 0,
        ) ?: return
        IosTonePlayer.play(r)
    }

    override fun setPreviewKeepAlive(on: Boolean) = IosTonePlayer.setPreviewKeepAlive(on)
    override fun startStream(frequencyHz: Int, durationMs: Int, gapMs: Int, volumePct: Int, transitionMs: Int, waveform: Int, effect: Int) =
        IosTonePlayer.startStream(frequencyHz, durationMs, gapMs, volumePct, transitionMs, waveform, effect)
    override fun updateStream(frequencyHz: Int, durationMs: Int, gapMs: Int, volumePct: Int, transitionMs: Int, waveform: Int, effect: Int) =
        IosTonePlayer.updateStream(frequencyHz, durationMs, gapMs, volumePct, transitionMs, waveform, effect)
    override fun stopStream() = IosTonePlayer.stopStream()

    // The alarm's own text, at the voice settings' rate and language.
    override fun speak(text: String) = IosAppGraph.voice.speakAlarm(text)

    // The rule's length, as Android's one-shot vibration.
    override fun vibrate(durationMs: Long) = IosHaptics.buzz(durationMs)
    // The Apple Watch's buzz, as Android's WatchVibrator.
    override fun vibrateWatch(durationMs: Int) {
        IosWatchBridge.vibrate(durationMs)
        IosAmazfit.vibrate(durationMs)
        IosGarmin.vibrate(durationMs)
    }
}
