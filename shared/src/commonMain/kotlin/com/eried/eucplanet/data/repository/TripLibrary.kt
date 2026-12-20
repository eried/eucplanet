package com.eried.eucplanet.data.repository

import com.eried.eucplanet.data.db.TripDao
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.TripRecord
import com.eried.eucplanet.data.sync.BackupFolderSync
import com.eried.eucplanet.data.sync.DropboxTripSync
import com.eried.eucplanet.platform.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What both phones do to a trip in the library: delete it, and send an
 * edited one (renamed, its wheel changed, split or joined) to the backup
 * folder and Dropbox at once. The trip files and the two sync engines are
 * each phone's; the steps and their order are these.
 */
class TripLibrary(
    private val dao: TripDao,
    /** The trip being recorded now (TripRecorder.currentTripId), or null. */
    private val recordingTripId: () -> Long?,
    /** TripRecorder.forgetPending: drop a trip from the discard grace. */
    private val forgetPending: (tripId: Long) -> Unit,
    private val settings: suspend () -> AppSettings,
    /** Lazy on both phones: the sync engines are built after the trip repository. */
    private val folderSync: () -> BackupFolderSync,
    private val dropboxTrips: () -> DropboxTripSync,
    private val fileExists: (fileName: String) -> Boolean,
    private val deleteFile: (fileName: String) -> Unit,
    private val scope: CoroutineScope,
    private val tag: String,
) {
    /**
     * Removes [trip]'s row and file. Not the trip being recorded: its rows
     * are still being written. False when it was left alone.
     */
    suspend fun delete(trip: TripRecord): Boolean {
        if (recordingTripId() == trip.id) return false
        // A trip deleted in its discard grace must not reach the folder after all.
        forgetPending(trip.id)
        dao.delete(trip)
        runCatching { deleteFile(trip.fileName) }
            .onFailure { Log.w(tag, "could not delete ${trip.fileName}", it) }
        // The trip may have been one of the copies that differed.
        folderSync().recountFolderConflictsIfWarned()
        return true
    }

    /**
     * An edited trip goes up now. Both destinations are marked first, so the
     * row shows backing up the moment the rider makes the edit, then the
     * folder and Dropbox get it in-process. The workers (Android) and the
     * retry chains (iPhone) only catch the failures: handed the whole job,
     * WorkManager left a rename at "Backing up" for minutes with the network
     * up (a Pixel on AC power and wifi, JobScheduler holding the job on a
     * network bit it would not call satisfied).
     */
    suspend fun resyncEditedTrip(tripId: Long) {
        val s = settings()
        val hasFolder = s.syncFolderUri != null
        val hasDropbox = s.dropboxAccessToken.isNotBlank()
        if (!hasFolder && !hasDropbox) return
        if (hasFolder) runCatching { dao.markPendingFolderUpload(tripId) }
        if (hasDropbox) runCatching { dao.setDropboxStatus(tripId, 1) }
        pushEditedTripNow(tripId)
    }

    /**
     * The folder, then Dropbox. The folder half answers false when the
     * trip's row went away meanwhile, and Dropbox is then left alone too.
     *
     * Overwrites the Dropbox copy without asking who changed it last, which
     * is correct here and only here: the rider has just edited this trip on
     * this phone, so this copy is the newest by definition.
     */
    fun pushEditedTripNow(tripId: Long) {
        scope.launch {
            val s = settings()
            val trip = dao.getById(tripId) ?: return@launch
            if (!fileExists(trip.fileName)) return@launch
            val carryOn = runCatching { folderSync().pushEditedTrip(s, trip) }
                .onFailure { Log.w(tag, "folder push of edited ${trip.fileName} failed", it) }
                .getOrDefault(true)
            if (!carryOn || s.dropboxAccessToken.isBlank()) return@launch
            runCatching { dropboxTrips().pushEditedTrip(trip.fileName) }
                .onFailure { Log.w(tag, "push of edited ${trip.fileName} failed", it) }
        }
    }
}
