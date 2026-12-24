package com.eried.eucplanet.ui.recording

import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.TripRecord
import kotlinx.coroutines.flow.first

/**
 * Whether the rider has anywhere for an archive to live: Dropbox linked, or a
 * backup folder chosen. Without one, archiving a trip would be deleting it.
 */
internal val AppSettings.hasTripBackup: Boolean
    get() = dropboxAccessToken.isNotBlank() || syncFolderUri != null

/**
 * Whether a backup holds this ride: a copy in the folder, or one in Dropbox.
 * One is enough, and a ride edited since still has its older copy there.
 */
internal fun TripRecord.hasBackupCopy(): Boolean =
    uploadStatus == 2 || uploadStatus == 4 ||
        dropboxStatus == 2 ||
        uploadedAt != null || dropboxUploadedAt != null

/** Takes trips off the phone by way of the backups' archive folder. */
class TripArchive(
    private val trips: RecordingTrips,
    private val settings: suspend () -> AppSettings,
) {
    /**
     * Removes [sources] from the phone once their backup copies are in the
     * archive, and answers how many went. Null with no backup set up: there
     * is no archive then, and nothing is touched.
     *
     * Only trips a backup holds go. Archiving ends in deleting the phone's
     * file, so a ride that was never sent anywhere would be gone. The rows
     * are read again, since the ones handed in may be older than their upload.
     */
    suspend fun archive(sources: List<TripRecord>): Int? {
        if (!settings().hasTripBackup) return null
        val now = trips.allTrips.first().associateBy { it.id }
        val held = sources.mapNotNull { now[it.id] }.filter { it.hasBackupCopy() }
        return if (held.isEmpty()) 0 else trips.archiveTrips(held)
    }
}
