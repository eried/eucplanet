package com.eried.eucplanet.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.eried.eucplanet.MainActivity
import com.eried.eucplanet.R
import com.eried.eucplanet.audio.AudioOutput
import com.eried.eucplanet.audio.EngineSoundEngine
import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.repository.TripRepository
import com.eried.eucplanet.data.repository.WheelRepository
import com.eried.eucplanet.share.ShareSession
import com.eried.eucplanet.share.ShareState
import com.eried.eucplanet.diagnostics.DiagnosticsLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.get

class WheelService : LifecycleService() {

    companion object {
        private const val TAG = "WheelService"
        /** True while the service is alive - i.e. the rider is actively using
         *  the app (a ride, or a background feature that needs the service).
         *  External-GPS auto-connect reads this (together with AppForeground) so
         *  a background worker wake that re-creates the process never connects
         *  the box. */
        @Volatile
        var isRunning: Boolean = false
            private set
        @Volatile
        var locationForegroundReady: Boolean = false
            private set
        // Minimum |speed| (km/h) that counts as "in motion", shared by the
        // auto-record start/stop loop and the "When riding" announcement gate
        // so the two never drift. Small enough to catch a real roll, large
        // enough to ignore sensor jitter at a standstill.
        // One definition, shared with the tests through AutoRecordPolicy.
        private const val MOTION_MIN_KMH = AutoRecordPolicy.MOTION_MIN_KMH
        /** Phone HUD redraw interval. 5 Hz reads as live without recomposing
         *  a window-manager view at BLE frame rate for a whole ride. */
        private const val PHONE_HUD_INTERVAL_MS = 200L
        /** Graph window kept for the Phone HUD. Matches the Studio's own. */
        private const val PHONE_HUD_HISTORY_MS = 360_000L
        /** Spacing of the GPS fix lines in the Service Mode log. Once a
         *  second shows a steady stretch without burying the wheel frames
         *  the log is really there to record. */
        private const val GPS_FIX_LOG_INTERVAL_MS = 1000L
        // Bumped to _v2 so the new lock-screen visibility on the channel actually
        // applies: a NotificationChannel's settings are frozen after first
        // creation, so an existing install ignores code changes to the old id.
        const val CHANNEL_ID = "wheel_connection_v2"
        private const val REQ_CHARGE_ALERT = 4201
        /** Launch extra: open the charging monitor, where the alert came from. */
        const val EXTRA_OPEN_CHARGING = "open_charging"
        private const val CHANNEL_ID_LEGACY = "wheel_connection"
        const val NOTIFICATION_ID = 1
        /** Longest an unchanged ongoing notification goes without a re-post. */
        private const val NOTIFICATION_REFRESH_MS = 30_000L

        /** What a notification reads as: title, text and button labels. */
        internal fun notificationKey(
            title: CharSequence?, text: CharSequence?, actionTitles: List<CharSequence?>?,
        ): String = buildString {
            append(title).append('|')
            append(text)
            actionTitles?.forEach { append('|').append(it) }
        }

        /** Post when it reads differently, or when the last post is [NOTIFICATION_REFRESH_MS] old. */
        internal fun shouldPostNotification(
            key: String, lastKey: String, nowMs: Long, lastPostMs: Long,
        ): Boolean = !(key == lastKey && nowMs - lastPostMs < NOTIFICATION_REFRESH_MS)
        private const val WIDGET_PLACED_RECHECK_MS = 30_000L
        private const val NOTIFICATION_SCREEN_OFF_MS = 10_000L
        const val ACTION_CONNECT = "com.eried.eucplanet.CONNECT"
        const val ACTION_DISCONNECT = "com.eried.eucplanet.DISCONNECT"
        const val ACTION_START_RECORDING = "com.eried.eucplanet.START_RECORDING"
        const val ACTION_STOP_RECORDING = "com.eried.eucplanet.STOP_RECORDING"
        const val ACTION_START_NAVIGATION = "com.eried.eucplanet.START_NAVIGATION"
        const val ACTION_STOP_NAVIGATION = "com.eried.eucplanet.STOP_NAVIGATION"
        const val ACTION_START_WATCH_MAP = "com.eried.eucplanet.START_WATCH_MAP"
        /** Stop everything AND hard-kill the process as the last step of
         *  onDestroy. The activity uses this for "Stop All" so the rider
         *  doesn't see the app card linger in the OS cached-process pool
         *  after every visible piece is gone. The kill runs from inside
         *  the service's onDestroy so cleanup completes first, on its own
         *  schedule -- no arbitrary delay timer needed. */
        const val ACTION_STOP_ALL_AND_KILL = "com.eried.eucplanet.STOP_ALL_AND_KILL"
        /** Set true on the Stop All *notification* action's intent so the service
         *  closes the paired watch(es) itself during teardown. The in-app Stop All
         *  (DashboardViewModel.stopEverything) sends the watch QUIT before it fires
         *  the kill, so it leaves this false to avoid a double QUIT. Without it the
         *  notification button killed the phone but left the watch on a stale
         *  "phone gone" dial instead of closing. */
        const val EXTRA_CLOSE_WATCH = "com.eried.eucplanet.extra.CLOSE_WATCH"
        /** Gentle stand-down when the "Keep app running" toggle is turned OFF.
         *  Unlike ACTION_STOP_ALL_AND_KILL this never kills the process and only
         *  stops the service if nothing else still needs it (a live connection,
         *  recording, navigation, HUD link, or always-on voice). */
        const val ACTION_STOP_KEEPALIVE = "com.eried.eucplanet.STOP_KEEPALIVE"
        // Wheel controls fired from notification action buttons.
        const val ACTION_TOGGLE_LIGHT = "com.eried.eucplanet.TOGGLE_LIGHT"
        const val ACTION_TOGGLE_LOCK = "com.eried.eucplanet.TOGGLE_LOCK"
        const val ACTION_HORN = "com.eried.eucplanet.HORN"
        /** Flip the periodic voice announcements. Fired by the home screen widget. */
        const val ACTION_TOGGLE_VOICE = "com.eried.eucplanet.TOGGLE_VOICE"
        const val EXTRA_ADDRESS = "device_address"
        const val EXTRA_NAME = "device_name"
        /** Marks an ACTION_CONNECT as auto-initiated (app-start / reconnect)
         *  rather than a wheel the rider picked, so the scan-screen hold can
         *  let user picks through while blocking auto-connects. */
        const val EXTRA_AUTO = "auto_connect"
    }

    /**
     * Injected so a paired tyre sensor is listened to for as long as the
     * service runs.
     *
     * It used to be created only when the TPMS settings screen was first
     * opened, so a rider who never went there had a paired cap that was never
     * heard, and the dashboard tile, the alarms and the HUD all sat on
     * nothing.
     */
    val tpmsScanner: com.eried.eucplanet.tpms.TpmsScanner = get()
    val wheelRepository: WheelRepository = get()
    val settingsRepository: SettingsRepository = get()

    @Volatile
    private var speedUnitCached: String = "kmh"
    // Mirrored alongside the speed unit so the widget painter, which runs off a
    // telemetry frame and cannot suspend, formats in the rider's own units.
    @Volatile
    private var distanceUnitCached: String = "km"
    @Volatile
    private var tempUnitCached: String = "C"
    @Volatile
    private var pressureUnitCached: String = "bar"
    @Volatile
    private var altitudeUnitCached: String = "m"
    // Widget layout, mirrored so the painter can run off a telemetry frame
    // without suspending.
    @Volatile
    private var widgetMetricsCached: String =
        com.eried.eucplanet.data.model.WidgetMetricType.DEFAULT_KEYS
    @Volatile
    private var widgetActionsCached: String =
        com.eried.eucplanet.data.model.WidgetActionType.DEFAULT_KEYS
    // The standalone button widgets carry their own actions, independent of the
    // big widget's row.
    @Volatile
    private var widgetStandaloneCached: String =
        com.eried.eucplanet.data.model.WidgetActionType.DEFAULT_KEYS
    // Last paired wheel's name, mirrored from settings so the notification can
    // show it (Tesla-style) without suspending - used when no wheel is actively
    // connected (e.g. while "Connecting" or after a drop).
    @Volatile
    private var lastDeviceNameCached: String? = null
    // Mirrored so the widget painter can read it without suspending.
    @Volatile
    private var voicePeriodicCached: Boolean = false
    // Notification quick-action config, mirrored from settings so the
    // notification builder can read it without suspending.
    @Volatile
    private var notifActionsEnabledCached: Boolean = true
    @Volatile
    private var notifActionsCsvCached: String =
        com.eried.eucplanet.data.model.NotificationActionType.DEFAULT_KEYS
    val voiceService: VoiceService = get()
    val tripRepository: TripRepository = get()
    val tripMeterRepository: com.eried.eucplanet.data.repository.TripMeterRepository = get()
    val automationManager: AutomationManager = get()
    val engineSoundEngine: EngineSoundEngine = get()
    /** The volume buttons with the screen off, see [com.eried.eucplanet.flic.VolumeKeySession]. */
    private var volumeKeySession: com.eried.eucplanet.flic.VolumeKeySession? = null
    val wearBridge: com.eried.eucplanet.wear.WearBridge = get()
    val wearMapBridge: com.eried.eucplanet.wear.WearMapBridge = get()
    val garminBridge: com.eried.eucplanet.garmin.GarminBridge = get()
    val amazfitBridge: com.eried.eucplanet.amazfit.AmazfitBridge = get()
    val externalGpsRepository:
        com.eried.eucplanet.data.repository.ExternalGpsRepository = get()
    val navigationEngine: com.eried.eucplanet.nav.NavigationEngine = get()
    val hudServer: com.eried.eucplanet.service.hud.HudServer = get()
    val engoHudRenderer: com.eried.eucplanet.service.hud.engo.EngoHudRenderer = get()
    val radarRepository: com.eried.eucplanet.data.repository.RadarRepository = get()
    val phoneHudWindow: com.eried.eucplanet.service.overlay.PhoneHudWindow = get()
    val legalLockdown: com.eried.eucplanet.data.repository.LegalLockdownController = get()
    val shareSession: ShareSession = get()

    // Phone HUD, mirrored so the telemetry loop can read it without suspending.
    @Volatile
    private var phoneHudEnabledCached: Boolean = false
    @Volatile
    private var phoneHudJsonCached: String = ""
    @Volatile
    private var phoneHudOnlyWhenAwayCached: Boolean = true
    private var lastPhoneHudPush = 0L
    private var lastGpsFixLogMs = 0L

    /**
     * Rolling telemetry for the Phone HUD's graph elements.
     *
     * Filled at the overlay's own 5 Hz push rate rather than the BLE frame
     * rate, so a six minute window is ~1800 entries, each just a timestamp and
     * a reference to a WheelData that already exists.
     */
    private val phoneHudHistory =
        ArrayDeque<com.eried.eucplanet.ui.studio.StudioSample>()
    // How often it takes a sample for the preset on show, and the copy last
    // handed to the overlay, reused until the next sample. See
    // OverlayHistoryNeed. Guarded by phoneHudHistory, like the deque.
    @Volatile private var phoneHudHistoryEveryMs = OverlayHistoryNeed.TRAIL_MS
    private var phoneHudHistoryAtMs = 0L
    private var phoneHudHistoryShown: List<com.eried.eucplanet.ui.studio.StudioSample> = emptyList()

    /**
     * Never opened. StudioElementData requires a hub, and the offscreen
     * exporter constructs a dead one for the same reason: replay mode never
     * asks it for a feed.
     */
    private val phoneHudCameraHub by lazy {
        com.eried.eucplanet.ui.studio.camera.StudioCameraHub()
    }

    // Voice announcement
    private var voiceJob: Job? = null
    // RaceBox-style acceleration splits. The session lives in a repository so
    // the settings screen can show and clear it; config is re-read each sample
    // so a settings change or the dashboard button takes effect at once.
    val accelSplitRepository: com.eried.eucplanet.data.repository.AccelSplitRepository = get()
    private var lastConnectionState: ConnectionState? = null
    // Written by the telemetry collector (a worker thread) and cleared on
    // disconnect from the main thread.
    @Volatile
    private var lastLightOn: Boolean? = null
    // Flipped true by ACTION_STOP_ALL_AND_KILL so onDestroy knows to
    // SIGKILL the process at the end of cleanup. Set only once -- never
    // cleared, the process is going away anyway.
    @Volatile
    private var killProcessOnDestroy: Boolean = false
    // Flipped true when Stop All arrives from the notification button (which
    // carries EXTRA_CLOSE_WATCH). Tells onDestroy to send the watch QUIT itself,
    // since nothing else did on that path. The in-app Stop All leaves it false
    // because DashboardViewModel already closed the watch before the kill.
    @Volatile
    private var closeWatchOnKill: Boolean = false
    @Volatile
    private var watchMapStartRequested: Boolean = false
    // Flipped true the instant a teardown begins (Stop All, or onDestroy).
    // Gates every NotificationManager.notify() so a telemetry or nav emission
    // arriving mid-shutdown can't RE-POST the ongoing notification after we
    // removed it -- a re-posted notify() is a standalone notification that
    // outlives the process kill, which is exactly the "Stop All but the
    // notification stays" bug riders reported.
    @Volatile
    private var shuttingDown: Boolean = false

    // True while the service holds foreground status. Android demands a
    // startForeground() for EVERY startForegroundService() call, not just the
    // one that created the service: a start that lands on a running instance
    // which already dropped foreground (keep-alive no longer needed) only gets
    // onStartCommand, and without a promotion there the app is killed with
    // ForegroundServiceDidNotStartInTimeException. Play reported that from
    // the dashboard's reconnect to the last wheel.
    private var inForeground: Boolean = false

    // The newest start id, so the keep-alive stop cannot swallow a start that
    // arrived after it decided to stop.
    private var lastStartId: Int = 0

    private fun hasPermission(perm: String) =
        ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED

    private fun promoteWithAvailableTypes(): Boolean {
        val canUseLocation = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        val canUseBluetooth = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
        if (!canUseLocation) locationForegroundReady = false
        if (!canUseLocation && !canUseBluetooth) return false

        var foregroundTypes = 0
        if (canUseBluetooth) {
            foregroundTypes =
                foregroundTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        if (canUseLocation) {
            foregroundTypes = foregroundTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        return try {
            startForeground(NOTIFICATION_ID, buildNotification(null), foregroundTypes)
            inForeground = true
            lastNotificationShown = ""
            locationForegroundReady =
                canUseLocation &&
                    (foregroundTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) != 0
            true
        } catch (e: RuntimeException) {
            locationForegroundReady = false
            Log.e(TAG, "startForeground failed", e)
            // Android 14+ refuses the location type while the app is not on
            // screen, even with location granted, and that used to take the
            // Bluetooth type down with it. Keep the wheel link: Bluetooth only.
            // GPS comes back on the next start while the app is visible.
            val bluetoothOnly = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (!canUseBluetooth || foregroundTypes == bluetoothOnly) return false
            try {
                startForeground(NOTIFICATION_ID, buildNotification(null), bluetoothOnly)
                inForeground = true
                lastNotificationShown = ""
                true
            } catch (e2: RuntimeException) {
                Log.e(TAG, "startForeground (Bluetooth only) failed", e2)
                false
            }
        }
    }

    /**
     * Running with Bluetooth only because location was refused in the
     * background? Once the app is on screen Android allows the location type
     * again, so take it back and restart GPS for trips and navigation.
     */
    private fun regainLocationIfVisible() {
        if (!inForeground || locationForegroundReady || shuttingDown) return
        if (!com.eried.eucplanet.util.AppForeground.isForeground.value) return
        val canUseLocation = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (!canUseLocation) return
        if (promoteWithAvailableTypes() && locationForegroundReady) {
            tripRepository.startLocationUpdates()
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        screenOn = getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true
        ContextCompat.registerReceiver(
            this, screenReceiver,
            android.content.IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        // Start listening for a paired tyre cap. Touching the injected scanner
        // is what creates it; it then follows the pairing on its own.
        tpmsScanner.startMonitoring()

        if (!promoteWithAvailableTypes()) {
            Log.e(TAG, "No permission for either location or bluetooth FGS type, stopping")
            stopWithoutBreakingTheForegroundPromise()
            return
        }
        wearMapBridge.onServiceStarted()

        voiceService.acquire("service")

        // Update the notification, widget, Phone HUD and automations on telemetry
        // updates. Alarms are evaluated in WheelRepository.
        // Off the main thread: a frame builds a notification, paints the widget
        // and copies the Phone HUD history, none of which needs the UI thread,
        // and at BLE rate it was competing with Compose for it. wheelData is a
        // StateFlow, so the stream is already conflated: a slow frame drops the
        // ones behind it instead of queueing them.
        lifecycleScope.launch(Dispatchers.Default) {
            wheelRepository.wheelData.collect { data ->
                updateNotification(data)
                // Every frame, so the load-style voice reports average over a
                // real window instead of whatever the wheel was doing at the
                // instant a report fired.
                voiceService.recordTelemetry(data)
                pushWidget(data)
                pushPhoneHud(data)
                val settings = settingsRepository.currentOrLoad()
                automationManager.evaluate(settings)
                shareSession.publishTick()
                checkLightTransition(data.lightOn, settings)
                evaluateAutoRecordOnTelemetry(data, settings)
                if (settings.engineSoundEnabled) {
                    engineSoundEngine.pushTelemetry(data.speed, data.pwm)
                }
                handleAccelSplits(data, settings)
                checkChargeAlerts(data, settings)
                logGpsFix(data)
            }
        }

        // Apply engine settings + lifecycle on settings changes and connection
        lifecycleScope.launch {
            var hudWasOn = false
            var engoLinkedTo: String? = null
            var watchMapWasEnabled: Boolean? = null
            settingsRepository.settings.collect { s ->
                // Notification builder reads the speed unit without suspending;
                // mirror the latest value here every settings update.
                speedUnitCached = com.eried.eucplanet.util.Units.effectiveSpeedUnit(s)
                distanceUnitCached = com.eried.eucplanet.util.Units.effectiveDistanceUnit(s)
                tempUnitCached = com.eried.eucplanet.util.Units.effectiveTempUnit(s)
                pressureUnitCached = com.eried.eucplanet.util.Units.effectivePressureUnit(s)
                altitudeUnitCached = com.eried.eucplanet.util.Units.effectiveAltitudeUnit(s)
                widgetMetricsCached = s.widget.metrics
                widgetActionsCached = s.widget.actions
                widgetStandaloneCached = s.widget.standaloneActions
                lastDeviceNameCached = s.lastDeviceName
                // The flag the periodic-report loop actually reads.
                voicePeriodicCached = s.voiceEnabled
                notifActionsEnabledCached = s.notificationActionsEnabled
                notifActionsCsvCached = s.notificationActions
                // Phone HUD follows the settings toggle the way the HUD server
                // does, so turning it on takes effect without a reconnect.
                phoneHudEnabledCached = s.phoneHudEnabled
                phoneHudJsonCached = s.phoneHudOverlayJson
                phoneHudOnlyWhenAwayCached = s.phoneHudOnlyWhenAway
                applyPhoneHud()
                // Repaint on a settings change: the rider reconfiguring the
                // widget expects it to change now, not at the next telemetry
                // frame, which may never arrive with no wheel connected.
                //
                // AFTER every mirrored field above, not before. This used to run
                // first, so it painted from the previous voicePeriodicCached:
                // tapping the widget's voice button wrote the setting, and this
                // repaint immediately put the old label back, which read as the
                // button doing nothing at all.
                renderWidgetFromCurrentState()

                engineSoundEngine.applySettings(s)
                engineSoundEngine.setConnected(
                    wheelRepository.connectionState.value == ConnectionState.CONNECTED,
                    s
                )
                // The screen-off volume keys live only while both switches are
                // on and the service runs, so the phone gets its buttons back
                // the moment the rider turns the option off or stops the app.
                val wantVolumeKeys = s.volumeKeysEnabled && s.volumeKeysScreenOff
                if (wantVolumeKeys && volumeKeySession == null) {
                    volumeKeySession = com.eried.eucplanet.flic.VolumeKeySession(
                        this@WheelService, settingsRepository, get()
                    ).also { it.start() }
                } else if (!wantVolumeKeys && volumeKeySession != null) {
                    volumeKeySession?.stop()
                    volumeKeySession = null
                }
                // HUD server lives only while the toggle is on AND the service
                // is running. Watching the settings flow rather than checking
                // once at onCreate so the rider can toggle it mid-session.
                // Debug prop `debug.eucplanet.hud.force=true` bypasses the
                // toggle for emulator testing, where finding the Compose
                // switch coordinates over adb is painful. No effect on real
                // devices, which never have this prop set.
                val forceOn = com.eried.eucplanet.hud.protocol.HudDebug
                    .read("debug.eucplanet.hud.force") == "true"
                val effective = s.hudServerEnabled || forceOn
                if (effective != hudWasOn) {
                    if (effective) hudServer.start() else hudServer.stop()
                    hudWasOn = effective
                }
                // ENGO glasses HUD: independent BLE output, started on its own toggle.
                // Linked to the paired glasses while the link is on; a new
                // pair, Disconnect or Forget device ends the old link first.
                val engoTarget = s.engoHud.pairedAddress?.takeIf { s.engoHud.enabled }
                if (engoTarget != engoLinkedTo) {
                    if (engoLinkedTo != null) engoHudRenderer.stop()
                    if (engoTarget != null) engoHudRenderer.start(engoTarget)
                    engoLinkedTo = engoTarget
                }
                val previousWatchMapEnabled = watchMapWasEnabled
                if (s.watchMap.enabled != previousWatchMapEnabled) {
                    watchMapWasEnabled = s.watchMap.enabled
                    if (!s.watchMap.enabled &&
                        (previousWatchMapEnabled == true || watchMapStartRequested)
                    ) {
                        wearMapBridge.onPublisherTick()
                        watchMapStartRequested = false
                        reevaluateKeepAlive()
                    }
                }
            }
        }

        // Engine ducks itself while TTS is speaking.
        lifecycleScope.launch {
            voiceService.isSpeaking.collect { speaking ->
                engineSoundEngine.setVoiceActive(speaking)
            }
        }

        // Speed→RPM mapping uses the wheel's top speed as the reference so 30 km/h on a
        // V11 (max 50) revs harder than 30 km/h on a P6 (max 150).
        lifecycleScope.launch {
            wheelRepository.maxSpeedCap.collect { cap ->
                engineSoundEngine.setMaxSpeedRef(cap)
            }
        }

        // Start periodic voice announcements
        startVoiceLoop()

        // Auto-record idle timeout loop (1 Hz)
        startAutoRecordIdleLoop()

        // Reset idle timer whenever a new recording starts so the stop-after-idle
        // threshold is measured from the fresh start, not from some stale
        // lastMotionAtMs left over from a prior session.
        lifecycleScope.launch {
            tripRepository.recording.collect { isRecording ->
                if (isRecording) lastMotionAtMs = android.os.SystemClock.elapsedRealtime()
                // Repaint: a RECORD button's label and the action behind it both
                // depend on this. Everything else the widget shows arrives on a
                // telemetry frame, but recording can start and stop with no
                // wheel connected, so nothing else would refresh it and the
                // button was left reading "Stop" after the trip had ended.
                renderWidgetFromCurrentState()
            }
        }

        // The Phone HUD hides while the app is in front, so it has to follow
        // the foreground flag as well as the settings.
        lifecycleScope.launch {
            com.eried.eucplanet.util.AppForeground.isForeground.collect {
                applyPhoneHud()
                // A background start can leave the service on Bluetooth only.
                // Opening the app is when Android allows location again, and
                // nothing else is sure to send a start then, so ask here.
                regainLocationIfVisible()
            }
        }

        // ...and while the app is in picture-in-picture, which it has to be
        // told about separately or the HUD would never come back on the way
        // out of PIP.
        lifecycleScope.launch {
            com.eried.eucplanet.util.PipHost.inPip.collect { applyPhoneHud() }
        }

        // Same for the lock state, which a LOCK button's label reads and which
        // can change without a telemetry frame following it.
        lifecycleScope.launch {
            wheelRepository.locked.collect { renderWidgetFromCurrentState() }
        }

        // Monitor connection state for announcements + auto-record
        lifecycleScope.launch {
            wheelRepository.connectionState.collect { state ->
                if (lastConnectionState != null && state != lastConnectionState) {
                    val settings = settingsRepository.get()

                    when (state) {
                        ConnectionState.CONNECTED -> {
                            // Fresh connection: the session suspensions are spent,
                            // auto-lights and proximity lock follow their settings again
                            automationManager.clearLightsSuspension()
                            automationManager.clearLockSuspension()
                            if (settings.announceConnection) {
                                voiceService.announceEvent(getString(R.string.voice_wheel_connected))
                            }
                            // Auto-record: start recording when wheel connects, unless the user
                            // gated it on "start in motion"; then the telemetry handler starts it.
                            if (settings.autoRecord && !settings.autoRecordStartInMotion &&
                                !tripRepository.recording.value) {
                                lifecycleScope.launch { tripRepository.startRecording() }
                            }
                            engineSoundEngine.setConnected(true, settings)
                        }
                        ConnectionState.DISCONNECTED -> {
                            // A new wheel, or the same one after a gap, must not
                            // average across the break.
                            voiceService.clearTelemetryHistory()
                            // Drop the widget back to dashes. Without this it
                            // keeps the last live numbers, which a rider
                            // glancing at the launcher reads as current.
                            renderWidget(null)
                            // Same for the ongoing notification. The repository
                            // zeroes the speed on disconnect, but that final
                            // emission can land inside updateNotification's
                            // 1 Hz throttle and be dropped, leaving the last
                            // "1.4 mph | 84%" line up for hours. Post the state
                            // once, unthrottled, so it reads "Disconnected".
                            if (!shuttingDown) {
                                postNotificationIfChanged(buildNotification(null))
                            }
                            // Only announce if we were actually connected (not just reconnect cycling)
                            if (lastConnectionState == ConnectionState.CONNECTED && settings.announceConnection) {
                                voiceService.announceEvent(getString(R.string.voice_wheel_disconnected))
                            }
                            lastLightOn = null
                            engineSoundEngine.setConnected(false, settings)
                            // Speed-based auto-volume drives STREAM_MUSIC down at
                            // standstill; put the rider's baseline back on
                            // disconnect so it isn't left turned down.
                            automationManager.restoreBaselineVolume()
                            automationManager.resetMediaControl()
                            automationManager.onProximityLinkLost()
                            // Drop the run in flight so the gap until the next
                            // sample cannot be read as one very slow step. The
                            // session's times are kept: a wheel powered off for
                            // a coffee is the same wheel, and the rider is still
                            // racing the same numbers. A different wheel resets
                            // them in WheelRepository.connect().
                            accelSplitRepository.pause()
                        }
                        else -> {}
                    }
                }
                lastConnectionState = state
            }
        }

        // GPS voice: speak only GENUINE satellite acquired/lost events. The
        // TripRepository signal state machine emits these and never the app's own
        // power management, so opening the app, connecting a wheel, and the idle
        // power-down all stay silent.
        lifecycleScope.launch {
            tripRepository.gpsSignalEvents.collect { event ->
                if (!settingsRepository.get().announceGps) return@collect
                val res = when (event) {
                    com.eried.eucplanet.data.model.GpsSignalEvent.ACQUIRED -> R.string.voice_gps_acquired
                    com.eried.eucplanet.data.model.GpsSignalEvent.LOST -> R.string.voice_gps_lost
                }
                voiceService.announceEvent(getString(res))
            }
        }

        // Start GPS tracking for trip recording (only if permission granted)
        if (locationForegroundReady) {
            tripRepository.startLocationUpdates()
        } else {
            Log.w(TAG, "Location permission not granted, GPS tracking disabled")
        }

        // Surface the next maneuver in the ongoing notification while navigating.
        // Throttled to 1 Hz so a per-GPS-fix NavState stream doesn't spam
        // notify(), but an active<->inactive flip always refreshes immediately
        // so the text reverts the moment navigation starts or ends.
        lifecycleScope.launch {
            var lastNavActive = false
            var lastNavNotifyMs = 0L
            navigationEngine.navState.collect { nav ->
                val now = System.currentTimeMillis()
                if (!shuttingDown &&
                    (nav.active != lastNavActive || now - lastNavNotifyMs >= 1000L)) {
                    lastNavActive = nav.active
                    lastNavNotifyMs = now
                    postNotificationIfChanged(buildNotification(wheelRepository.wheelData.value), now)
                }
            }
        }
    }

    private suspend fun reevaluateKeepAlive() {
        val s = settingsRepository.get()
        val stillNeeded =
            wheelRepository.connectionState.value != ConnectionState.DISCONNECTED ||
                tripRepository.recording.value ||
                navigationEngine.navState.value.active ||
                s.hudServerEnabled ||
                s.phoneHudEnabled ||
                s.watchMap.enabled ||
                shareSession.state.value is ShareState.Joined ||
                (s.voiceEnabled && s.voiceAnnounceWhen == "ALWAYS")
        if (!s.keepAppAlive && !stillNeeded) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            inForeground = false
            stopSelfResult(lastStartId)
        }
    }

    /**
     * We were started with startForegroundService() but cannot declare our
     * real foreground type (the rider revoked Bluetooth and location). A bare
     * stopSelf() here breaks that promise and Android kills the whole app with
     * ForegroundServiceDidNotStartInTimeException, which is what a rider who
     * denied the permission and then tapped a wheel used to get. Honour the
     * promise first with a type that needs no permission, then stop; if even
     * that is refused, stop the old way, no worse than before.
     *
     * API 34+ uses shortService, which must also be listed in the manifest's
     * foregroundServiceType or Android rejects it. Below 34 there is no
     * shortService, and type 0 (none) is accepted there.
     */
    private fun stopWithoutBreakingTheForegroundPromise() {
        val fallbackType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
        } else {
            0
        }
        runCatching {
            startForeground(NOTIFICATION_ID, buildNotification(null), fallbackType)
        }.onFailure { Log.w(TAG, "Foreground fallback refused: ${it.message}") }
        inForeground = false
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        lastStartId = startId
        if (!inForeground && !shuttingDown && !promoteWithAvailableTypes()) {
            stopWithoutBreakingTheForegroundPromise()
            return START_NOT_STICKY
        }
        regainLocationIfVisible()

        when (intent?.action) {
            ACTION_CONNECT -> {
                // Hard guard against starting a BLE connection before the
                // rider has granted BLUETOOTH_CONNECT. BluetoothGatt's
                // binder will throw a SecurityException straight out of
                // native code if we proceed without it, taking the whole
                // process down, including any system permission dialog
                // that's currently in front. Bail silently here; the
                // Dashboard's autoConnectIfNeeded already gates on the
                // same permission, this is the belt to its braces.
                val canBt = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                    hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
                if (!canBt) {
                    Log.w(TAG, "ACTION_CONNECT before BLUETOOTH_CONNECT granted, skipping")
                    return START_NOT_STICKY
                }
                val address = intent.getStringExtra(EXTRA_ADDRESS)
                val name = intent.getStringExtra(EXTRA_NAME)
                val isAuto = intent.getBooleanExtra(EXTRA_AUTO, false)
                if (address != null) {
                    wheelRepository.connect(address, name, isAuto)
                }
            }
            ACTION_DISCONNECT -> {
                wheelRepository.disconnect()
            }
            // A tap from the notification, a widget or the car screen is a hand
            // on the light or lock like the dashboard's, so the automation steps
            // aside for the session instead of undoing it on its next tick.
            ACTION_TOGGLE_LIGHT -> {
                automationManager.notifyManualLightChange()
                wheelRepository.toggleLight()
            }
            ACTION_TOGGLE_LOCK -> {
                automationManager.notifyManualLockChange()
                wheelRepository.toggleLock()
            }
            ACTION_HORN -> wheelRepository.sendHorn()
            // voiceEnabled, NOT voicePeriodicEnabled. The periodic-report loop
            // gates on voiceEnabled (see the comment there); voicePeriodicEnabled
            // is retired, so flipping it changed nothing a rider could hear while
            // the button relabelled itself as though it had worked.
            ACTION_TOGGLE_VOICE -> lifecycleScope.launch {
                val on = !settingsRepository.get().voiceEnabled
                settingsRepository.update { it.copy(voiceEnabled = on) }
                voicePeriodicCached = on
                // Repaint at once so the button label matches the new state
                // without waiting for the next telemetry frame, which may never
                // arrive if no wheel is connected.
                renderWidgetFromCurrentState()

            }
            ACTION_START_RECORDING -> {
                lifecycleScope.launch { tripRepository.startRecording() }
            }
            ACTION_STOP_RECORDING -> {
                lifecycleScope.launch { tripRepository.stopRecording() }
            }
            ACTION_START_NAVIGATION -> {
                // The engine drives navigation; the service just guarantees GPS
                // keeps flowing and the process stays alive while guiding.
                tripRepository.startLocationUpdates()
            }
            ACTION_START_WATCH_MAP -> {
                watchMapStartRequested = true
                val enabled = kotlinx.coroutines.runBlocking {
                    settingsRepository.get().watchMap.enabled
                }
                if (enabled) {
                    if (promoteWithAvailableTypes()) {
                        wearMapBridge.onServiceStarted()
                    } else {
                        Log.w(TAG, "Watch map foreground promotion unavailable")
                    }
                    wearMapBridge.onPublisherTick()
                } else {
                    wearMapBridge.onPublisherTick()
                    watchMapStartRequested = false
                    lifecycleScope.launch { reevaluateKeepAlive() }
                }
            }
            ACTION_STOP_NAVIGATION -> {
                navigationEngine.stop()
            }
            ACTION_STOP_KEEPALIVE -> {
                lifecycleScope.launch { reevaluateKeepAlive() }
            }
            ACTION_STOP_ALL_AND_KILL -> {
                // Mark first, drop foreground status second, then stopSelf
                // last. Order matters: stopForeground clears the FG flag
                // so START_NOT_STICKY actually keeps Android from
                // resurrecting us; if we skipped that, the SIGKILL at the
                // end of onDestroy looked like a crash and the OS
                // restarted the service (and re-spawned MainActivity off
                // the launcher route, which the rider was seeing as a
                // grey screen + "app reset"). Returning START_NOT_STICKY
                // below seals it: even if Android wanted to redeliver,
                // this intent's stickiness is disabled.
                killProcessOnDestroy = true
                locationForegroundReady = false
                // From the notification button only: onDestroy must close the
                // watch(es) too. The in-app path already did and omits the extra.
                closeWatchOnKill = intent?.getBooleanExtra(EXTRA_CLOSE_WATCH, false) == true
                // Stop All clears the running trip meter (car-odometer reset):
                // zero the total and wipe the split log. Block on the write so the
                // wipe is durable before the SIGKILL at the end of onDestroy - a
                // fire-and-forget persist would race the kill and could be lost.
                runCatching {
                    kotlinx.coroutines.runBlocking { tripMeterRepository.resetAndPersist() }
                }
                // Gate notify() BEFORE removing the notification, so a telemetry /
                // nav emission racing this teardown can't re-post it afterwards.
                shuttingDown = true
                stopForeground(STOP_FOREGROUND_REMOVE)
                inForeground = false
                // Belt-and-braces: explicitly cancel by id in case an update
                // slipped in just before shuttingDown latched.
                getSystemService(NotificationManager::class.java)
                    .cancel(NOTIFICATION_ID)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        runCatching { unregisterReceiver(screenReceiver) }
        runCatching { volumeKeySession?.stop() }
        volumeKeySession = null
        locationForegroundReady = false
        // Any destroy path (not just Stop All) tears the notification down and
        // stops further re-posts, so an ordinary stopSelf() can't leave it behind
        // either.
        shuttingDown = true
        try {
            getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        } catch (_: Exception) {}
        // Send one last DataMap so the watch flips to its disconnected
        // ("--") state instantly. If the process is hard-killed and this
        // line never runs, the watch's 3-s stale timer kicks in as
        // fallback. Either way the rider never sees a frozen-stale dial.
        try { wearBridge.publishFarewell() } catch (_: Exception) {}
        try { garminBridge.publishFarewell() } catch (_: Exception) {}
        try { amazfitBridge.publishFarewell() } catch (_: Exception) {}
        // Stop All from the notification button lands here directly, so nothing
        // has told the paired watch(es) to CLOSE - the farewell above only flips
        // them to a disconnected "--" dial, leaving the watch app open. Send the
        // QUIT now, mirroring DashboardViewModel.stopEverything and gated on the
        // same watchCloseOnExit setting. Runs on a short-lived worker because
        // sendCloseToWatchBlocking uses Tasks.await(), which throws on the main
        // thread; join (capped) so Garmin's QUIT - which dies with our process -
        // lands before the SIGKILL at the end of onDestroy.
        if (closeWatchOnKill) {
            runCatching {
                val closer = Thread {
                    runCatching {
                        if (kotlinx.coroutines.runBlocking { settingsRepository.get() }.watchCloseOnExit) {
                            try { wearBridge.sendCloseToWatchBlocking() } catch (_: Exception) {}
                            try { garminBridge.sendCloseToWatchBlocking() } catch (_: Exception) {}
                            try { amazfitBridge.sendCloseToWatchBlocking() } catch (_: Exception) {}
                        }
                    }
                }
                closer.start()
                closer.join(2500)
            }
        }
        // Same farewell for the widget, and for the same reason. Nothing else
        // repaints it on the way out: the DISCONNECTED collector that would
        // normally drop it back to dashes lives on lifecycleScope, which
        // super.onDestroy cancels, and Stop All then kills the process outright.
        // The widget was left reading "Connected" with the last speed and
        // battery, with bright buttons that fire into a service that is gone.
        try { renderWidget(null) } catch (_: Exception) {}
        // The window belongs to this service; nothing else would remove it.
        try { phoneHudWindow.hide() } catch (_: Exception) {}
        synchronized(phoneHudHistory) {
            phoneHudHistory.clear()
            phoneHudHistoryShown = emptyList()
            phoneHudHistoryAtMs = 0L
        }
        try { hudServer.stop() } catch (_: Exception) {}
        try { engoHudRenderer.stop() } catch (_: Exception) {}
        voiceJob?.cancel()
        engineSoundEngine.stop()
        // Restore the rider's media volume if speed-based auto-volume scaled it
        // down. onDestroy cancels the connection-state collector above, so the
        // disconnect restore may not run on Stop All - do it explicitly here.
        automationManager.restoreBaselineVolume()
        automationManager.resetMediaControl()
        automationManager.resetProximityLock()
        shareSession.leave()
        voiceService.release("service")
        wearMapBridge.onServiceStopped()
        tripRepository.stopLocationUpdates()
        // Finish the trip before anything below can end it. It was launched on
        // lifecycleScope, which super.onDestroy() cancels at the first
        // suspension, and on Stop All the process dies right after: the trip
        // kept no end time or distance until the next cold start rebuilt it.
        if (tripRepository.recording.value) {
            if (killProcessOnDestroy) {
                // The kill below waits for it, capped well under any ANR limit.
                kotlinx.coroutines.runBlocking {
                    kotlinx.coroutines.withTimeoutOrNull(3_000L) { tripRepository.stopRecording() }
                }
            } else {
                // The process lives on: finish it on a scope this service
                // does not own.
                @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
                kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    tripRepository.stopRecording()
                }
            }
        }
        wheelRepository.disconnect()
        // On a Stop All (process kill), also close the external GPS (Dragy)
        // GATT first. Without this the Bluetooth stack keeps the connection
        // open for our killed process: the box never powers down (LED stays on,
        // battery drains), the vendor app can't connect, and it looks like EUC
        // Planet "reconnects" because the link was never actually dropped.
        // disconnect() cancels the auto-reconnect loop too, so it stays down.
        // Gated on the kill path so an ordinary teardown (process surviving)
        // leaves the app-scoped GPS connection with the repository that owns it.
        if (killProcessOnDestroy) {
            try { externalGpsRepository.disconnect() } catch (_: Exception) {}
        }
        super.onDestroy()
        // Last thing: if this destroy was driven by Stop All, SIGKILL
        // our own process. Doing it here (instead of from the activity
        // via a delayed Handler) means we kill the moment our cleanup
        // is done -- no arbitrary timer window where the OS keeps the
        // app card around as a cached zombie.
        if (killProcessOnDestroy) {
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    // --- Auto-record motion gating ---

    // Timestamp of the last sample in motion (|speed| > MOTION_MIN_KMH) while
    // connected. Used by the idle-timeout loop to decide when to auto-stop.
    // Written from the telemetry collector's worker thread and from the main
    // thread loops, so it must be visible to both.
    // On the clock that never jumps: on the wall clock a time fix that
    // stepped back made the idle time negative, and the trip never auto-stopped.
    @Volatile
    private var lastMotionAtMs: Long = 0L

    private fun evaluateAutoRecordOnTelemetry(
        data: WheelData,
        settings: com.eried.eucplanet.data.model.AppSettings
    ) {
        if (!settings.autoRecord) return
        val moving = AutoRecordPolicy.isMoving(data.speed)
        if (moving) lastMotionAtMs = android.os.SystemClock.elapsedRealtime()

        // Motion-linked loop: start on first motion and restart after each idle auto-stop.
        if (AutoRecordPolicy.shouldStart(
                settings,
                moving = moving,
                connected = wheelRepository.connectionState.value == ConnectionState.CONNECTED,
                alreadyRecording = tripRepository.recording.value,
            )
        ) {
            lifecycleScope.launch { tripRepository.startRecording() }
        }
    }

    private fun startAutoRecordIdleLoop() {
        lifecycleScope.launch {
            while (true) {
                // Only a recording can be auto-stopped. Waiting here instead of
                // checking once a second keeps an idle phone asleep; it used to
                // parse every setting on the main thread each second, all night.
                if (!tripRepository.recording.value) tripRepository.recording.first { it }
                delay(1000L)
                val settings = settingsRepository.currentOrLoad()
                if (!settings.autoRecord || !settings.autoRecordStartInMotion) continue
                if (!tripRepository.recording.value) continue

                val connected = wheelRepository.connectionState.value == ConnectionState.CONNECTED
                val moving = connected && kotlin.math.abs(wheelRepository.wheelData.value.speed) > MOTION_MIN_KMH
                if (moving) {
                    lastMotionAtMs = android.os.SystemClock.elapsedRealtime()
                    continue
                }

                // Idle = not moving OR disconnected. Give a short grace period when we just started
                // recording so we don't instantly stop a recording that began before the wheel moves.
                if (lastMotionAtMs == 0L) lastMotionAtMs = android.os.SystemClock.elapsedRealtime()
                val idleMs = android.os.SystemClock.elapsedRealtime() - lastMotionAtMs
                if (AutoRecordPolicy.shouldStop(settings, recording = true, idleMs = idleMs)) {
                    Log.i(TAG, "Auto-stop: idle for ${idleMs / 1000}s (connected=$connected)")
                    tripRepository.stopRecording()
                }
            }
        }
    }

    private fun checkLightTransition(current: Boolean, settings: com.eried.eucplanet.data.model.AppSettings) {
        val previous = lastLightOn
        lastLightOn = current
        // Skip the first observation; that's the state we inherit on connect,
        // not a change the user should hear.
        if (previous == null || previous == current) return
        if (!settings.announceLights) return
        voiceService.announceEvent(
            getString(if (current) R.string.voice_lights_on else R.string.voice_lights_off)
        )
    }

    // --- Periodic voice announcements ---

    private val audioManager by lazy {
        getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    private fun startVoiceLoop() {
        voiceJob?.cancel()
        voiceJob = lifecycleScope.launch {
            while (true) {
                delay(settingsRepository.currentOrLoad().voiceIntervalSeconds * 1000L)
                // Re-read settings *after* the wait, not before it. If the rider
                // turns "Report status periodically" off during the countdown, the
                // pending report is dropped instead of one last one slipping through.
                // Only this periodic report is gated here, alarm/trigger/nav voice
                // lives on separate paths and is unaffected.
                val settings = settingsRepository.currentOrLoad()
                // Gate on the single visible "Enable periodic reports" toggle
                // (voiceEnabled). The old `&& voicePeriodicEnabled` required a
                // second flag that no Settings control ever set - it defaulted
                // false and was only reachable from the dashboard voice menu /
                // wizard, so turning the labelled Settings toggle on produced no
                // periodic reports at all. voicePeriodicEnabled is now retired
                // (the dashboard quick-toggle drives voiceEnabled too).
                if (settings.voiceEnabled) {
                    val connected = wheelRepository.connectionState.value == ConnectionState.CONNECTED
                    val data = wheelRepository.wheelData.value
                    // "RIDING" = the same "in motion" test that auto-starts a trip
                    // recording (shared MOTION_MIN_KMH), so the two stay in lockstep.
                    val moving = connected && kotlin.math.abs(data.speed) > MOTION_MIN_KMH
                    val allowed = when (settings.voiceAnnounceWhen) {
                        "ALWAYS" -> true
                        "RIDING" -> moving
                        else -> connected   // "CONNECTED" + any legacy/unknown value
                    }
                    if (!allowed) continue
                    // Extra opt-in condition: only speak while audio is on an
                    // external output (headphones / Bluetooth / wired / USB).
                    if (settings.voiceAnnounceRequireExternal &&
                        !AudioOutput.isExternalActive(audioManager)) continue
                    voiceService.announceStatus(data, settings, isRecording = tripRepository.recording.value)
                }
            }
        }
    }

    // --- Acceleration splits (RaceBox-style) ---

    private fun handleAccelSplits(data: WheelData, settings: AppSettings) {
        val cfg = settings.accelSplit
        // Fire on the feature's own toggle only, like the other event
        // announcements (connection, GPS, lights). Do NOT also gate on
        // settings.voiceEnabled: that field is the "Report status periodically"
        // switch, so gating here silenced split announcements for any rider who
        // turned periodic reports off while wanting acceleration splits on.
        if (!cfg.enabled) {
            // Off is a pause, not a reset. The dashboard button cycles through
            // off mid-ride, and losing the session's bests on every tap would
            // make it a button nobody presses.
            accelSplitRepository.pause()
            return
        }
        val unit = com.eried.eucplanet.util.Units.effectiveSpeedUnit(settings)
        val speed = com.eried.eucplanet.util.Units.speed(data.speed, unit).toDouble()
        // announceEvent queues (QUEUE_ADD) and never drops, so a step crossed
        // while the previous line is still speaking is voiced right after.
        for (s in accelSplitRepository.onSample(cfg, data.timestamp, speed)) {
            val text = AccelSplitVoice.splitText(this, s, cfg)
            Log.i(TAG, "accel split: $text")
            com.eried.eucplanet.diagnostics.DiagnosticsLogger.note("accel_split: $text")
            voiceService.announceEvent(text)
        }
    }

    // --- Notification ---

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
            // Show the live speed/battery on a secure lock screen instead of
            // "Contents hidden". The user's system "Notifications on lock screen"
            // setting still has the final say.
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val manager = getSystemService(NotificationManager::class.java)
        // Drop the pre-v2 channel so its old (private) lock-screen setting and
        // duplicate entry don't linger in system settings.
        runCatching { manager.deleteNotificationChannel(CHANNEL_ID_LEGACY) }
        manager.createNotificationChannel(channel)

        ChargeAlertNotification.ensureChannel(this)
    }

    // --- Charge alerts ---

    private var chargeAlertState = ChargeAlertPolicy.State()

    /**
     * Tell the rider when the pack passes 80%, their own level, or
     * finishes, if they asked.
     *
     * Runs on every telemetry frame, which is why the deciding is in
     * [ChargeAlertPolicy] and only the posting is here.
     */
    private fun checkChargeAlerts(data: WheelData, settings: AppSettings) {
        val step = ChargeAlertPolicy.step(
            chargeAlertState,
            wheelRepository.chargeStatus.value,
            data.batteryPercent,
            want80 = settings.chargingNotify80,
            wantFull = settings.chargingNotifyFull,
            customMark = if (settings.chargingNotifyCustom) settings.chargingNotifyCustomPct else 0,
        )
        chargeAlertState = step.state
        when (step.alert) {
            ChargeAlertPolicy.Alert.AT_80 -> postChargeAlert(
                R.string.charge_alert_80_title, R.string.charge_alert_80_text,
            )
            ChargeAlertPolicy.Alert.FULL -> postChargeAlert(
                R.string.charge_alert_full_title, R.string.charge_alert_full_text,
            )
            ChargeAlertPolicy.Alert.CUSTOM -> postChargeAlert(
                getString(R.string.charge_alert_custom_title, settings.chargingNotifyCustomPct),
                getString(R.string.charge_alert_custom_text),
            )
            ChargeAlertPolicy.Alert.NONE -> Unit
        }
    }

    private fun postChargeAlert(titleRes: Int, textRes: Int) =
        postChargeAlert(getString(titleRes), getString(textRes))

    private fun postChargeAlert(title: String, text: String) {
        if (shuttingDown) return
        if (!hasPermission(Manifest.permission.POST_NOTIFICATIONS)) return
        val open = PendingIntent.getActivity(
            this, REQ_CHARGE_ALERT,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EXTRA_OPEN_CHARGING, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = ChargeAlertNotification.build(this, title, text, open)
        runCatching {
            getSystemService(NotificationManager::class.java)
                .notify(ChargeAlertNotification.NOTIFICATION_ID, n)
        }
    }

    /** Opens the app from the notification. Built once: it never changes. */
    private val openAppIntent: PendingIntent by lazy {
        PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNotification(data: WheelData?): Notification {
        val pendingIntent = openAppIntent

        val nav = navigationEngine.navState.value
        val text = if (nav.active) {
            // Navigation takes over the notification text so a pocketed phone
            // still shows the next move.
            listOf(nav.primaryText, nav.distanceText)
                .filter { it.isNotBlank() }
                .joinToString("  ·  ")
                .ifBlank { getString(R.string.nav_title) }
        } else if (data != null && data.speed > 0) {
            val displaySpeed = com.eried.eucplanet.util.Units.speed(data.speed, speedUnitCached)
            val speedUnit = com.eried.eucplanet.util.Units.speedUnit(this, speedUnitCached)
            "%.1f %s | %d%% | %.1f V".format(displaySpeed, speedUnit, data.batteryPercent, data.voltage)
        } else {
            val state = wheelRepository.connectionState.value
            state.name.lowercase().replaceFirstChar { it.uppercase() }
        }

        // Title = the wheel's name (Tesla shows the car name here), so the
        // expanded notification doesn't repeat the app name that's already in
        // the header. Prefer the actively-connected name; fall back to the last
        // paired wheel; only show the app name when we've never paired one.
        val wheelName = wheelRepository.connectedDeviceName.value
            ?: lastDeviceNameCached
            ?: getString(R.string.app_name)

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(wheelName)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            // Full content on a secure lock screen (pairs with the channel's
            // PUBLIC lockscreenVisibility above).
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        // No setSilent(true): IMPORTANCE_LOW already means no sound/peek, and
        // tagging it silent made lock screens set to "hide silent
        // notifications" suppress it entirely.
        // Lockdown strips the notification buttons: they are another surface
        // that could reach a gated action.
        if (!legalLockdown.isEngaged()) {
            buildNotificationActions(nav.active, data).forEach { builder.addAction(it) }
        }
        return builder.build()
    }

    /**
     * The rider's chosen quick-action buttons (up to 3). Labels are context
     * aware - Lock/Unlock, Light on/off, Record/Stop - and STOP_NAV is only
     * shown while navigating (Android can't grey out a notification action).
     */
    private fun buildNotificationActions(
        navActive: Boolean,
        data: WheelData?
    ): List<NotificationCompat.Action> {
        if (!notifActionsEnabledCached) return emptyList()
        val locked = wheelRepository.locked.value
        val lightOn = data?.lightOn ?: false
        val recording = tripRepository.recording.value
        return com.eried.eucplanet.data.model.NotificationActionType
            .parse(notifActionsCsvCached).mapNotNull { type ->
                when (type) {
                    com.eried.eucplanet.data.model.NotificationActionType.STOP_ALL ->
                        notifAction(type, android.R.drawable.ic_menu_close_clear_cancel,
                            getString(R.string.notif_btn_stop_all), ACTION_STOP_ALL_AND_KILL)
                    com.eried.eucplanet.data.model.NotificationActionType.LOCK ->
                        notifAction(type, android.R.drawable.ic_lock_lock,
                            getString(if (locked) R.string.notif_btn_unlock else R.string.notif_btn_lock),
                            ACTION_TOGGLE_LOCK)
                    com.eried.eucplanet.data.model.NotificationActionType.LIGHT ->
                        notifAction(type, android.R.drawable.ic_menu_view,
                            getString(if (lightOn) R.string.notif_btn_light_off else R.string.notif_btn_light_on),
                            ACTION_TOGGLE_LIGHT)
                    com.eried.eucplanet.data.model.NotificationActionType.RECORD ->
                        notifAction(type, android.R.drawable.ic_menu_save,
                            getString(if (recording) R.string.notif_btn_stop_record else R.string.notif_btn_record),
                            if (recording) ACTION_STOP_RECORDING else ACTION_START_RECORDING)
                    com.eried.eucplanet.data.model.NotificationActionType.HORN ->
                        notifAction(type, android.R.drawable.ic_lock_silent_mode_off,
                            getString(R.string.notif_btn_horn), ACTION_HORN)
                    com.eried.eucplanet.data.model.NotificationActionType.DISCONNECT ->
                        notifAction(type, android.R.drawable.ic_menu_close_clear_cancel,
                            getString(R.string.notif_btn_disconnect), ACTION_DISCONNECT)
                    com.eried.eucplanet.data.model.NotificationActionType.STOP_NAV ->
                        if (navActive) notifAction(type, android.R.drawable.ic_menu_directions,
                            getString(R.string.notif_btn_stop_nav), ACTION_STOP_NAVIGATION) else null
                }
            }
    }

    private fun notifAction(
        type: com.eried.eucplanet.data.model.NotificationActionType,
        icon: Int,
        label: String,
        action: String
    ): NotificationCompat.Action {
        val actionIntent = Intent(this, WheelService::class.java).setAction(action)
        // Stop All from the notification must also close the paired watch(es);
        // the flag tells onDestroy to send the QUIT (the in-app path does its own).
        if (action == ACTION_STOP_ALL_AND_KILL) {
            actionIntent.putExtra(EXTRA_CLOSE_WATCH, true)
        }
        // The intent for an action never changes, and every getService is a
        // Binder call: built once each, not on every 1 Hz notification build.
        val pi = notifIntents.getOrPut(action) {
            PendingIntent.getService(
                this, 200 + type.ordinal,
                actionIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        return NotificationCompat.Action.Builder(icon, label, pi).build()
    }

    private val notifIntents = java.util.concurrent.ConcurrentHashMap<String, PendingIntent>()

    @Volatile private var lastNotificationUpdate = 0L
    @Volatile private var screenOn = true
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenOn = intent.action == Intent.ACTION_SCREEN_ON
            if (screenOn) lastNotificationUpdate = 0L  // fresh numbers on the next frame
        }
    }

    // --- Home screen widget ---------------------------------------------------

    private var lastWidgetUpdate = 0L

    /**
     * Repaint the widget from live telemetry, at most once a second.
     *
     * Telemetry can arrive several times a second; a RemoteViews update crosses
     * a Binder into the launcher's process and re-inflates the layout there, so
     * pushing every frame would burn battery on both sides for numbers no one
     * can read that fast. Skipped entirely when no widget is placed.
     *
     * Connection state comes from the repository, NOT from the presence of
     * telemetry: wheelData is a StateFlow holding its last value indefinitely,
     * so a disconnected wheel still has numbers.
     */
    private fun pushWidget(data: WheelData) {
        if (legalLockdown.isEngaged()) return  // lockdown stops the widgets
        // Throttle first: isPlaced() asks the system once per widget kind, and
        // asked on every frame it was the service's biggest cost while riding.
        val now = System.currentTimeMillis()
        if (now - lastWidgetUpdate < 1_000L) return
        lastWidgetUpdate = now
        // Even at 1 Hz that was seven Binder calls a second with no widget on
        // the home screen. Placement is re-checked every 30 s; a widget placed
        // in between paints itself from the stored snapshot in onUpdate.
        if (now - widgetPlacedCheckedMs >= WIDGET_PLACED_RECHECK_MS) {
            widgetPlacedCheckedMs = now
            widgetPlaced = com.eried.eucplanet.widget.EucWidget.isPlaced(this)
        }
        if (!widgetPlaced) return
        renderWidget(data, placedKnown = true)
    }

    private var widgetPlaced = false
    private var widgetPlacedCheckedMs = 0L

    /**
     * Put the Phone HUD window up or take it down to match the settings.
     *
     * Idempotent: show() is a no-op when the window is already there, so this
     * can be called from every settings emission without churning the window.
     */
    private fun applyPhoneHud() {
        // Legal Mode Lockdown hides the overlay. Not an early return: the
        // window may already be up when the rider arms, so it has to be told
        // to go away rather than merely stop being re-shown.
        if (legalLockdown.isEngaged()) {
            phoneHudWindow.hide()
            return
        }
        // Hidden while the app itself is in front, unless the rider asked for
        // it everywhere. Drawing the overlay over the dashboard would cover a
        // fuller version of the same numbers.
        //
        // Picture-in-picture is not "in front". The rider has left: the app is
        // a thumbnail floating over whatever they are actually using, which is
        // the situation "only outside EUC Planet" exists for. Android keeps the
        // activity started while the PIP window is up, so the foreground flag
        // alone would claim otherwise and hide the HUD - hence the explicit
        // exclusion here.
        //
        // The two windows coexist perfectly well, which is easy to confirm by
        // switching the setting off and watching them share the screen.
        val inOwnApp = phoneHudOnlyWhenAwayCached &&
            com.eried.eucplanet.util.AppForeground.isForeground.value &&
            !com.eried.eucplanet.util.PipHost.inPip.value
        val wanted = phoneHudEnabledCached && phoneHudJsonCached.isNotBlank() && !inOwnApp
        android.util.Log.i(
            "EucPlanetHud",
            "apply: enabled=$phoneHudEnabledCached onlyAway=$phoneHudOnlyWhenAwayCached " +
                "fg=${com.eried.eucplanet.util.AppForeground.isForeground.value} " +
                "inPip=${com.eried.eucplanet.util.PipHost.inPip.value} " +
                "preset=${phoneHudJsonCached.isNotBlank()} -> wanted=$wanted " +
                "showing=${phoneHudWindow.isShowing}",
        )
        if (!wanted) {
            phoneHudWindow.hide()
            return
        }
        if (phoneHudWindow.isShowing) return
        val preset = runCatching {
            com.eried.eucplanet.data.store.OverlayPresetJson
                .fromJson(org.json.JSONObject(phoneHudJsonCached))
        }.getOrNull() ?: return
        phoneHudHistoryEveryMs = OverlayHistoryNeed.sampleIntervalMs(preset.elements.map { it.type })
        phoneHudWindow.show(preset.elements)
    }

    /**
     * While Service Mode is recording, log the GPS fix as its own observation.
     *
     * The log is worth reading because every line is something that actually
     * arrived, so this records only what the satellites reported, not the
     * app's view of the wheel. The wheel's speed is already in the frames
     * beside it and the comparison is arithmetic anyone can do afterwards;
     * writing our own answer into the record would just be us marking our own
     * homework. What makes the fix worth logging at all is that it is the one
     * source that does not come from the wheel: wheel speed and wheel
     * odometer share a sensor, so they agree even when both are wrong.
     *
     * Accuracy rides along because a fix is only evidence when it is a good
     * one.
     */
    private fun logGpsFix(data: WheelData) {
        if (!DiagnosticsLogger.enabled.value) return
        val now = System.currentTimeMillis()
        if (now - lastGpsFixLogMs < GPS_FIX_LOG_INTERVAL_MS) return
        val external = data.gpsSpeedKmh.takeIf { it >= 0f }
        val loc = tripRepository.currentLocation.value
        val speed = external ?: loc?.takeIf { it.hasSpeed() }?.let { it.speed * 3.6f } ?: return
        lastGpsFixLogMs = now
        val source = if (external != null) "external" else "phone"
        val accuracy = loc?.takeIf { it.hasAccuracy() }?.let { " accuracy %.0fm".format(it.accuracy) }
            ?: ""
        DiagnosticsLogger.note("gps %s: %.2f km/h%s".format(source, speed, accuracy))
    }

    /**
     * Feed the Phone HUD, throttled well below the telemetry rate.
     *
     * A window-manager view recomposing at BLE frame rate for a whole ride is
     * real battery for no visible gain, and the HUD renderer has already been
     * pushed into ANR territory by exactly that. The live G-force trail is left
     * out for the same reason: it is a 1100-sample buffer at IMU rate.
     */
    private fun pushPhoneHud(rawData: WheelData) {
        if (legalLockdown.isEngaged()) return  // lockdown stops the overlay updates
        if (!phoneHudWindow.isShowing) return
        val now = System.currentTimeMillis()
        if (now - lastPhoneHudPush < PHONE_HUD_INTERVAL_MS) return
        lastPhoneHudPush = now
        // Fold the phone's own fix in, the way the Overlay Studio does for its
        // preview: the wheel stream carries lat/long and GPS speed only when a
        // paired box (RaceBox / Dragy) is feeding them, so on a phone-only
        // setup those elements had nothing to draw. Filled only where the
        // stream is silent, so a paired box still wins where it speaks.
        val loc = tripRepository.currentLocation.value
        val data = if (loc == null) rawData else rawData.copy(
            latitude = if (rawData.latitude == 0.0 && rawData.longitude == 0.0) loc.latitude
                else rawData.latitude,
            longitude = if (rawData.latitude == 0.0 && rawData.longitude == 0.0) loc.longitude
                else rawData.longitude,
            gpsSpeedKmh = if (rawData.gpsSpeedKmh < 0f && loc.hasSpeed()) loc.speed * 3.6f
                else rawData.gpsSpeedKmh,
            gpsAltitudeM = if (rawData.gpsAltitudeM.isNaN() && loc.hasAltitude()) {
                loc.altitude.toFloat()
            } else rawData.gpsAltitudeM,
        )
        // Graph elements plot StudioElementData.history, so passing an empty
        // list drew their frame and axes with nothing inside. A sample is only
        // a timestamp plus the WheelData we already hold, so the buffer costs
        // the list and nothing else: same shape the Studio keeps for its own
        // live graphs, trimmed to the same window it uses.
        //
        // Locked because onDestroy clears the deque from the main thread while
        // this runs on the collector's worker thread.
        val every = phoneHudHistoryEveryMs
        val history = if (every == OverlayHistoryNeed.NONE) emptyList() else synchronized(phoneHudHistory) {
            // A sample, and a new copy, only when one is due for what the
            // preset draws. Between samples the last copy goes out again.
            if (phoneHudHistoryAtMs == 0L || now - phoneHudHistoryAtMs >= every || now < phoneHudHistoryAtMs) {
                phoneHudHistoryAtMs = now
                phoneHudHistory.addLast(com.eried.eucplanet.ui.studio.StudioSample(now, data))
                val cutoff = now - PHONE_HUD_HISTORY_MS
                while (phoneHudHistory.isNotEmpty() && phoneHudHistory.first().timeMs < cutoff) {
                    phoneHudHistory.removeFirst()
                }
                // Copied, not handed over: Compose needs a stable snapshot, and
                // the deque keeps mutating underneath on the next sample.
                phoneHudHistoryShown = phoneHudHistory.toList()
            }
            phoneHudHistoryShown
        }
        phoneHudWindow.update(
            com.eried.eucplanet.ui.studio.StudioElementData(
                wheelData = data,
                wheelName = lastDeviceNameCached.orEmpty(),
                connected = wheelRepository.connectionState.value == ConnectionState.CONNECTED,
                history = history,
                // Radar, mapped exactly as the Studio maps it, so a RADAR
                // element shows real threats here instead of its "no radar"
                // face. Same eight-target cap.
                radarConnected =
                    radarRepository.connectionState.value == ConnectionState.CONNECTED,
                radarBatteryPercent = radarRepository.currentFrame.value?.batteryPercent ?: -1,
                radarTargets = radarRepository.currentFrame.value?.threats?.take(8)?.map {
                    com.eried.eucplanet.hud.protocol.RadarTargetWire(
                        id = it.id,
                        distanceM = it.distanceM,
                        approachSpeedKmh = it.approachSpeedKmh,
                        level = it.threatLevel.ordinal,
                    )
                } ?: emptyList(),
                cameraHub = phoneHudCameraHub,
                speedUnit = speedUnitCached,
                distanceUnit = distanceUnitCached,
                tempUnit = tempUnitCached,
                pressureUnit = pressureUnitCached,
                altitudeUnit = altitudeUnitCached,
                clockTimeMs = now,
            )
        )
    }

    /**
     * Repaint the widget from whatever is true right now.
     *
     * For the state changes that are not telemetry: with no wheel connected no
     * frame is coming, so a caller that changes recording or lock state has to
     * ask for the repaint itself.
     */
    private fun renderWidgetFromCurrentState() {
        renderWidget(
            wheelRepository.wheelData.value.takeIf {
                wheelRepository.connectionState.value == ConnectionState.CONNECTED
            }
        )
    }

    /** Paints the widget in the rider's own units, one entry per configured
     *  slot. [data] null paints the disconnected state. */
    private fun renderWidget(data: WheelData?, placedKnown: Boolean = false) {
        if (legalLockdown.isEngaged()) return  // lockdown stops the widgets
        if (!placedKnown && !com.eried.eucplanet.widget.EucWidget.isPlaced(this)) return
        val connected =
            wheelRepository.connectionState.value == ConnectionState.CONNECTED && data != null
        val u = com.eried.eucplanet.util.Units
        val speedUnit = speedUnitCached
        val distUnit = distanceUnitCached
        val tempUnit = tempUnitCached

        val metricKeys = com.eried.eucplanet.data.model.WidgetMetricType.slots(widgetMetricsCached)
        val values = ArrayList<String>(metricKeys.size)
        val captions = ArrayList<String>(metricKeys.size)
        fun unitFor(type: com.eried.eucplanet.data.model.WidgetMetricType): String =
            com.eried.eucplanet.widget.WidgetMetricFormat.unit(this, type, speedUnit, distUnit, tempUnit)
        // The phone's own charge, read once per repaint (at most 1 Hz) and only
        // when a slot shows it. An in-memory system read, no sticky broadcast.
        val phoneBattery by lazy(LazyThreadSafetyMode.NONE) {
            (getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager)
                ?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                ?.coerceIn(0, 100) ?: 0
        }

        metricKeys.forEach { key ->
            val type = com.eried.eucplanet.data.model.WidgetMetricType.byKey(key)
            if (type == null) {
                values.add("--")
                captions.add("")
                return@forEach
            }
            // The unit rides in the caption so the number itself stays large.
            val unit = unitFor(type)
            if (data == null) {
                values.add("--")
                captions.add(getString(type.pickerLabel) + if (unit.isBlank()) "" else " ($unit)")
                return@forEach
            }
            val v = com.eried.eucplanet.widget.WidgetMetricFormat.value(
                type, data, speedUnit, distUnit, tempUnit, phoneBattery
            )
            values.add(v)
            captions.add(getString(type.pickerLabel) + if (unit.isBlank()) "" else " ($unit)")
        }

        // Labels come from the notification's own set, and read the same live
        // state it does, through the one function every widget surface uses.
        // See EucWidget.buttonLabel for why the picker labels are wrong here.
        fun labelFor(key: String): String =
            com.eried.eucplanet.widget.EucWidget.buttonLabel(
                context = this,
                key = key,
                lightOn = data?.lightOn == true,
                locked = wheelRepository.locked.value,
                recording = tripRepository.recording.value,
                voiceOn = voicePeriodicCached,
            )

        val actionKeys = com.eried.eucplanet.data.model.WidgetActionType.slots(widgetActionsCached)
        val buttons = actionKeys.map(::labelFor)
        // The standalone button widgets carry their own actions, so they need
        // their own labels through the same state-aware mapping.
        val standaloneKeys = com.eried.eucplanet.data.model.WidgetActionType
            .slots(widgetStandaloneCached)
        val standaloneButtons = standaloneKeys.map(::labelFor)

        com.eried.eucplanet.widget.EucWidget.render(
            this,
            com.eried.eucplanet.widget.EucWidget.Snapshot(
                connected = connected,
                values = values,
                captions = captions,
                buttons = buttons,
                buttonKeys = actionKeys,
                standaloneButtons = standaloneButtons,
                standaloneKeys = standaloneKeys,
                voiceOn = voicePeriodicCached,
                recording = tripRepository.recording.value,
            )
        )
    }

    private fun updateNotification(data: WheelData) {
        // Never re-post once teardown has begun: a notify() after
        // stopForeground(REMOVE) creates a standalone notification that survives
        // the process kill, leaving the notification stuck after Stop All.
        if (shuttingDown) return
        // 1 Hz while the screen is on. Off, nobody can read it, and each post
        // wakes the system UI: every 10 s, and at once when the screen comes on.
        val now = System.currentTimeMillis()
        val interval = if (screenOn) 1_000L else NOTIFICATION_SCREEN_OFF_MS
        if (now - lastNotificationUpdate < interval) return
        lastNotificationUpdate = now
        postNotificationIfChanged(buildNotification(data), now)
    }

    // What the ongoing notification last showed, and when it was last posted.
    private var lastNotificationShown = ""
    private var lastNotificationPostMs = 0L

    /**
     * Posts [n] only when it reads differently from the last one, or when the
     * last post is [NOTIFICATION_REFRESH_MS] old. Re-posting an identical
     * notification every second made the system UI redraw it all ride long,
     * mostly for a wheel standing still; the refresh is the safety net that
     * keeps a notification the system lost or garbled from staying that way.
     */
    private fun postNotificationIfChanged(n: Notification, now: Long = System.currentTimeMillis()) {
        val shown = notificationKey(
            n.extras.getCharSequence(Notification.EXTRA_TITLE),
            n.extras.getCharSequence(Notification.EXTRA_TEXT),
            n.actions?.map { it.title },
        )
        if (!shouldPostNotification(shown, lastNotificationShown, now, lastNotificationPostMs)) return
        lastNotificationShown = shown
        lastNotificationPostMs = now
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
    }
}
