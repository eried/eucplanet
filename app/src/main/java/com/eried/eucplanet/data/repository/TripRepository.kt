package com.eried.eucplanet.data.repository

import com.eried.eucplanet.data.model.GpsSpeedCheck
import kotlinx.coroutines.Job
import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.Build
import android.os.Looper
import android.util.Log
import com.eried.eucplanet.R
import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.db.TripDao
import com.eried.eucplanet.data.model.GpsDemand
import com.eried.eucplanet.data.model.GpsPowerController
import com.eried.eucplanet.data.model.GpsPowerRules
import com.eried.eucplanet.data.model.GpsSignalEvent
import com.eried.eucplanet.data.model.GpsSignalWatch
import com.eried.eucplanet.data.model.GpsTier
import com.eried.eucplanet.data.model.LocationEngine
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.ExternalGpsSample
import com.eried.eucplanet.data.model.TripRecord
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.util.AppForeground
import com.eried.eucplanet.data.sync.SyncManager
import com.eried.eucplanet.service.VoiceService
import com.eried.eucplanet.ui.dashboard.toPhoneLocation
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.eried.eucplanet.util.FileTextSink
import com.eried.eucplanet.util.TextSink
import com.eried.eucplanet.util.TripCsv
import java.io.File

class TripRepository(
    private val context: Context,
    private val tripDao: TripDao,
    // Source of the rider's known wheels for the trip-tools wheel picker.
    private val wheelProfileDao: com.eried.eucplanet.data.db.WheelProfileDao,
    private val wheelRepository: WheelRepository,
    private val voiceService: VoiceService,
    private val settingsRepository: SettingsRepository,
    private val syncManager: SyncManager,
    private val externalGpsRepository: ExternalGpsRepository,
    private val legalLockdown: LegalLockdownController,
    /**
     * Injected as a Lazy because [com.eried.eucplanet.share.ShareSession]
     * takes this repository (it publishes [currentLocation]). A Lazy breaks
     * the construction cycle: the instance is only asked for from a coroutine,
     * once, after both singletons exist. That coroutine runs on [scope], which
     * is Dispatchers.IO, so this never runs inline on the constructing thread;
     * a Lazy alone does not guarantee that, the dispatcher does.
     */
    private val shareSession: Lazy<com.eried.eucplanet.share.ShareSession>,
    private val appHealth: AppHealthRepository,
) : RideRecording {
    companion object {
        private const val TAG = "TripRepo"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fusedLocationClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)

    // What the shared recorder asks of this phone. Every member is read when
    // used, so the fields declared further down are in place by then.
    private val recorderHost = object : TripRecorderHost {
        override val tripDao: TripDao get() = this@TripRepository.tripDao
        override val settings: SettingsRepository get() = settingsRepository

        override fun newTripSink(fileName: String): TextSink = FileTextSink(File(getTripsDir(), fileName))

        override fun deleteTripFile(fileName: String) {
            val file = File(getTripsDir(), fileName)
            if (file.exists()) file.delete()
        }

        override fun readTripText(fileName: String): String? {
            val file = File(getTripsDir(), fileName)
            return if (file.exists()) runCatching { file.readText() }.getOrNull() else null
        }

        override fun startLocation() {
            // Missing permission at recording start, made obvious in the logs.
            if (!hasLocationPermission()) {
                Log.w(TAG, "Starting recording WITHOUT location permission, trip will have no GPS")
            }
            // May already run for WheelService; GPS is wanted without a wheel too.
            startLocationUpdates()
        }

        override fun currentFix(): PhoneLocation? = _currentLocation.value?.toPhoneLocation()

        // Location.distanceTo's own computation (the WGS84 ellipsoid), as a Float.
        override fun distanceMeters(from: PhoneLocation, to: PhoneLocation): Double {
            val out = FloatArray(1)
            Location.distanceBetween(from.latitude, from.longitude, to.latitude, to.longitude, out)
            return out[0].toDouble()
        }

        override fun externalGpsSample(): ExternalGpsSample? = externalGpsRepository.currentSample.value

        override fun wheelData(): WheelData = wheelRepository.wheelData.value
        override fun wheelConnected(): Boolean =
            wheelRepository.connectionState.value == ConnectionState.CONNECTED

        override suspend fun captureWheel(log: TripWheelLog) =
            log.capture(wheelRepository, settingsRepository.currentOrLoad().lastDeviceAddress)

        override fun lockdownEngaged(): Boolean = legalLockdown.isEngaged()

        override fun noteWriteFailed(e: Throwable) { appHealth.noteWriteFailed(e) }
        override fun noteStorageFull() = appHealth.noteStorageFull()
        override fun refreshStorageWarning() = appHealth.refreshStorageWarning()
        override fun isStorageFull(e: Throwable): Boolean = e is android.database.sqlite.SQLiteFullException

        override fun announceRecordingStarted() =
            voiceService.announceEvent(context.getString(R.string.voice_recording_started))
        override fun announceRecordingFinished() =
            voiceService.announceEvent(context.getString(R.string.voice_recording_finished))

        override fun eucStatsUploadsOn(settings: AppSettings): Boolean =
            com.eried.eucplanet.data.sync.eucStatsUploadsOn(settings, syncManager.riderStoreId.value)
        override fun enqueueFolderUpload(settings: AppSettings) = syncManager.enqueueTripUpload(settings)
        override fun enqueueEucStatsUpload() {
            syncManager.enqueueEucStatsUpload()
            Log.i(TAG, "Eucstats upload enqueued (incl. retry sweep for prior failures)")
        }
        override fun enqueueDropboxSync() = syncManager.enqueueDropboxSync()

        override fun newTripUuid(): String = java.util.UUID.randomUUID().toString()
    }

    /**
     * The recorder, shared with the iPhone: start, row loop, stop, the discard
     * grace before the uploads, and the killed-recording sweep.
     */
    private val recorder = TripRecorder(recorderHost, scope, TripRecorderRules.ANDROID)

    override val recording: StateFlow<Boolean> = recorder.recording

    private val _currentLocation = MutableStateFlow<Location?>(null)
    val currentLocation: StateFlow<Location?> = _currentLocation.asStateFlow()

    /** [currentLocation] in the units WheelRepository's history buffers keep. */
    override fun currentFix(): GpsFix? = currentLocation.value?.let { loc ->
        GpsFix(
            speedKmh = if (loc.hasSpeed()) loc.speed * 3.6f else null,
            altitudeM = if (loc.hasAltitude()) loc.altitude.toFloat() else null,
            accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
        )
    }

    private val _lastKnownLocation = MutableStateFlow<Location?>(null)
    /**
     * The most recent position at ANY age, for framing a map only.
     *
     * [currentLocation] is deliberately gated on freshness so a recording never
     * starts with a stale fix, which means it stays null whenever the rider has
     * location switched off for battery or privacy, or the GPS cannot get a
     * fix. That left every map with nothing to show. This flow has no age gate,
     * so a map can still open somewhere sensible.
     *
     * Never feed this into a recording, a distance, or a navigation decision.
     * It can be hours old and the rider may be nowhere near it.
     */
    val lastKnownLocation: StateFlow<Location?> = _lastKnownLocation.asStateFlow()

    // Id of the TripRecord currently being recorded (null when idle). Used so the trip detail
    // screen can tell whether it is viewing the live-recording trip and animate the marker.
    val currentTripId: StateFlow<Long?> = recorder.currentTripId

    // Id of the trip that just finished recording and is in the discard-grace window.
    // Cleared when the trip is finalized or discarded by the user.
    val pendingTripId: StateFlow<Long?> = recorder.pendingTripId

    // Live GPS-accumulated trip distance, in km: the same source of truth the
    // SAVED distance falls back to at finalize.
    val liveGpsDistanceKm: StateFlow<Float> = recorder.liveGpsDistanceKm

    val allTrips: Flow<List<TripRecord>> = tripDao.observeAll()
    val tripCount: Flow<Int> = tripDao.observeCount()

    /** Every trip file this phone holds, for comparing against a backup. */
    suspend fun allTripFileNames(): List<String> =
        tripDao.observeAll().first().map { it.fileName }

    // Advanced: phone GPS (fused-location) update interval, mirrored from settings
    // so the non-suspend location-request builder can read it synchronously. A
    // change takes effect the next time location updates (re)start.
    @Volatile private var phoneGpsIntervalMs: Long = 1000L
    // Slow keep-warm interval for the idle (balanced / low-power) GPS tiers.
    @Volatile private var phoneGpsIdleIntervalMs: Long = 10000L

    // Demand-driven GPS power (GpsPowerPolicy). The stream only runs after a real
    // consumer calls startLocationUpdates(); once running it self-adjusts its tier
    // from recording / navigating / sharing / a visible watch map /
    // wheel-connected / app-visible so it never burns the 1 Hz high-accuracy
    // stream when nothing needs it. The wiring is shared with the iPhone
    // (GpsPowerController); this repository owns the fused request.
    @Volatile private var gpsNavigating = false
    // Live location share is running: friends are watching this rider's dot, so
    // GPS stays at 1 Hz even with the app backgrounded and no wheel connected.
    @Volatile private var gpsSharing = false
    @Volatile private var gpsWatchMapVisible = false
    // A HUD is linked and its carousel has the Map screen, which is drawn from
    // this phone's position.
    @Volatile private var gpsHudMapLinked = false

    private val gpsDemand: GpsDemand = object : GpsDemand {
        override val recording get() = recorder.recording.value
        override val navigating get() = gpsNavigating
        override val connected get() =
            wheelRepository.connectionState.value == ConnectionState.CONNECTED
        override val appVisible get() = AppForeground.isForeground.value
        override val sharing get() = gpsSharing
        override val watchMapVisible get() = gpsWatchMapVisible
        override val hudMapLinked get() = gpsHudMapLinked
    }

    // The fused request for each tier the shared controller picks.
    private val gpsEngine: LocationEngine = object : LocationEngine {
        override fun canLocate() = hasLocationPermission()

        override fun havePosition() = _currentLocation.value != null

        @SuppressLint("MissingPermission")
        override fun apply(tier: GpsTier): Boolean {
            // OFF: release the GPS entirely (ultra battery saving idle state) and
            // drop the last position so the fix indicator reads honestly. The
            // stream re-arms on the next recompute when a higher tier is due.
            if (tier == GpsTier.OFF) {
                if (locationUpdatesActive) {
                    fusedLocationClient.removeLocationUpdates(locationCallback)
                    locationUpdatesActive = false
                    Log.i(TAG, "GPS tier=OFF - released (background, disconnected, idle)")
                }
                forgetSpeed()
                _currentLocation.value = null
                return true
            }
            val (priority, interval) = when (tier) {
                GpsTier.HIGH -> Priority.PRIORITY_HIGH_ACCURACY to phoneGpsIntervalMs
                GpsTier.PARKED -> Priority.PRIORITY_HIGH_ACCURACY to phoneGpsIdleIntervalMs
                GpsTier.BALANCED -> Priority.PRIORITY_BALANCED_POWER_ACCURACY to phoneGpsIdleIntervalMs
                GpsTier.LOW -> Priority.PRIORITY_LOW_POWER to phoneGpsIdleIntervalMs
                GpsTier.OFF -> return false
            }
            val request = LocationRequest.Builder(priority, interval)
                .setMinUpdateIntervalMillis(interval / 2)
                .build()
            return try {
                // Re-registering the same callback replaces its prior request, so a
                // tier change swaps power level without a gap in fixes.
                fusedLocationClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
                locationUpdatesActive = true
                fixIntervalMs = interval
                Log.i(TAG, "GPS tier=$tier priority=$priority interval=${interval}ms")
                true
            } catch (e: SecurityException) {
                Log.e(TAG, "Location permission missing", e)
                false
            } catch (e: Exception) {
                Log.e(TAG, "Failed to request location updates", e)
                false
            }
        }

        override fun stop() {
            fusedLocationClient.removeLocationUpdates(locationCallback)
            locationUpdatesActive = false
            Log.i(TAG, "Location updates stopped (received $locationFixCount fixes this session)")
        }
    }

    // The tier wiring shared with the iPhone: the idle grace (gpsIdleOffDelaySec),
    // the parked wheel (gpsParkedDelaySec, see ParkedDetector) and the GPS signal
    // state machine (drives the "GPS acquired/lost" voice). The voice runs ONLY
    // while a trip is recording or navigation is active - when GPS is both
    // needed AND the app is kept awake, so a stale stream means a genuine
    // satellite loss rather than OEM doze throttling our background location. It
    // never voices the app's own power management (idle power-down, or re-engage
    // on app open / wheel connect).
    private val gpsPower: GpsPowerController = GpsPowerController(
        engine = gpsEngine,
        demand = gpsDemand,
        rules = GpsPowerRules.ANDROID,
        clock = { android.os.SystemClock.elapsedRealtime() },
        scope = scope,
    )
    private val gpsSignal: GpsSignalWatch = gpsPower.signal
    /** Genuine GPS acquired/lost events; power management is never emitted here.
     *  WheelService speaks these through the shared RideSession. */
    val gpsSignalEvents: kotlinx.coroutines.flow.SharedFlow<GpsSignalEvent> = gpsSignal.events

    // Ultra battery saving: freshness gates so a cold GPS-off -> record start
    // never logs the stale last-known position (a fake jump at the track start).
    // The recorded-track gates (gpsFixMaxAgeSec, accuracy) are TripRecorder's.
    private val FRESH_SEED_MS = 15_000L    // seed _currentLocation from cache only if newer than this

    init {
        // Re-evaluate the GPS tier whenever any input changes. A settings change
        // re-issues the request at the current tier, with the new intervals.
        gpsPower.bind(
            scope = scope,
            triggers = listOf(recorder.recording, AppForeground.isForeground),
            connectionState = wheelRepository.connectionState,
            wheelData = wheelRepository.wheelData,
            chargeStatus = wheelRepository.chargeStatus,
            settings = settingsRepository.settings,
            beforeSettings = {
                phoneGpsIntervalMs = it.phoneGpsIntervalMs.toLong().coerceAtLeast(100L)
                phoneGpsIdleIntervalMs = it.phoneGpsIdleIntervalMs.toLong().coerceAtLeast(1000L)
            },
        )
        // Joining or leaving a group changes the tier the same way navigation
        // does. Resolved here, off the constructor thread, so the Lazy
        // above never re-enters this repository's own construction.
        scope.launch { shareSession.value.sharing.collect { gpsSharing = it; gpsPower.recompute() } }
    }

    init {
        // First finalize any recording a previous session was killed mid-flight
        // (an endTime=null row plus a CSV full of flushed rows); then adopt CSVs
        // that have no DB row at all. Order matters: finalize drops empty killed
        // rows AND their files, so adopt can't re-add them as duplicates.
        scope.launch {
            runCatching { finalizeUnfinishedTrips() }
            runCatching { adoptOrphanCsvs() }
            // Then read the wheel out of any file that has never been asked.
            // Old rows predate the wheelMetaJson column and restored trips
            // arrived before downloads captured it, so the change-wheel picker
            // sat empty while every CSV named its wheel. One streaming read
            // per file, once ever: files with no wheel rows are stamped "{}"
            // so they are never opened again. A 352-trip library takes a few
            // seconds in the background; even thousands stay under a minute.
            runCatching { backfillWheelMetaFromFiles() }
        }
        // The upload passes for trips a previous session left behind are queued
        // once per start, by SyncManager.reconcileOnStart from EucPlanetApp. A
        // second sweep used to sit here and queue the same three again, at
        // once, which is the job-due-during-start-up that reconcile avoids.
    }

    private var locationFixCount = 0
    private var locationUpdatesActive = false

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            locationFixCount++
            // Log first fix and then every 30th update so we can see GPS is alive without spamming.
            if (locationFixCount == 1 || locationFixCount % 30 == 0) {
                Log.i(
                    TAG,
                    "GPS fix #$locationFixCount lat=${"%.6f".format(loc.latitude)} " +
                            "lon=${"%.6f".format(loc.longitude)} " +
                            "acc=${"%.1f".format(loc.accuracy)}m " +
                            "speed=${if (loc.hasSpeed()) "%.1f m/s".format(loc.speed) else "n/a"}"
                )
            }
            // Track mock-location usage during the active recording.
            if (recorder.recording.value) recorder.noteFix(isMockLocation(loc))
            var checked = loc
            for (fix in result.locations) checked = withCheckedSpeed(fix)
            _currentLocation.value = checked
            _lastKnownLocation.value = checked
            dropSpeedWhenStale(checked)
            onGpsFix()
        }
    }

    private val speedCheck = GpsSpeedCheck()
    @Volatile private var fixIntervalMs = 1000L
    private var staleSpeedJob: Job? = null

    /** What the phone claimed for the last fix, m/s, and its error, before [GpsSpeedCheck]. For the Service Mode log. */
    @Volatile var claimedSpeed: Pair<Float, Float?>? = null
        private set

    /** [fix] with the speed worth using, see [GpsSpeedCheck]. Main thread, like every fix. */
    private fun withCheckedSpeed(fix: Location): Location {
        val claimed = if (fix.hasSpeed()) fix.speed else null
        val error = if (fix.hasSpeedAccuracy()) fix.speedAccuracyMetersPerSecond else null
        claimedSpeed = claimed?.let { it to error }
        val speed = speedCheck.speedFor(
            fix.latitude, fix.longitude, claimed, error, fix.elapsedRealtimeNanos / 1_000_000)
        if (speed == claimed) return fix
        return Location(fix).apply { if (speed == null) removeSpeed() else this.speed = speed }
    }

    /** No new fix (a tunnel, a garage): the last speed must not stand as live. */
    private fun dropSpeedWhenStale(fix: Location) {
        staleSpeedJob?.cancel()
        if (!fix.hasSpeed()) return
        staleSpeedJob = scope.launch {
            delay(fixIntervalMs + GpsSpeedCheck.HOLD_MS)
            _currentLocation.compareAndSet(fix, Location(fix).apply { removeSpeed() })
        }
    }

    private fun forgetSpeed() {
        staleSpeedJob?.cancel()
        claimedSpeed = null
    }

    // --- GPS signal state machine: voice for genuine satellite loss/regain only ---

    private fun onGpsFix() = gpsSignal.onFix()

    /**
     * Ensure the demand-driven GPS stream is running. Callers no longer force a
     * power level - the tier is picked by the shared GpsPowerController from what actually
     * needs a position (recording / navigating / sharing / connected /
     * app-visible), so a
     * bare "be ready" call from a UI screen costs a low-power keep-warm fix, not
     * the full 1 Hz stream.
     */
    fun startLocationUpdates() {
        // Refuse early starts before the rider has granted a location
        // permission. FusedLocationProviderClient does NOT throw on
        // requestLocationUpdates when the permission is missing on modern
        // devices -- it just silently registers a queue that delivers no fixes.
        if (!hasLocationPermission()) {
            Log.d(TAG, "startLocationUpdates: no location permission yet, skipping")
            return
        }
        // Warm the UI's first fix once per stream start (not on every tier flip).
        if (gpsPower.request()) warmUpFirstFix()
    }

    private fun hasLocationPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_COARSE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /**
     * NavigationEngine reports guidance start/stop so GPS runs at 1 Hz while
     * navigating even with no wheel connected.
     */
    fun setNavigating(active: Boolean) {
        gpsNavigating = active
        gpsPower.recompute()
    }

    fun setWatchMapVisible(visible: Boolean) {
        gpsWatchMapVisible = visible
        if (visible) startLocationUpdates()
        gpsPower.recompute()
    }

    fun setHudMapLinked(linked: Boolean) {
        if (gpsHudMapLinked == linked) return
        gpsHudMapLinked = linked
        if (linked) startLocationUpdates()
        gpsPower.recompute()
    }

    /**
     * Two-pronged warm-up so the UI sees a position ASAP on first start:
     *   1. lastLocation reads Play Services' shared cache (instant if Maps / a
     *      weather widget / our previous launch touched GPS recently).
     *   2. getCurrentLocation actively requests one fresh HIGH_ACCURACY fix,
     *      waking the GPS engine independent of the periodic stream.
     * Both write to _currentLocation only if still null, so the fresher fix wins.
     */
    @SuppressLint("MissingPermission")
    private fun warmUpFirstFix() {
        try {
            fusedLocationClient.lastLocation.addOnSuccessListener { cached ->
                // No age gate here: this only ever frames a map. Play Services
                // keeps its cached fix even while the rider has location
                // switched off, which is what lets a map open somewhere sensible
                // instead of on the middle of the Atlantic.
                if (cached != null && _lastKnownLocation.value == null) {
                    _lastKnownLocation.value = cached
                }
                if (cached != null && _currentLocation.value == null &&
                    System.currentTimeMillis() - cached.time < FRESH_SEED_MS) {
                    Log.i(
                        TAG,
                        "Seeded from cached last-known fix " +
                            "lat=${"%.6f".format(cached.latitude)} " +
                            "lon=${"%.6f".format(cached.longitude)} " +
                            "acc=${"%.1f".format(cached.accuracy)}m " +
                            "age=${(System.currentTimeMillis() - cached.time)}ms"
                    )
                    // The position only: a cached speed is up to 15 s old.
                    _currentLocation.value = Location(cached).apply { removeSpeed() }
                }
            }
            val cts = CancellationTokenSource()
            fusedLocationClient.getCurrentLocation(
                Priority.PRIORITY_HIGH_ACCURACY, cts.token
            ).addOnSuccessListener { fresh ->
                if (fresh != null) _lastKnownLocation.value = fresh
                if (fresh != null && _currentLocation.value == null) {
                    Log.i(
                        TAG,
                        "Seeded from active getCurrentLocation " +
                            "lat=${"%.6f".format(fresh.latitude)} " +
                            "lon=${"%.6f".format(fresh.longitude)} " +
                            "acc=${"%.1f".format(fresh.accuracy)}m"
                    )
                    _currentLocation.value = Location(fresh).apply { removeSpeed() }
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "lastLocation / getCurrentLocation denied", e)
        } catch (e: Exception) {
            Log.e(TAG, "warm-up location fetch failed", e)
        }
    }

    /** Fully stop GPS (Stop all). Ordinary teardown just lets the tier fall to idle. */
    fun stopLocationUpdates() {
        // Android's Stop all also forgets the watch map and HUD map demand.
        gpsWatchMapVisible = false
        gpsHudMapLinked = false
        gpsPower.release()
    }

    fun getTripsDir(): File {
        val dir = File(context.getExternalFilesDir(null), "trips")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /**
     * Adopt any `*.csv` in the trips directory that has no matching [TripRecord].
     * This recovers trip history after a DB rebuild (the CSVs survive on disk),
     * and lets a CSV dropped into the folder appear as a replayable trip. Metadata
     * (start/end/distance/sample count) is recomputed from the CSV header-driven,
     * so it works for native + imported (DarknessBot etc.) layouts.
     */
    suspend fun adoptOrphanCsvs() {
        val dir = getTripsDir()
        val csvs = dir.listFiles { f ->
            f.isFile && f.name.endsWith(".csv", ignoreCase = true)
        } ?: emptyArray()
        Log.i(TAG, "adoptOrphanCsvs: dir=${dir.absolutePath} csv=${csvs.size}")
        if (csvs.isEmpty()) return
        val known = tripDao.allFileNames().toHashSet()
        val settings = runCatching { settingsRepository.get() }.getOrNull()
        val hasFolder = settings?.syncFolderUri != null
        var adopted = 0
        for (f in csvs) {
            if (f.name in known) continue
            val text = runCatching { f.readText() }.getOrNull() ?: continue
            val quads = parseTripQuads(text)
            val m = TripCsv.metricsFrom(quads)
            val rows = (text.count { it == '\n' } - 1).coerceAtLeast(0)  // minus header
            tripDao.insert(
                TripRecord(
                    fileName = f.name,
                    startTime = if (m.valid) m.startMs else f.lastModified(),
                    endTime = if (m.valid) m.endMs else null,
                    distanceKm = m.distanceKm,
                    sampleCount = rows,
                    // ALWAYS null. A uuid is this device's claim that it
                    // recorded the ride itself, and it is what makes a trip
                    // eligible for an eucstats upload; adoption is finding a
                    // file, which is not a recording. Minting one here handed
                    // that claim to imported CSVs, files restored from a
                    // backup, and anything a rider dropped in the folder, and
                    // the upload sweep has no age limit, so a whole back
                    // catalogue went to the leaderboard at once. Live
                    // recording mints its own when the row is created (see
                    // startRecording).
                    tripUuid = null,
                    // The file's own name, the way every other road in reads
                    // it. Ten real files adopted on the emulator showed "test
                    // 3" to eucviewer and a date to the phone.
                    customName = runCatching { readTripNameFromCsv(f) }.getOrNull(),
                    // Queued for the folder like a recorded trip. Adopted files
                    // stayed at status 0, which no worker walks, so they never
                    // reached the backup folder until a manual sync.
                    uploadStatus = if (hasFolder) 1 else 0,
                )
            )
            adopted++
            Log.i(TAG, "Adopted orphan trip CSV ${f.name} ($rows rows, ${m.distanceKm} km)")
        }
        if (adopted > 0 && hasFolder && settings != null) syncManager.enqueueTripUpload(settings)
    }

    /**
     * Finalize any trip left with no end time by a previous session that was
     * killed mid-recording (force-close / crash). The CSV on disk holds every
     * flushed row, so we reconstruct end time / distance / sample count from it
     * and UPDATE the existing row in place -- never insert, so a recovered trip
     * can never duplicate. Runs before [adoptOrphanCsvs] so an empty one is
     * dropped (row + file) and can't then be re-adopted. Idempotent: once an
     * end time is set the row no longer matches [TripDao.getUnfinished].
     */
    suspend fun finalizeUnfinishedTrips() = recorder.sweepKilled()

    init {
        // Lockdown engaging mid-ride finalises and saves the ride.
        recorder.followLockdown(legalLockdown.engaged)
    }

    /** See [TripRecorder.startRecording]. */
    suspend fun startRecording() = recorder.startRecording()

    /** See [TripRecorder.stopRecording]. */
    suspend fun stopRecording() = recorder.stopRecording()

    /**
     * Delete and the edited-trip push, shared with the iPhone: the trip being
     * recorded is never deleted, one in its discard grace never reaches the
     * folder, and an edit goes up in-process with the workers as the retry net.
     */
    private val library by lazy {
        TripLibrary(
            tripDao,
            recordingTripId = { recorder.currentTripId.value },
            forgetPending = recorder::forgetPending,
            settings = { settingsRepository.get() },
            folderSync = { syncManager.folderSync },
            dropboxTrips = { syncManager.dropboxTrips },
            fileExists = { name -> File(getTripsDir(), name).exists() },
            deleteFile = { name -> File(getTripsDir(), name).let { if (it.exists()) it.delete() } },
            scope = scope,
            tag = TAG,
        )
    }

    suspend fun deleteTrip(trip: TripRecord) {
        library.delete(trip)
    }

    /**
     * The trip tools (section, split, combine, rename, change wheel), shared
     * with the iPhone in [TripTools] so both write the same files and rows.
     * Lazy: the init block's backfill can reach it before this line runs.
     */
    private val tools by lazy {
        TripTools(
            tripDao,
            AndroidTripToolFiles { getTripsDir() },
            profileNames = { wheelProfileDao.allNames() },
            resync = { resyncEditedTrip(it) },
        )
    }

    /** See [TripTools.saveTripSection]. */
    suspend fun saveTripSection(source: TripRecord, startMs: Long, endMs: Long): TripRecord? =
        tools.saveTripSection(source, startMs, endMs)

    /** First trip.name= in the Extra column, the way the sync parser reads it. */
    private fun readTripNameFromCsv(file: File): String? {
        file.bufferedReader().use { reader ->
            val header = reader.readLine() ?: return null
            val idx = header.lowercase().split(",").map { it.trim() }.indexOf("extra")
            if (idx < 0) return null
            while (true) {
                val line = reader.readLine() ?: break
                val cell = line.split(",").getOrNull(idx)?.trim().orEmpty()
                if (cell.startsWith("trip.name=", ignoreCase = true)) {
                    val v = cell.substringAfter('=').trim().take(60)
                    if (v.isNotEmpty()) return v
                }
            }
        }
        return null
    }

    /** See [TripTools.backfillWheelMetaFromFiles]. */
    private suspend fun backfillWheelMetaFromFiles() = tools.backfillWheelMetaFromFiles()

    /** See [TripTools.knownWheels]. */
    suspend fun knownWheels(): List<WheelChoice> = tools.knownWheels()

    /** See [TripTools.changeTripWheel]. */
    suspend fun changeTripWheel(trip: TripRecord, wheel: WheelChoice): Boolean = tools.changeTripWheel(trip, wheel)

    /** See [TripTools.renameTrip]. */
    suspend fun renameTrip(trip: TripRecord, name: String): Boolean = tools.renameTrip(trip, name)

    /** Dropbox backup state for one trip, by file name. */
    suspend fun setDropboxStatusByName(fileName: String, status: Int, at: Long?) =
        tripDao.setDropboxStatusByName(fileName, status, at)

    /** Public door to [resyncEditedTrip], for the rider tapping a failed
     *  backup in the trip list. */
    suspend fun resyncTrip(tripId: Long) = resyncEditedTrip(tripId)

    /** See [TripLibrary.resyncEditedTrip]. */
    private suspend fun resyncEditedTrip(tripId: Long) = library.resyncEditedTrip(tripId)

    /** See [TripTools.splitTrip]. */
    suspend fun splitTrip(source: TripRecord, boundariesMs: List<Long>): List<TripRecord> =
        tools.splitTrip(source, boundariesMs)

    /** See [TripTools.combineTrips]. */
    suspend fun combineTrips(sources: List<TripRecord>): TripRecord? = tools.combineTrips(sources)

    /**
     * Delete [trips] from this phone, moving their backup copies into the
     * archive first.
     *
     * For a source that an extend or a split has replaced. Its samples now live
     * inside another trip, so keeping it means the same ride is counted twice
     * in any listing, and on the next sync it would come back down to a phone
     * that had already merged it away.
     *
     * @return how many were archived and removed
     */
    suspend fun archiveTrips(trips: List<TripRecord>): Int =
        // Only drop the phone's copies once the files are out of the way in
        // the backups, otherwise the next sync hands them straight back and
        // the rider is left doing this again.
        archiveThenDeleteTrips(trips, TAG, archive = { syncManager.archiveTripFiles(it) }, delete = { deleteTrip(it) })

    suspend fun insertTrip(trip: TripRecord): Long = tripDao.insert(trip)

    suspend fun updateTrip(trip: TripRecord) = tripDao.update(trip)

    suspend fun getTripById(id: Long): TripRecord? = tripDao.getById(id)

    /** Every trip but the one being recorded, and the trip files and old exports no row names. */
    suspend fun clearAll() = library.deleteAll(tripDao.observeAll().first()) {
        getTripsDir().listFiles().orEmpty().map { it.name }
            .filter { it.substringAfterLast('.').lowercase() in STRAY_TRIP_FILES }
    }

    fun getTripFile(trip: TripRecord): File = File(getTripsDir(), trip.fileName)
}

/** Returns true if the location fix came from a mock provider. */
internal fun isMockLocation(loc: Location): Boolean =
    if (Build.VERSION.SDK_INT >= 31) loc.isMock
    else @Suppress("DEPRECATION") loc.isFromMockProvider

