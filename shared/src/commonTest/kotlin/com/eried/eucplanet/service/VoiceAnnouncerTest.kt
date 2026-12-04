package com.eried.eucplanet.service

import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.VoiceReportSettings
import com.eried.eucplanet.data.model.WheelData
import org.jetbrains.compose.resources.StringResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The rules both phones' voices share through [VoiceAnnouncer], over a fake
 * speech engine: what lockdown silences, one trigger at a time, the reset
 * after one, the welcome once and the low-volume note.
 */
class VoiceAnnouncerTest {

    private object Strings : SpokenStrings {
        override fun text(res: StringResource, vararg args: Any): String =
            if (args.isEmpty()) res.key else res.key + "=" + args.joinToString("/")

        override fun timeNow(): String = "12:00"
    }

    private class FakePort : VoiceAnnouncer.Port {
        val reports = mutableListOf<Pair<String, Boolean>>()
        val events = mutableListOf<String>()
        val lines = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val notes = mutableListOf<String>()
        var welcomes = 0
        var resets = 0
        var warnings = 0
        var lockdown = false
        var volume: Float? = 1f
        var accept = true

        override fun spokenStrings(settings: AppSettings): SpokenStrings = Strings
        override fun speakReport(text: String, settings: AppSettings, isTrigger: Boolean): Boolean {
            if (accept) reports += text to isTrigger
            return accept
        }
        override fun speakEvent(text: String) { events += text }
        override fun speakLine(text: String) { lines += text }
        override fun speakWelcome() { welcomes++ }
        override fun lockdownEngaged(): Boolean = lockdown
        override fun resetMetrics() { resets++ }
        override fun outputVolume(settings: AppSettings): Float? = volume
        override fun warnLowVolume() { warnings++ }
        override fun log(line: String) { logs += line }
        override fun note(line: String) { notes += line }
    }

    private val voiceReports = VoiceReports(
        fullHistory = { error("no statistic reports in these settings") },
        phoneBattery = { 80 },
    )
    private val port = FakePort()
    private val data = WheelData(speed = 23f, batteryPercent = 64, tripDistance = 4.2f, maxTemperature = 41f)
    private val settings = AppSettings()

    private fun announcer(previewAsTrigger: Boolean = true) = VoiceAnnouncer(voiceReports, port, previewAsTrigger)

    private fun expected(periodic: Boolean, s: AppSettings = settings, isRecording: Boolean = false) =
        voiceReports.buildReportParts(data, s, isRecording, periodic, Strings).joinToString(", ")

    @Test
    fun periodicAndTriggerTextComeFromBuildReportParts() {
        val a = announcer()
        a.announceStatus(data, settings, isRecording = false)
        a.announceTrigger(data, settings, isRecording = false)
        val periodic = expected(periodic = true)
        val trigger = expected(periodic = false)
        assertTrue(periodic.isNotEmpty() && trigger.isNotEmpty())
        assertTrue(periodic != trigger, "the default periodic and trigger sets differ")
        assertEquals(listOf(periodic to false, trigger to true), port.reports)
        assertEquals(
            listOf("announced (periodic): \"$periodic\"", "announced (trigger): \"$trigger\""),
            port.logs,
        )
        assertEquals(
            listOf("Voice: announced (periodic) \"$periodic\"", "Voice: announced (trigger) \"$trigger\""),
            port.notes,
        )
    }

    @Test
    fun recordingFlagReachesTheReport() {
        val a = announcer()
        a.announceTrigger(data, settings, isRecording = true)
        assertEquals(expected(periodic = false, isRecording = true), port.reports.single().first)
    }

    @Test
    fun triggerDroppedWhileInFlightAndAllowedAfterItEnds() {
        val a = announcer()
        a.announceTrigger(data, settings, isRecording = false)
        a.announceTrigger(data, settings, isRecording = false)
        assertEquals(1, port.reports.size)
        assertTrue(a.isTriggerInFlight)

        a.triggerEnded()
        assertFalse(a.isTriggerInFlight)
        a.announceTrigger(data, settings, isRecording = false)
        assertEquals(2, port.reports.size)
    }

    @Test
    fun periodicReportIgnoresTheTriggerSlot() {
        val a = announcer()
        a.announceTrigger(data, settings, isRecording = false)
        a.announceStatus(data, settings, isRecording = false)
        a.announceStatus(data, settings, isRecording = false)
        assertEquals(listOf(true, false, false), port.reports.map { it.second })
    }

    @Test
    fun swallowedTriggerFreesTheSlot() {
        val a = announcer()
        port.accept = false
        a.announceTrigger(data, settings, isRecording = false)
        assertFalse(a.isTriggerInFlight)
        port.accept = true
        a.announceTrigger(data, settings, isRecording = false)
        assertEquals(1, port.reports.size)
    }

    @Test
    fun emptyTriggerSpeaksNothingAndKeepsTheSlotFree() {
        val quiet = settings.copy(
            voiceReports = VoiceReportSettings(
                triggerSpeed = false, triggerBattery = false, triggerTemp = false,
                triggerDistance = false, triggerTime = false, triggerRecording = false,
                triggerResetAfter = true,
            ),
        )
        assertEquals("", expected(periodic = false, s = quiet))
        val a = announcer()
        a.announceTrigger(data, quiet, isRecording = false)
        assertTrue(port.reports.isEmpty())
        assertFalse(a.isTriggerInFlight)
        assertEquals(0, port.resets)
    }

    @Test
    fun triggerResetAfterCallsResetOnceWhenOn() {
        val a = announcer()
        val resetting = settings.copy(voiceReports = settings.voiceReports.copy(triggerResetAfter = true))
        a.announceTrigger(data, resetting, isRecording = false)
        assertEquals(1, port.resets)
        // Dropped while the first is in flight: no second reset.
        a.announceTrigger(data, resetting, isRecording = false)
        assertEquals(1, port.resets)
        // The periodic report never resets.
        a.announceStatus(data, resetting, isRecording = false)
        assertEquals(1, port.resets)
    }

    @Test
    fun triggerResetAfterOffNeverResets() {
        val a = announcer()
        assertFalse(settings.voiceReports.triggerResetAfter)
        a.announceTrigger(data, settings, isRecording = false)
        a.triggerEnded()
        a.announceTrigger(data, settings, isRecording = false)
        assertEquals(2, port.reports.size)
        assertEquals(0, port.resets)
    }

    @Test
    fun lockdownSilencesReportsAndEventsButNotAlarms() {
        val a = announcer()
        port.lockdown = true
        a.announceStatus(data, settings, isRecording = false)
        a.announceTrigger(data, settings.copy(voiceReports = settings.voiceReports.copy(triggerResetAfter = true)), false)
        a.announceEvent("recording started")
        a.speak("speed alarm")
        assertTrue(port.reports.isEmpty())
        assertTrue(port.events.isEmpty())
        assertEquals(0, port.resets)
        assertFalse(a.isTriggerInFlight)
        assertEquals(listOf("speed alarm"), port.lines)

        port.lockdown = false
        a.announceEvent("recording started")
        assertEquals(listOf("recording started"), port.events)
    }

    @Test
    fun lockdownBlanksReportText() {
        val a = announcer()
        assertEquals(expected(periodic = false), a.reportText(null, data, settings, isRecording = false))
        port.lockdown = true
        assertNull(a.reportText(null, data, settings, isRecording = false))
        assertNull(a.reportText("Speed", data, settings, isRecording = false))
    }

    @Test
    fun reportTextNamesOneReport() {
        val a = announcer()
        val one = voiceReports.buildReportParts(data, settings, false, periodic = false, vctx = Strings, only = "Speed")
        assertEquals(one.joinToString(", "), a.reportText("Speed", data, settings, isRecording = false))
    }

    @Test
    fun welcomeSpeaksOnce() {
        val a = announcer()
        a.welcomeOnce()
        a.welcomeOnce()
        assertEquals(1, port.welcomes)
    }

    @Test
    fun skippedWelcomeNeverSpeaks() {
        val a = announcer()
        a.skipWelcome()
        a.welcomeOnce()
        assertEquals(0, port.welcomes)
    }

    @Test
    fun lowVolumeWarnsAtAFifthOrLess() {
        val a = announcer()
        port.volume = 0.5f
        a.announceTrigger(data, settings, isRecording = false)
        assertEquals(0, port.warnings)
        a.triggerEnded()
        port.volume = 0.2f
        a.announceTrigger(data, settings, isRecording = false)
        assertEquals(1, port.warnings)
        // Warned even when the press itself is dropped, as before.
        a.announceTrigger(data, settings, isRecording = false)
        assertEquals(2, port.warnings)
        port.volume = null
        a.warnIfLowVolume(port.volume)
        assertEquals(2, port.warnings)
        // Not under lockdown.
        port.volume = 0f
        port.lockdown = true
        a.announceTrigger(data, settings, isRecording = false)
        assertEquals(2, port.warnings)
    }

    @Test
    fun previewTakesTheTriggerSlotOnlyWhenAsked() {
        val android = announcer(previewAsTrigger = true)
        android.announceTrigger(data, settings, isRecording = false)
        android.previewReport(data, settings, isRecording = false, periodic = true)
        assertEquals(1, port.reports.size)
        android.triggerEnded()
        android.previewReport(data, settings, isRecording = false, periodic = true)
        assertEquals(true, port.reports.last().second)
        assertTrue(android.isTriggerInFlight)

        port.reports.clear()
        val iphone = announcer(previewAsTrigger = false)
        iphone.announceTrigger(data, settings, isRecording = false)
        iphone.previewReport(data, settings, isRecording = false, periodic = true)
        assertEquals(listOf(true, false), port.reports.map { it.second })
    }

    @Test
    fun previewSpeaksUnderLockdownAndNeverResets() {
        val a = announcer(previewAsTrigger = false)
        port.lockdown = true
        val resetting = settings.copy(voiceReports = settings.voiceReports.copy(triggerResetAfter = true))
        a.previewReport(data, resetting, isRecording = false, periodic = false)
        assertEquals(1, port.reports.size)
        assertEquals(0, port.resets)
        assertTrue(port.logs.single().startsWith("preview (trigger): "))
        assertTrue(port.notes.isEmpty())
    }
}
