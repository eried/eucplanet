package com.eried.eucplanet.ui.recording

import com.eried.eucplanet.data.model.TripRecord
import com.eried.eucplanet.data.repository.PhoneLocation
import com.eried.eucplanet.data.repository.WheelChoice
import kotlinx.coroutines.flow.MutableStateFlow

/** The trip store behind the trip list, in memory: rows and their files. */
class FakeRecordingTrips : RecordingTrips {
    val files = LinkedHashMap<String, ByteArray>()
    override val allTrips = MutableStateFlow<List<TripRecord>>(emptyList())
    val rows: List<TripRecord> get() = allTrips.value
    /** A file name the phone has no room for. */
    var failWritesOf: String? = null
    /** What [archiveTrips] was asked to take, call by call. */
    val archived = mutableListOf<List<TripRecord>>()
    private var nextId = 1L

    fun text(name: String): String = files.getValue(name).decodeToString()

    override val recording = MutableStateFlow(false)
    override val currentTripId = MutableStateFlow<Long?>(null)
    override val pendingTripId = MutableStateFlow<Long?>(null)
    override val currentLocation = MutableStateFlow<PhoneLocation?>(null)
    override val liveGpsDistanceKm = MutableStateFlow(0f)
    override fun startLocationUpdates() = Unit
    override suspend fun startRecording() = Unit
    override suspend fun stopRecording() = Unit

    override suspend fun getTripById(id: Long) = rows.firstOrNull { it.id == id }
    override suspend fun insertTrip(trip: TripRecord): Long {
        val id = nextId++
        allTrips.value += trip.copy(id = id)
        return id
    }
    override suspend fun updateTrip(trip: TripRecord) {
        allTrips.value = rows.map { if (it.id == trip.id) trip else it }
    }
    override suspend fun deleteTrip(trip: TripRecord) {
        allTrips.value = rows.filter { it.id != trip.id }
        files.remove(trip.fileName)
    }
    override suspend fun archiveTrips(trips: List<TripRecord>): Int {
        archived += trips
        trips.forEach { deleteTrip(it) }
        return trips.size
    }
    override suspend fun clearAll() {
        allTrips.value = emptyList()
        files.clear()
    }

    override suspend fun knownWheels() = emptyList<WheelChoice>()
    override suspend fun changeTripWheel(trip: TripRecord, wheel: WheelChoice) = Unit
    override suspend fun renameTrip(trip: TripRecord, name: String) = Unit
    override suspend fun resyncTrip(tripId: Long) = Unit
    override suspend fun splitTrip(source: TripRecord, boundariesMs: List<Long>) = emptyList<TripRecord>()
    override suspend fun combineTrips(sources: List<TripRecord>): TripRecord? = null
    override suspend fun saveTripSection(source: TripRecord, startMs: Long, endMs: Long): TripRecord? = null

    override fun <R> readTripLines(trip: TripRecord, block: (Sequence<String>) -> R): R? =
        files[trip.fileName]?.let { block(it.decodeToString().lineSequence()) }
    override fun readTripBytes(trip: TripRecord): ByteArray? = files[trip.fileName]
    override fun openTripFile(trip: TripRecord): TripFileRead? = null
    override fun writeImportedTrip(baseName: String, bytes: ByteArray): String {
        if (baseName == failWritesOf) error("no room for $baseName")
        var name = "$baseName.csv"
        var n = 1
        while (name in files) name = "${baseName}_${n++}.csv"
        files[name] = bytes
        return name
    }
    override fun deleteTripFile(fileName: String) { files.remove(fileName) }
}
