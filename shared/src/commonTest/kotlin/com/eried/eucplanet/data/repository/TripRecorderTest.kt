package com.eried.eucplanet.data.repository

import com.eried.eucplanet.data.db.TripDao
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.ExternalGpsSample
import com.eried.eucplanet.data.model.TripRecord
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.data.store.DefaultUnits
import com.eried.eucplanet.data.store.SettingsStore
import com.eried.eucplanet.data.sync.MemoryDataStore
import com.eried.eucplanet.data.sync.MemoryTripDao
import com.eried.eucplanet.platform.JSONObject
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.util.CsvWriter
import com.eried.eucplanet.util.TextSink
import com.eried.eucplanet.util.TripCsv
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking

/**
 * The trip recorder both phones run (Android's TripRepository, the iPhone's
 * IosTrips). Every expected value here is what the two recorders did before
 * they shared this code: the same CSV columns, the same distance rules, the
 * same trip row and the same uploads.
 */
class TripRecorderTest {

    private class FullError : RuntimeException("No space left on device")

    /** The trips folder in memory, one text per file name. */
    private class Folder {
        val files = LinkedHashMap<String, StringBuilder>()
        fun lines(name: String): List<String> = files[name]?.toString()?.split('\n')?.dropLast(1).orEmpty()
    }

    private class FakeSink(
        private val folder: Folder,
        private val name: String,
        private val keepBytes: Long? = null,
        private val failOpen: Boolean = false,
        private val full: () -> Boolean = { false },
    ) : TextSink {
        var closed = false
        override fun open() {
            folder.files[name] = StringBuilder()
            if (failOpen) throw IllegalStateException("read-only trips folder")
        }
        override fun openAppend() {
            val text = folder.files[name] ?: error("no $name")
            // ASCII in these files, so bytes are characters.
            keepBytes?.let { text.setLength(it.toInt()) }
        }
        override fun writeLine(line: String) {
            if (full()) throw FullError()
            folder.files[name]!!.append(line).append('\n')
        }
        override fun flush() = Unit
        override fun close() { closed = true }
    }

    /** The trip rows, with the failures a full phone brings. */
    private class Dao(val inner: MemoryTripDao = MemoryTripDao()) : TripDao by inner {
        var failInsert = false
        var failUpdate: Throwable? = null
        val wheelMetaWrites = mutableListOf<String?>()
        val finalized = mutableListOf<Triple<Long, Boolean, Boolean>>()
        override suspend fun insert(trip: TripRecord): Long =
            if (failInsert) throw IllegalStateException("database is locked") else inner.insert(trip)
        override suspend fun update(trip: TripRecord) {
            failUpdate?.let { throw it }
            inner.update(trip)
        }
        override suspend fun updateWheelMeta(id: Long, json: String?) {
            wheelMetaWrites += json
            inner.updateWheelMeta(id, json)
        }
        override suspend fun markFinalized(id: Long, folder: Boolean, eucstats: Boolean) {
            finalized += Triple(id, folder, eucstats)
            inner.markFinalized(id, folder, eucstats)
        }
    }

    /** The row loop's and the grace timer's waits, released by the test. */
    private class Sleeper {
        private val waiting = mutableListOf<Pair<Long, CompletableDeferred<Unit>>>()
        val asked = mutableListOf<Long>()
        suspend fun sleep(ms: Long) {
            val d = CompletableDeferred<Unit>()
            waiting += ms to d
            asked += ms
            try { d.await() } finally { waiting.removeAll { it.second === d } }
        }
        fun wake(ms: Long) = waiting.filter { it.first == ms }.forEach { it.second.complete(Unit) }
        fun isWaiting(ms: Long) = waiting.any { it.first == ms }
    }

    private inner class Host(val rig: Rig) : TripRecorderHost {
        override val tripDao: TripDao get() = rig.dao
        override val settings: SettingsRepository get() = rig.settings
        var lockdown = false
        var failOpen = false
        var full = false
        var storageFullRule: (Throwable) -> Boolean = { it is FullError }
        val sinks = mutableListOf<FakeSink>()
        var fix: PhoneLocation? = null
        var data = WheelData()
        var connected = false
        var wheelName: String? = null
        var wheelBrand: String? = null
        var wheelModel: String? = null
        var wheelSerial: String? = null
        var eucstats = false
        val calls = mutableListOf<String>()

        override fun newTripSink(fileName: String): TextSink =
            FakeSink(rig.folder, fileName, failOpen = failOpen, full = { full }).also { sinks += it }
        override fun resumeTripSink(fileName: String, keepBytes: Long): TextSink =
            FakeSink(rig.folder, fileName, keepBytes = keepBytes, full = { full }).also { sinks += it }
        override fun deleteTripFile(fileName: String) { rig.folder.files.remove(fileName) }
        override fun readTripText(fileName: String): String? = rig.folder.files[fileName]?.toString()
        override fun startLocation() { calls += "location" }
        override fun currentFix(): PhoneLocation? = fix
        // Fixes on a north-south line where latitude is metres.
        override fun distanceMeters(from: PhoneLocation, to: PhoneLocation): Double = abs(to.latitude - from.latitude)
        override fun externalGpsSample(): ExternalGpsSample? = null
        override fun wheelData(): WheelData = data
        override fun wheelConnected(): Boolean = connected
        override suspend fun captureWheel(log: TripWheelLog) =
            log.identity.merge(brand = wheelBrand, model = wheelModel, serial = wheelSerial, bleName = wheelName)
        override fun lockdownEngaged(): Boolean = lockdown
        override fun noteWriteFailed(e: Throwable) { calls += "writeFailed" }
        override fun noteStorageFull() { calls += "storageFull" }
        override fun refreshStorageWarning() { calls += "refreshStorage" }
        override fun isStorageFull(e: Throwable): Boolean = storageFullRule(e)
        override fun announceRecordingStarted() { calls += "voiceStarted" }
        override fun announceRecordingFinished() { calls += "voiceFinished" }
        override fun eucStatsUploadsOn(settings: AppSettings): Boolean = eucstats
        override fun enqueueFolderUpload(settings: AppSettings) { calls += "folder" }
        override fun enqueueEucStatsUpload() { calls += "eucstats" }
        override fun enqueueDropboxSync() { calls += "dropbox" }
        override fun newTripUuid(): String = "uuid-${sinks.size}"
    }

    private inner class Rig(val scope: CoroutineScope, rules: TripRecorderRules) {
        val folder = Folder()
        val dao = Dao()
        val settings = SettingsRepository(SettingsStore(MemoryDataStore(), startingUnits = { DefaultUnits.METRIC }))
        // Near the real time, so CSV rows written now parse as recent.
        var now = System.currentTimeMillis()
        val sleeper = Sleeper()
        val host = Host(this)
        val recorder = TripRecorder(host, scope, rules, clock = { now }, sleep = { sleeper.sleep(it) })

        val interval get() = AppSettings().tripRecordIntervalMs.toLong()
        val grace get() = AppSettings().tripFinalizeGraceMs.toLong()

        suspend fun until(what: String, cond: () -> Boolean) {
            repeat(3000) {
                if (cond()) return
                delay(1)
            }
            fail("timed out waiting for $what")
        }

        suspend fun edit(change: (AppSettings) -> AppSettings) = settings.update(change(settings.get()))

        val tripFile: String get() = dao.inner.all.maxByOrNull { it.id }!!.fileName
        fun lines() = folder.lines(tripFile)

        /** Starts a recording and waits for its first row. */
        suspend fun start() {
            recorder.startRecording()
            until("the first row") { lines().size == 2 && sleeper.isWaiting(interval) }
        }

        /** Lets one interval pass; the row it wrote. */
        suspend fun row(): String {
            val before = lines().size
            now += interval
            sleeper.wake(interval)
            until("row ${before}") { lines().size == before + 1 && sleeper.isWaiting(interval) }
            return lines().last()
        }

        /** Stops 60 s on, so the next trip gets a new file name. */
        suspend fun stop(): TripRecord {
            val id = recorder.currentTripId.value!!
            now += 60_000
            recorder.stopRecording()
            return dao.inner.getById(id)!!
        }
    }

    private fun rig(rules: TripRecorderRules = TripRecorderRules.ANDROID, block: suspend Rig.() -> Unit) = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try { Rig(scope, rules).block() } finally { scope.cancel() }
    }

    private fun fixAt(rig: Rig, metres: Double, accuracy: Float = 5f, ageMs: Long = 0) = PhoneLocation(
        latitude = metres, longitude = 10.0, accuracy = accuracy, accuracyKnown = true, time = rig.now - ageMs,
    )

    /** The row the shared CsvWriter writes for these inputs, without its date. */
    private fun csvRow(data: WheelData, fix: PhoneLocation?, connected: Boolean, extra: String?): String {
        val out = StringBuilder()
        val w = CsvWriter(object : TextSink {
            override fun open() = Unit
            override fun writeLine(line: String) { out.append(line).append('\n') }
            override fun flush() = Unit
            override fun close() = Unit
        })
        w.open()
        out.clear()
        w.writeRow(data, fix, null, connected, extra)
        return out.toString().trimEnd('\n').substringAfter(',')
    }

    private fun extra(row: String) = row.substringAfterLast(',')

    // --- start ---------------------------------------------------------------

    @Test fun startUnderLockdownDoesNothing() = rig {
        host.lockdown = true
        recorder.startRecording()
        assertFalse(recorder.recording.value)
        assertTrue(folder.files.isEmpty())
        assertTrue(dao.inner.all.isEmpty())
        assertFalse("location" in host.calls)
    }

    @Test fun aFailedOpenBacksOffTenSecondsAndLeavesNothing() = rig {
        host.failOpen = true
        recorder.startRecording()
        assertFalse(recorder.recording.value)
        assertTrue(folder.files.isEmpty(), "an empty file was left behind")
        assertTrue(dao.inner.all.isEmpty())
        assertEquals(1, host.calls.count { it == "writeFailed" })
        assertEquals(1, host.sinks.size)

        // Auto-record calls again on the next moving packet: nothing is tried.
        host.failOpen = false
        now += 9_999
        recorder.startRecording()
        assertEquals(1, host.sinks.size)
        assertFalse(recorder.recording.value)

        now += 1
        recorder.startRecording()
        assertEquals(2, host.sinks.size)
        assertTrue(recorder.recording.value)
        recorder.stopRecording()
    }

    @Test fun aFailedRowInsertUnwinds() = rig {
        dao.failInsert = true
        recorder.startRecording()
        assertFalse(recorder.recording.value, "the slot stayed claimed")
        assertNull(recorder.currentTripId.value)
        assertTrue(host.sinks.single().closed, "the writer was left open")
        assertTrue(folder.files.isEmpty(), "the CSV was orphaned")
        assertEquals(1, host.calls.count { it == "writeFailed" })
        assertFalse("refreshStorage" in host.calls)
        // The same back-off as a failed open.
        dao.failInsert = false
        recorder.startRecording()
        assertEquals(1, host.sinks.size)
    }

    // --- the row loop -----------------------------------------------------------

    @Test fun eachIntervalWritesOneRowInTheCsvWritersColumns() = rig {
        edit { it.copy(announceRecording = true) }
        host.connected = true
        host.wheelName = "GotWay_1"
        host.wheelBrand = "Begode"
        val data = WheelData(speed = 31.25f, voltage = 100.8f, batteryPercent = 77, totalDistance = 1234.567f, tripDistance = 3f)
        host.data = data
        host.fix = fixAt(this, 59.5, accuracy = 4f)
        start()

        val file = tripFile
        assertTrue(Regex("trip_\\d{8}_\\d{6}\\.csv").matches(file), file)
        val row = dao.inner.all.single()
        assertEquals("uuid-1", row.tripUuid)
        assertNull(row.endTime)
        assertEquals(
            "Date,Speed,Voltage,Temperature,Battery level,Altitude,Latitude,Longitude,Total mileage,GPS speed,Current,PWM,G-Force,G-Force X,G-Force Y,Torque,Phase current,Extra",
            lines()[0],
        )
        assertEquals(csvRow(data, host.fix, true, "wheel.name=GotWay_1"), lines()[1].substringAfter(','))
        host.fix = fixAt(this, 60.0, accuracy = 4f)
        assertEquals(csvRow(data, host.fix, true, "wheel.brand=Begode"), row().substringAfter(','))
        host.fix = fixAt(this, 60.5, accuracy = 4f)
        assertEquals(csvRow(data, host.fix, true, null), row().substringAfter(','))
        assertEquals(listOf(interval, interval, interval), sleeper.asked)
        until("the voice") { "voiceStarted" in host.calls }
        assertEquals(listOf("location", "refreshStorage", "voiceStarted"), host.calls)
        recorder.stopRecording()
    }

    @Test fun beforeAnyWheelConnectsTheRowsCarryNoOldWheelNumbers() = rig {
        // The last session's wheel left its numbers behind after disconnecting.
        val stale = WheelData(voltage = 84f, batteryPercent = 51, current = 3f, totalDistance = 900f)
        host.data = stale
        host.connected = false
        start()
        assertEquals(csvRow(WheelData(), null, false, null), lines()[1].substringAfter(','))

        // The new wheel connects: its numbers from then on.
        host.wheelName = "GotWay_1"
        host.connected = true
        val live = WheelData(voltage = 116f, batteryPercent = 36, current = -40f, totalDistance = 1234f)
        host.data = live
        assertEquals(csvRow(live, null, true, "wheel.name=GotWay_1"), row().substringAfter(','))

        // A drop mid-ride keeps this wheel's last values, as before.
        host.connected = false
        assertEquals(csvRow(live, null, false, TripWheelLog.DISCONNECTED), row().substringAfter(','))
        recorder.stopRecording()
    }

    @Test fun wheelKmCountsOnlyForwardPlausibleStepsPerSegment() = rig {
        host.connected = true
        host.wheelName = "GotWay_1"
        host.wheelBrand = "Begode"
        host.wheelModel = "Master"
        host.data = WheelData(tripDistance = 5.0f)           // the baseline
        start()
        val extras = mutableListOf(extra(lines()[1]))
        host.data = WheelData(tripDistance = 5.25f)          // +0.25
        extras += extra(row())
        host.data = WheelData(tripDistance = 5.0f)           // backwards: a new baseline
        extras += extra(row())
        host.data = WheelData(tripDistance = 6.5f)           // a 1.5 km jump: a new baseline
        host.wheelSerial = "SN-1"                            // and a late serial
        extras += extra(row())
        host.data = WheelData(tripDistance = 6.75f)          // +0.25
        extras += extra(row())
        host.connected = false                               // a drop
        extras += extra(row())
        host.connected = true                                // back, the wheel restarted at 0
        host.data = WheelData(tripDistance = 0f)
        extras += extra(row())
        host.data = WheelData(tripDistance = 0.5f)           // +0.5
        extras += extra(row())
        host.data = WheelData(tripDistance = 1.5f)           // exactly 1 km: not counted
        extras += extra(row())
        extras += extra(row())

        assertEquals(
            listOf(
                "wheel.name=GotWay_1", "wheel.brand=Begode", "wheel.model=Master", "wheel.serial=SN-1", "",
                TripWheelLog.DISCONNECTED,
                // The whole block again after the reconnect.
                "wheel.name=GotWay_1", "wheel.brand=Begode", "wheel.model=Master", "wheel.serial=SN-1",
            ),
            extras,
        )
        // On the row as soon as known, and again when it grew: not per row.
        assertEquals(2, dao.wheelMetaWrites.size)
        assertEquals("SN-1", JSONObject(dao.wheelMetaWrites.last()!!).getString("serial"))

        host.fix = null
        val trip = stop()
        var expected = 0f
        expected += 5.25f - 5.0f
        expected += 6.75f - 6.5f
        expected += 0.5f - 0f
        assertEquals(expected, trip.distanceKm)
        assertEquals(1.0f, trip.distanceKm)
        assertEquals(dao.wheelMetaWrites.last(), trip.wheelMetaJson)
    }

    @Test fun gpsDistanceSkipsJitterJumpsAndPoorFixes() = rig {
        host.fix = fixAt(this, 0.0)                          // the first fix adds nothing
        start()
        host.fix = fixAt(this, 0.25); row()                  // 0.25 m: jitter
        host.fix = fixAt(this, 10.25); row()                 // +10 m
        host.fix = fixAt(this, 260.25); row()                // 250 m: a jump
        host.fix = fixAt(this, 280.25, accuracy = 30f); row() // plotted, too coarse for distance
        host.fix = fixAt(this, 300.25, accuracy = 60f)
        val coarse = row()                                   // too coarse to plot at all
        host.fix = fixAt(this, 320.25, ageMs = 10_000)
        val stale = row()                                    // as old as gpsFixMaxAgeSec: not plotted
        host.fix = fixAt(this, 330.25); row()                // +50 m from the 30 m fix
        host.fix = fixAt(this, 530.25); row()                // exactly 200 m: counted
        host.fix = fixAt(this, 530.75); row()                // exactly 0.5 m: counted

        assertEquals("0.000000", coarse.split(',')[6])
        assertEquals("0.000000", stale.split(',')[6])
        assertEquals("280.250000", lines()[5].split(',')[6])
        val km = listOf(10.0, 50.0, 200.0, 0.5).fold(0.0) { a, m -> a + m / 1000.0 }
        assertEquals(km.toFloat(), recorder.liveGpsDistanceKm.value)
        // No wheel moved, so the saved distance is the GPS's.
        assertEquals(km.toFloat(), stop().distanceKm)
    }

    @Test fun aFullPhoneStopsTheTripAndSaysSo() = rig {
        start()
        row()
        host.full = true
        now += interval
        sleeper.wake(interval)
        until("the stop") { !recorder.recording.value && recorder.currentTripId.value == null }
        val trip = dao.inner.all.single()
        assertNotNull(trip.endTime)
        assertEquals(2, trip.sampleCount)
        assertEquals(1, host.calls.count { it == "storageFull" })
    }

    // --- stop ---------------------------------------------------------------

    @Test fun stopSavesEndTimeDistanceAndRows() = rig {
        edit { it.copy(announceRecording = true) }
        host.connected = true
        host.wheelModel = "Master"
        host.data = WheelData(tripDistance = 2f)
        start()
        host.data = WheelData(tripDistance = 2.5f)
        row()
        row()
        // The wheel is powered off to end the ride: its identity reads back blank.
        host.connected = false
        host.wheelModel = null
        val trip = stop()
        assertEquals(now, trip.endTime)
        assertEquals(0.5f, trip.distanceKm)
        assertEquals(3, trip.sampleCount)
        assertEquals(0, trip.uploadStatus)
        assertFalse(trip.isMockLocation)
        assertEquals("Master", JSONObject(trip.wheelMetaJson!!).getString("model"))
        assertFalse(recorder.recording.value)
        assertNull(recorder.pendingTripId.value, "no folder, no grace")
        until("the voice") { "voiceFinished" in host.calls }
        assertTrue(host.sinks.single().closed)
        // A second stop does nothing.
        recorder.stopRecording()
        assertEquals(1, host.calls.count { it == "voiceFinished" })
    }

    @Test fun aMockFixMarksTheTrip() = rig {
        recorder.noteFix(mock = true)                        // not recording: ignored
        start()
        assertFalse(stop().isMockLocation)
        start()
        recorder.noteFix(mock = true)
        recorder.noteFix(mock = false)
        assertTrue(stop().isMockLocation)
    }

    @Test fun onlyAFullPhoneIsCaughtWhenTheEndCannotBeSaved() = rig {
        start()
        dao.failUpdate = FullError()
        stop()
        assertEquals(1, host.calls.count { it == "storageFull" })
        // Android lets any other failure through to the caller, as it always did.
        dao.failUpdate = IllegalStateException("database disk image is malformed")
        start()
        now += 60_000
        assertFailsWith<IllegalStateException> { recorder.stopRecording() }
        assertEquals(1, host.calls.count { it == "storageFull" })
        // The iPhone takes any failure there as a full phone.
        host.storageFullRule = { true }
        start()
        stop()
        assertEquals(2, host.calls.count { it == "storageFull" })
    }

    @Test fun lockdownEngagingMidRideStopsIt() = rig {
        val engaged = MutableStateFlow(false)
        recorder.followLockdown(engaged)
        start()
        host.lockdown = true
        engaged.value = true
        until("the stop") { !recorder.recording.value }
        assertNotNull(dao.inner.all.single().endTime)
    }

    // --- the grace and the uploads ------------------------------------------

    @Test fun aStopInsideTheGraceFinalizesTheEarlierTripFirst() = rig {
        edit { it.copy(syncFolderUri = "content://backups") }
        start()
        val first = stop()
        assertEquals(first.id, recorder.pendingTripId.value)
        until("the grace") { sleeper.isWaiting(grace) }
        assertTrue(dao.finalized.isEmpty())

        start()
        val second = stop()
        // The first went across the line before the second took its place.
        assertEquals(Triple(first.id, true, false), dao.finalized.single())
        assertEquals(listOf("folder"), host.calls.filter { it == "folder" })
        assertEquals(second.id, recorder.pendingTripId.value)

        // The first timer, cancelled, can still be on its way out: wait for the second's.
        until("the second grace") { sleeper.asked.count { it == grace } == 2 }
        sleeper.wake(grace)
        until("the second finalize") { dao.finalized.size == 2 }
        assertEquals(Triple(second.id, true, false), dao.finalized[1])
        assertNull(recorder.pendingTripId.value)
        assertEquals(2, host.calls.count { it == "folder" })
        assertEquals(1, dao.inner.getById(first.id)!!.uploadStatus)
        assertEquals(1, dao.inner.getById(second.id)!!.uploadStatus)
    }

    @Test fun deletingInTheGraceCancelsTheUploads() = rig {
        edit { it.copy(syncFolderUri = "content://backups", dropboxAccessToken = "token") }
        host.eucstats = true
        start()
        val trip = stop()
        until("the grace") { sleeper.isWaiting(grace) }
        assertEquals(trip.id, recorder.pending?.id)

        recorder.forgetPending(trip.id)
        assertNull(recorder.pendingTripId.value)
        assertNull(recorder.pending)
        until("the timer to go") { !sleeper.isWaiting(grace) }
        sleeper.wake(grace)
        delay(20)
        assertTrue(dao.finalized.isEmpty())
        assertTrue(host.calls.none { it == "folder" || it == "eucstats" || it == "dropbox" })
    }

    @Test fun withoutAFolderThereIsNoGraceAndUploadsQueueAtOnce() = rig {
        edit { it.copy(dropboxAccessToken = "token") }
        host.eucstats = true
        start()
        val trip = stop()
        until("the finalize") { dao.finalized.isNotEmpty() }
        assertEquals(Triple(trip.id, false, true), dao.finalized.single())
        assertFalse(sleeper.asked.contains(grace))
        assertEquals(listOf("eucstats", "dropbox"), host.calls.filter { it in setOf("folder", "eucstats", "dropbox") })
        assertNull(recorder.pendingTripId.value)
        val row = dao.inner.getById(trip.id)!!
        assertEquals(0, row.uploadStatus)
        assertEquals(1, row.eucstatsStatus)
    }

    @Test fun dropboxAloneFollowsEachPhonesRule() {
        // Android leaves it to its periodic Dropbox worker.
        rig(TripRecorderRules.ANDROID) {
            edit { it.copy(dropboxAccessToken = "token") }
            start()
            stop()
            delay(20)
            assertFalse("dropbox" in host.calls)
            assertTrue(dao.finalized.isEmpty())
        }
        // The iPhone has no such pass, so the stop queues it.
        rig(TripRecorderRules.IPHONE) {
            edit { it.copy(dropboxAccessToken = "token") }
            start()
            stop()
            assertEquals(1, host.calls.count { it == "dropbox" })
            assertTrue(dao.finalized.isEmpty())
            assertNull(recorder.pendingTripId.value)
        }
    }

    // --- killed recordings ----------------------------------------------------

    /** A CSV as the recorder writes it: the header and one row per mileage. */
    private fun csvText(vararg mileage: Float): String {
        val out = StringBuilder()
        val w = CsvWriter(object : TextSink {
            override fun open() = Unit
            override fun writeLine(line: String) { out.append(line).append('\n') }
            override fun flush() = Unit
            override fun close() = Unit
        })
        w.open()
        for (m in mileage) w.writeRow(WheelData(totalDistance = m), null, null, true, null)
        return out.toString()
    }

    @Test fun theKilledSweepFinalizesOrDrops() = rig {
        val killedText = csvText(100f, 100.5f, 101f)
        folder.files["trip_killed.csv"] = StringBuilder(killedText)
        folder.files["trip_empty.csv"] = StringBuilder(csvText())
        val killed = dao.inner.insert(TripRecord(fileName = "trip_killed.csv", startTime = 1L, wheelMetaJson = "{\"model\":\"V14\"}"))
        val empty = dao.inner.insert(TripRecord(fileName = "trip_empty.csv", startTime = 2L))
        val done = dao.inner.insert(TripRecord(fileName = "trip_done.csv", startTime = 3L, endTime = 4L, distanceKm = 9f))
        start()
        val live = recorder.currentTripId.value!!

        recorder.sweepKilled()

        val metrics = TripCsv.metricsFrom(parseTripQuads(killedText))
        val k = dao.inner.getById(killed)!!
        assertEquals(metrics.startMs, k.startTime)
        assertEquals(metrics.endMs, k.endTime)
        assertEquals(metrics.distanceKm, k.distanceKm)
        assertEquals(3, k.sampleCount)
        assertEquals("{\"model\":\"V14\"}", k.wheelMetaJson)
        assertNull(dao.inner.getById(empty))
        assertFalse("trip_empty.csv" in folder.files)
        assertEquals(9f, dao.inner.getById(done)!!.distanceKm)
        assertNull(dao.inner.getById(live)!!.endTime, "the live recording was touched")
        assertTrue(recorder.recording.value)
        recorder.stopRecording()
    }

    @Test fun theIphoneRelaunchCarriesOnTheSameRowAndFile() = rig(TripRecorderRules.IPHONE) {
        val whole = csvText(100f, 100.5f, 101f)
        // The app was ended in the middle of writing a row.
        val half = csvText(101.5f).split('\n')[1].take(30)
        folder.files["trip_cut.csv"] = StringBuilder(whole + half)
        val id = dao.inner.insert(TripRecord(fileName = "trip_cut.csv", startTime = now - 60_000, tripUuid = "u-1"))
        now += 5_000

        recorder.sweepKilled(resumeWithinMs = KilledTripResume.MAX_GAP_MS)

        assertTrue(recorder.recording.value)
        assertEquals(id, recorder.currentTripId.value)
        val priorKm = TripCsv.metricsFrom(parseTripQuads(whole)).distanceKm
        assertEquals(1f, priorKm)
        assertEquals(priorKm, recorder.liveGpsDistanceKm.value)
        until("the carried-on row") { folder.lines("trip_cut.csv").size == 5 && sleeper.isWaiting(interval) }
        val lines = folder.lines("trip_cut.csv")
        assertEquals(1, lines.count { it.startsWith("Date,") })
        assertEquals(whole.split('\n').dropLast(1), lines.take(4))
        assertTrue(lines[4].count { it == ',' } == 17, "the half line was not cut: ${lines[4]}")
        assertEquals(1, dao.inner.all.size, "a second trip was started")

        val trip = stop()
        assertEquals(id, trip.id)
        assertEquals("u-1", trip.tripUuid)
        assertEquals(4, trip.sampleCount)
        assertEquals(priorKm, trip.distanceKm)
        assertEquals(now, trip.endTime)
    }

    @Test fun theRelaunchLeavesAnOldRideToTheSweep() = rig(TripRecorderRules.IPHONE) {
        val text = csvText(100f, 100.5f)
        folder.files["trip_old.csv"] = StringBuilder(text)
        val id = dao.inner.insert(TripRecord(fileName = "trip_old.csv", startTime = now - 3_600_000))
        now += KilledTripResume.MAX_GAP_MS + 60_000
        recorder.sweepKilled(resumeWithinMs = KilledTripResume.MAX_GAP_MS)
        assertFalse(recorder.recording.value)
        assertNotNull(dao.inner.getById(id)!!.endTime)
    }

    // --- archive ---------------------------------------------------------------

    @Test fun onlyArchivedTripsAreDeleted() = runBlocking {
        val trips = listOf("a.csv", "b.csv", "c.csv").map { TripRecord(fileName = it) }
        val deleted = mutableListOf<String>()
        val n = archiveThenDeleteTrips(trips, "test", archive = { setOf("a.csv", "c.csv") }, delete = { deleted += it.fileName })
        assertEquals(2, n)
        assertEquals(listOf("a.csv", "c.csv"), deleted)
        val none = archiveThenDeleteTrips(trips, "test", archive = { error("offline") }, delete = { deleted += it.fileName })
        assertEquals(0, none)
    }
}
