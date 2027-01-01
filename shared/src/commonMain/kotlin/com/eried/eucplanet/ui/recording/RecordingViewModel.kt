package com.eried.eucplanet.ui.recording

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.eried.eucplanet.data.model.TripRecord
import com.eried.eucplanet.data.repository.DropboxRepository
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.repository.WheelRepository
import com.eried.eucplanet.platform.FormUrl
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.resources.*
import com.eried.eucplanet.util.TripCsv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How long a freshly made trip stays flashed in the list. */
private const val HIGHLIGHT_MS = 3_000L

class RecordingViewModel(
    private val tripRepository: RecordingTrips,
    private val wheelRepository: WheelRepository,
    private val settingsRepository: SettingsRepository,
    private val online: RecordingOnline,
    private val dropboxRepository: DropboxRepository,
    private val platform: RecordingPlatform,
) : ViewModel() {

    companion object {
        private const val TAG = "RecordingVM"
    }

    private val _onlineRetryRunning = MutableStateFlow(false)
    val onlineRetryRunning: StateFlow<Boolean> = _onlineRetryRunning.asStateFlow()

    /**
     * Foreground retry of any pending / failed online uploads. Mirrors the Settings
     * "Sync all" path so a tap on the orange or red cloud icon actually does
     * something now instead of just enqueueing a WorkManager job that the OS may
     * defer for minutes. A background worker is still enqueued as a safety net.
     */
    fun retryOnlineUploads() {
        if (_onlineRetryRunning.value) return
        viewModelScope.launch {
            _onlineRetryRunning.value = true
            try {
                val settings = settingsRepository.get()
                // Prereqs gone since the icon was shown (unlinked, deleted,
                // folder lost). Don't attempt the upload and don't relight the
                // worker safety net, it would just bail at the gate anyway.
                if (!settings.onlineUploadEnabled || !online.riderLinked) {
                    _toasts.send(platform.text(Res.string.online_upload_sync_nothing))
                    return@launch
                }
                _toasts.send(platform.text(Res.string.online_status_pending))
                val result = online.syncPendingNow()
                val msg = when {
                    result.total == 0 -> platform.text(Res.string.online_upload_sync_nothing)
                    result.allFailed -> platform.text(Res.string.online_status_failed)
                    else -> platform.text(Res.string.online_upload_sync_done, result.uploaded)
                }
                _toasts.send(msg)
                // Background safety net for the next network change. Skipped when
                // we early-bailed above so we don't queue work doomed to no-op.
                online.enqueueUpload(settings)
            } finally {
                _onlineRetryRunning.value = false
            }
        }
    }

    val recording: StateFlow<Boolean> = tripRepository.recording

    val speedUnit: StateFlow<String> = settingsRepository.settings
        .map { com.eried.eucplanet.util.Units.effectiveSpeedUnit(it) }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, "kmh")

    val distanceUnit: StateFlow<String> = settingsRepository.settings
        .map { com.eried.eucplanet.util.Units.effectiveDistanceUnit(it) }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, "km")

    /** Whether a backup folder is set, so a row only reports on destinations
     *  the rider actually has: a cloud that can never go green because nothing
     *  was configured is just a complaint. Dropbox already has [dropboxLinked]
     *  below. */
    val folderConfigured: StateFlow<Boolean> = settingsRepository.settings
        .map { it.syncFolderUri != null }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)

    /**
     * Whether there are backup copies for the archive choice to act on:
     * Dropbox linked, or a backup folder chosen. With neither, the row would
     * offer to do something to files that do not exist.
     */
    val canArchiveTrips: StateFlow<Boolean> = settingsRepository.settings
        .map { it.hasTripBackup }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)

    val tempUnit: StateFlow<String> = settingsRepository.settings
        .map { com.eried.eucplanet.util.Units.effectiveTempUnit(it) }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, "C")

    // Which side the route map docks on in the landscape trip-detail split.
    val tripMapSide: StateFlow<String> = settingsRepository.settings
        .map { it.tripMapSide }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, "LEFT")

    // The rider's Trip-details base map pick (LIGHT / DARK / SAT), persisted so it
    // sticks across restarts. Blank = follow the active theme's luminance default.
    val tripMapType: StateFlow<String> = settingsRepository.settings
        .map { it.tripMapType }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, "")

    /** Remembers the Trip-details base map style across restarts. */
    fun setTripMapType(type: String) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(tripMapType = type) }
        }
    }

    // Trip Details customizer state, driven by the Customize sheet on that screen.
    // Both are stored compactly as CSV in settings; here they are parsed into the
    // shapes the screen consumes.
    val tripHiddenTiles: StateFlow<Set<String>> = settingsRepository.settings
        .map { csvToList(it.tripHiddenTiles).toSet() }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptySet())

    val tripTileOrder: StateFlow<List<String>> = settingsRepository.settings
        .map { csvToList(it.tripTileOrder) }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyList())

    val tripChartOrder: StateFlow<List<String>> = settingsRepository.settings
        .map { csvToList(it.tripChartOrder) }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyList())

    val tripHiddenCharts: StateFlow<Set<String>> = settingsRepository.settings
        .map { csvToList(it.tripHiddenCharts).toSet() }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptySet())

    /** Samples averaged by the smoothed graphs. Trips log at about 1 Hz, so this
     *  reads as seconds. Clamped by its AdvancedSpec range. */
    val smoothingWindowSamples: StateFlow<Int> = settingsRepository.settings
        .map { it.smoothingWindowSamples }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, 10)

    /** Extra graphs the rider switched on. Empty = the original six only. */
    val tripExtraCharts: StateFlow<Set<String>> = settingsRepository.settings
        .map { csvToList(it.tripExtraCharts).toSet() }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptySet())

    /** Metrics on the combined graph. Empty = the default pick. */
    val tripCombinedCharts: StateFlow<List<String>> = settingsRepository.settings
        .map { csvToList(it.tripCombinedCharts) }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyList())

    /** Extra stat tiles the rider switched on (start battery, energy, consumption).
     *  Empty = the original tiles only. */
    val tripExtraTiles: StateFlow<Set<String>> = settingsRepository.settings
        .map { csvToList(it.tripExtraTiles).toSet() }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptySet())

    /** Show or hide a stat tile, persisting the compact hidden-keys CSV. */
    fun setTileHidden(key: String, hidden: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { s ->
                val cur = csvToList(s.tripHiddenTiles).toMutableSet()
                if (hidden) cur.add(key) else cur.remove(key)
                s.copy(tripHiddenTiles = cur.joinToString(","))
            }
        }
    }

    /** Show or hide a graph (or the pinned "extra" details block), persisting
     *  the compact hidden-keys CSV. Kept separate from the tile set because
     *  chart and tile keys overlap. */
    fun setChartHidden(key: String, hidden: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { s ->
                val cur = csvToList(s.tripHiddenCharts).toMutableSet()
                if (hidden) cur.add(key) else cur.remove(key)
                s.copy(tripHiddenCharts = cur.joinToString(","))
            }
        }
    }

    /** Switch an opt-in extra graph on or off. Separate from the hidden-keys CSV
     *  because these start OFF: that set records only what was hidden, so it
     *  cannot express "new, and off until asked for". */
    fun setExtraChart(key: String, enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { s ->
                val cur = csvToList(s.tripExtraCharts).toMutableSet()
                if (enabled) cur.add(key) else cur.remove(key)
                s.copy(tripExtraCharts = cur.joinToString(","))
            }
        }
    }

    /** Switch an opt-in extra stat tile on or off. Same inverted store as
     *  [setExtraChart]: these ship OFF, so the set records only what was
     *  switched ON. */
    fun setExtraTile(key: String, enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { s ->
                val cur = csvToList(s.tripExtraTiles).toMutableSet()
                if (enabled) cur.add(key) else cur.remove(key)
                s.copy(tripExtraTiles = cur.joinToString(","))
            }
        }
    }

    /** Persist the metrics the rider picked for the combined graph. */
    fun setCombinedCharts(keys: List<String>) {
        viewModelScope.launch {
            settingsRepository.update { s -> s.copy(tripCombinedCharts = keys.joinToString(",")) }
        }
    }

    /** Persist the rider's stat-tile display order as a compact CSV of tile keys. */
    fun setTileOrder(order: List<String>) {
        viewModelScope.launch {
            settingsRepository.update { s -> s.copy(tripTileOrder = order.joinToString(",")) }
        }
    }

    /** Persist the rider's chart display order as a compact CSV of chart keys. */
    fun setChartOrder(order: List<String>) {
        viewModelScope.launch {
            settingsRepository.update { s -> s.copy(tripChartOrder = order.joinToString(",")) }
        }
    }

    /** Restore the Trip Details layout to defaults: clears the seven customizer
     *  settings, so nothing stays hidden, switched on or reordered. */
    fun resetTripLayout() {
        viewModelScope.launch {
            settingsRepository.update { s ->
                s.copy(
                    tripHiddenTiles = "",
                    tripHiddenCharts = "",
                    tripExtraCharts = "",
                    tripCombinedCharts = "",
                    tripExtraTiles = "",
                    tripTileOrder = "",
                    tripChartOrder = "",
                )
            }
        }
    }

    private fun csvToList(csv: String): List<String> =
        csv.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * Id of the just-stopped trip waiting out the discard grace window (Advanced,
     * 15 s by default). Its row shows the pending dots instead of the cloud. Tapping
     * delete on that row goes through the regular confirmation dialog;
     * TripRepository.deleteTrip cancels the pending grace if the deleted trip is
     * the pending one.
     */
    val pendingTripId: StateFlow<Long?> = tripRepository.pendingTripId

    // Current GPS fix as (lat, lon) pair so the trip detail screen can animate a live marker.
    val liveLocation: StateFlow<LatLon?> = tripRepository.currentLocation
        .map { loc -> loc?.let { LatLon(it.latitude, it.longitude) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // True while the given trip is the one currently being recorded.
    fun isTripLiveRecording(trip: TripRecord): StateFlow<Boolean> =
        tripRepository.currentTripId
            .map { it != null && it == trip.id }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    val trips: StateFlow<List<TripRecord>> = tripRepository.allTrips
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Live label uses GPS-accumulated distance (same source the saved trip
    // distance uses at finalize), with the wheel's tripDistance as a fallback
    // only when GPS hasn't moved yet. Without this the label would freeze /
    // snap on BLE drop or wheel power-cycle while the time keeps ticking.
    val liveTripDistanceKm: StateFlow<Float> = kotlinx.coroutines.flow.combine(
        tripRepository.liveGpsDistanceKm,
        wheelRepository.wheelData.map { it.tripDistance }
    ) { gps, wheel -> if (gps > 0f) gps else wheel }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0f)

    val gpsFix: StateFlow<Boolean> = tripRepository.currentLocation
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val _locationPermissionGranted = MutableStateFlow(hasLocationPermission())
    val locationPermissionGranted: StateFlow<Boolean> = _locationPermissionGranted.asStateFlow()

    // Transient strings the ViewModel wants to surface as a snackbar (auto-stop
    // warning, etc.). The screen collects this flow once and pipes each emission
    // into its local SnackbarHostState. Replaces the previous native Toast that
    // sat behind the keyboard when triggered from a focused field.
    private val _toasts = Channel<String>(capacity = Channel.BUFFERED)
    val toasts: Flow<String> = _toasts.receiveAsFlow()

    private fun hasLocationPermission(): Boolean = platform.hasLocationPermission()

    fun refreshLocationPermission(): Boolean {
        val granted = hasLocationPermission()
        _locationPermissionGranted.value = granted
        return granted
    }

    suspend fun getTripById(id: Long): TripRecord? = tripRepository.getTripById(id)

    fun startGpsPreview() {
        if (!hasLocationPermission()) return
        tripRepository.startLocationUpdates()
    }

    fun toggleRecording() {
        viewModelScope.launch {
            if (tripRepository.recording.value) {
                tripRepository.stopRecording()
            } else {
                tripRepository.startRecording()
                val s = settingsRepository.get()
                if (s.autoRecord && s.autoRecordStartInMotion && s.autoRecordStopIdleSeconds > 0) {
                    val msg = platform.text(
                        Res.string.recording_will_auto_stop,
                        s.autoRecordStopIdleSeconds
                    )
                    _toasts.send(msg)
                }
            }
        }
    }

    /**
     * Delete [trip] from this phone, and optionally from the backups too.
     *
     * Both syncs treat a file the phone does not have as one to fetch, so a
     * deleted trip is handed straight back on the next sync and the rider has
     * to delete it again. [archiveBackups] moves the file into the archive on
     * Dropbox and in the backup folder first, which takes it out of the
     * listings the syncs walk. Off by default, because the app promises that
     * clearing here only removes the copies on the phone.
     */
    fun deleteTrip(trip: TripRecord, archiveBackups: Boolean = false) {
        viewModelScope.launch {
            if (archiveBackups) tripRepository.archiveTrips(listOf(trip))
            else tripRepository.deleteTrip(trip)
        }
    }

    fun shareTrip(trip: TripRecord) {
        platform.shareTripFile(trip)
    }

    /** True while a Dropbox account is linked, toggles the two extra
     *  options in the trip Share dialog. */
    val dropboxLinked: kotlinx.coroutines.flow.StateFlow<Boolean> =
        dropboxRepository.linked.stateIn(
            viewModelScope,
            kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000L),
            false
        )

    /**
     * Upload [trip] to Dropbox if it's not already there, create (or
     * fetch) a public shared link, then fire ACTION_SEND with the link
     * as plain-text. The rider's contact app picks how to send it.
     */
    fun shareViaDropbox(trip: TripRecord) {
        viewModelScope.launch {
            _toasts.send(platform.text(Res.string.dropbox_preparing))
            val link = ensureDropboxLink(trip) ?: run {
                _toasts.send(shareFailureMessage())
                return@launch
            }
            platform.shareText(link)
        }
    }

    /**
     * Upload (idempotent) and share the trip's eucviewer link
     * (`https://eucviewer.ried.no/?file=<direct-csv-url>`) via the Android
     * share sheet, so the recipient can open it in a browser and inspect the
     * ride online. The rider can also pick a browser from the sheet to open it
     * themselves.
     */
    fun inspectOnline(trip: TripRecord) {
        viewModelScope.launch {
            _toasts.send(platform.text(Res.string.dropbox_preparing))
            val viewerUrl = ensureEucviewerUrl(trip) ?: return@launch
            platform.shareText(viewerUrl)
        }
    }

    /**
     * Build the eucviewer share URL for [trip], uploads to Dropbox if needed,
     * swaps the share host to `dl.dropboxusercontent.com` and forces `dl=1` so
     * the URL is a raw CSV download a browser can fetch without CORS pain.
     *
     * Emits the compact short link (`…/#d-<fileId>-<ts36>-<rlkey>`) when the
     * direct URL matches the Dropbox trip template, otherwise the classic
     * `…/?file=<encoded-direct-url>` form. Shows a toast and returns null on
     * failure. See [com.eried.eucplanet.util.TripShareLink].
     */
    private suspend fun ensureEucviewerUrl(trip: TripRecord): String? {
        val link = ensureDropboxLink(trip) ?: run {
            _toasts.send(shareFailureMessage())
            return null
        }
        val direct = toDropboxDirectUrl(link)
        return com.eried.eucplanet.util.TripShareLink.shortViewerUrl(direct)
            ?: ("https://eucviewer.ried.no/?file=" +
                FormUrl.encode(direct))
    }

    /** Convert a www.dropbox.com share URL into a dl.dropboxusercontent.com
     *  direct-download URL with `dl=1`. */
    private fun toDropboxDirectUrl(link: String): String {
        // A get_temporary_link result is already a direct download URL on
        // dl.dropboxusercontent.com, leave it untouched (no dl=1 rewrite).
        if (link.startsWith("https://dl.dropboxusercontent.com/")) return link
        val onDirectHost = link
            .replace("https://www.dropbox.com/", "https://dl.dropboxusercontent.com/")
            .replace("https://dropbox.com/", "https://dl.dropboxusercontent.com/")
        return when {
            onDirectHost.contains("dl=0") -> onDirectHost.replace("dl=0", "dl=1")
            onDirectHost.contains("dl=1") -> onDirectHost
            onDirectHost.contains("?") -> "$onDirectHost&dl=1"
            else -> "$onDirectHost?dl=1"
        }
    }

    /** Share-failure message: a specific reason when Dropbox supplied one
     *  (e.g. an unverified account email), else the generic failure. */
    private fun shareFailureMessage(): String = platform.text(
        when (dropboxRepository.lastShareErrorTag) {
            "email_not_verified" -> Res.string.dropbox_email_unverified
            else -> Res.string.dropbox_share_failed
        }
    )

    private suspend fun ensureDropboxLink(trip: TripRecord): String? {
        val bytes = tripRepository.readTripBytes(trip) ?: return null
        val remote = "/trips/${trip.fileName}"
        // Upload first (idempotent; Dropbox dedupes content by hash so a
        // repeat call returns instantly). Then ask for the shared link.
        val ok = dropboxRepository.uploadFile(remote, bytes)
        if (!ok) return null
        // Prefer a persistent shared link; fall back to a ~4-hour temporary
        // link (needs only files.content.read) so sharing always works even
        // without the sharing.* scopes and on repeat shares.
        return dropboxRepository.createSharedLink(remote)
            ?: dropboxRepository.getTemporaryLink(remote)
    }

    fun exportAllAsZip() {
        viewModelScope.launch {
            if (!platform.exportAllAsZip()) _toasts.send(platform.text(Res.string.charging_export_failed))
        }
    }

    // --- Import ---

    /**
     * Import trips from a .dbb (ZIP of CSVs) or .csv URI, and say what came of
     * it. [onResult] gets the number of trips imported.
     */
    fun importTrips(uri: String, onResult: (Int) -> Unit) {
        viewModelScope.launch {
            _importing.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    val importer = TripImporter(tripRepository)
                    try {
                        platform.readImport(uri) { importer.add(it) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // What was read before the file turned out damaged stays.
                        Log.e(TAG, "Import failed", e)
                    }
                    importer.result
                }
                _toasts.send(importMessage(result))
                onResult(result.imported)
            } finally {
                _importing.value = false
            }
        }
    }

    /** What was added, then what was not, each only when there is some. */
    private fun importMessage(r: TripImportResult): String {
        if (r.imported == 0 && r.skipped == 0) return platform.text(Res.string.trip_import_none)
        return buildList {
            add(platform.text(Res.string.trip_import_done, r.imported))
            if (r.skipped > 0) add(platform.text(Res.string.trip_import_skipped, r.skipped))
            if (r.failed > 0) add(platform.text(Res.string.trip_import_failed, r.failed))
            if (r.undated > 0) add(platform.text(Res.string.trip_import_undated, r.undated))
        }.joinToString("  ·  ")
    }

    // --- Clear all ---

    /**
     * Clear the trip list, moving the backup copies to the archive when
     * [archive] is set. A ride no backup holds then stays: the rider asked to
     * keep the files, so nothing goes without its copy being safe. With no
     * backup set up there is no archive, and this is a plain delete.
     *
     * Archiving a whole library is the one case where doing it a file at a
     * time would be felt: the repository batches the Dropbox side, and the
     * folder side is a rename rather than a copy, so a big library is seconds
     * rather than minutes.
     */
    fun clearAllTrips(archive: Boolean, onDone: () -> Unit) {
        viewModelScope.launch {
            if (!archive || !archive(tripRepository.allTrips.first())) tripRepository.clearAll()
            onDone()
        }
    }


    /** Wheels for the picker: saved profiles plus the wheel identities existing trips carry. */
    suspend fun knownWheels(): List<com.eried.eucplanet.data.repository.WheelChoice> =
        tripRepository.knownWheels()

    /** Reassign a trip's wheel, rewriting both the row and the CSV. */
    fun changeTripWheel(trip: TripRecord, wheel: com.eried.eucplanet.data.repository.WheelChoice) {
        viewModelScope.launch {
            tripRepository.changeTripWheel(trip, wheel)
            _toasts.send(platform.text(Res.string.trip_tools_wheel_changed, wheel.label))
        }
    }

    /** Rename a trip (blank clears it). Writes the name into the CSV and DB and
     *  re-syncs the file to the folder / Dropbox. */
    fun renameTrip(trip: TripRecord, name: String) {
        viewModelScope.launch {
            tripRepository.renameTrip(trip, name)
            // No toast. The rename is already visible - the row is showing the
            // new name - so a message saying so tells the rider nothing, and
            // then vanishes before the part they actually care about: whether
            // the new name reached their backups. The row's cloud says that,
            // and keeps saying it.
        }
    }

    /** Send a trip to the backups again, from the row's cloud icon. */
    fun retryBackup(trip: TripRecord) {
        viewModelScope.launch { tripRepository.resyncTrip(trip.id) }
    }

    /**
     * Cut points this trip plausibly contains, for the rider to choose from.
     * Reads the CSV off the main thread; a long ride is a lot of rows.
     */
    suspend fun detectSplitPoints(trip: TripRecord): List<com.eried.eucplanet.data.repository.TripSplitDetector.Cut> =
        withContext(Dispatchers.IO) {
            val points = readTripData(trip)
            if (points.size < 2) return@withContext emptyList()
            val elapsed = TripTrim.elapsedOffsets(points)
            // The Extra-column walker already tells a genuinely different wheel
            // from the same one reconnecting, so wheel cuts need no new analysis.
            val wheelChanges = extractExtraEvents(points)
                .filter { it.isWheelChange }
                .map { it.index }
                .toSet()
            com.eried.eucplanet.data.repository.TripSplitDetector.detect(
                elapsedMs = elapsed,
                speedKmh = points.map { it.speed },
                wheelChangeIndices = wheelChanges,
            )
        }

    /**
     * Trips just produced by a tool, for the list to point at.
     *
     * A split drops several new rides into a list ordered by date, right among
     * the ones they came from, and a combine drops one. Either way the rider
     * has no way to tell which rows are the ones they just asked for. Opening
     * the result works for a combine and cannot work for a split, which makes
     * several at once, so both flash the list instead: one mechanism, one
     * behaviour to learn.
     */
    private val _highlightedTripIds = MutableStateFlow<Set<Long>>(emptySet())
    val highlightedTripIds: StateFlow<Set<Long>> = _highlightedTripIds.asStateFlow()

    private var highlightJob: Job? = null

    /** Flash [ids] in the list, then clear. Re-running restarts the clock so a
     *  second tool run does not inherit the first one's leftover time. */
    private fun flashTrips(ids: Set<Long>) {
        if (ids.isEmpty()) return
        highlightJob?.cancel()
        _highlightedTripIds.value = ids
        highlightJob = viewModelScope.launch {
            delay(HIGHLIGHT_MS)
            _highlightedTripIds.value = emptySet()
        }
    }

    /** Apply the chosen cuts, leaving the original trip untouched. */
    fun splitTrip(
        trip: TripRecord,
        cuts: List<com.eried.eucplanet.data.repository.TripSplitDetector.Cut>,
        archiveSource: Boolean = false,
    ) {
        viewModelScope.launch {
            val base = withContext(Dispatchers.IO) {
                readTripData(trip).firstNotNullOfOrNull { TripCsv.parseDate(it.date) }
            }
            if (base == null) {
                _toasts.send(platform.text(Res.string.trip_tools_split_failed))
                return@launch
            }
            val pieces = tripRepository.splitTrip(trip, cuts.map { base + it.atElapsedMs })
            _toasts.send(
                if (pieces.isEmpty()) platform.text(Res.string.trip_tools_split_failed)
                else platform.text(Res.string.trip_tools_split_done, pieces.size)
            )
            // Only once there are pieces to replace it with: a failed split
            // that archived its source would leave the rider with neither.
            if (archiveSource && pieces.isNotEmpty()) archive(listOf(trip))
            flashTrips(pieces.map { it.id }.toSet())
        }
    }

    /**
     * Merge a continuous span of trips into one new trip, leaving every source
     * alone. [range] is already the full inclusive span the rider chose,
     * including anything that fell between the two ends.
     */
    fun combineRange(range: List<TripRecord>, archiveSources: Boolean = false) {
        viewModelScope.launch {
            val made = tripRepository.combineTrips(range)
            _toasts.send(
                platform.text(
                    if (made != null) Res.string.trip_tools_combine_done else Res.string.trip_tools_combine_failed
                )
            )
            // Flash it rather than open it. Opening was the stronger signal for
            // a combine, but a split cannot open its several results, and one
            // behaviour across both tools beats a better one that only half of
            // them can use.
            if (archiveSources && made != null) archive(range)
            made?.let { flashTrips(setOf(it.id)) }
        }
    }

    /** Move superseded sources into the archive and say how many went. */
    private val tripArchive = TripArchive(tripRepository) { settingsRepository.get() }

    /** Archives [sources] and says how it went; false, saying nothing, with no backup to archive in. */
    private suspend fun archive(sources: List<TripRecord>): Boolean {
        val n = tripArchive.archive(sources) ?: return false
        _toasts.send(
            if (n == sources.size) platform.text(Res.string.trip_tools_archived, n)
            else platform.text(Res.string.trip_tools_archive_failed)
        )
        return true
    }

    /**
     * Save the rider's trimmed selection as a new trip, leaving the original
     * alone. [startMs] / [endMs] are absolute epoch millis.
     *
     * The result never reaches the eucstats leaderboard (it is a view the rider
     * built, not a ride as recorded) but is backed up like any other trip. See
     * [com.eried.eucplanet.data.repository.TripDerive].
     */
    fun saveTripSection(trip: TripRecord, startMs: Long, endMs: Long) {
        viewModelScope.launch {
            val saved = tripRepository.saveTripSection(trip, startMs, endMs)
            _toasts.send(
                platform.text(
                    if (saved != null) Res.string.trip_section_saved else Res.string.trip_section_failed
                )
            )
        }
    }

    fun readTripData(trip: TripRecord): List<TripDataPoint> =
        tripRepository.readTripLines(trip) { lines -> TripCsvPoints.readAll(lines) } ?: emptyList()

    /**
     * The trip being recorded, read further: only the rows added since [tail]
     * was read. A null [tail] is the first, whole read. See [TripTail].
     */
    fun readTripTail(trip: TripRecord, tail: TripTail?): TripTail {
        val open = { tripRepository.openTripFile(trip) }
        return tail?.advance(open) ?: TripTail.read(open)
    }

    /**
     * Single source of truth for a trip's duration + distance, derived from its
     * CSV samples rather than the stored summary fields. The trip-detail screen
     * uses this so a finished trip can never show 0:00 / 0.0 km when the file
     * plainly has minutes of data and GPS movement -- the historic bug where
     * the summary row held 0 (poor GPS at record time, or an import that never
     * computed distance) while the chart read the same CSV and looked fine.
     */
    fun tripMetrics(points: List<TripDataPoint>): TripCsv.Metrics =
        TripCsv.metricsFrom(
            points.map { TripCsv.Quad(it.date, it.latitude, it.longitude, it.totalMileage) }
        )

    /**
     * Persist recomputed metrics back onto a trip whose stored summary is
     * clearly stale, so the trip list -- which reads the stored fields, not the
     * CSV -- self-heals the next time it loads. This covers the common case of a
     * recording that was killed before finalize ran: its CSV holds the full
     * ride but the row kept endTime == null (0:00) and distanceKm == 0 (0.0 km).
     *
     * The caller only invokes this when the trip is NOT the one currently
     * recording, so a null endTime here means "abandoned", not "in progress" --
     * safe to fill in. Only broken fields are touched; good values are left as
     * they are.
     */
    fun healTripMetrics(trip: TripRecord, metrics: TripCsv.Metrics) {
        if (!metrics.valid) return
        viewModelScope.launch {
            // Authoritative guard against finalising a live recording: if this
            // trip is the one actively recording, leave it to the recorder.
            if (tripRepository.currentTripId.value == trip.id) return@launch
            val current = tripRepository.getTripById(trip.id) ?: return@launch
            val startBroken = current.startTime <= 0L
            val endBroken = current.endTime == null || current.endTime!! <= current.startTime
            val distanceBroken = current.distanceKm <= 0f
            if (!startBroken && !endBroken && !distanceBroken) return@launch
            val newStart = if (startBroken) metrics.startMs else current.startTime
            val healed = current.copy(
                startTime = newStart,
                endTime = if (endBroken) metrics.endMs.coerceAtLeast(newStart) else current.endTime,
                distanceKm = if (distanceBroken) metrics.distanceKm else current.distanceKm,
            )
            if (healed != current) tripRepository.updateTrip(healed)
        }
    }
}
