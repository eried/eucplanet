package com.eried.eucplanet.data.repository

import com.eried.eucplanet.data.db.TripDao
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.ExternalGpsSample
import com.eried.eucplanet.data.model.TripRecord
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.platform.format
import com.eried.eucplanet.platform.formatLocalDateUs
import com.eried.eucplanet.util.CsvWriter
import com.eried.eucplanet.util.TextSink
import com.eried.eucplanet.util.TripCsv
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * What the trip recorder asks of the phone it runs on: Android's
 * TripRepository, the iPhone's IosTrips. Everything here is read when it is
 * used, never at construction, so the iPhone's lazy database and settings are
 * not opened early.
 */
interface TripRecorderHost {
    val tripDao: TripDao
    val settings: SettingsRepository

    /** A sink that creates [fileName] in the trips folder, making the folder first. */
    fun newTripSink(fileName: String): TextSink

    /**
     * A sink that carries on [fileName], cut to its first [keepBytes] bytes
     * (its whole lines). Only the iPhone has it, for [TripRecorder.sweepKilled]'s relaunch.
     */
    fun resumeTripSink(fileName: String, keepBytes: Long): TextSink =
        throw UnsupportedOperationException("this phone does not carry on a trip")

    fun deleteTripFile(fileName: String)

    /** The trip file's text, or null when it is missing or unreadable. */
    fun readTripText(fileName: String): String?

    /** Makes sure the phone's GPS runs, for a recording with no wheel too. */
    fun startLocation()

    /** The phone's latest fix, any age; the recorder applies its own age and accuracy gates. */
    fun currentFix(): PhoneLocation?

    /**
     * Metres between two fixes. Android: Location.distanceTo (the WGS84
     * ellipsoid); the iPhone: the haversine on a 6371 km sphere. Kept per
     * phone so each records the distances it always has.
     */
    fun distanceMeters(from: PhoneLocation, to: PhoneLocation): Double

    fun externalGpsSample(): ExternalGpsSample?

    fun wheelData(): WheelData
    fun wheelConnected(): Boolean

    /** Folds what the wheel reports right now into [log] ([TripWheelLog.capture]). */
    suspend fun captureWheel(log: TripWheelLog)

    /** Legal Mode Lockdown is engaged: nothing records. */
    fun lockdownEngaged(): Boolean

    fun noteWriteFailed(e: Throwable)
    fun noteStorageFull()
    fun refreshStorageWarning()

    /**
     * Whether a failed trip write means the phone is out of room. Android:
     * only SQLiteFullException; any other failure goes on to the caller as
     * it always did. The iPhone: every failure.
     */
    fun isStorageFull(e: Throwable): Boolean

    fun announceRecordingStarted()
    fun announceRecordingFinished()

    fun eucStatsUploadsOn(settings: AppSettings): Boolean
    fun enqueueFolderUpload(settings: AppSettings)
    fun enqueueEucStatsUpload()
    fun enqueueDropboxSync()

    /** The new trip's uuid, its claim that this phone recorded it. */
    fun newTripUuid(): String = Uuid.random().toString()
}

/** Where the two phones' recorders really differ. */
class TripRecorderRules(
    /** The log tag each phone always wrote under. */
    val logTag: String,
    /**
     * A stopped trip with no backup folder and no leaderboard upload still
     * goes to Dropbox at once when it is linked. The iPhone: it has no
     * periodic Dropbox pass to pick it up. Android: its periodic Dropbox
     * worker does, so the stop leaves it.
     */
    val dropboxWithoutOtherUploads: Boolean,
) {
    companion object {
        val ANDROID = TripRecorderRules(logTag = "TripRepo", dropboxWithoutOtherUploads = false)
        val IPHONE = TripRecorderRules(logTag = "Trips", dropboxWithoutOtherUploads = true)
    }
}

/**
 * The trip recorder both phones run, so a ride makes the same CSV and the same
 * trip row on either: the start with its lockdown gate and failure back-off,
 * the row loop at the rider's interval with the wheel's identity, the
 * per-segment wheel distance and the gated GPS distance, the stop, the
 * discard grace before the uploads, and the start-up sweep for a recording
 * the app was killed in (with the iPhone's Bluetooth relaunch carrying it on).
 */
class TripRecorder(
    private val host: TripRecorderHost,
    private val scope: CoroutineScope,
    private val rules: TripRecorderRules,
    private val clock: () -> Long = { System.currentTimeMillis() },
    /** The row loop's and the grace timer's wait. */
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    companion object {
        /**
         * After a stop with a backup folder, the trip waits this long (unless
         * the rider set tripFinalizeGraceMs) so a stray short trip can be
         * discarded before it is uploaded. Without a folder there is nothing
         * to undo, so there is no grace.
         */
        const val FINALIZE_GRACE_MS = 15_000L

        /** How long auto-record waits after a failed start before trying again. */
        const val START_BACKOFF_MS = 10_000L

        /** What a row carries before any wheel has connected in the trip. */
        private val NO_WHEEL_DATA = WheelData()

        /** Fixes worse than this are left off the recorded track. */
        const val MAX_PLOT_ACCURACY_M = 50f

        /** Fixes worse than this add no GPS distance. */
        const val MAX_DISTANCE_ACCURACY_M = 25f

        /** A GPS step shorter than this is jitter, longer than [MAX_GPS_STEP_M] a jump. */
        const val MIN_GPS_STEP_M = 0.5
        const val MAX_GPS_STEP_M = 200.0

        /** A wheel trip-meter step this big or bigger between two rows is not riding. */
        const val MAX_WHEEL_STEP_KM = 1f
    }

    private val tag = rules.logTag
    private val dao: TripDao get() = host.tripDao

    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording.asStateFlow()

    // The row being recorded, so the trip screen can tell it is live.
    private val _currentTripId = MutableStateFlow<Long?>(null)
    val currentTripId: StateFlow<Long?> = _currentTripId.asStateFlow()

    // The trip that just stopped and waits out its discard grace before the
    // uploads. Cleared when it is finalized or discarded.
    private val _pendingTripId = MutableStateFlow<Long?>(null)
    val pendingTripId: StateFlow<Long?> = _pendingTripId.asStateFlow()

    // The GPS distance so far, the same number the saved trip falls back to,
    // so the trip row does not show the wheel's own meter, which freezes on a
    // Bluetooth drop and snaps to 0 when the wheel restarts.
    private val _liveGpsDistanceKm = MutableStateFlow(0f)
    val liveGpsDistanceKm: StateFlow<Float> = _liveGpsDistanceKm.asStateFlow()

    private var csvWriter: CsvWriter? = null
    private var currentTrip: TripRecord? = null
    private var recordJob: Job? = null

    private var pendingTrip: TripRecord? = null
    private var pendingFinalizeJob: Job? = null

    /** The trip in its discard grace, if any. */
    val pending: TripRecord? get() = pendingTrip

    // When a start last failed (an unwritable trips folder, a full phone).
    @Volatile private var lastStartFailureMs = 0L

    // Whether any fix during this recording came from a mock provider (Android only).
    @Volatile private var tripHadMockFix = false

    // The wheel's identity for this recording and the Extra pairs it streams.
    private val wheelLog = TripWheelLog()

    // GPS distance for this recording. Preferred over nothing when the wheel
    // never moved its meter, because Bluetooth can drop mid-ride.
    private var gpsDistanceKm = 0.0
    // The part of it covered while no wheel was connected. The wheel's count
    // knows nothing of those stretches, so they are added to it at stop.
    private var gpsKmWithoutWheel = 0.0

    // Per-segment wheel distance: the wheel's trip meter only means something
    // within one connection, so its steps add up per segment, with the
    // baseline reset across a disconnect. A mid-ride wheel switch then cannot
    // fold two meters into one (a P6 to V14 swap once made a 914.5 km trip).
    private var tripWheelKmAccum = 0f

    // What a trip carried on after a relaunch had covered before (iPhone).
    private var priorKm = 0f

    /** A phone fix arrived; a mock one marks the recording as such. */
    fun noteFix(mock: Boolean) {
        if (_recording.value) tripHadMockFix = tripHadMockFix || mock
    }

    /**
     * Lockdown can engage long after it was armed, the moment legal mode
     * comes on, so a ride may already be in progress. Finalise and save it
     * rather than leaving a partial trip open behind a locked screen.
     */
    fun followLockdown(engaged: Flow<Boolean>) {
        scope.launch {
            engaged.collect { on -> if (on && _recording.value) stopRecording() }
        }
    }

    suspend fun startRecording() {
        // Legal Mode Lockdown stops the recorders. Auto-record reaches this
        // same function, so gating here covers the policy too.
        if (host.lockdownEngaged()) return

        // Back off after a failed start. Auto-record calls this on every
        // moving packet (about 10 a second) and would spin on a doomed open.
        if (clock() - lastStartFailureMs < START_BACKOFF_MS) return

        // Claim the slot atomically, so a racing second caller (connect and
        // first motion, a duplicate intent) bails before opening anything.
        if (!_recording.compareAndSet(expect = false, update = true)) return

        // GPS for the trip, also when recording without a wheel.
        host.startLocation()

        val fileName = "trip_${formatLocalDateUs("yyyyMMdd_HHmmss", clock())}.csv"

        // Opening the CSV can fail (read-only folder, full phone). This runs
        // from auto-record the moment a wheel moves, so fail soft: release the
        // slot, leave no empty file, and skip recording.
        val writer = try {
            CsvWriter(host.newTripSink(fileName)).also { it.open() }
        } catch (e: Exception) {
            Log.e(tag, "Could not open trip file $fileName; recording aborted", e)
            host.noteWriteFailed(e)
            lastStartFailureMs = clock()
            runCatching { host.deleteTripFile(fileName) }
            _recording.value = false
            return
        }
        csvWriter = writer

        gpsDistanceKm = 0.0
        gpsKmWithoutWheel = 0.0
        _liveGpsDistanceKm.value = 0f
        tripHadMockFix = false
        priorKm = 0f
        wheelLog.reset()               // never inherit the previous ride's wheel
        tripWheelKmAccum = 0f
        host.captureWheel(wheelLog)
        if (host.wheelConnected()) wheelLog.queueIdentity()

        val trip = TripRecord(fileName = fileName, tripUuid = host.newTripUuid())
        // Saving the row can fail (full phone, locked database). Unwind it
        // all, or the slot stays claimed for the session and the CSV is left
        // with no row.
        val id = try {
            dao.insert(trip)
        } catch (e: Exception) {
            Log.e(tag, "Could not persist trip row; recording aborted", e)
            host.noteWriteFailed(e)
            lastStartFailureMs = clock()
            runCatching { writer.close() }
            runCatching { host.deleteTripFile(fileName) }
            csvWriter = null
            _recording.value = false
            return
        }
        currentTrip = trip.copy(id = id)
        _currentTripId.value = id
        refreshSyncHold()
        // Clears a storage warning only if the phone has room again. A start
        // that got this far is not proof: a full phone can still take the
        // first few bytes.
        host.refreshStorageWarning()

        Log.i(tag, "Recording started: $fileName")
        scope.launch {
            if (host.settings.get().announceRecording) host.announceRecordingStarted()
        }
        startLoop()
    }

    /**
     * Carries on [t], the trip iOS ended the app in, after a Bluetooth
     * relaunch: the same row and file, appended to, with the distance it had
     * covered kept. A partly written last line is cut off first. False when
     * a recording already runs (it wins, and the sweep finalizes [t]) or the
     * file cannot be opened.
     */
    private suspend fun resume(t: TripRecord, text: String): Boolean {
        if (host.lockdownEngaged()) return false
        if (!_recording.compareAndSet(expect = false, update = true)) return false
        val whole = text.lastIndexOf('\n').let { if (it < 0) "" else text.substring(0, it + 1) }
        val writer = try {
            CsvWriter(host.resumeTripSink(t.fileName, whole.encodeToByteArray().size.toLong()))
                .also { it.resume(tripCsvRowCount(whole)) }
        } catch (e: Exception) {
            Log.e(tag, "Could not reopen ${t.fileName}; left for the sweep", e)
            _recording.value = false
            return false
        }
        host.startLocation()
        csvWriter = writer
        currentTrip = t
        _currentTripId.value = t.id
        refreshSyncHold()
        priorKm = TripCsv.metricsFrom(parseTripQuads(whole)).distanceKm
        gpsDistanceKm = 0.0
        gpsKmWithoutWheel = 0.0
        _liveGpsDistanceKm.value = priorKm
        tripHadMockFix = t.isMockLocation
        tripWheelKmAccum = 0f
        wheelLog.reset()
        host.captureWheel(wheelLog)
        Log.i(tag, "Recording resumed after relaunch: ${t.fileName}, ${writer.rows} rows, $priorKm km so far")
        startLoop()
        return true
    }

    /**
     * Writes the wheel's identity onto the row the first time it is known,
     * and again only if it grows: about one write a ride. A killed recording
     * is recovered from its CSV with the row's wheelMetaJson kept, so this is
     * what lets it still name its wheel. Best effort: a database hiccup here
     * must never disturb recording.
     */
    private suspend fun persistWheelIdentityIfChanged() {
        val id = currentTrip?.id ?: return
        val json = wheelLog.jsonIfChanged() ?: return
        runCatching { dao.updateWheelMeta(id, json) }
    }

    /**
     * The row loop. Its cadence is the rider's trip recording interval, read
     * once at start; a change takes effect at the next recording.
     */
    private fun startLoop() {
        recordJob = scope.launch {
            val s = host.settings.get()
            val recordIntervalMs = s.tripRecordIntervalMs.toLong()
            val fixMaxAgeMs = s.gpsFixMaxAgeSec * 1000L
            var rowsWritten = 0
            var rowsWithGps = 0
            var lastGpsPoint: PhoneLocation? = null
            var lastWheelTripKm: Float? = null
            var wasConnected = host.wheelConnected()
            // Out of storage, the CSV row or the trip row fails to write. The
            // trip then ends with what was saved, and the dashboard says why.
            // Only for this recording: a normal stop closes the writer too,
            // and a write racing that close must not read as a full disk.
            val loopTripId = _currentTripId.value
            fun stopForFullStorage(e: Throwable?) {
                if (!_recording.value || _currentTripId.value != loopTripId) return
                Log.e(tag, "Storage full, stopping the recording", e)
                host.noteStorageFull()
                // Its own coroutine: stopRecording cancels this loop.
                scope.launch { if (_currentTripId.value == loopTripId) stopRecording() }
            }
            // The last wheel's numbers outlive its connection, so a trip started
            // with no wheel connected would open on another session's frozen
            // battery and voltage. Until a wheel connects in this trip, rows
            // carry no wheel telemetry (GPS columns still do). A later drop
            // mid-ride keeps this wheel's last values.
            var wheelSeenThisTrip = wasConnected
            try {
                while (_recording.value) {
                    if (host.wheelConnected()) wheelSeenThisTrip = true
                    val data = if (wheelSeenThisTrip) host.wheelData() else NO_WHEEL_DATA
                    // Fresh and accurate fixes only, so a cold GPS logs "no
                    // GPS yet" instead of a stale position (a fake jump at the
                    // start of the track).
                    val location = host.currentFix()?.takeIf {
                        clock() - it.time < fixMaxAgeMs && it.accuracy <= MAX_PLOT_ACCURACY_M
                    }
                    // The merged GPS-speed column takes the external box's
                    // speed when the rider prioritises it and it is recent.
                    val extSpeed = externalSpeedForTrip(
                        host.externalGpsSample(),
                        host.settings.currentOrLoad().gpsPrioritizeExternal,
                        recordIntervalMs,
                        clock(),
                    )
                    val wheelConnected = host.wheelConnected()
                    // The wheel's identity while it talks to us (serial and
                    // model often arrive seconds in): on the row as soon as it
                    // is known, and in the Extra column, the whole block on
                    // every (re)connect and a marker on a drop, so a trip that
                    // switches wheels stays readable from the file alone.
                    if (wheelConnected) {
                        if (!wasConnected) wheelLog.onReconnect()
                        host.captureWheel(wheelLog)
                        persistWheelIdentityIfChanged()
                        wheelLog.queueIdentity()
                        // Only forward, plausible steps count; the baseline
                        // resets across disconnects.
                        val wtd = data.tripDistance
                        val lastKm = lastWheelTripKm
                        if (lastKm != null && wtd >= lastKm && wtd - lastKm < MAX_WHEEL_STEP_KM) {
                            tripWheelKmAccum += wtd - lastKm
                        }
                        lastWheelTripKm = wtd
                    } else if (wasConnected) {
                        wheelLog.onDisconnect()
                        lastWheelTripKm = null
                    }
                    wasConnected = wheelConnected
                    if (csvWriter?.writeRow(data, location, extSpeed, wheelConnected, wheelLog.nextExtra()) == false) {
                        stopForFullStorage(null)
                        break
                    }
                    rowsWritten++
                    if (location != null) {
                        rowsWithGps++
                        val prev = lastGpsPoint
                        // Distance only from a credible fix and a real step.
                        // The first fix after acquiring adds nothing, so
                        // cold-start jitter does not inflate the total.
                        if (prev != null && location.accuracy <= MAX_DISTANCE_ACCURACY_M) {
                            val deltaMeters = host.distanceMeters(prev, location)
                            if (deltaMeters in MIN_GPS_STEP_M..MAX_GPS_STEP_M) {
                                gpsDistanceKm += deltaMeters / 1000.0
                                if (!wheelConnected) gpsKmWithoutWheel += deltaMeters / 1000.0
                                _liveGpsDistanceKm.value = priorKm + gpsDistanceKm.toFloat()
                            }
                        }
                        lastGpsPoint = location
                    }
                    if (rowsWritten % 30 == 0) {
                        Log.i(tag, "Recording: $rowsWritten rows ($rowsWithGps with GPS, ${"%.2f".format(gpsDistanceKm)} km)")
                    }
                    sleep(recordIntervalMs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!host.isStorageFull(e)) throw e
                stopForFullStorage(e)
            }
            Log.i(tag, "Recorder loop ending: $rowsWritten rows, $rowsWithGps with GPS")
        }
    }

    suspend fun stopRecording() {
        // Release the slot atomically, so a second stop cannot clean up or
        // announce twice.
        if (!_recording.compareAndSet(expect = true, update = false)) return
        recordJob?.cancel()
        recordJob = null

        // The row count before the writer is closed and dropped.
        val capturedRowCount = csvWriter?.rows ?: 0
        csvWriter?.close()
        csvWriter = null

        // A previous stop still in its grace window is finalized now: only one
        // trip is ever pending, and overwriting it would never upload it.
        finalizePendingTripIfAny()

        val trip = currentTrip
        currentTrip = null
        _currentTripId.value = null
        // Still held: it stays out of every sync until its grace starts below.
        if (trip == null) {
            Log.i(tag, "Recording stopped (no current trip to finalize)")
            return
        }

        // The wheel's per-segment distance, else the GPS's. Zero from the
        // wheel is an answer: a wheel that never moved rode zero km. The
        // wheel's own trip meter is never used, it counts from whenever the
        // rider last cleared it (8 stationary seconds once saved 6 km). A
        // trip carried on after a relaunch adds what it had covered before.
        // With a wheel count, the stretches it missed (Bluetooth dropped, wheel
        // off) come from GPS: 2 km connected and 10 km after a drop used to
        // save as 2 km.
        val distance = priorKm + if (tripWheelKmAccum > 0f) tripWheelKmAccum + gpsKmWithoutWheel.toFloat()
            else gpsDistanceKm.toFloat()
        priorKm = 0f
        val capturedMock = tripHadMockFix
        // A last look in case the wheel is still connected, then what the ride
        // gathered: a powered-off wheel reads back as blanks, which are ignored.
        host.captureWheel(wheelLog)
        val finishedTrip = trip.copy(
            endTime = clock(),
            distanceKm = distance,
            // Flipped to 1 (queued for the folder) only after the grace.
            uploadStatus = 0,
            isMockLocation = capturedMock,
            sampleCount = capturedRowCount,
            // A resumed trip whose wheel never came back keeps what it had.
            wheelMetaJson = wheelLog.identity.toJson() ?: trip.wheelMetaJson,
        )
        // The end time and distance go in now, so the trip list shows them.
        try {
            dao.update(finishedTrip)
        } catch (e: Exception) {
            if (!host.isStorageFull(e)) throw e
            // No room to save the end. The rows are in the CSV and the row
            // keeps its start, so the trip still shows.
            Log.e(tag, "Storage full, could not save the trip's end", e)
            host.noteStorageFull()
        }
        Log.i(tag, "Recording stopped: ${trip.fileName}, $capturedRowCount rows, $distance km")

        // The voice says so at once, even if the rider then discards the trip
        // in the grace window; only the uploads wait.
        val appSettings = host.settings.get()
        if (appSettings.announceRecording) {
            scope.launch { host.announceRecordingFinished() }
        }

        val willSync = appSettings.syncFolderUri != null
        val willEucstats = host.eucStatsUploadsOn(appSettings)

        // No folder and no leaderboard: nothing to defer, the trip is saved.
        if (!willSync && !willEucstats) {
            if (rules.dropboxWithoutOtherUploads && appSettings.dropboxAccessToken.isNotBlank()) {
                host.enqueueDropboxSync()
            }
            Log.i(tag, "Recording stopped (no sync, no cloud, finalized immediately)")
            refreshSyncHold()
            return
        }

        pendingTrip = finishedTrip
        _pendingTripId.value = finishedTrip.id
        refreshSyncHold()

        if (willSync) {
            // The folder upload gets the discard grace, so a short or
            // accidental trip can be undone before it lands in the folder;
            // the leaderboard and Dropbox wait for the same grace.
            val graceMs = runCatching { host.settings.get().tripFinalizeGraceMs.toLong() }
                .getOrDefault(FINALIZE_GRACE_MS)
            Log.i(tag, "Recording stopped, ${graceMs / 1000}s grace before sync")
            pendingFinalizeJob = scope.launch {
                try {
                    sleep(graceMs)
                    finalizePendingTrip()
                } catch (_: CancellationException) {
                    // Cancelled by deleting the pending trip: the rider discarded it.
                }
            }
        } else {
            // Leaderboard only: the grace exists for the folder's undo, so
            // without a folder it would only delay the upload. Skipping the
            // finalize here once left a trip with no upload at all.
            Log.i(tag, "Recording stopped (cloud-only, finalized immediately)")
            scope.launch { finalizePendingTrip() }
        }
    }

    /** The grace is over: queue the trip for every upload. */
    private suspend fun finalizePendingTrip() {
        // Out of storage, the status update fails. The trip keeps its
        // unfinalized status and the next finalize sweep picks it up.
        try {
            finalizePendingTripOrThrow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!host.isStorageFull(e)) throw e
            Log.e(tag, "Storage full, trip left to the next finalize", e)
            host.noteStorageFull()
            pendingTrip = null
            _pendingTripId.value = null
            pendingFinalizeJob = null
            refreshSyncHold()
        }
    }

    private suspend fun finalizePendingTripOrThrow() {
        val trip = pendingTrip ?: return
        val appSettings = host.settings.get()
        val willSync = appSettings.syncFolderUri != null
        val willEucstats = host.eucStatsUploadsOn(appSettings)
        // One targeted update: the row read before the grace is stale by now
        // (a Dropbox pass may have marked it), so only the two statuses go.
        if (willSync || willEucstats) dao.markFinalized(trip.id, willSync, willEucstats)
        pendingTrip = null
        _pendingTripId.value = null
        pendingFinalizeJob = null
        refreshSyncHold()
        Log.i(tag, "Trip finalized: ${trip.fileName} (sync=$willSync, eucstats=$willEucstats)")
        if (willSync) host.enqueueFolderUpload(appSettings)
        // The leaderboard pass walks every trip still due, so this is also the
        // retry for a trip that failed last ride.
        if (willEucstats) host.enqueueEucStatsUpload()
        // Dropbox mirrors the trip too when it is linked.
        if (appSettings.dropboxAccessToken.isNotBlank()) host.enqueueDropboxSync()
    }

    /**
     * Tells every sync pass which trips to leave alone, see [TripSyncHold].
     * [forgetPending] does not release its trip: the caller deletes it next,
     * and the hold is recomputed at the next start or stop.
     */
    private fun refreshSyncHold() {
        com.eried.eucplanet.data.sync.TripSyncHold.set(
            listOfNotNull(currentTrip?.fileName, pendingTrip?.fileName)
        )
    }

    /** Brings a trip still in its grace window across the line (a new stop pre-empts its undo). */
    private suspend fun finalizePendingTripIfAny() {
        if (pendingTrip == null) return
        pendingFinalizeJob?.cancel()
        pendingFinalizeJob = null
        finalizePendingTrip()
    }

    /**
     * The trip [tripId] is being deleted: if it is the one in its grace
     * window, its finalize is cancelled so it never reaches an upload.
     */
    fun forgetPending(tripId: Long) {
        if (pendingTrip?.id != tripId) return
        pendingFinalizeJob?.cancel()
        pendingFinalizeJob = null
        pendingTrip = null
        _pendingTripId.value = null
    }

    /**
     * The start-up sweep for recordings a previous session was killed in (an
     * open row and a CSV of flushed rows): each is finalized from its file,
     * or dropped with its file when nothing usable was written. With
     * [resumeWithinMs] (the iPhone's Bluetooth relaunch) the newest one, if
     * its last row is that recent, carries on instead ([KilledTripResume]).
     * Throws what the database throws; each phone wraps it.
     */
    suspend fun sweepKilled(resumeWithinMs: Long? = null) {
        val unfinished = dao.getUnfinished()
        val texts = HashMap<Long, String?>()
        fun csv(t: TripRecord): String? = texts.getOrPut(t.id) { host.readTripText(t.fileName) }
        if (resumeWithinMs != null) {
            val pick = KilledTripResume.pick(
                unfinished,
                lastRowMs = { t -> csv(t)?.let { TripCsv.metricsFrom(parseTripQuads(it)) }?.takeIf { it.valid }?.endMs },
                nowMs = clock(),
                maxGapMs = resumeWithinMs,
            )
            if (pick == null) Log.i(tag, "Relaunch: no recording to carry on")
            pick?.let { t -> csv(t)?.let { text -> resume(t, text) } }
        }
        recoverKilledRecordings(
            unfinished,
            // Never touch the live recording (a resumed one, or a guard).
            liveTripId = _currentTripId.value,
            readCsv = { t -> csv(t) },
            keep = { finalized, rows ->
                dao.update(finalized)
                Log.i(tag, "Finalized killed recording ${finalized.fileName} ($rows rows, ${finalized.distanceKm} km)")
            },
            drop = { t ->
                // Nothing usable was captured: drop the row and its empty file
                // so it does not linger as a 0 km trip.
                dao.delete(t)
                runCatching { host.deleteTripFile(t.fileName) }
                Log.i(tag, "Dropped empty killed recording ${t.fileName}")
            },
        )
    }
}

/**
 * Deletes [trips] from the phone after moving their backup copies into the
 * archive ([archive] answers the file names it moved). Only those leave, so
 * the next sync does not hand the others straight back.
 *
 * @return how many were archived and removed
 */
suspend fun archiveThenDeleteTrips(
    trips: List<TripRecord>,
    tag: String,
    archive: suspend (List<String>) -> Set<String>,
    delete: suspend (TripRecord) -> Unit,
): Int {
    if (trips.isEmpty()) return 0
    val archived = runCatching { archive(trips.map { it.fileName }) }.getOrDefault(emptySet())
    var done = 0
    for (t in trips) {
        if (t.fileName !in archived) {
            Log.w(tag, "Could not archive ${t.fileName}, leaving the trip alone")
            continue
        }
        delete(t)
        done++
    }
    return done
}
