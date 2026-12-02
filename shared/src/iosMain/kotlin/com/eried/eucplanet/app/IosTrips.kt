package com.eried.eucplanet.app

import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.db.TripDao
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.ExternalGpsSample
import com.eried.eucplanet.data.model.TripRecord
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.data.repository.PhoneLocation
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.repository.TripRecorder
import com.eried.eucplanet.data.repository.TripRecorderHost
import com.eried.eucplanet.data.repository.TripRecorderRules
import com.eried.eucplanet.data.repository.archiveThenDeleteTrips
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.resources.Res
import com.eried.eucplanet.resources.voice_recording_finished
import com.eried.eucplanet.resources.voice_recording_started
import com.eried.eucplanet.service.RideRecorder
import com.eried.eucplanet.data.repository.WheelChoice
import com.eried.eucplanet.data.repository.recoverKilledRecordings
import com.eried.eucplanet.data.repository.KilledTripResume
import com.eried.eucplanet.data.repository.TripTools
import com.eried.eucplanet.data.repository.TripWheelLog
import com.eried.eucplanet.ui.dashboard.DashboardTrips
import com.eried.eucplanet.ui.recording.RecordingTrips
import com.eried.eucplanet.ui.settings.SettingsTrips
import com.eried.eucplanet.util.CsvWriter
import com.eried.eucplanet.util.TextSink
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.Foundation.NSError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile
import kotlinx.cinterop.readBytes
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.closeFile
import platform.Foundation.dataWithBytes
import platform.Foundation.fileHandleForWritingAtPath
import platform.Foundation.writeData
import platform.Foundation.seekToEndOfFile
import platform.Foundation.seekToFileOffset
import platform.Foundation.readDataOfLength
import platform.Foundation.fileHandleForReadingAtPath
import platform.Foundation.truncateFileAtOffset

/**
 * Trip recording on iOS: the shared [TripRecorder], which Android's
 * TripRepository runs too, so the same CSV (the shared [CsvWriter]) and the
 * same trip row land in the shared database, written at the rider's recording
 * interval, with the phone's GPS from [IosLocation].
 *
 * The wheel's identity streams into the Extra column and the trip row through
 * the shared [TripWheelLog], as on Android, and an external GPS box feeds it
 * when one is linked. With a backup folder a stopped trip waits the discard
 * grace before it syncs, as on Android; without one it is final at once. A
 * recording the app was killed in is finalized or dropped at the next start
 * ([recoverKilledRecordings], the same sweep), except on a Bluetooth relaunch
 * moments after iOS ended the app mid-ride, where it carries on in the same
 * file and row ([KilledTripResume]). A finished trip goes to Dropbox through
 * [IosDropboxSync]. The trip list reads it as [RecordingTrips]; the trip
 * tools (rename, wheel, split, combine, section) are the shared [TripTools],
 * so they write the files and rows Android's do. See docs/IOS_PARITY.md.
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosTrips : DashboardTrips, SettingsTrips, RecordingTrips, RideRecorder {
    private const val TAG = "Trips"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dao get() = IosAppGraph.database.tripDao()
    val tripsDir: String get() = "${IosAppGraph.documents}/trips"

    /**
     * The recorder, shared with Android's TripRepository: start, row loop,
     * stop, the discard grace before the uploads, the killed-recording sweep
     * and the Bluetooth relaunch that carries a trip on.
     */
    private val recorder = TripRecorder(RecorderHost, scope, TripRecorderRules.IPHONE)

    override val recording: StateFlow<Boolean> get() = recorder.recording
    override val currentTripId: StateFlow<Long?> get() = recorder.currentTripId

    override val tripCount: Flow<Int> get() = dao.observeCount()
    override val newestTripId: Flow<Long?> get() = dao.observeAll().map { list -> list.maxByOrNull { it.startTime }?.id }
    override val currentFix: StateFlow<PhoneLocation?> get() = IosLocation.fix
    override val lastKnownFix: StateFlow<PhoneLocation?> get() = IosLocation.lastKnown
    override val currentLocation: StateFlow<PhoneLocation?> get() = IosLocation.fix
    override val allTrips: Flow<List<TripRecord>> get() = dao.observeAll()
    // The discard grace before a stopped trip goes to the backup folder, as
    // TripRepository's: without a folder a stopped trip is final at once.
    override val pendingTripId: StateFlow<Long?> get() = recorder.pendingTripId
    override val liveGpsDistanceKm: StateFlow<Float> get() = recorder.liveGpsDistanceKm

    /** What the shared recorder asks of the iPhone. */
    private object RecorderHost : TripRecorderHost {
        override val tripDao: TripDao get() = dao
        override val settings: SettingsRepository get() = IosAppGraph.settings

        override fun newTripSink(fileName: String): TextSink {
            NSFileManager.defaultManager.createDirectoryAtPath(tripsDir, true, null, null)
            return FileSink("$tripsDir/$fileName")
        }

        override fun resumeTripSink(fileName: String, keepBytes: Long): TextSink =
            FileSink("$tripsDir/$fileName", keepBytes = keepBytes.toULong())

        override fun deleteTripFile(fileName: String) {
            NSFileManager.defaultManager.removeItemAtPath("$tripsDir/$fileName", null)
        }

        override fun readTripText(fileName: String): String? =
            NSString.stringWithContentsOfFile("$tripsDir/$fileName", NSUTF8StringEncoding, null)

        // The GPS goes to HIGH and keeps running in the background (IosGpsPower).
        override fun startLocation() = IosLocation.start()
        override fun currentFix(): PhoneLocation? = IosLocation.fix.value
        override fun distanceMeters(from: PhoneLocation, to: PhoneLocation): Double = meters(from, to)
        override fun externalGpsSample(): ExternalGpsSample? = IosAppGraph.externalGps.currentSample.value

        override fun wheelData(): WheelData = IosAppGraph.wheel.wheelData.value
        override fun wheelConnected(): Boolean = IosAppGraph.wheel.connectionState.value == ConnectionState.CONNECTED

        /**
         * The address is a CoreBluetooth id on the iPhone, not the wheel's
         * MAC, so it is left out ([TripWheelLog.macOrNull]).
         */
        override suspend fun captureWheel(log: TripWheelLog) =
            log.capture(IosAppGraph.wheel, TripWheelLog.macOrNull(IosAppGraph.settings.currentOrLoad().lastDeviceAddress))

        override fun lockdownEngaged(): Boolean = IosLockdown.controller.isEngaged()

        override fun noteWriteFailed(e: Throwable) { IosAppHealth.noteWriteFailed(e) }
        override fun noteStorageFull() = IosAppHealth.noteStorageFull()
        override fun refreshStorageWarning() = IosAppHealth.refreshStorageWarning()
        // A failed trip write here is taken as a full phone, whatever it was.
        override fun isStorageFull(e: Throwable): Boolean = true

        override fun announceRecordingStarted() =
            IosAppGraph.voice.announceEvent(IosPhoneDevice.text(Res.string.voice_recording_started))
        override fun announceRecordingFinished() =
            IosAppGraph.voice.announceEvent(IosPhoneDevice.text(Res.string.voice_recording_finished))

        override fun eucStatsUploadsOn(settings: AppSettings): Boolean = IosEucStats.uploadsOn(settings)
        override fun enqueueFolderUpload(settings: AppSettings) = IosFolderSync.sync.enqueueUpload(settings)
        override fun enqueueEucStatsUpload() = IosEucStats.sweep()
        override fun enqueueDropboxSync() = IosDropboxSync.enqueue()
    }

    /**
     * The start-up sweep Android's TripRepository runs: a recording the app
     * was killed in is finalized from its CSV, or dropped with its file when
     * nothing usable was written, so no 0 s trip is left in the list. On a
     * Bluetooth relaunch the ride iOS cut short carries on, when it was just now.
     */
    suspend fun recoverKilled(resumeWithinMs: Long? = null) {
        runCatching { recorder.sweepKilled(resumeWithinMs) }
            .onFailure { Log.w(TAG, "killed-recording sweep failed", it) }
    }

    override suspend fun allTripFileNames(): List<String> = dao.observeAll().first().map { it.fileName }

    override suspend fun clearAll() {
        if (recorder.recording.value) return
        val fm = NSFileManager.defaultManager
        dao.observeAll().first().forEach { fm.removeItemAtPath("$tripsDir/${it.fileName}", null) }
        dao.observeAll().first().forEach { dao.delete(it) }
        IosFolderSync.sync.recountFolderConflictsIfWarned()
    }

    override suspend fun startRecording() = recorder.startRecording()

    override suspend fun stopRecording() = recorder.stopRecording()

    // --- RecordingTrips ---

    override fun startLocationUpdates() = IosLocation.start()
    override suspend fun getTripById(id: Long): TripRecord? = dao.getById(id)
    override suspend fun insertTrip(trip: TripRecord): Long = dao.insert(trip)
    override suspend fun updateTrip(trip: TripRecord) = dao.update(trip)

    override suspend fun deleteTrip(trip: TripRecord) {
        if (recorder.currentTripId.value == trip.id) return
        // A trip deleted in its discard grace never reaches the folder.
        recorder.forgetPending(trip.id)
        NSFileManager.defaultManager.removeItemAtPath("$tripsDir/${trip.fileName}", null)
        dao.delete(trip)
        // The trip may have been one of the copies that differed.
        IosFolderSync.sync.recountFolderConflictsIfWarned()
    }

    /**
     * As TripRepository.archiveTrips: the Dropbox copies move into
     * /trips/archive first, and only the trips that made it are removed here,
     * so the next sync does not hand them straight back.
     */
    override suspend fun archiveTrips(trips: List<TripRecord>): Int = archiveThenDeleteTrips(
        trips, TAG,
        archive = { IosDropboxSync.trips.archiveTripFiles(it) },
        delete = { deleteTrip(it) },
    )

    override suspend fun archiveAllTrips(): Int = archiveTrips(dao.observeAll().first())

    // --- the trip tools, shared with Android's TripRepository ---

    private val tools by lazy {
        TripTools(
            dao,
            IosTripToolFiles { tripsDir },
            profileNames = { IosAppGraph.database.wheelProfileDao().allNames() },
            resync = { resyncEdited(it) },
        )
    }

    /** Reads the wheel out of trip files never asked, as Android does at start. */
    suspend fun backfillWheelMeta() {
        runCatching { tools.backfillWheelMetaFromFiles() }
            .onFailure { Log.w(TAG, "wheel backfill failed", it) }
    }

    override suspend fun knownWheels(): List<WheelChoice> = tools.knownWheels()
    override suspend fun changeTripWheel(trip: TripRecord, wheel: WheelChoice) {
        tools.changeTripWheel(trip, wheel)
    }
    override suspend fun renameTrip(trip: TripRecord, name: String) {
        tools.renameTrip(trip, name)
    }
    override suspend fun resyncTrip(tripId: Long) = resyncEdited(tripId)
    override suspend fun splitTrip(source: TripRecord, boundariesMs: List<Long>): List<TripRecord> =
        tools.splitTrip(source, boundariesMs)
    override suspend fun combineTrips(sources: List<TripRecord>): TripRecord? = tools.combineTrips(sources)
    override suspend fun saveTripSection(source: TripRecord, startMs: Long, endMs: Long): TripRecord? =
        tools.saveTripSection(source, startMs, endMs)

    /**
     * As TripRepository.resyncEditedTrip and SyncManager.pushEditedTripNow:
     * the row shows backing up at once, then the trip goes to the backup
     * folder and up to Dropbox straight away rather than at the next pass.
     */
    private suspend fun resyncEdited(tripId: Long) {
        val settings = IosAppGraph.settings.get()
        val hasFolder = settings.syncFolderUri != null
        val hasDropbox = settings.dropboxAccessToken.isNotBlank()
        if (!hasFolder && !hasDropbox) return
        if (hasFolder) runCatching { dao.markPendingFolderUpload(tripId) }
        if (hasDropbox) runCatching { dao.setDropboxStatus(tripId, 1) }
        val trip = dao.getById(tripId) ?: return
        scope.launch {
            if (!fileExists(trip.fileName)) return@launch
            val carryOn = runCatching { IosFolderSync.sync.pushEditedTrip(settings, trip) }
                .onFailure { Log.w(TAG, "folder push of edited ${trip.fileName} failed", it) }
                .getOrDefault(true)
            if (!carryOn || !hasDropbox) return@launch
            runCatching { IosDropboxSync.trips.pushEditedTrip(trip.fileName) }
                .onFailure { Log.w(TAG, "push of edited ${trip.fileName} failed", it) }
        }
    }

    private fun fileExists(name: String) = NSFileManager.defaultManager.fileExistsAtPath("$tripsDir/$name")

    override fun <R> readTripLines(trip: TripRecord, block: (Sequence<String>) -> R): R? {
        val text = NSString.stringWithContentsOfFile("$tripsDir/${trip.fileName}", NSUTF8StringEncoding, null)
            ?: return null
        return block(text.lineSequence())
    }

    override fun readTripBytes(trip: TripRecord): ByteArray? {
        val data = NSData.dataWithContentsOfFile("$tripsDir/${trip.fileName}") ?: return null
        val n = data.length.toInt()
        return if (n == 0) ByteArray(0) else data.bytes!!.readBytes(n)
    }

    override fun openTripFile(trip: TripRecord): com.eried.eucplanet.ui.recording.TripFileRead? {
        val handle = NSFileHandle.fileHandleForReadingAtPath("$tripsDir/${trip.fileName}")
            ?: return null
        return object : com.eried.eucplanet.ui.recording.TripFileRead {
            override val length: Long = handle.seekToEndOfFile().toLong()
            override fun read(at: Long, count: Int): ByteArray {
                if (count <= 0) return ByteArray(0)
                handle.seekToFileOffset(at.toULong())
                val data = handle.readDataOfLength(count.toULong())
                val n = data.length.toInt()
                return if (n == 0) ByteArray(0) else data.bytes!!.readBytes(n)
            }
            override fun close() = handle.closeFile()
        }
    }

    override fun writeImportedTrip(baseName: String, bytes: ByteArray): String {
        val fm = NSFileManager.defaultManager
        fm.createDirectoryAtPath(tripsDir, true, null, null)
        var name = "$baseName.csv"
        var counter = 1
        while (fm.fileExistsAtPath("$tripsDir/$name")) {
            name = "${baseName}_$counter.csv"
            counter++
        }
        val data = if (bytes.isEmpty()) NSData() else bytes.usePinned { NSData.dataWithBytes(it.addressOf(0), bytes.size.toULong()) }
        data.writeToFile("$tripsDir/$name", true)
        return name
    }

    override fun deleteTripFile(fileName: String) {
        NSFileManager.defaultManager.removeItemAtPath("$tripsDir/$fileName", null)
    }

    /**
     * Lockdown stops a recording. Auto-record's start and idle stop are the
     * shared RideSession's, as on Android.
     */
    fun followWheel() {
        // Lockdown can engage long after it was armed, the moment legal mode
        // comes on, so a ride may already be in progress. Finalise and save it
        // rather than leaving a partial trip open behind a locked screen.
        recorder.followLockdown(IosLockdown.controller.engaged)
    }

    private fun meters(a: PhoneLocation, b: PhoneLocation): Double {
        val r = 6_371_000.0
        val dLat = (b.latitude - a.latitude) * kotlin.math.PI / 180
        val dLon = (b.longitude - a.longitude) * kotlin.math.PI / 180
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(a.latitude * kotlin.math.PI / 180) * cos(b.latitude * kotlin.math.PI / 180) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * asin(sqrt(h))
    }

    /** Lines appended to a file, flushed when the writer asks. */
    @OptIn(ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
    private class FileSink(private val path: String, private val keepBytes: ULong? = null) : TextSink {
        private var handle: NSFileHandle? = null
        private val pending = StringBuilder()

        override fun open() {
            check(NSFileManager.defaultManager.createFileAtPath(path, null, null)) { "cannot create $path" }
            handle = NSFileHandle.fileHandleForWritingAtPath(path) ?: error("cannot open $path")
        }

        /** The existing file, cut to its whole lines ([keepBytes]), written on from its end. */
        override fun openAppend() {
            val h = NSFileHandle.fileHandleForWritingAtPath(path) ?: error("cannot open $path")
            keepBytes?.let { h.truncateFileAtOffset(it) }
            h.seekToEndOfFile()
            handle = h
        }

        override fun writeLine(line: String) {
            pending.append(line).append('\n')
        }

        override fun flush() {
            val h = handle ?: return
            if (pending.isEmpty()) return
            val bytes = pending.toString().encodeToByteArray()
            pending.clear()
            val data = bytes.usePinned { NSData.dataWithBytes(it.addressOf(0), bytes.size.toULong()) }
            // The NSError form: the plain writeData raises an Objective-C
            // exception on a full disk, which Kotlin cannot catch and which
            // closed the app. This one fails as a Kotlin exception, which
            // CsvWriter turns into a refused row.
            memScoped {
                val err = alloc<ObjCObjectVar<NSError?>>()
                if (!h.writeData(data, err.ptr)) {
                    throw IllegalStateException("trip write failed: ${err.value?.localizedDescription}")
                }
            }
        }

        override fun close() {
            flush()
            handle?.closeFile()
            handle = null
        }
    }
}
