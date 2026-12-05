package com.eried.eucplanet.data.sync

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import com.eried.eucplanet.util.LocaleHelper
import com.eried.eucplanet.data.db.AlarmDao
import com.eried.eucplanet.data.db.TripDao
import com.eried.eucplanet.data.model.AlarmRule
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.TripRecord
import com.eried.eucplanet.data.repository.DropboxRepository
import com.eried.eucplanet.data.repository.MoveOutcome
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.store.SettingsJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.eried.eucplanet.util.TripCsv
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Coordinates backup and sync: the SAF backup folder the rider picks (trips,
 * settings.json, themes, overlays, the eucstats rider id file), the Dropbox
 * mirror through [DropboxRepository], and the WorkManager jobs that retry both.
 *
 * The folder is picked in any DocumentsProvider with ACTION_OPEN_DOCUMENT_TREE.
 * We take persistable permission and store the tree URI in settings, and write
 * through DocumentFile.
 */
class SyncManager(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val tripDao: TripDao,
    private val alarmDao: AlarmDao,
    private val dropboxRepository: DropboxRepository
) {
    /**
     * Trip files no upload may take yet, in lower case: the one still being
     * recorded and the one in its discard grace. Every sync pass (folder,
     * Dropbox, leaderboard) skips them, so a trip the rider discards in the
     * grace never reaches a backup or the leaderboard, and a half-written
     * recording is never mirrored. [TripRepository] keeps it current.
     */
    @Volatile var heldTripFiles: Set<String> = emptySet()

    fun isHeldFromSync(fileName: String): Boolean = fileName.lowercase() in heldTripFiles

    companion object {
        private const val TAG = "SyncManager"
        const val SETTINGS_BACKUP_NAME = "eucplanet_settings.json"
        const val SETTINGS_BACKUP_PREFIX = "eucplanet_settings-"
        const val SETTINGS_BACKUP_SUFFIX = ".json"
        // Plain-text file holding ONLY the eucstats online rider id (the
        // store_id UUID, nothing else) -- the recovery token for "found a
        // previous profile" after a reinstall / new device. Name/flag/stats all
        // come from the server, so the id is the entire identity.
        const val RIDER_BACKUP_NAME = "eucstats_riderid.txt"
        const val TRIPS_SUBFOLDER = "trips"
        const val UPLOAD_WORK_NAME = "trip_upload"
        const val PERIODIC_UPLOAD_WORK_NAME = "trip_upload_periodic"
        const val EUCSTATS_UPLOAD_WORK_NAME = "eucstats_upload"
        const val EUCSTATS_PERIODIC_WORK_NAME = "eucstats_upload_periodic"
        const val DROPBOX_SYNC_WORK_NAME = "dropbox_sync"
        const val DROPBOX_PERIODIC_WORK_NAME = "dropbox_sync_periodic"
        const val KEY_ATTEMPT = "attempt"

        // Custom backoff curve, since WorkManager's native MAX_BACKOFF_MILLIS is
        // a hard-coded 5h and the workers schedule their own next attempt rather
        // than returning Result.retry().
        //
        // attempt 0  → immediate (initial enqueue)
        // attempt 1  → 15s
        // attempt 2  → 30s
        // attempt 3  → 1m
        // attempt 4  → 2m
        // attempt 5  → 4m
        // attempt 6+ → 5m (capped, retries forever)
        //
        // Capped at 5m, not 1h: the CONNECTED constraint already holds a retry
        // until the network is back, but the initial delay is a floor, so a trip
        // whose attempt counter climbed while connectivity flapped mid-ride would
        // otherwise sit up to an hour before the next attempt even once wifi is
        // back home. A 5m ceiling means a stranded trip catches up within minutes.
        // The workers no-op once nothing is pending, so a tighter cap costs
        // nothing in the common case.
        /** Attempt number for the watchdog queued when a foreground sync
         *  starts: far enough up the backoff curve to sit ~5 minutes behind
         *  it, so it only ever runs if the foreground pass stopped. */
        const val WATCHDOG_ATTEMPT = 8
        private const val BACKOFF_BASE_SECONDS = 15L
        private const val BACKOFF_MAX_SECONDS = 300L
        // After this many attempts the outage is a long one (a server down for
        // the night, a folder on a card that was taken out), about an hour and
        // a half of trying every five minutes. From there on it is tried twice
        // an hour, so it does not keep the phone busy for as long as it lasts.
        // The five minute ceiling above still holds for everything before, so
        // a trip that waited for the home Wi-Fi still lands within minutes.
        private const val LONG_OUTAGE_ATTEMPT = 25
        private const val LONG_OUTAGE_SECONDS = 1800L

        /**
         * How long to leave Dropbox alone after it refuses us outright.
         *
         * Long on purpose: a refusal is not a hiccup, and retrying into one
         * every minute is what earns a longer one.
         */
        const val REFUSED_RETRY_SECONDS = 30L * 60

        fun delayForAttempt(attempt: Int): Long {
            if (attempt <= 0) return 0L
            if (attempt >= LONG_OUTAGE_ATTEMPT) return LONG_OUTAGE_SECONDS
            val shift = (attempt - 1).coerceAtMost(20)
            val raw = BACKOFF_BASE_SECONDS * (1L shl shift)
            return raw.coerceAtMost(BACKOFF_MAX_SECONDS)
        }
    }

    // App-scoped so trip sync survives settings screen navigation.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The current rider's store_id, read from the `.txt` recovery file in the
     * sync folder. This is the **single source of truth** for the rider's
     * online identity. We deliberately do NOT keep it in DataStore /
     * AppSettings, so the .txt and the server card together carry everything
     * a profile needs and nothing about the rider's name / flag / join date
     * ends up persisted on-device beyond what the server already holds.
     *
     * Null while the rider is unregistered, while no sync folder is
     * configured, or while the .txt is missing. Re-read on init and on any
     * `syncFolderUri` change so a fresh folder pick or an unlink updates
     * every consumer (trip upload, profile card, the restore prompt) in
     * lock-step.
     */
    private val _riderStoreId = MutableStateFlow<String?>(null)
    val riderStoreId: StateFlow<String?> = _riderStoreId.asStateFlow()

    init {
        scope.launch {
            _riderStoreId.value = readRiderIdFile()
            settingsRepository.settings
                .map { it.syncFolderUri }
                .distinctUntilChanged()
                .collect { _riderStoreId.value = readRiderIdFile() }
        }
    }

    /**
     * Start watching the pending-upload interval and (re)registering the periodic
     * safety-net worker. Called from EucPlanetApp.onCreate -- NOT from init{} --
     * because it touches WorkManager.getInstance, which pulls the app's
     * workerFactory; while the start-up singletons are still being built (when
     * init{} runs) that factory was not always ready, which crashed cold starts.
     * onCreate runs after every start-up singleton is built, so it is safe there.
     */
    fun startPendingUploadWatcher() {
        scope.launch {
            settingsRepository.settings
                .map { PeriodicUploads.of(it) }
                .distinctUntilChanged()
                .collect { plan ->
                    // A destination that is not set up gets no periodic pass:
                    // its worker would wake the app only to return at once.
                    val work = WorkManager.getInstance(context)
                    if (plan.folder) schedulePeriodicTripUpload(plan.intervalMin)
                    else work.cancelUniqueWork(PERIODIC_UPLOAD_WORK_NAME)
                    if (plan.leaderboard) schedulePeriodicEucStatsUpload(plan.intervalMin)
                    else work.cancelUniqueWork(EUCSTATS_PERIODIC_WORK_NAME)
                    if (plan.dropbox) schedulePeriodicDropboxSync(plan.intervalMin)
                    else work.cancelUniqueWork(DROPBOX_PERIODIC_WORK_NAME)
                }
        }
    }

    private val _syncRunning = MutableStateFlow(false)
    val syncRunning: StateFlow<Boolean> = _syncRunning.asStateFlow()

    /** True while a running sync is winding down after the rider tapped Cancel:
     *  the current file finishes, then the loop stops. Drives the "Stopping..."
     *  label and disables the Cancel button so it can't be tapped twice. */
    private val _syncCancelling = MutableStateFlow(false)
    val syncCancelling: StateFlow<Boolean> = _syncCancelling.asStateFlow()

    /** The in-flight foreground sync (folder or Dropbox). Retained so Cancel can
     *  reach it; both share _syncRunning, so at most one runs at a time. */
    private var activeSyncJob: kotlinx.coroutines.Job? = null

    private val _syncProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val syncProgress: StateFlow<Pair<Int, Int>?> = _syncProgress.asStateFlow()

    private val _syncConflictPrompt = MutableStateFlow<Int?>(null)
    val syncConflictPrompt: StateFlow<Int?> = _syncConflictPrompt.asStateFlow()

    /** Which sync the conflict dialog is for. The same dialog handles both
     *  the SAF folder sync and Dropbox sync; the only difference is the
     *  button labels (FOLDER → "Backup", DROPBOX → "Dropbox"). */
    private val _syncConflictKind = MutableStateFlow(SyncConflictKind.FOLDER)
    val syncConflictKind: StateFlow<SyncConflictKind> = _syncConflictKind.asStateFlow()

    /** The Dropbox prompt includes settings this phone has never synced: the
     *  rider changed nothing, so the dialog asks which settings to use instead
     *  of saying they changed on both sides. */
    private val _syncConflictFirstSettings = MutableStateFlow(false)
    val syncConflictFirstSettings: StateFlow<Boolean> = _syncConflictFirstSettings.asStateFlow()

    /** Which sync is currently running, or null if idle. Lets the UI show
     *  the progress bar under the SAF section vs the Dropbox section
     *  depending on which Sync all button the rider tapped. */
    private val _activeSyncKind = MutableStateFlow<SyncConflictKind?>(null)
    val activeSyncKind: StateFlow<SyncConflictKind?> = _activeSyncKind.asStateFlow()

    private val _syncResult = MutableStateFlow<SyncResult?>(null)
    val syncResult: StateFlow<SyncResult?> = _syncResult.asStateFlow()
    fun consumeSyncResult() { _syncResult.value = null }

    private var conflictChoice: CompletableDeferred<SyncChoice>? = null

    fun resolveSyncConflict(choice: SyncChoice) { conflictChoice?.complete(choice) }
    fun cancelSyncConflict() { conflictChoice?.complete(SyncChoice.CANCEL) }

    /**
     * Cancel the in-flight foreground sync (folder or Dropbox). Cooperative:
     * the current file finishes so no half-written upload is left behind, then
     * the loop stops at its next ensureActive() check and the launch's finally
     * resets state. Also releases a sync parked on the conflict dialog. Trips
     * not yet processed simply stay pending and re-sync next time. No-op if idle.
     */
    fun cancelActiveSync() {
        if (!_syncRunning.value) return
        _syncCancelling.value = true
        conflictChoice?.complete(SyncChoice.CANCEL)
        activeSyncJob?.cancel()
        // The Dropbox pass queues a watchdog run behind itself in case Android
        // takes the app away mid-sync. A rider who cancels wants it stopped,
        // not resumed five minutes later, so the queued run goes too.
        if (_activeSyncKind.value == SyncConflictKind.DROPBOX) {
            WorkManager.getInstance(context).cancelUniqueWork(DROPBOX_SYNC_WORK_NAME)
            scope.launch { settingsRepository.update { it.copy(dropboxPullRequested = false) } }
        }
    }

    fun startSync() {
        if (!_syncRunning.compareAndSet(false, true)) return
        _activeSyncKind.value = SyncConflictKind.FOLDER
        activeSyncJob = scope.launch {
            try {
                runSync()
            } finally {
                _syncProgress.value = null
                _syncConflictPrompt.value = null
                conflictChoice = null
                _activeSyncKind.value = null
                _syncCancelling.value = false
                _syncRunning.value = false
            }
        }
    }

    /**
     * Takes the same pass lock as the upload worker.
     *
     * Both write into the trips folder, and the app runs this on launch, which
     * is exactly when a worker mirroring a restored library is busy. Two of
     * them creating one file does not fail: the document provider renames the
     * loser, leaving "trip (1) (1).csv" beside the backup. Seen happening.
     */
    private suspend fun runSync() = withUploadPass {
        try {
            runSyncPass()
        } finally {
            // The rider just picked a side, or skipped, or cancelled: the
            // warning must say what the folder holds now, not what the worker
            // saw on its last pass. Counted even after a cancel, which is why
            // it cannot itself be cancelled.
            withContext(kotlinx.coroutines.NonCancellable) {
                val settings = settingsRepository.get()
                if (settings.syncFolderUri != null) refreshFolderConflictCount(settings)
            }
        }
    }

    /**
     * Count the trips whose phone and folder copies differ and store it for
     * the Backup conflicts warning. The one place that number is written:
     * the folder worker calls it on every pass with the listing it already
     * has, and a manual sync calls it when it ends. A folder that cannot be
     * listed leaves the number alone.
     */
    suspend fun refreshFolderConflictCount(
        settings: AppSettings,
        folderSizes: Map<String, Long>? = null,
    ) = withContext(Dispatchers.IO) {
        val folderSizes = folderSizes ?: listFolderTripSizes(settings) ?: return@withContext
        val tripsDir = getTripsDir()
        val localSizes = HashMap<String, Long>()
        for (trip in tripDao.observeAll().first()) {
            if (trip.endTime == null) continue
            val file = File(tripsDir, trip.fileName)
            if (file.exists()) localSizes[trip.fileName] = file.length()
        }
        val conflicts = countFolderConflicts(localSizes, folderSizes)
        if (settings.folderConflictCount != conflicts) {
            settingsRepository.update { it.copy(folderConflictCount = conflicts) }
        }
    }

    /**
     * Count again, but only while the warning is up. For a change on the
     * phone that can only settle a conflict, never make one: a trip deleted,
     * or the library cleared. Costs nothing when there is no warning.
     */
    suspend fun recountFolderConflictsIfWarned() {
        val settings = settingsRepository.get()
        if (settings.folderConflictCount > 0 && settings.syncFolderUri != null) {
            refreshFolderConflictCount(settings)
        }
    }

    private suspend fun runSyncPass() {
        val settings = settingsRepository.get()
        if (settings.syncFolderUri == null) {
            _syncResult.value = SyncResult.NoFolder
            return
        }
        val folderSizes = listFolderTripSizes(settings)
        if (folderSizes == null) {
            _syncResult.value = SyncResult.NoFolder
            return
        }
        val folderNames = folderSizes.keys
        val folderSizeByLower = folderSizes.mapKeys { it.key.lowercase() }

        val dbTrips = tripDao.observeAll().first()
        // Handed to uploadCsv so it does not re-list the folder per trip.
        val folderByLower = folderNames.associateBy { it.lowercase() }
        val dbByLower = dbTrips.associateBy { it.fileName.lowercase() }

        // A trip both sides hold is a conflict only when the copies differ; the
        // prompt used to count every shared name, "changed" or not, and either
        // answer then rewrote the whole library.
        val tripsDir = getTripsDir()
        val conflictKeys = (folderByLower.keys intersect dbByLower.keys).filterTo(HashSet()) { key ->
            val local = File(tripsDir, dbByLower.getValue(key).fileName)
            local.exists() && local.length() != folderSizeByLower[key]
        }
        val folderOnlyKeys = folderByLower.keys - dbByLower.keys
        val dbOnly = dbTrips.filter {
            it.endTime != null && it.fileName.lowercase() !in folderByLower.keys
        }

        var choice = SyncChoice.IGNORE
        if (conflictKeys.isNotEmpty()) {
            val deferred = CompletableDeferred<SyncChoice>()
            conflictChoice = deferred
            _syncConflictKind.value = SyncConflictKind.FOLDER
            _syncConflictFirstSettings.value = false
            _syncConflictPrompt.value = conflictKeys.size
            choice = deferred.await()
            _syncConflictPrompt.value = null
            conflictChoice = null
            if (choice == SyncChoice.CANCEL) return
        }

        val toUpload = dbOnly.toMutableList()
        val toDownload = folderOnlyKeys.mapNotNull { folderByLower[it] }.toMutableList()
        // Known trip, file gone from the phone: the folder's copy is the only one.
        (folderByLower.keys intersect dbByLower.keys)
            .filter { !File(tripsDir, dbByLower.getValue(it).fileName).exists() }
            .mapNotNullTo(toDownload) { folderByLower[it] }
        when (choice) {
            SyncChoice.APP -> toUpload.addAll(conflictKeys.mapNotNull { dbByLower[it] })
            SyncChoice.FOLDER -> toDownload.addAll(conflictKeys.mapNotNull { folderByLower[it] })
            SyncChoice.IGNORE, SyncChoice.CANCEL -> {}
        }

        val total = toUpload.size + toDownload.size
        if (total == 0) {
            _syncResult.value = SyncResult.UpToDate
            return
        }

        var done = 0
        // Uploads that failed this pass (folder access lost, storage full). They
        // are marked uploadStatus=3 and retried by the folder-backup worker.
        var failed = 0
        _syncProgress.value = done to total

        for (trip in toUpload) {
            currentCoroutineContext().ensureActive() // stop cleanly if cancelled
            val file = File(getTripsDir(), trip.fileName)
            if (file.exists()) {
                val ok = uploadCsv(settings, file, knownNames = folderByLower)
                if (ok) {
                    tripDao.markUploaded(trip.id, System.currentTimeMillis())
                } else {
                    tripDao.setUploadStatus(trip.id, 3)
                    failed++
                }
            }
            done++
            _syncProgress.value = done to total
        }

        for (fileName in toDownload) {
            currentCoroutineContext().ensureActive() // stop cleanly if cancelled
            val destFile = File(getTripsDir(), fileName)
            if (downloadCsv(settings, fileName, destFile)) {
                val meta = parseCsvMeta(destFile)
                val existing = dbByLower[fileName.lowercase()]
                if (existing != null) {
                    tripDao.update(existing.copy(
                        startTime = meta.startTime,
                        endTime = meta.endTime,
                        distanceKm = meta.distanceKm,
                        // Take the file's name when it has one, and keep the
                        // rider's when it does not: an older copy without the
                        // Extra cell must not wipe a name set on this phone.
                        customName = meta.name ?: existing.customName,
                        wheelMetaJson = meta.wheelJson ?: existing.wheelMetaJson,
                        uploadStatus = 2,
                        uploadedAt = System.currentTimeMillis()
                    ))
                } else {
                    tripDao.insert(TripRecord(
                        startTime = meta.startTime,
                        endTime = meta.endTime,
                        fileName = fileName,
                        distanceKm = meta.distanceKm,
                        // The file carries the rider's name for it; a downloaded
                        // trip used to arrive nameless and show its date instead.
                        customName = meta.name,
                        wheelMetaJson = meta.wheelJson,
                        uploadStatus = 2,
                        uploadedAt = System.currentTimeMillis()
                    ))
                }
            }
            done++
            _syncProgress.value = done to total
        }

        // Failed uploads are uploadStatus=3, which the folder-backup worker
        // retries, so kick it so they keep retrying in the background.
        // The result is always Finished -- no error toast; failed folder uploads
        // finish silently once conditions recover.
        if (failed > 0) enqueueTripUpload(settings)
        _syncResult.value = SyncResult.Finished(total)
    }

    private fun getTripsDir(): File {
        val dir = File(context.getExternalFilesDir(null), "trips")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private data class CsvMeta(
        val startTime: Long,
        val endTime: Long,
        val distanceKm: Float,
        /**
         * The rider's name for the trip, carried in the CSV's Extra column as
         * `trip.name=`.
         *
         * A rename writes it into the file precisely so it survives export and
         * Dropbox, but nothing ever read it back: a trip arriving by download
         * was inserted nameless and shown as its date. Rename a trip, let it
         * sync, come back to it on a new phone or after a restore, and the
         * name was gone - the file had it all along.
         */
        val name: String? = null,
        /**
         * The wheel identity the file carries (wheel.name= / wheel.mac= rows
         * in the Extra column), as the same JSON shape TripRecord caches.
         * Same story as the trip name: the file always had it - eucviewer
         * reads exactly these rows - and every download dropped it, so the
         * change-wheel picker on a restored library offered nothing.
         */
        val wheelJson: String? = null,
    )

    /**
     * Pull the trips Dropbox has and this phone does not, for up to [budgetMs].
     *
     * The background worker owns the upload half; this is the download half it
     * never had. A rider setting up a new phone from a big Dropbox library could
     * only get it through the foreground sync, which at real-world speed runs
     * for the better part of an hour - so it only finished if they sat and
     * watched it, and nothing continued once Android reclaimed the app.
     *
     * Time-bounded rather than count-bounded, because WorkManager gives a job
     * about ten minutes: take what fits, report what is left, and let the
     * worker be run again. Already-downloaded trips are skipped, so each run
     * picks up where the last one stopped.
     *
     * @return how many trips are still missing when the budget ran out
     */
    suspend fun downloadMissingTrips(budgetMs: Long, isStopped: () -> Boolean): Int {
        val settings = settingsRepository.get()
        if (settings.dropboxAccessToken.isBlank()) return 0
        // Only ever finishing a pull the rider asked for. Downloading on the
        // app's own initiative would spend a rider's data on a library they may
        // have linked Dropbox only to back up.
        if (!settings.dropboxPullRequested) return 0
        val remote = dropboxRepository.listFolder("/trips") ?: return 0
        val tripsDir = getTripsDir()
        val localLower = tripsDir.listFiles { f -> f.isFile }
            ?.map { it.name.lowercase() }?.toHashSet().orEmpty()
        val missing = remote.keys.filter { it.lowercase() !in localLower }
        if (missing.isEmpty()) {
            // Nothing left to bring over: the request is finished.
            settingsRepository.update { it.copy(dropboxPullRequested = false) }
            return 0
        }

        val deadline = System.currentTimeMillis() + budgetMs
        var left = missing.size
        // The rider sees the same persistent indicator a foreground pass puts
        // up. Without it a background download is invisible: trips appear in
        // the list with nothing to say where they came from or how many are
        // still on the way.
        settingsRepository.update {
            it.copy(
                dropboxSyncPending = true,
                dropboxPendingCount = missing.size,
                dropboxSyncTotal = missing.size,
            )
        }
        for (name in missing) {
            if (isStopped() || System.currentTimeMillis() > deadline) break
            val bytes = dropboxRepository.downloadFile("/trips/$name") ?: continue
            val dest = File(tripsDir, name)
            writeWhole(dest, bytes)
            // Same reason as the foreground pass: a file wearing this moment's
            // timestamp reads as edited here, and a whole pulled library would
            // be uploaded straight back.
            remote[name]?.let { dest.setLastModified(it.serverModifiedSec * 1000L) }
            if (tripDao.findByFileName(name) == null) {
                val meta = parseCsvMeta(dest)
                tripDao.insert(TripRecord(
                    startTime = meta.startTime,
                    endTime = meta.endTime,
                    fileName = name,
                    distanceKm = meta.distanceKm,
                    // The file carries the rider's name for it; a downloaded
                    // trip used to arrive nameless and show its date instead.
                    customName = meta.name,
                        wheelMetaJson = meta.wheelJson,
                    // Pending when a backup folder exists, so the folder worker
                    // mirrors it: same rule as the foreground pass.
                    uploadStatus = if (settings.syncFolderUri != null) 4 else 0,
                    // It came from Dropbox, so that is where it already is.
                    dropboxStatus = 2,
                    dropboxUploadedAt = System.currentTimeMillis(),
                ))
            }
            markDropboxSynced(name, bytes)
            left--
            settingsRepository.update { it.copy(dropboxPendingCount = left) }
        }
        if (left < missing.size && settings.syncFolderUri != null) enqueueTripUpload(settings)
        settingsRepository.update {
            it.copy(
                dropboxSyncPending = left > 0,
                dropboxPendingCount = left,
                dropboxSyncTotal = if (left > 0) it.dropboxSyncTotal else 0,
                dropboxPullRequested = left > 0,
            )
        }
        return left
    }

    private fun parseCsvMeta(file: File): CsvMeta {
        var startTime = System.currentTimeMillis()
        var endTime = startTime
        var gpsDistanceKm = 0.0
        var tripName: String? = null
        var wheelName: String? = null
        var wheelMac: String? = null
        var wheelBrand: String? = null
        var wheelModel: String? = null
        var lastLat = Double.NaN
        var lastLon = Double.NaN
        var minMileage = Float.MAX_VALUE
        var maxMileage = 0f
        try {
            // Stream the CSV line-by-line instead of readText().lines(), so a
            // long trip (a big CSV) never has to sit fully in memory at once.
            file.bufferedReader().use { reader ->
                val headerLine = reader.readLine() ?: return CsvMeta(startTime, endTime, 0f)
                val header = headerLine.lowercase().split(",").map { it.trim() }
                val extraIdx = header.indexOf("extra")
                val dateIdx = TripCsv.Columns.date(header).takeIf { it >= 0 } ?: 0
                val latIdx = TripCsv.Columns.latitude(header).takeIf { it >= 0 } ?: 6
                val lonIdx = TripCsv.Columns.longitude(header).takeIf { it >= 0 } ?: 7
                val mileageIdx = TripCsv.Columns.mileage(header).takeIf { it >= 0 } ?: 8
                var first = true
                // Stay streaming (one big CSV never fully resident), but share
                // the timestamp + great-circle logic with the import/detail
                // paths via TripCsv so every surface agrees on duration/distance.
                reader.forEachLine { raw ->
                    val line = raw.trim()
                    if (line.isEmpty()) return@forEachLine
                    val parts = line.split(",")
                    if (parts.size < 2) return@forEachLine
                    if (extraIdx >= 0) {
                        val cell = parts.getOrNull(extraIdx)?.trim().orEmpty()
                        if (tripName == null && cell.startsWith("trip.name=", ignoreCase = true)) {
                            tripName = cell.substringAfter('=').trim().take(60)
                                .takeIf { it.isNotEmpty() }
                        }
                        if (cell.startsWith("wheel.", ignoreCase = true)) {
                            val v = cell.substringAfter('=').trim().take(80)
                            if (v.isNotEmpty()) when {
                                cell.startsWith("wheel.name=", true) -> wheelName = wheelName ?: v
                                cell.startsWith("wheel.mac=", true) -> wheelMac = wheelMac ?: v
                                cell.startsWith("wheel.brand=", true) -> wheelBrand = wheelBrand ?: v
                                cell.startsWith("wheel.model=", true) -> wheelModel = wheelModel ?: v
                            }
                        }
                    }
                    TripCsv.parseDate(parts.getOrNull(dateIdx)?.trim())?.let { t ->
                        if (first) { startTime = t; first = false }
                        endTime = t
                    }
                    val lat = parts.getOrNull(latIdx)?.toDoubleOrNull()
                    val lon = parts.getOrNull(lonIdx)?.toDoubleOrNull()
                    if (lat != null && lon != null && lat != 0.0 && lon != 0.0) {
                        if (!lastLat.isNaN() && !lastLon.isNaN()) {
                            val d = TripCsv.haversineMeters(lastLat, lastLon, lat, lon)
                            if (d in 0.5..200.0) gpsDistanceKm += d / 1000.0
                        }
                        lastLat = lat
                        lastLon = lon
                    }
                    val mileage = parts.getOrNull(mileageIdx)?.toFloatOrNull()
                    if (mileage != null && mileage > 0f) {
                        if (mileage < minMileage) minMileage = mileage
                        if (mileage > maxMileage) maxMileage = mileage
                    }
                }
            }
        } catch (_: Exception) {}
        val distance = when {
            gpsDistanceKm > 0.0 -> gpsDistanceKm.toFloat()
            minMileage != Float.MAX_VALUE && maxMileage > minMileage -> maxMileage - minMileage
            else -> 0f
        }
        val wheelJson = if (wheelName == null && wheelMac == null) null else
            org.json.JSONObject().apply {
                wheelName?.let { put("ble_name", it) }
                wheelMac?.let { put("ble_mac", it) }
                wheelBrand?.let { put("brand", it) }
                wheelModel?.let { put("model", it) }
            }.toString()
        return CsvMeta(startTime, endTime, distance, tripName, wheelJson)
    }

    /**
     * Persist read/write permission on the picked tree URI and save it.
     * Returns true if the folder is now usable.
     */
    suspend fun setSyncFolder(uri: Uri): Boolean {
        return try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
            val current = settingsRepository.get()
            settingsRepository.update(current.copy(syncFolderUri = uri.toString()))
            // The count belonged to the folder before this one.
            refreshFolderConflictCount(settingsRepository.get())
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "Could not take persistable permission for $uri", e)
            false
        }
    }

    suspend fun clearSyncFolder() {
        val s = settingsRepository.get()
        s.syncFolderUri?.let { uriStr ->
            try {
                val uri = Uri.parse(uriStr)
                context.contentResolver.releasePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
        }
        settingsRepository.update(s.copy(
            syncFolderUri = null,
            onlineUploadEnabled = false,  // online upload requires a folder
            folderConflictCount = 0,      // no folder, nothing to differ from
        ))
        // Both destinations just lost their prerequisites: folder is gone, and
        // the rider id file went with it. Drop any pending retries so we don't
        // sit on a backed-off worker that would only no-op when it finally fires.
        cancelTripUpload()
        cancelEucStatsUpload()
        // Clear pending/failed eucstats icons; status=2 (already on the
        // leaderboard) is preserved so a rider who restores the same folder
        // doesn't lose their "uploaded" history.
        resetUnfinishedEucstatsRows()
    }

    /** The chosen folder's DocumentFile, or null if none or no longer accessible. */
    fun getSyncFolder(settings: AppSettings): DocumentFile? {
        val uriStr = settings.syncFolderUri ?: return null
        return try {
            DocumentFile.fromTreeUri(context, Uri.parse(uriStr))?.takeIf { it.canWrite() }
        } catch (e: Exception) {
            Log.e(TAG, "Cannot open sync folder", e)
            null
        }
    }

    fun getSyncFolderDisplayName(settings: AppSettings): String? {
        val folder = getSyncFolder(settings) ?: return null
        // Prefer the decoded tree path so the user sees where the folder lives
        // (e.g. "Internal storage › Documents › EUC Planet") instead of just the leaf.
        val treePath = folder.uri.lastPathSegment
        if (!treePath.isNullOrEmpty()) {
            val parts = treePath.split(":", limit = 2)
            val volume = when (parts.getOrNull(0)) {
                "primary" -> "Internal storage"
                null, "" -> null
                else -> parts[0]
            }
            val path = parts.getOrNull(1).orEmpty().trim('/')
            val segments = if (path.isEmpty()) emptyList() else path.split('/')
            val all = listOfNotNull(volume) + segments
            if (all.isNotEmpty()) return all.joinToString(" › ")
        }
        return folder.name
    }

    /** Serialise AppSettings + alarm rules to JSON and write to SETTINGS_BACKUP_NAME. */
    suspend fun backupSettings(): Boolean =
        backupSettingsAs(name = null, overwrite = true) == BackupOutcome.Saved

    /**
     * Write a named backup file in the sync folder. [name] = null is the
     * default `eucplanet_settings.json`; a non-null sanitised name produces
     * `eucplanet_settings-{name}.json`. When [overwrite] is false and the
     * target already exists, returns [BackupOutcome.AlreadyExists] without
     * touching the file so the caller can prompt the rider.
     */
    suspend fun backupSettingsAs(name: String?, overwrite: Boolean): BackupOutcome {
        val current = settingsRepository.get()
        val folder = getSyncFolder(current) ?: return BackupOutcome.Failed
        val fileName = buildBackupFileName(name)
        val existing = folder.findFile(fileName)
        if (existing != null && !overwrite) return BackupOutcome.AlreadyExists
        val payload = SettingsJson.toJson(SettingsJson.stripDeviceBindings(current)).apply {
            put("alarms", AlarmBackupJson.alarmsToJson(alarmDao.getAll()))
        }
        // The file says when it was written; the app keeps no copy of that.
        val json = BackupStamp.stamp(payload.toString(2), System.currentTimeMillis())
        return try {
            if (!writeReplacing(folder, existing, "application/json", fileName, json.toByteArray(Charsets.UTF_8))) {
                return BackupOutcome.Failed
            }
            BackupOutcome.Saved
        } catch (e: Exception) {
            Log.e(TAG, "Settings backup failed", e)
            BackupOutcome.Failed
        }
    }

    /**
     * Writes [bytes] over [existing] in place, or into a new [fileName] when
     * there is none. It used to delete the old file first and create a new
     * one: a write that then failed (provider error, full cloud drive,
     * permission dropped) left the rider with no settings backup, or no rider
     * id, which is their whole leaderboard identity. Some providers also
     * renamed the recreated file to "name (1)", which the restore list never
     * shows. Throws on an I/O error, like the writes it replaces.
     */
    private fun writeReplacing(
        folder: androidx.documentfile.provider.DocumentFile,
        existing: androidx.documentfile.provider.DocumentFile?,
        mime: String,
        fileName: String,
        bytes: ByteArray,
    ): Boolean {
        val target = existing ?: folder.createFile(mime, fileName) ?: return false
        // "wt" truncates: a shorter payload must not keep the old tail.
        return context.contentResolver.openOutputStream(target.uri, "wt")?.use { out ->
            out.write(bytes)
            true
        } ?: false
    }

    /**
     * Write a rider's store_id to the recovery file ([RIDER_BACKUP_NAME]) in
     * the sync folder and publish it on [riderStoreId]. This is the
     * registration / restore path's persistence step; we don't keep the id
     * anywhere else on-device. Name / flag / avatar / stats all live on the
     * server. Returns true on success; false if there's no folder or the
     * write failed.
     */
    suspend fun writeRiderId(storeId: String): Boolean {
        val folder = getSyncFolder(settingsRepository.get()) ?: return false
        val ok = try {
            writeReplacing(
                folder, folder.findFile(RIDER_BACKUP_NAME), "text/plain",
                RIDER_BACKUP_NAME, storeId.toByteArray(Charsets.UTF_8),
            )
        } catch (e: Exception) {
            Log.e(TAG, "Rider id write failed", e)
            false
        }
        if (ok) _riderStoreId.value = storeId
        return ok
    }

    /** Delete the recovery file ([RIDER_BACKUP_NAME]). Used when the rider
     *  deletes their account so the just-deleted profile is NOT offered for
     *  "restore" on the next Join (the store_id no longer exists server-side).
     *  Also clears [riderStoreId] so every consumer sees the unregistered
     *  state immediately. Best-effort; returns true if a file was deleted. */
    suspend fun deleteRiderIdFile(): Boolean {
        val folder = getSyncFolder(settingsRepository.get()) ?: run {
            _riderStoreId.value = null
            return false
        }
        val deleted = folder.findFile(RIDER_BACKUP_NAME)?.delete() ?: false
        _riderStoreId.value = null
        return deleted
    }

    /** Read the plain-text online rider id (store_id) from RIDER_BACKUP_NAME, or null. */
    suspend fun readRiderIdFile(): String? {
        val current = settingsRepository.get()
        val folder = getSyncFolder(current) ?: return null
        val file = folder.findFile(RIDER_BACKUP_NAME) ?: return null
        return try {
            context.contentResolver.openInputStream(file.uri)?.use {
                String(it.readBytes(), Charsets.UTF_8).trim()
            }?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            Log.e(TAG, "Could not read rider id file", e)
            null
        }
    }

    /** Outcome of [ensureRiderIdFile]. */
    enum class RiderFileResult {
        /** No folder or no registered rider, nothing to do. */
        SKIPPED,
        /** The file already holds this rider's id. */
        ALREADY_PRESENT,
        /** The file was absent and has now been written with this rider's id. */
        WROTE,
        /** A DIFFERENT rider's id is in the file; left untouched so the caller can warn. */
        MISMATCH,
    }

    /**
     * Ensure the recovery file holds [storeId]. Used at registration / link
     * time so the rider's identity is hardened in the sync folder before
     * anything else can clobber it. Leaves a foreign rider's file untouched
     * and reports [RiderFileResult.MISMATCH] so the caller can warn.
     */
    suspend fun ensureRiderIdFile(storeId: String): RiderFileResult {
        getSyncFolder(settingsRepository.get()) ?: return RiderFileResult.SKIPPED
        return when (readRiderIdFile()) {
            storeId -> RiderFileResult.ALREADY_PRESENT
            null -> if (writeRiderId(storeId)) RiderFileResult.WROTE else RiderFileResult.SKIPPED
            else -> RiderFileResult.MISMATCH
        }
    }

    /** Read settings.json from the folder and apply, keeps current syncFolder/device fields. */
    suspend fun restoreSettings(): Boolean = restoreSettingsFrom(SETTINGS_BACKUP_NAME)

    /** Restore from the named backup file in the sync folder. */
    suspend fun restoreSettingsFrom(fileName: String): Boolean {
        val current = settingsRepository.get()
        val folder = getSyncFolder(current) ?: return false
        val file = folder.findFile(fileName) ?: return false
        val bytes = context.contentResolver.openInputStream(file.uri)?.use { it.readBytes() }
            ?: return false
        return applySettingsFromJson(bytes)
    }

    /**
     * Apply a settings JSON (from a backup file or a Dropbox download) to this
     * phone via [SettingsJson.applyPortable], so the phone keeps its own device +
     * sync bindings. Re-applies language and, if the JSON carries an "alarms"
     * array, replaces the alarm rules. Caller takes any snapshot first.
     */
    suspend fun applySettingsFromJson(bytes: ByteArray): Boolean {
        val current = settingsRepository.get()
        return try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            val restored = SettingsJson.applyPortable(json, current)
            settingsRepository.update(restored)
            applyRestoredLanguage(restored.language)
            // Replace alarm rules wholesale only if the backup contains an
            // "alarms" array. Older backups (pre-v0.4.3) keep the user's
            // current rules untouched.
            if (json.has("alarms")) {
                val rules = AlarmBackupJson.jsonToAlarms(json.optJSONArray("alarms"))
                alarmDao.deleteAll()
                rules.forEach { alarmDao.insert(it.copy(id = 0)) }
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Settings apply failed", e)
            false
        }
    }

    /**
     * Put the restored language into effect, not just into the settings row.
     *
     * Language is the one setting the app does not own: the picker writes the
     * row and hands the tag to the system, which is what actually decides
     * which strings load. A restore wrote the row alone, so the app carried on
     * in whatever language the phone is set to, and the next launch overwrote
     * the restored row to match - the rider's choice arrived and was thrown
     * away, twice over. Reinstall then restore is exactly when the row and the
     * system disagree, since a fresh install has no app locale at all.
     */
    private suspend fun applyRestoredLanguage(tag: String) {
        if (tag.isBlank()) return
        val applied = LocaleHelper.normalizeToSupportedTag(LocaleHelper.current())
        // Setting the same locale again would restart the activity for
        // nothing, and a restore that changes no language should not blink.
        if (applied == tag) return
        withContext(Dispatchers.Main) { LocaleHelper.apply(tag) }
    }

    /**
     * Reset rider configuration to factory defaults. Reuses the file-restore
     * merge with an in-memory [AppSettings] snapshot instead of a backup file:
     * [SettingsJson.stripDeviceBindings] drops the device + sync fields from the
     * factory JSON, so [SettingsJson.fromJson] keeps the rider's current
     * pairings, sync folder and backup history while every other field reverts
     * to its default. Custom alarm rules are cleared (a fresh install ships
     * none). Needs no sync folder, it's a purely local reset.
     */
    suspend fun restoreFactoryDefaults(): Boolean {
        val current = settingsRepository.get()
        return try {
            // Factory reset keeps device bindings (pairings, sync folder) and
            // the live Dropbox link, same as the restore path above.
            settingsRepository.update(SettingsJson.factoryReset(current))
            alarmDao.deleteAll()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Factory reset failed", e)
            false
        }
    }

    /**
     * List every settings backup in the sync folder. The default
     * `eucplanet_settings.json` is always returned first (with [BackupEntry.label]
     * = null), followed by named snapshots sorted by display label. Each
     * carries when it was written, read from the file.
     */
    suspend fun listSettingsBackups(): List<BackupEntry> {
        val current = settingsRepository.get()
        val folder = getSyncFolder(current) ?: return emptyList()
        val out = mutableListOf<BackupEntry>()
        val named = mutableListOf<BackupEntry>()
        folder.listFiles().forEach { doc ->
            val n = doc.name ?: return@forEach
            if (!n.endsWith(".json", ignoreCase = true)) return@forEach
            when {
                n.equals(SETTINGS_BACKUP_NAME, ignoreCase = true) -> {
                    out += BackupEntry(fileName = n, label = null, writtenAt = writtenAt(doc))
                }
                n.startsWith(SETTINGS_BACKUP_PREFIX, ignoreCase = true) &&
                    n.length > SETTINGS_BACKUP_PREFIX.length + SETTINGS_BACKUP_SUFFIX.length -> {
                    val label = n.substring(
                        SETTINGS_BACKUP_PREFIX.length,
                        n.length - SETTINGS_BACKUP_SUFFIX.length
                    )
                    if (label.isNotEmpty()) {
                        named += BackupEntry(fileName = n, label = label, writtenAt = writtenAt(doc))
                    }
                }
            }
        }
        named.sortBy { it.label?.lowercase() }
        return out + named
    }

    /** When a backup file was written: its own stamp, or for a file from
     *  before backups carried one, the time the folder has for it. */
    private fun writtenAt(doc: DocumentFile): Long? {
        val stamp = runCatching {
            context.contentResolver.openInputStream(doc.uri)?.use { input ->
                val head = ByteArray(BackupStamp.HEAD_BYTES)
                val n = input.read(head)
                if (n > 0) BackupStamp.read(String(head, 0, n, Charsets.UTF_8)) else null
            }
        }.getOrNull()
        return stamp ?: runCatching { doc.lastModified() }.getOrNull()?.takeIf { it > 0L }
    }

    /**
     * The recoverable rider identity for this sync folder. The store_id in
     * `eucstats_riderid.txt` is the only thing the app needs to identify the
     * rider on reinstall. The display name and the rest of the profile come
     * from `api.getCard(storeId)` once the rider opts in to restore. Returns
     * null when no folder is configured, no `.txt` file is present, or the
     * file is empty.
     */
    suspend fun findRestorableRider(): RestorableRider? {
        val id = readRiderIdFile() ?: return null
        return RestorableRider(fileName = RIDER_BACKUP_NAME, storeId = id)
    }

    /**
     * Save a timestamped safety copy of the CURRENT settings before a restore
     * that would replace the rider identity, so the previous rider stays
     * recoverable even if the rider taps through the confirm. Best-effort.
     */
    suspend fun snapshotBeforeRestore(): Boolean {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
            .format(java.util.Date())
        return backupSettingsAs(name = "before-restore-$stamp", overwrite = false) == BackupOutcome.Saved
    }

    /** Path-safe sanitiser. Strips anything that isn't [A-Za-z0-9_- ], trims,
     *  collapses whitespace, caps at 32 chars. Empty input returns null so the
     *  caller can show a validation error. */
    fun sanitizeBackupName(raw: String): String? {
        val cleaned = raw.trim()
            .replace(Regex("[^A-Za-z0-9_\\- ]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(32)
        return cleaned.takeIf { it.isNotEmpty() }
    }

    private fun buildBackupFileName(name: String?): String =
        if (name == null) SETTINGS_BACKUP_NAME else "$SETTINGS_BACKUP_PREFIX$name$SETTINGS_BACKUP_SUFFIX"

    /** Initial enqueue of the folder-backup worker. Retries are scheduled by the
     *  worker itself via [scheduleTripUploadAttempt]. */
    fun enqueueTripUpload(settings: AppSettings) {
        if (settings.syncFolderUri == null) return
        scheduleTripUploadAttempt(attempt = 0)
    }

    /** Initial enqueue of the eucstats worker. Retries are scheduled by the worker
     *  itself via [scheduleEucStatsUploadAttempt]. */
    fun enqueueEucStatsUpload() {
        scheduleEucStatsUploadAttempt(attempt = 0)
    }

    /** Schedule the folder worker for [attempt]. attempt=0 fires immediately;
     *  higher attempts use the [delayForAttempt] curve. Always under the same
     *  unique-work name so a fresh enqueue (new trip, manual retry) cancels and
     *  resets the retry chain. */
    fun scheduleTripUploadAttempt(attempt: Int) {
        val data = workDataOf(KEY_ATTEMPT to attempt)
        val request = OneTimeWorkRequestBuilder<TripUploadWorker>()
            .setInputData(data)
            .setInitialDelay(delayForAttempt(attempt), TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UPLOAD_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    /**
     * Reconcile trips left pending, e.g. by an app that was closed mid-sync.
     * Called on cold app start: the worker no-ops when there is no sync folder
     * or nothing pending, so this is cheap to fire every launch and is what
     * catches an upload the rider "closed too early" -- next open, it lands.
     */
    fun reconcilePendingTripUploads() {
        // Not immediate: a job due at once started while the main thread was
        // still busy with start-up, and its onStartJob timed out (an ANR on a
        // slow phone). KEEP leaves a retry chain that is already queued alone.
        val request = OneTimeWorkRequestBuilder<TripUploadWorker>()
            .setInputData(workDataOf(KEY_ATTEMPT to 0))
            .setInitialDelay(10, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UPLOAD_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    /**
     * The cold-start WorkManager calls, off the main thread: the first
     * WorkManager.getInstance builds its database and schedulers.
     */
    fun reconcileOnStart() {
        scope.launch {
            reconcilePendingTripUploads()
            reconcilePendingEucStatsUploads()
            reconcilePendingDropboxSync()
            startPendingUploadWatcher()
        }
    }

    /**
     * Background safety-net: a periodic worker that retries pending trip uploads
     * every [intervalMin] minutes (Android's floor is 15). Unlike the one-time
     * retry chain, WorkManager reschedules periodic work across app death and
     * reboots, so a stranded upload lands even if the rider never reopens the
     * app. The worker itself no-ops when nothing is pending (the rider's "if
     * there is nothing to sync, sleep"). Re-registered with UPDATE whenever the
     * interval setting changes.
     */
    fun schedulePeriodicTripUpload(intervalMin: Int) {
        val request = PeriodicWorkRequestBuilder<TripUploadWorker>(
            intervalMin.coerceAtLeast(15).toLong(), TimeUnit.MINUTES
        ).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_UPLOAD_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    /** Cancel any queued / in-backoff folder-upload work. Used when the rider
     *  unlinks the sync folder so a long-tail retry doesn't sit waiting for a
     *  destination that no longer exists. */
    fun cancelTripUpload() {
        WorkManager.getInstance(context).cancelUniqueWork(UPLOAD_WORK_NAME)
    }

    /** Cancel any queued / in-backoff eucstats-upload work. Used when the rider
     *  toggles leaderboards off, deletes their account, or unlinks the sync
     *  folder (since the rider id lives in that folder). Without this, a retry
     *  waiting in backoff would still fire later and find the
     *  prerequisites gone; cancelling here keeps the trip icons and WorkManager
     *  state in lockstep. */
    fun cancelEucStatsUpload() {
        WorkManager.getInstance(context).cancelUniqueWork(EUCSTATS_UPLOAD_WORK_NAME)
    }

    /**
     * Retry stranded online (eucstats) uploads, e.g. a trip queued when the app
     * was closed too early or whose retry chain ended on a cold-start bail before
     * the rider id had loaded. Mirrors [reconcilePendingTripUploads] for the
     * online path. A short initial delay lets the rider id and settings load so
     * the worker does not immediately no-op. The worker no-ops when nothing is
     * pending or the prerequisites are gone, so this is cheap every launch.
     */
    fun reconcilePendingEucStatsUploads() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<EucStatsUploadWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(KEY_ATTEMPT to 0))
            .setInitialDelay(10, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            EUCSTATS_UPLOAD_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    /**
     * Background safety-net for online (eucstats) uploads, mirroring
     * [schedulePeriodicTripUpload]. Retries queued / failed leaderboard uploads
     * every [intervalMin] minutes (Android floor 15), rescheduled across app
     * death and reboots, so a stranded trip lands even if the rider never
     * reopens the app or rides again. No-ops when nothing is pending.
     */
    fun schedulePeriodicEucStatsUpload(intervalMin: Int) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<EucStatsUploadWorker>(
            intervalMin.coerceAtLeast(15).toLong(), TimeUnit.MINUTES
        ).setConstraints(constraints).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            EUCSTATS_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    /**
     * Push one edited trip to every configured backup, right now, in-process.
     *
     * The rider who renames a trip is looking at the row while it says
     * "Backing up", and that promise used to be handed to WorkManager -
     * which is free to sit on the job for minutes even with the network up
     * (seen on a Pixel: renamed trip parked at "Backing up", JobScheduler
     * holding the job on an unsatisfied network bit, on AC power with wifi).
     * The app is in the foreground with the network right there; use it.
     * The workers stay behind this as the retry net for everything that
     * fails or happens with the app gone.
     *
     * Overwrites the Dropbox copy without asking who changed it last, which
     * is correct here and only here: the rider has just edited this trip on
     * this phone, so this copy is the newest by definition.
     */
    fun pushEditedTripNow(tripId: Long) {
        scope.launch {
            val settings = settingsRepository.get()
            val trip = tripDao.getById(tripId) ?: return@launch
            val file = File(getTripsDir(), trip.fileName)
            if (!file.exists()) return@launch
            if (settings.syncFolderUri != null) {
                val ok = runCatching { withUploadPass { uploadCsv(settings, file) } }
                    .getOrDefault(false)
                tripDao.update((tripDao.getById(tripId) ?: return@launch).copy(
                    uploadStatus = if (ok) 2 else 3,
                    uploadedAt = if (ok) System.currentTimeMillis() else trip.uploadedAt,
                ))
                if (!ok) scheduleTripUploadAttempt(1)
            }
            if (settings.dropboxAccessToken.isNotBlank()) {
                tripDao.setDropboxStatusByName(trip.fileName, 1, null)
                val editedBytes = file.readBytes()
                val sec = dropboxRepository.uploadFileStamped("/trips/${trip.fileName}", editedBytes)
                if (sec != null) {
                    markDropboxSynced(trip.fileName, editedBytes)
                    if (sec > 0L) file.setLastModified(sec * 1000L)
                    tripDao.setDropboxStatusByName(trip.fileName, 2, System.currentTimeMillis())
                } else {
                    tripDao.setDropboxStatusByName(trip.fileName, 3, null)
                    scheduleDropboxSyncAttempt(1)
                }
            }
        }
    }

    /** Initial enqueue of the Dropbox sync worker. Retries reschedule
     *  themselves via [scheduleDropboxSyncAttempt]. Caller should check
     *  the linked state before calling, this is unconditional. */
    fun enqueueDropboxSync() {
        // Do NOT set the pending flag here. This runs on every app start
        // (TripRepository reconcile) whenever Dropbox is linked, so flipping it
        // true flashed the "Syncing trips…" indicator on every open even with
        // nothing to upload. The worker sets the flag from the real needUpload
        // count on its next pass, so a genuine backlog (e.g. a just-finished ride)
        // still surfaces the indicator, and an all-synced state stays quiet.
        scheduleDropboxSyncAttempt(0)
    }

    /**
     * Retry a stranded Dropbox mirror on cold start, a few seconds in so the
     * link token has loaded. Mirrors [reconcilePendingTripUploads] /
     * [reconcilePendingEucStatsUploads] for the Dropbox path, which otherwise
     * only ran on trip finish / manual Sync all and left a trip stranded if its
     * retry chain ended. The worker no-ops when Dropbox is not linked, so this
     * is cheap every launch.
     */
    fun reconcilePendingDropboxSync() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<DropboxSyncWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(KEY_ATTEMPT to 0))
            .setInitialDelay(10, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            DROPBOX_SYNC_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    /**
     * Background safety-net for the Dropbox mirror, mirroring
     * [schedulePeriodicTripUpload]. Re-mirrors local trips every [intervalMin]
     * minutes (Android floor 15), rescheduled across app death, so a stranded
     * upload lands even if the rider never reopens the app. The worker no-ops
     * when Dropbox is not linked or everything is already mirrored.
     */
    fun schedulePeriodicDropboxSync(intervalMin: Int) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<DropboxSyncWorker>(
            intervalMin.coerceAtLeast(15).toLong(), TimeUnit.MINUTES
        ).setConstraints(constraints).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            DROPBOX_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    /**
     * Ask for the Dropbox library to come down, without taking over the screen.
     *
     * For linking, where the rider has just said "bring my trips over" but is
     * still in the middle of setting the app up. The worker does the fetching:
     * it takes what it can in the time it is given, leaves anything the phone
     * already has alone, and comes back for the rest.
     */
    fun requestDropboxPull() {
        scope.launch {
            settingsRepository.update { it.copy(dropboxPullRequested = true) }
            enqueueDropboxSync()
        }
    }

    /**
     * Foreground "Sync all" for Dropbox. Mirrors [startSync] but talks to
     * Dropbox: compare local trips dir against /trips/, prompt the rider
     * on shared file names with the same conflict dialog the SAF sync uses,
     * then upload / download to reconcile. Runs in the app-scoped coroutine
     * so leaving Settings does NOT cancel a half-finished reconcile.
     */
    fun startDropboxSync() {
        if (!_syncRunning.compareAndSet(false, true)) return
        _activeSyncKind.value = SyncConflictKind.DROPBOX
        // A safety net for the pass about to start. Pulling a big library takes
        // the better part of an hour, and the rider will put the phone in a
        // pocket long before that: Android reclaims the app, the coroutine dies
        // mid-loop, and the code that would have scheduled a retry never runs.
        // WorkManager outlives the process, so this is queued up front. If the
        // foreground pass finishes, the worker wakes to nothing left to do.
        scope.launch { settingsRepository.update { it.copy(dropboxPullRequested = true) } }
        scheduleDropboxSyncAttempt(WATCHDOG_ATTEMPT)
        activeSyncJob = scope.launch {
            try {
                // A manual sync is starting: mark trips as pending so the
                // persistent indicator shows until this pass (or the background
                // worker) clears it. runDropboxSync flips it back on a clean pass.
                settingsRepository.update { it.copy(dropboxSyncPending = true) }
                dropboxPassLock.withLock { runDropboxSync() }
            } finally {
                _syncProgress.value = null
                _syncConflictPrompt.value = null
                conflictChoice = null
                _activeSyncKind.value = null
                _syncCancelling.value = false
                _syncRunning.value = false
            }
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /**
     * What goes to Dropbox as settings.json, and what both sides' fingerprints
     * are taken over: the portable settings plus the alarm rules, the same
     * shape as the backup-folder copy, so alarms travel too.
     */
    private suspend fun portableSettingsBytes(s: AppSettings): ByteArray =
        SettingsJson.toJson(SettingsJson.stripDeviceBindings(s)).apply {
            put("alarms", AlarmBackupJson.alarmsToJson(alarmDao.getAll()))
        }.toString().toByteArray(Charsets.UTF_8)

    /**
     * Dropbox's settings.json. [known] is false when it cannot be told whether
     * the file exists: a download returns null for a missing file and for a
     * network blip alike, and treating a blip as "missing" uploaded this phone
     * over the rider's real settings. A listing settles it.
     */
    private class RemoteSettings(val known: Boolean, val bytes: ByteArray?)

    private suspend fun readRemoteSettings(): RemoteSettings {
        dropboxRepository.downloadFile("/settings.json")?.let { return RemoteSettings(true, it) }
        val root = dropboxRepository.listFolder("") ?: return RemoteSettings(false, null)
        val present = root.keys.any { it.equals("settings.json", ignoreCase = true) }
        return RemoteSettings(known = !present, bytes = null)
    }

    /**
     * Follow archives made on another phone. A split, an extend or a delete
     * with "archive" moves the trip on Dropbox into /trips/archive. A phone
     * that still had it then saw a trip Dropbox lacked and uploaded it again,
     * and the ride came back everywhere beside the pieces that replaced it.
     *
     * Of [localOnly] (trip files this phone has and Dropbox's /trips does not),
     * those whose identical copy is in Dropbox's archive are archived here
     * too: the backup-folder copy moves to its archive, then the phone's row
     * and file go. A copy that differs is left alone, so nothing that exists
     * once is dropped. Returns the lowercased names handled.
     */
    suspend fun followDropboxArchive(settings: AppSettings, localOnly: Collection<File>): Set<String> {
        if (localOnly.isEmpty()) return emptySet()
        val archive = dropboxRepository.listFolder("/trips/archive") ?: return emptySet()
        val archivedHash = archive.entries.associate { it.key.lowercase() to it.value.contentHash }
        val handled = HashSet<String>()
        for (file in localOnly) {
            val key = file.name.lowercase()
            val remoteHash = archivedHash[key] ?: continue
            if (remoteHash != DropboxContentHash.of(file.readBytes())) continue
            if (settings.syncFolderUri != null && !archiveInBackupFolder(settings, file.name)) continue
            tripDao.findByFileName(file.name)?.let { tripDao.delete(it) }
            file.delete()
            handled += key
            Log.i(TAG, "${file.name} was archived on another phone; archived here too")
        }
        return handled
    }

    /** Remember [bytes] as the version of [fileName] both sides now hold. */
    suspend fun markDropboxSynced(fileName: String, bytes: ByteArray) {
        tripDao.setDropboxSyncedHash(fileName, DropboxContentHash.of(bytes))
    }

    /** Held by every Dropbox pass, foreground or background, so two never move the same files. */
    val dropboxPassLock = kotlinx.coroutines.sync.Mutex()

    /**
     * The background half of the settings sync: push this phone's settings only
     * when Dropbox's copy has not moved since the last sync, so another phone's
     * edit is never overwritten without the prompt. A Dropbox-side change is left
     * for the foreground sync, which can ask the rider. Returns false only when
     * an upload was due and failed.
     */
    suspend fun pushDropboxSettingsIfOnlyPhoneChanged(): Boolean {
        val settings = settingsRepository.get()
        val remote = readRemoteSettings()
        if (!remote.known) return true
        val payload = portableSettingsBytes(settings)
        val phoneHash = sha256Hex(payload)
        return when (SettingsSyncPolicy.decide(
            phoneHash, remote.bytes?.let { sha256Hex(it) }, settings.dropboxSettingsBaseHash
        )) {
            SettingsSyncAction.UPLOAD ->
                dropboxRepository.uploadFile("/settings.json", payload).also { ok ->
                    if (ok) settingsRepository.update { it.copy(dropboxSettingsBaseHash = phoneHash) }
                }
            SettingsSyncAction.NONE -> {
                settingsRepository.update { it.copy(dropboxSettingsBaseHash = phoneHash) }
                true
            }
            SettingsSyncAction.APPLY, SettingsSyncAction.CONFLICT -> true
        }
    }

    private suspend fun runDropboxSync() {
        val settings = settingsRepository.get()
        if (settings.dropboxAccessToken.isBlank()) {
            _syncResult.value = SyncResult.NoFolder
            return
        }
        dropboxRepository.clearRateLimited()
        val remote = dropboxRepository.listFolder("/trips")
        if (remote == null) {
            // Auth or network failed: same UX as "no folder" since the rider
            // can't act on the sync until they re-link or reconnect.
            _syncResult.value = SyncResult.NoFolder
            return
        }
        val tripsDir = getTripsDir()
        val localFiles = tripsDir.listFiles { f -> f.isFile && f.name.endsWith(".csv", ignoreCase = true) }
            ?.toList().orEmpty()
            .filter { !isHeldFromSync(it.name) }
        val localByLower = localFiles.associateBy { it.name.lowercase() }
        val remoteByLower = remote.keys.associateBy { it.lowercase() }
        val remoteMetaByLower = remote.entries.associate { it.key.lowercase() to it.value }

        // A same-name file is a conflict only when the copies differ. Same name
        // and same size is already synced: neither a conflict nor work.
        val bothNames = remoteByLower.keys intersect localByLower.keys
        // Same name, different size: the copies differ. The fingerprint of the
        // version last synced tells which side moved on, so an edit made on one
        // phone (a rename, a wheel change) transfers without asking the other.
        val syncedHash = tripDao.observeAll().first()
            .associate { it.fileName.lowercase() to it.dropboxSyncedHash }
        val phoneMovedOn = HashSet<String>()
        val dropboxMovedOn = HashSet<String>()
        val conflictKeys = HashSet<String>()
        for (key in bothNames) {
            val local = localByLower.getValue(key)
            val remoteMeta = remoteMetaByLower[key]
            if (local.length() == (remoteMeta?.size ?: -2L)) {
                // Already matching. Remember it, so a later edit on one side is
                // recognised as one-sided instead of asked about.
                if (syncedHash[key] == null && remoteMeta?.contentHash != null &&
                    syncedHash.containsKey(key)) tripDao.setDropboxSyncedHash(local.name, remoteMeta.contentHash)
                continue
            }
            val base = syncedHash[key]
            val remoteHash = remoteMeta?.contentHash
            val localHash = if (base != null) DropboxContentHash.of(local.readBytes()) else null
            when {
                base != null && remoteHash == base && localHash != base -> phoneMovedOn += key
                base != null && localHash == base && remoteHash != base -> dropboxMovedOn += key
                else -> conflictKeys += key
            }
        }
        val remoteOnly = remoteByLower.keys - localByLower.keys
        val archivedElsewhere = followDropboxArchive(
            settings, (localByLower.keys - remoteByLower.keys).mapNotNull { localByLower[it] })
        val localOnly = localByLower.keys - remoteByLower.keys - archivedElsewhere

        // --- Settings (whole-blob, 3-way vs the stored baseline) ---
        val phoneSettingsBytes = portableSettingsBytes(settings)
        val phoneSettingsHash = sha256Hex(phoneSettingsBytes)
        val remoteSettings = readRemoteSettings()
        val remoteSettingsBytes = remoteSettings.bytes
        val remoteSettingsHash = remoteSettingsBytes?.let { sha256Hex(it) }
        var settingsAction = if (!remoteSettings.known) {
            // Could not tell what Dropbox holds: leave settings for the next pass.
            SettingsSyncAction.NONE
        } else {
            SettingsSyncPolicy.decide(
                phoneSettingsHash, remoteSettingsHash, settings.dropboxSettingsBaseHash
            )
        }
        val settingsConflict = settingsAction == SettingsSyncAction.CONFLICT

        val subdirConflicts = countBackupSubdirConflicts(settings)
        val totalConflicts = conflictKeys.size + (if (settingsConflict) 1 else 0) + subdirConflicts
        var choice = SyncChoice.IGNORE
        if (totalConflicts > 0) {
            val deferred = CompletableDeferred<SyncChoice>()
            conflictChoice = deferred
            _syncConflictKind.value = SyncConflictKind.DROPBOX
            _syncConflictFirstSettings.value =
                settingsConflict && settings.dropboxSettingsBaseHash.isEmpty()
            _syncConflictPrompt.value = totalConflicts
            choice = deferred.await()
            _syncConflictPrompt.value = null
            conflictChoice = null
            if (choice == SyncChoice.CANCEL) {
                // Rider aborted at the conflict prompt: clear the pending flag +
                // count so the persistent indicator disappears, and drop the
                // watchdog run, or it would carry on five minutes later with
                // the very transfers the rider just declined.
                WorkManager.getInstance(context).cancelUniqueWork(DROPBOX_SYNC_WORK_NAME)
                settingsRepository.update {
                    it.copy(dropboxSyncPending = false, dropboxPendingCount = 0,
                        dropboxSyncTotal = 0, dropboxPullRequested = false)
                }
                return
            }
        }

        val toUpload = mutableListOf<java.io.File>()
        val toDownload = mutableListOf<String>()
        localOnly.forEach { key -> localByLower[key]?.let { toUpload += it } }
        remoteOnly.forEach { key -> remoteByLower[key]?.let { toDownload += it } }
        phoneMovedOn.forEach { key -> localByLower[key]?.let { toUpload += it } }
        dropboxMovedOn.forEach { key -> remoteByLower[key]?.let { toDownload += it } }
        when (choice) {
            SyncChoice.APP -> conflictKeys.forEach { key -> localByLower[key]?.let { toUpload += it } }
            SyncChoice.FOLDER -> conflictKeys.forEach { key -> remoteByLower[key]?.let { toDownload += it } }
            SyncChoice.IGNORE, SyncChoice.CANCEL -> {}
        }

        // The shared choice resolves the settings conflict too.
        if (settingsConflict) settingsAction = when (choice) {
            SyncChoice.APP -> SettingsSyncAction.UPLOAD
            SyncChoice.FOLDER -> SettingsSyncAction.APPLY
            else -> SettingsSyncAction.NONE // IGNORE / skip
        }

        // Settings go first, right after the decision: deciding now and writing
        // after a library-sized transfer left minutes for another phone to
        // change them in between, and that change would have been overwritten.
        var settingsFailed = false
        when (settingsAction) {
            SettingsSyncAction.UPLOAD -> {
                if (dropboxRepository.uploadFile("/settings.json", phoneSettingsBytes)) {
                    settingsRepository.update { it.copy(dropboxSettingsBaseHash = phoneSettingsHash) }
                } else settingsFailed = true
            }
            SettingsSyncAction.APPLY -> {
                if (remoteSettingsBytes != null) {
                    snapshotBeforeRestore() // best-effort undo point (needs a SAF folder)
                    if (applySettingsFromJson(remoteSettingsBytes)) {
                        settingsRepository.update {
                            it.copy(dropboxSettingsBaseHash = remoteSettingsHash ?: it.dropboxSettingsBaseHash)
                        }
                    } else {
                        // Unreadable on Dropbox. Not "up to date": the pass
                        // reports a failure and the baseline stays put.
                        Log.w(TAG, "Dropbox settings.json could not be applied")
                        settingsFailed = true
                    }
                }
            }
            SettingsSyncAction.NONE -> {
                // Already in sync (or skipped). Advance the baseline so we do not
                // re-flag the same state next pass.
                if (remoteSettingsHash == phoneSettingsHash)
                    settingsRepository.update { it.copy(dropboxSettingsBaseHash = phoneSettingsHash) }
            }
            SettingsSyncAction.CONFLICT -> { /* resolved into UPLOAD/APPLY/NONE above */ }
        }

        val total = toUpload.size + toDownload.size

        var done = 0
        // Count files that could NOT be transferred. The most common cause is the
        // OS cutting the app's network the moment it leaves the foreground: the
        // Dropbox host stops resolving and every upload throws. Previously the
        // result was ignored, so a half-skipped sync still reported "Finished".
        var failed = if (settingsFailed) 1 else 0
        // Only show the determinate "X of Y" bar when there are trips to move.
        // When total is 0 (everything already backed up) it stays on the
        // indeterminate "Checking" state while settings/themes mirror, instead of
        // a meaningless "0 of 0".
        if (total > 0) _syncProgress.value = done to total
        // Seed the pending-count indicator with the trips to upload, then
        // decrement live as each one lands so the count reflects trips remaining.
        settingsRepository.update {
            it.copy(dropboxPendingCount = toUpload.size, dropboxSyncTotal = toUpload.size)
        }

        for (file in toUpload) {
            currentCoroutineContext().ensureActive() // stop cleanly if cancelled
            tripDao.setDropboxStatusByName(file.name, 1, null)
            val uploadBytes = file.readBytes()
            val storedAtSec = dropboxRepository.uploadFileStamped("/trips/${file.name}", uploadBytes)
            if (storedAtSec != null) {
                markDropboxSynced(file.name, uploadBytes)
                if (storedAtSec > 0L) file.setLastModified(storedAtSec * 1000L)
                tripDao.setDropboxStatusByName(file.name, 2, System.currentTimeMillis())
                settingsRepository.update {
                    it.copy(dropboxPendingCount = (it.dropboxPendingCount - 1).coerceAtLeast(0))
                }
            } else {
                tripDao.setDropboxStatusByName(file.name, 3, null)
                failed++
            }
            done++
            _syncProgress.value = done to total
        }

        for (name in toDownload) {
            currentCoroutineContext().ensureActive() // stop cleanly if cancelled
            val bytes = dropboxRepository.downloadFile("/trips/$name")
            if (bytes == null) failed++
            if (bytes != null) {
                val dest = File(tripsDir, name)
                writeWhole(dest, bytes)
                // Carry Dropbox's timestamp on to the file. Without it every
                // trip just pulled down looks like it was written on this phone
                // a moment ago, and the next pass sends the whole library
                // straight back up.
                remoteMetaByLower[name.lowercase()]?.let {
                    dest.setLastModified(it.serverModifiedSec * 1000L)
                }
                // Mirror the SAF path: if the file is not yet known to Room,
                // insert a row so it shows up in the trips list.
                val existing = tripDao.findByFileName(name)
                val meta = parseCsvMeta(dest)
                if (existing == null) {
                    tripDao.insert(TripRecord(
                        startTime = meta.startTime,
                        endTime = meta.endTime,
                        fileName = name,
                        distanceKm = meta.distanceKm,
                        // The file carries the rider's name for it; a downloaded
                        // trip used to arrive nameless and show its date instead.
                        customName = meta.name,
                        wheelMetaJson = meta.wheelJson,
                        // It came from Dropbox, so that is where it already is.
                        dropboxStatus = 2,
                        dropboxUploadedAt = System.currentTimeMillis(),
                        // Mirror it into the backup folder, but only where the
                        // folder has nothing by that name: a download is not the
                        // authority on a file the rider already has there.
                        uploadStatus = if (settings.syncFolderUri != null) 4 else 0,
                    ))
                } else {
                    // The rider reached this file by answering "keep Dropbox's
                    // copy" at the conflict prompt, and the bytes on disk have
                    // just been replaced. The row has to follow, or the list
                    // goes on showing what the old copy said - which is how a
                    // rename made in another tool arrived on the phone and was
                    // still displayed under its old name.
                    tripDao.update(existing.copy(
                        startTime = meta.startTime,
                        endTime = meta.endTime,
                        distanceKm = meta.distanceKm,
                        // A copy with no name in it does not erase one set here.
                        customName = meta.name ?: existing.customName,
                        wheelMetaJson = meta.wheelJson ?: existing.wheelMetaJson,
                        // The backup folder now holds the copy the rider chose
                        // against, so send this one over it.
                        uploadStatus = if (settings.syncFolderUri != null) 1 else existing.uploadStatus,
                    ))
                }
                markDropboxSynced(name, bytes)
            }
            done++
            _syncProgress.value = done to total
        }

        syncBackupSubdirs(settings, choice)

        if (failed == 0) {
            // Only stamp the sync time on a clean pass, so a partial run stays
            // detectable and the next comparison re-uploads what it missed.
            // Clear the pending flag: everything landed, so the persistent
            // "Syncing trips…" indicator disappears.
            settingsRepository.update {
                it.copy(
                    dropboxLastSyncAt = System.currentTimeMillis(),
                    dropboxSyncPending = false,
                    dropboxPendingCount = 0,
                    dropboxSyncTotal = 0,
                )
            }
            // "Synchronized N trips" counts TRIPS only, not the settings.json /
            // themes / overlays mirror - counting those made an all-synced
            // pass that merely refreshed settings report "1 trip". When no trip
            // moved, say "already up to date" instead of "0 trips".
            _syncResult.value =
                if (total == 0) SyncResult.UpToDate else SyncResult.Finished(total)
            if (settings.syncFolderUri != null) enqueueTripUpload(settings)
            settingsRepository.update { it.copy(dropboxPullRequested = false) }
        } else if (dropboxRepository.refused) {
            // Dropbox has cut us off rather than asked us to wait. Coming back
            // in a minute, as an ordinary failure would, is what keeps us cut
            // off - so wait properly. The rider is told the same thing either
            // way: Dropbox is limiting us and their trips are not lost.
            _syncResult.value = SyncResult.RateLimited(total - failed, total)
            settingsRepository.update {
                it.copy(dropboxSyncPending = true, dropboxPendingCount = failed)
            }
            scheduleDropboxSyncAttempt(0, delaySeconds = REFUSED_RETRY_SECONDS)
        } else if (dropboxRepository.rateLimited) {
            // Say which it was. The retry worker still picks the rest up, but
            // the rider is owed the reason their library stopped halfway.
            _syncResult.value = SyncResult.RateLimited(total - failed, total)
            settingsRepository.update {
                it.copy(dropboxSyncPending = true, dropboxPendingCount = failed)
            }
            scheduleDropboxSyncAttempt(0)
        } else {
            // Hand the skipped trips to the retry worker (missing/newer only), so
            // they upload once the network is back instead of being silently lost.
            // No toast: the persistent pending flag + count + indicator cover it,
            // and the worker keeps retrying until every trip lands or the rider
            // cancels.
            settingsRepository.update {
                it.copy(dropboxSyncPending = true, dropboxPendingCount = failed)
            }
            scheduleDropboxSyncAttempt(0)
        }
    }

    /** One side of a themes/ or overlays/ comparison. */
    private class SubdirState(
        val dir: androidx.documentfile.provider.DocumentFile,
        val docs: Map<String, androidx.documentfile.provider.DocumentFile>,
        val plan: FileSyncPlan,
    )

    /**
     * Compare one backup subfolder with Dropbox by content. Only .json files
     * take part: a theme or overlay is JSON, and anything else would be renamed
     * by the provider on the way in and come back every pass. Null when the
     * folder or the listing is out of reach, which must not read as "empty".
     */
    private suspend fun planSubdir(
        folder: androidx.documentfile.provider.DocumentFile, sub: String, create: Boolean,
    ): SubdirState? {
        val dir = folder.findFile(sub)?.takeIf { it.isDirectory }
            ?: (if (create) folder.createDirectory(sub) else null) ?: return null
        val remote = dropboxRepository.listFolder("/$sub") ?: return null
        val docs = dir.listFiles()
            .filter { it.isFile && it.name?.endsWith(".json", ignoreCase = true) == true }
            .associateBy { it.name!! }
        val local = docs.mapValues { (_, doc) ->
            context.contentResolver.openInputStream(doc.uri)?.use { DropboxContentHash.of(it.readBytes()) } ?: ""
        }
        val remoteHashes = remote
            .filterKeys { it.endsWith(".json", ignoreCase = true) }
            .mapValues { it.value.contentHash ?: "size:${it.value.size}" }
        return SubdirState(dir, docs, FileSyncPolicy.decide(local, remoteHashes))
    }

    /**
     * Sync the backup folder's themes/ and overlays/ both ways with Dropbox.
     * Per-file like trips: on one side only -> transfer; same name different
     * content -> conflict, resolved with the shared [choice]. Downloads write
     * into the SAF subfolder, where ThemeStore/OverlayPresetStore read them.
     * @return number of files transferred (not counted as trips).
     */
    private suspend fun syncBackupSubdirs(settings: AppSettings, choice: SyncChoice): Int {
        val folder = getSyncFolder(settings) ?: return 0
        var count = 0
        for (sub in listOf("themes", "overlays")) {
            try {
                val state = planSubdir(folder, sub, create = true) ?: continue
                val plan = state.plan
                suspend fun upload(name: String) {
                    val doc = state.docs[name] ?: return
                    val bytes = context.contentResolver.openInputStream(doc.uri)?.use { it.readBytes() } ?: return
                    if (dropboxRepository.uploadFile("/$sub/$name", bytes)) count++
                }
                plan.upload.forEach { upload(it) }
                val toDownload = plan.download.toMutableList()
                // Conflicts follow the shared choice: APP keeps phone (upload),
                // FOLDER uses Dropbox (download), IGNORE/CANCEL skip.
                when (choice) {
                    SyncChoice.APP -> plan.conflicts.forEach { upload(it) }
                    SyncChoice.FOLDER -> toDownload.addAll(plan.conflicts)
                    else -> {}
                }
                for (name in toDownload) {
                    val bytes = dropboxRepository.downloadFile("/$sub/$name") ?: continue
                    // Replace an existing file in place. Deleting it and
                    // creating it again races the provider, which then names
                    // the new one "name (1).json" beside a missing original.
                    val existing = state.docs[name]
                    val target = existing ?: state.dir.createFile("application/json", name) ?: continue
                    val ok = try {
                        context.contentResolver.openOutputStream(target.uri, "wt")?.use { it.write(bytes); true } ?: false
                    } catch (e: Exception) { false }
                    if (!ok) {
                        // A half-created empty file would look like a conflict next pass and could
                        // overwrite the real Dropbox copy on an APP choice. Remove it so a failed
                        // download simply retries next time.
                        if (existing == null) target.delete()
                        continue
                    }
                    count++
                }
            } catch (e: Exception) {
                android.util.Log.w(TAG, "sync /$sub failed: ${e.message}")
            }
        }
        return count
    }

    /** List both subfolders and count conflicts only (no transfers), so the
     *  ONE prompt can include themes/overlays conflicts before it shows. */
    private suspend fun countBackupSubdirConflicts(settings: AppSettings): Int {
        val folder = getSyncFolder(settings) ?: return 0
        var n = 0
        for (sub in listOf("themes", "overlays")) {
            n += try {
                planSubdir(folder, sub, create = false)?.plan?.conflicts?.size ?: 0
            } catch (e: Exception) {
                android.util.Log.w(TAG, "count /$sub failed: ${e.message}")
                0
            }
        }
        return n
    }

    /**
     * Move a trip's file out of the way on every destination that has it.
     *
     * A trip that was extended into a longer one, split into pieces, or that
     * the rider deleted and meant it, still has its own file in Dropbox and in
     * the backup folder. Both syncs treat a file the phone does not have as one
     * to fetch, so leaving it there hands the trip straight back. Archiving
     * moves it into an "archive" subfolder on each: out of the listings the
     * syncs walk, still the rider's data, and undeletable by us.
     *
     * Order is the whole design. Dropbox goes first because it is the step that
     * needs the network and therefore the step that fails, and failing there
     * has touched nothing yet. The backup folder goes second, and if it fails
     * the Dropbox move is put back, so a half-archived trip never exists. The
     * phone's copy goes last of all: while it is here the rider can try again,
     * and deleting it while a backup still holds the file is what produces a
     * trip that keeps coming back.
     *
     * @return true only when the file is archived everywhere it existed
     */
    suspend fun archiveTripFile(fileName: String): Boolean {
        val settings = settingsRepository.get()
        val moved = if (settings.dropboxAccessToken.isNotBlank()) {
            dropboxRepository.moveFile("/trips/$fileName", "/trips/archive/$fileName")
        } else null
        val folderOk = moved !is MoveOutcome.Failed && archiveInBackupFolder(settings, fileName)
        val decision = ArchivePolicy.decide(moved, folderOk)
        if (decision.rollback && moved is MoveOutcome.Moved) {
            // Best effort: if putting it back also fails, the phone still has
            // the trip and the next sync re-uploads it, so the rider loses
            // nothing either way.
            dropboxRepository.moveFile(moved.toPath, "/trips/$fileName")
        }
        return decision.archived
    }

    /**
     * A name nothing in [archive] is using yet: "trip.csv", then "trip (1).csv".
     *
     * The same shape Dropbox's autorename produces, so a rider looking at the
     * two archives sees the same thing in both.
     */
    private fun freeArchiveName(archive: DocumentFile, fileName: String): String {
        if (archive.findFile(fileName) == null) return fileName
        val stem = fileName.substringBeforeLast('.', fileName)
        val ext = fileName.substringAfterLast('.', "")
        val suffix = if (ext.isEmpty()) "" else ".$ext"
        var n = 1
        while (n < 1000) {
            val candidate = "$stem ($n)$suffix"
            if (archive.findFile(candidate) == null) return candidate
            n++
        }
        return fileName
    }

    /**
     * Archive many trips at once, for "delete all".
     *
     * Same rule as the single-file path - Dropbox first, folder second, and
     * the caller only drops its phone copies for the names that come back -
     * but in batches, because a rider with two thousand trips would otherwise
     * wait out two thousand round trips.
     *
     * All or nothing per destination rather than per file: a batch either goes
     * through or it does not, and a partly-moved batch is put back the same
     * way the single move is.
     *
     * @return the file names that are now archived everywhere they existed
     */
    suspend fun archiveTripFiles(fileNames: List<String>): Set<String> {
        if (fileNames.isEmpty()) return emptySet()
        if (fileNames.size == 1) {
            return if (archiveTripFile(fileNames.first())) fileNames.toSet() else emptySet()
        }
        val settings = settingsRepository.get()
        val dropboxLinked = settings.dropboxAccessToken.isNotBlank()
        if (dropboxLinked) {
            val pairs = fileNames.map { "/trips/$it" to "/trips/archive/$it" }
            if (!dropboxRepository.moveFilesBatch(pairs)) {
                // A batch that reports failure may still have moved some of it:
                // the job runs on Dropbox's side and the answer can be lost on
                // the way back. Ask for the reverse before giving up, so the
                // two sides cannot be left disagreeing. Entries that never
                // moved simply are not found, which the batch tolerates.
                dropboxRepository.moveFilesBatch(
                    fileNames.map { "/trips/archive/$it" to "/trips/$it" }
                )
                return emptySet()
            }
        }
        val accepted = fileNames.filterTo(HashSet()) { archiveInBackupFolder(settings, it) }
        val (done, putBack) = ArchivePolicy.decideBatch(fileNames, dropboxOk = true, folderAccepted = accepted)
        if (dropboxLinked && putBack.isNotEmpty()) {
            // Whatever the folder would not take goes back to /trips, so the
            // two sides never disagree about where a trip lives.
            dropboxRepository.moveFilesBatch(putBack.map { "/trips/archive/$it" to "/trips/$it" })
        }
        return done
    }

    /**
     * Move [fileName] into trips/archive inside the backup folder.
     *
     * Trips live in the folder's trips/ subdirectory, the same place
     * listFolderTripNames and downloadCsv read them from, so the archive sits
     * beside them rather than at the root next to themes/ and overlays/.
     *
     * @return true when the file was moved, or when there was nothing to move
     */
    private fun archiveInBackupFolder(settings: AppSettings, fileName: String): Boolean {
        val tripsDir = getSyncFolder(settings)
            ?.findFile(TRIPS_SUBFOLDER)?.takeIf { it.isDirectory }
            ?: return true
        return try {
            // Shared storage ignores case and the folder may spell the name
            // its own way ("Inmotion_V14" for the app's "inmotion_v14").
            // findFile matches exactly, so such a copy read as "nothing to
            // move", stayed in the folder, and the next sync brought the
            // deleted trip back.
            val doc = (tripsDir.findFile(fileName)
                ?: tripsDir.listFiles().firstOrNull { it.name.equals(fileName, ignoreCase = true) })
                ?.takeIf { it.isFile } ?: return true
            val archive = tripsDir.findFile("archive")?.takeIf { it.isDirectory }
                ?: tripsDir.createDirectory("archive") ?: return false
            // An archive never destroys: a name already in there is an earlier
            // ride the rider archived, and a second one of the same name - the
            // same library restored and cleared again - has to sit beside it,
            // not on top of it. Dropbox does this for us with autorename; here
            // it has to be worked out, so the two sides behave the same way.
            val free = freeArchiveName(archive, fileName)
            // A provider-side move is a rename: no bytes read, no bytes
            // written. Only usable when the name is untaken, since the move
            // cannot rename as it goes. Every provider is allowed to refuse it,
            // so the copy below stays as the fallback.
            if (free == fileName) {
                val moved = runCatching {
                    android.provider.DocumentsContract.moveDocument(
                        context.contentResolver, doc.uri, tripsDir.uri, archive.uri
                    )
                }.getOrNull()
                if (moved != null) return true
            }
            val bytes = context.contentResolver.openInputStream(doc.uri)?.use { it.readBytes() }
                ?: return false
            val dest = archive.createFile("text/csv", free) ?: return false
            val wrote = runCatching {
                context.contentResolver.openOutputStream(dest.uri, "wt")?.use { it.write(bytes) }
                true
            }.getOrDefault(false)
            if (wrote) doc.delete() else false
        } catch (e: Exception) {
            Log.w(TAG, "archive in backup folder failed for $fileName: ${e.message}")
            false
        }
    }

    fun scheduleDropboxSyncAttempt(attempt: Int, delaySeconds: Long? = null) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val data = workDataOf(KEY_ATTEMPT to attempt)
        val request = OneTimeWorkRequestBuilder<DropboxSyncWorker>()
            .setConstraints(constraints)
            .setInputData(data)
            .setInitialDelay(delaySeconds ?: delayForAttempt(attempt), TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            DROPBOX_SYNC_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun cancelDropboxSync() {
        WorkManager.getInstance(context).cancelUniqueWork(DROPBOX_SYNC_WORK_NAME)
    }

    /**
     * Rider tapped Cancel on the persistent "Syncing trips…" indicator: stop
     * retrying the Dropbox mirror entirely. Cancels the background retry worker,
     * cancels a running manual Dropbox reconcile if one is in flight, and clears
     * the pending flag so the indicator disappears. Trips that were pending stay
     * local until the next sync; nothing is lost.
     */
    fun stopDropboxSync() {
        WorkManager.getInstance(context).cancelUniqueWork(DROPBOX_SYNC_WORK_NAME)
        if (_activeSyncKind.value == SyncConflictKind.DROPBOX) cancelActiveSync()
        scope.launch {
            settingsRepository.update {
                it.copy(dropboxSyncPending = false, dropboxPendingCount = 0, dropboxSyncTotal = 0)
            }
        }
    }

    /** Clear pending / failed eucstats statuses for every trip. Used by the
     *  toggle-off and folder-unlink paths so the orange / red cloud icons stop
     *  appearing for trips that no longer have a path to upload. Status=2
     *  trips (already on the leaderboard) are preserved. */
    suspend fun resetUnfinishedEucstatsRows() {
        tripDao.resetUnfinishedEucstatsStatuses()
    }

    /** Clear ALL non-zero eucstats statuses, including the green ticks for
     *  previously-uploaded trips. Used only by the account-delete path: the
     *  server has nothing for this rider anymore so even status=2 is
     *  misleading. */
    suspend fun resetAllEucstatsRows() {
        tripDao.resetAllEucstatsStatuses()
    }

    /** Schedule the eucstats worker for [attempt]. See [scheduleTripUploadAttempt]
     *  for semantics; this one also carries the CONNECTED network constraint. */
    fun scheduleEucStatsUploadAttempt(attempt: Int) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val data = workDataOf(KEY_ATTEMPT to attempt)
        val request = OneTimeWorkRequestBuilder<EucStatsUploadWorker>()
            .setConstraints(constraints)
            .setInputData(data)
            .setInitialDelay(delayForAttempt(attempt), TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            EUCSTATS_UPLOAD_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    /**
     * List CSV filenames in the trips subfolder. Returns null if the folder
     * is unavailable, empty list if the folder exists but has no trips yet.
     */
    fun listFolderTripNames(settings: AppSettings): List<String>? =
        listFolderTripSizes(settings)?.keys?.toList()

    /**
     * Delete the renamed duplicates a case mismatch used to leave in the
     * backup folder's trips, see [RenamedCopyCleanup]. Names and sizes come
     * from one provider query, and files are only read when a "(N)" copy has a
     * same-sized candidate, so a clean folder costs one listing. Returns how
     * many copies went.
     */
    fun removeRenamedTripCopies(settings: AppSettings): Int {
        val root = getSyncFolder(settings) ?: return 0
        val trips = root.findFile(TRIPS_SUBFOLDER) ?: return 0
        val resolver = context.contentResolver
        val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
            trips.uri, android.provider.DocumentsContract.getDocumentId(trips.uri))
        val ids = HashMap<String, String>()
        val entries = mutableListOf<RenamedCopyCleanup.Entry>()
        try {
            resolver.query(children, arrayOf(
                android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                android.provider.DocumentsContract.Document.COLUMN_SIZE,
            ), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    if (!name.endsWith(".csv", ignoreCase = true)) continue
                    ids[name] = c.getString(0)
                    entries += RenamedCopyCleanup.Entry(name, c.getLong(2))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not list the trips folder for duplicates", e)
            return 0
        }
        fun uriOf(name: String) =
            android.provider.DocumentsContract.buildDocumentUriUsingTree(trips.uri, ids.getValue(name))
        fun bytes(name: String) = resolver.openInputStream(uriOf(name))?.use { it.readBytes() }
        val doomed = RenamedCopyCleanup.plan(entries) { a, b ->
            val x = bytes(a.name); x != null && x.contentEquals(bytes(b.name))
        }
        var removed = 0
        for (name in doomed) {
            val ok = try {
                android.provider.DocumentsContract.deleteDocument(resolver, uriOf(name))
            } catch (e: Exception) { false }
            if (ok) removed++
        }
        if (removed > 0) Log.i(TAG, "Removed $removed duplicate trip copies from the backup folder")
        return removed
    }

    /** CSV name -> byte size for the trips subfolder, in one directory walk.
     *  Sizes are what tell an already-backed-up trip from a conflict: same
     *  name, different bytes means the two sides disagree and neither may be
     *  overwritten without the rider choosing. */
    fun listFolderTripSizes(settings: AppSettings): Map<String, Long>? {
        val root = getSyncFolder(settings) ?: return null
        val trips = root.findFile(TRIPS_SUBFOLDER) ?: return emptyMap()
        return listTripSizesInOneQuery(trips) ?: listTripSizesFileByFile(trips)
    }

    /**
     * Name and size of every trip file, from one query to the storage
     * provider. Null when the provider would not answer it, and the caller
     * asks file by file as before.
     *
     * Asking file by file is three calls to the provider for each file (its
     * name, whether it is a file, its size), so a library of a few hundred
     * trips was about a thousand calls, on every backup pass.
     */
    internal fun listTripSizesInOneQuery(trips: DocumentFile): Map<String, Long>? {
        val doc = android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME
        val size = android.provider.DocumentsContract.Document.COLUMN_SIZE
        val mime = android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE
        return try {
            val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
                trips.uri, android.provider.DocumentsContract.getDocumentId(trips.uri))
            context.contentResolver.query(children, arrayOf(doc, size, mime), null, null, null)?.use { c ->
                val out = LinkedHashMap<String, Long>()
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    // A file, as DocumentFile.isFile means it: it has a type
                    // and the type is not "folder".
                    val type = c.getString(2)
                    if (type.isNullOrEmpty() ||
                        type == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) continue
                    if (!name.endsWith(".csv", ignoreCase = true)) continue
                    // No size given reads as 0, as DocumentFile.length() does.
                    out[name] = if (c.isNull(1)) 0L else c.getLong(1)
                }
                out
            }
        } catch (e: Exception) {
            Log.w(TAG, "One-query listing of the trips folder failed, asking file by file", e)
            null
        }
    }

    /** The same listing asked file by file. Slow, but every provider answers it. */
    internal fun listTripSizesFileByFile(trips: DocumentFile): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        for (doc in trips.listFiles()) {
            val name = doc.name ?: continue
            if (doc.isFile && name.endsWith(".csv", ignoreCase = true)) out[name] = doc.length()
        }
        return out
    }

    /** Debug check: both listings of the configured folder, timed. */
    internal fun timeFolderListings(settings: AppSettings): String {
        val root = getSyncFolder(settings) ?: return "no folder"
        val trips = root.findFile(TRIPS_SUBFOLDER) ?: return "no trips subfolder"
        val t0 = System.nanoTime()
        val slow = listTripSizesFileByFile(trips)
        val t1 = System.nanoTime()
        val fast = listTripSizesInOneQuery(trips)
        val t2 = System.nanoTime()
        return "entries=${slow.size} file_by_file_ms=${(t1 - t0) / 1_000_000} one_query_ms=${(t2 - t1) / 1_000_000} same=${fast == slow}"
    }

    /**
     * Serialises folder-upload passes.
     *
     * The one-time upload worker and the periodic one are separate unique work
     * names, so WorkManager is free to run both at once, and both walk the same
     * pending list. Two passes creating the same file is not a harmless race:
     * the document provider renames the loser rather than refusing it, leaving
     * "trip (1).csv" beside the real backup. They share a process, so a lock is
     * all it takes.
     */
    private val uploadPassLock = kotlinx.coroutines.sync.Mutex()

    suspend fun <T> withUploadPass(block: suspend () -> T): T =
        uploadPassLock.withLock { block() }

    /**
     * Write [bytes] to [dest] all at once. A trip cut off mid-write by the app
     * being killed carries a fresh timestamp, so the next pass took it for a
     * newer local edit and uploaded it over the good copy. Written beside it
     * first, then renamed, it is either the whole file or not there.
     */
    private fun writeWhole(dest: File, bytes: ByteArray) {
        val part = File(dest.parentFile, dest.name + ".part")
        part.writeBytes(bytes)
        if (!part.renameTo(dest)) {
            dest.delete()
            if (!part.renameTo(dest)) throw java.io.IOException("Could not write ${dest.name}")
        }
    }

    /** Copy a folder CSV into destFile. */
    fun downloadCsv(settings: AppSettings, fileName: String, destFile: File): Boolean {
        val root = getSyncFolder(settings) ?: return false
        val trips = root.findFile(TRIPS_SUBFOLDER) ?: return false
        val src = trips.findFile(fileName) ?: return false
        return try {
            context.contentResolver.openInputStream(src.uri)?.use { input ->
                destFile.outputStream().use { out -> input.copyTo(out) }
            } ?: return false
            true
        } catch (e: Exception) {
            Log.e(TAG, "Download failed for $fileName", e)
            false
        }
    }

    /**
     * Write a single CSV file to trips subfolder, returning true on success.
     * Called from the worker.
     */
    fun uploadCsv(
        settings: AppSettings,
        localFile: java.io.File,
        /** Leave a file of the same name alone instead of replacing it. Set for
         *  trips that came down from Dropbox: the folder's copy may be a
         *  different version and is not ours to overwrite unasked. */
        skipIfPresent: Boolean = false,
        /**
         * The names the folder already held when the pass started, if the
         * caller has them.
         *
         * findFile lists the whole directory to answer one question, so a
         * caller looping over a library pays that once per trip: with 2000
         * trips backed up it slowed to eight files a minute and got slower as
         * the folder filled. A caller that already enumerated the folder can
         * hand the names over, and the common case - a name the folder does
         * not have - then costs nothing. Keyed by the lowercased name, valued
         * by the folder's own spelling: shared storage ignores case, so a trip
         * the app spells "inmotion_v14" IS the folder's "Inmotion_V14", and
         * treating it as missing made the provider add "(1)", "(2)"... on
         * every pass until it refused at 32.
         */
        knownNames: Map<String, String>? = null,
    ): Boolean {
        val root = getSyncFolder(settings) ?: return false
        val tripsFolder = root.findFile(TRIPS_SUBFOLDER)
            ?: root.createDirectory(TRIPS_SUBFOLDER)
            ?: return false
        return try {
            val folderSpelling = knownNames?.get(localFile.name.lowercase())
            val knownHas = knownNames?.let { folderSpelling != null }
            // Nothing to do, and the caller's listing already proves it. Going
            // to the folder to confirm costs a full directory listing, which is
            // the whole reason mirroring a restored library crawled: most of
            // those trips are already backed up.
            if (knownHas == true && skipIfPresent) return true
            val existing = when {
                knownHas == false -> null
                folderSpelling != null -> tripsFolder.findFile(folderSpelling)
                else -> tripsFolder.listFiles().firstOrNull { it.name.equals(localFile.name, ignoreCase = true) }
            }
            if (existing != null && skipIfPresent) return true
            existing?.delete()
            val dest = tripsFolder.createFile("text/csv", localFile.name) ?: return false
            context.contentResolver.openOutputStream(dest.uri)?.use { out ->
                localFile.inputStream().use { it.copyTo(out) }
            } ?: return false
            true
        } catch (e: Exception) {
            Log.e(TAG, "Upload failed for ${localFile.name}", e)
            false
        }
    }
}

/**
 * Alarm rules as they travel inside the settings backup. Kept outside
 * [SyncManager] so a JVM test can round-trip a rule without building the
 * whole manager. Every [AlarmRule] field except the row id must appear in
 * BOTH halves; the drift-guard test fails on the first one that does not.
 */
internal object AlarmBackupJson {
    fun alarmsToJson(rules: List<AlarmRule>): JSONArray = JSONArray().apply {
        rules.forEach { r ->
            put(JSONObject().apply {
                put("name", r.name)
                put("enabled", r.enabled)
                put("sortOrder", r.sortOrder)
                put("metric", r.metric)
                put("comparator", r.comparator)
                put("threshold", r.threshold.toDouble())
                put("beepEnabled", r.beepEnabled)
                put("beepFrequency", r.beepFrequency)
                put("beepDurationMs", r.beepDurationMs)
                put("beepCount", r.beepCount)
                put("beepModulation", r.beepModulation)
                put("beepGapMs", r.beepGapMs)
                put("beepTransitionPct", r.beepTransitionPct)
                put("beepWaveform", r.beepWaveform)
                put("beepEffect", r.beepEffect)
                put("beepVolume", r.beepVolume)
                put("beepVolumeModulation", r.beepVolumeModulation)
                put("beepModulationReachPct", r.beepModulationReachPct)
                put("beepVolumeReachPct", r.beepVolumeReachPct)
                put("voiceEnabled", r.voiceEnabled)
                put("voiceText", r.voiceText)
                put("vibrateEnabled", r.vibrateEnabled)
                put("vibrateDurationMs", r.vibrateDurationMs)
                put("vibrateTarget", r.vibrateTarget)
                put("cooldownSeconds", r.cooldownSeconds)
                put("repeatWhileActive", r.repeatWhileActive)
                put("leadTimeMs", r.leadTimeMs)
                r.wheelAddress?.let { put("wheelAddress", it) }
                r.wheelName?.let { put("wheelName", it) }
            })
        }
    }

    fun jsonToAlarms(arr: JSONArray?): List<AlarmRule> {
        if (arr == null) return emptyList()
        val out = mutableListOf<AlarmRule>()
        val default = AlarmRule()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out += AlarmRule(
                name = o.optString("name", default.name),
                enabled = o.optBoolean("enabled", default.enabled),
                sortOrder = o.optInt("sortOrder", default.sortOrder),
                metric = o.optString("metric", default.metric),
                comparator = o.optString("comparator", default.comparator),
                threshold = o.optDouble("threshold", default.threshold.toDouble()).toFloat(),
                beepEnabled = o.optBoolean("beepEnabled", default.beepEnabled),
                beepFrequency = o.optInt("beepFrequency", default.beepFrequency),
                beepDurationMs = o.optInt("beepDurationMs", default.beepDurationMs),
                beepCount = o.optInt("beepCount", default.beepCount),
                beepModulation = o.optInt("beepModulation", default.beepModulation),
                beepGapMs = o.optInt("beepGapMs", default.beepGapMs),
                // Absent in backups written before the timbre controls: entity defaults.
                beepTransitionPct = o.optInt("beepTransitionPct", default.beepTransitionPct),
                beepWaveform = o.optInt("beepWaveform", default.beepWaveform),
                beepEffect = o.optInt("beepEffect", default.beepEffect),
                beepVolume = o.optInt("beepVolume", default.beepVolume),
                beepVolumeModulation = o.optInt("beepVolumeModulation", default.beepVolumeModulation),
                beepModulationReachPct = o.optInt("beepModulationReachPct", default.beepModulationReachPct),
                beepVolumeReachPct = o.optInt("beepVolumeReachPct", default.beepVolumeReachPct),
                voiceEnabled = o.optBoolean("voiceEnabled", default.voiceEnabled),
                voiceText = o.optString("voiceText", default.voiceText),
                vibrateEnabled = o.optBoolean("vibrateEnabled", default.vibrateEnabled),
                vibrateDurationMs = o.optInt("vibrateDurationMs", default.vibrateDurationMs),
                vibrateTarget = o.optString("vibrateTarget", default.vibrateTarget),
                cooldownSeconds = o.optInt("cooldownSeconds", default.cooldownSeconds),
                repeatWhileActive = o.optBoolean("repeatWhileActive", default.repeatWhileActive),
                leadTimeMs = o.optInt("leadTimeMs", default.leadTimeMs),
                // Absent in older backups -> null -> the classic any-wheel rule.
                wheelAddress = o.optString("wheelAddress").takeIf { it.isNotEmpty() },
                wheelName = o.optString("wheelName").takeIf { it.isNotEmpty() }
            )
        }
        return out
    }
}

/**
 * Result of a settings-backup attempt. [AlreadyExists] is only ever returned
 * when the caller asked not to overwrite.
 */
sealed interface BackupOutcome {
    data object Saved : BackupOutcome
    data object AlreadyExists : BackupOutcome
    data object Failed : BackupOutcome
}

/**
 * One row in the restore picker. [label] = null is the default backup
 * (`eucplanet_settings.json`); non-null is the rider-supplied snapshot name.
 */
data class BackupEntry(
    val fileName: String,
    val label: String?,
    val isFactory: Boolean = false,
    /** When the file was written, epoch ms; null when it cannot be told. */
    val writtenAt: Long? = null,
)

/**
 * The rider id found in the sync folder's eucstats_riderid.txt. Used to
 * offer "restore your existing rider" when a sync folder is linked.
 */
data class RestorableRider(val fileName: String, val storeId: String)
