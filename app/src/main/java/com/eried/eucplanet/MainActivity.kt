package com.eried.eucplanet

import androidx.compose.foundation.layout.imePadding
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.eried.eucplanet.data.model.ActionUi
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.dispatchAction
import com.eried.eucplanet.data.model.withUnitsToggled
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.ui.navigation.Screen
import com.eried.eucplanet.diagnostics.ConnectionInfo
import com.eried.eucplanet.diagnostics.DiagnosticsLogger
import com.eried.eucplanet.diagnostics.ServiceModeOverlay
import com.eried.eucplanet.diagnostics.ServiceOverlaySnapshot
import com.eried.eucplanet.diagnostics.ServiceOverlayState
import com.eried.eucplanet.flic.FlicManager
import com.eried.eucplanet.service.WheelService
import androidx.navigation.compose.composable
import com.eried.eucplanet.ui.navigation.NavGraph
import com.eried.eucplanet.ui.theme.EucPlanetTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import com.eried.eucplanet.data.repository.handleAuthCallback
import org.koin.android.ext.android.get

// Process-scoped: the theme customization widget is session-only, so we clear any
// persisted "on" state exactly once per launch (this survives Activity recreation
// such as a rotation, so toggling it on mid-session isn't undone).
private var widgetSessionReset = false
private var languageReconciled = false

/** Its own tag so a rider reporting "PIP does nothing" can be answered with
 *  a single `adb logcat -s EucPlanetPip`. */
private const val TAG_PIP = "EucPlanetPip"

class MainActivity : AppCompatActivity() {

    val settingsRepository: SettingsRepository = get()
    val themeController: com.eried.eucplanet.ui.theme.ThemeController = get()
    val flicManager: FlicManager = get()
    val wearBridge: com.eried.eucplanet.wear.WearBridge = get()
    val garminBridge: com.eried.eucplanet.garmin.GarminBridge = get()
    val amazfitBridge: com.eried.eucplanet.amazfit.AmazfitBridge = get()
    val tripRepository: com.eried.eucplanet.data.repository.TripRepository = get()
    private val ratingPrompt: com.eried.eucplanet.rating.RatingPrompt = get()
    val wheelRepository: com.eried.eucplanet.data.repository.WheelRepository = get()
    val metricsReset: com.eried.eucplanet.data.repository.MetricsReset = get()
    val incomingShareRepository:
        com.eried.eucplanet.data.repository.IncomingShareRepository = get()
    val pendingShareJoin: com.eried.eucplanet.share.PendingShareJoin = get()
    val dropboxRepository:
        com.eried.eucplanet.data.repository.DropboxRepository = get()
    val syncManager: com.eried.eucplanet.data.sync.SyncManager = get()
    val appHealthRepository:
        com.eried.eucplanet.data.repository.AppHealthRepository = get()
    val appNotifier: com.eried.eucplanet.util.AppNotifier = get()
    val voiceCommands: com.eried.eucplanet.voice.VoiceCommandController = get()
    val legalLockdown: com.eried.eucplanet.data.repository.LegalLockdownController = get()

    private val _settings = MutableStateFlow<AppSettings?>(null)

    private var volumeUpDownTime = 0L
    private var volumeDownDownTime = 0L
    private var volumeUpHoldFired = false
    private var volumeDownHoldFired = false
    private val holdThresholdMs = 600L

    private val requiredPermissions = buildList {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** The microphone prompt, shown when a rider presses Listen without the permission. */
    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> voiceCommands.micPermissionResult(granted) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // Now that the rider has finished the permission flow, kick off the
        // global location stream so the Dashboard, Navigator and Studio all
        // see a fix the moment they're opened instead of each having to
        // start their own stream. startLocationUpdates() also seeds the
        // StateFlow from the OS's cached last-known fix, so the UI shows
        // a position effectively instantly when Maps / a weather widget /
        // anyone else recently used GPS.
        if (hasLocationPermission()) {
            tripRepository.startLocationUpdates()
        }
        val s = _settings.value
        val needsServiceForBackgroundFeature = s != null && canStartWheelService() && (
            // Voice loop needs the service alive between rides so the periodic
            // announcement keeps firing even before a wheel is connected, but
            // only in "ALWAYS" mode; the connected/riding modes have nothing to
            // say until a wheel is on the line.
            (s.voiceEnabled && s.voiceAnnounceWhen == "ALWAYS") ||
            // HUD companion: the embedded HTTP/SSE server lives inside
            // WheelService, so we need the service running for the HUD to
            // pair even before a wheel is on the line.
            s.hudServerEnabled ||
            // Phone HUD: the overlay window is owned by WheelService, so the
            // service has to be up for it to appear at all.
            s.phoneHudEnabled ||
            // Keep-alive: rider opted to keep the ongoing notification (and
            // thus background trip sync / voice) alive with no wheel connected.
            s.keepAppAlive
        )
        if (needsServiceForBackgroundFeature) {
            startForegroundService(Intent(this, WheelService::class.java))
        }
        ensureWatchMapService(s)
        // Whatever the rider answered (yes or no), refresh the warning list so
        // the dashboard top-bar indicator reflects the new permission state.
        reconcilePipWithSystem()
    }

    /**
     * Keep our picture-in-picture setting honest about what Android allows.
     *
     * The rider can revoke PIP from the cogwheel on the PIP window itself,
     * which leaves the app promising a mode it can no longer deliver. Rather
     * than let it sit broken, the setting is turned off to match, and the
     * dashboard says once why it happened - the Fix button leads to the switch
     * that would bring it back.
     */
    private fun reconcilePipWithSystem() {
        val s = _settings.value
        val pipWanted = s?.pipMode.orEmpty().let { it.isNotEmpty() && it != "OFF" }
        val hudWanted = s?.phoneHudEnabled == true
        val pipBlocked = pipWanted && !appHealthRepository.pipAllowed()
        val hudBlocked = hudWanted && !appHealthRepository.overlayAllowed()
        appHealthRepository.refreshPermissionWarnings(
            pipRequested = pipWanted,
            phoneHudRequested = hudWanted,
        )
        if (pipBlocked || hudBlocked) {
            lifecycleScope.launch {
                var next = settingsRepository.get()
                if (pipBlocked) next = next.copy(pipMode = "OFF")
                if (hudBlocked) next = next.copy(phoneHudEnabled = false)
                settingsRepository.update(next)
            }
        }
    }

    /** True if either fine or coarse location is granted. */
    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

    private fun ensureWatchMapService(settings: AppSettings?) {
        if (settings?.watchMap?.enabled != true) return
        if (!hasLocationPermission()) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        startForegroundService(
            Intent(this, WheelService::class.java)
                .setAction(WheelService.ACTION_START_WATCH_MAP),
        )
    }

    /**
     * Starts WheelService when a setting needs it running: the Phone HUD, the
     * HUD companion server, keep-alive and always-on voice.
     *
     * Only while this activity is visible. The settings collector keeps
     * running after the rider leaves the app, and a setting written in the
     * background (a restore, a Flic button, a watch command) used to call
     * startForegroundService from the background, which Android 12+ refuses
     * with an exception that closed the app. onResume calls this again, so a
     * change made in the background takes effect when the rider comes back.
     *
     * Gated on permission because Android 14+ crashes startForeground with
     * location/connectedDevice types if neither perm is granted. The
     * HUD-force debug prop is honoured too so emulator testers don't have to
     * find the Compose toggle by tap. Repeat calls are harmless: a plain start
     * with no action falls straight through WheelService's onStartCommand.
     */
    private fun ensureWheelService(settings: AppSettings?) {
        if (settings == null) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val forceHud = com.eried.eucplanet.hud.protocol.HudDebug
            .read("debug.eucplanet.hud.force") == "true"
        val needsService = canStartWheelService() && (
            (settings.voiceEnabled && settings.voiceAnnounceWhen == "ALWAYS") ||
                settings.hudServerEnabled ||
                settings.phoneHudEnabled ||
                settings.keepAppAlive ||
                forceHud
            )
        if (!needsService) return
        runCatching { startForegroundService(Intent(this, WheelService::class.java)) }
            .onFailure { android.util.Log.w("MainActivity", "WheelService start refused: ${it.message}") }
    }

    private fun canStartWheelService(): Boolean {
        val hasBt = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        val hasLoc = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        return hasBt || hasLoc
    }

    /**
     * What the PIP window shows. Two faces, picked by the rider: four large
     * readings, or the gauge beside their own dashboard metrics.
     */
    @androidx.compose.runtime.Composable
    private fun PipContent(settings: com.eried.eucplanet.data.model.AppSettings) {
        val wheel by wheelRepository.wheelData.collectAsState()
        val conn by wheelRepository.connectionState.collectAsState()
        val connected = conn == com.eried.eucplanet.ble.ConnectionState.CONNECTED
        val sUnit = com.eried.eucplanet.util.Units.effectiveSpeedUnit(settings)
        val dUnit = com.eried.eucplanet.util.Units.effectiveDistanceUnit(settings)
        if (settings.pipMode == "SIMPLE") {
            com.eried.eucplanet.ui.pip.PipSimple(
                data = wheel,
                connected = connected,
                speedUnit = sUnit,
                distanceUnit = dUnit,
            )
        } else {
            com.eried.eucplanet.ui.pip.PipDashboard(
                data = wheel,
                connected = connected,
                metricOrder = settings.dashboardMetricOrder,
                // Same rounding the dashboard uses for its dial: next 10 above
                // the tiltback, never below 30, so the needle sits where the
                // rider is used to seeing it.
                maxSpeed = com.eried.eucplanet.util.Units.speed(
                    (((settings.tiltbackSpeedKmh / 10f).toInt() + 1) * 10f)
                        .coerceAtLeast(30f),
                    sUnit,
                ),
                speedUnit = sUnit,
                distanceUnit = dUnit,
                tempUnit = com.eried.eucplanet.util.Units.effectiveTempUnit(settings),
            )
        }
    }

    /**
     * Shrink into picture-in-picture as the rider leaves, the way a video app
     * does. Off unless asked for, and from any screen but the Overlay Studio:
     * PIP swaps in its own face, so where the rider happened to be does not
     * change what the little window shows.
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Every branch below says why it did nothing. PIP failing looks
        // identical to PIP being broken - the window simply never appears -
        // and the usual cause is outside the app: Android keeps a per-app
        // "Picture-in-picture" permission that, once off, makes the request
        // fail silently. One logcat line turns "it does not work on my phone"
        // into an answerable question.
        val mode = _settings.value?.pipMode.orEmpty()
        if (mode == "OFF") {
            android.util.Log.i(TAG_PIP, "not entering PIP: mode is off in settings")
            return
        }
        if (com.eried.eucplanet.util.PipHost.suppressPip) {
            android.util.Log.i(TAG_PIP, "not entering PIP: the Overlay Studio is on screen")
            return
        }
        runCatching {
            enterPictureInPictureMode(
                android.app.PictureInPictureParams.Builder()
                    // Wide, so the gauge and the metric grid sit side by side
                    // instead of stacking into two unreadable halves.
                    .setAspectRatio(android.util.Rational(16, 9))
                    .build()
            )
        }.onSuccess { entered ->
            if (entered) android.util.Log.i(TAG_PIP, "entered PIP in $mode mode")
            else android.util.Log.w(
                TAG_PIP,
                "Android refused PIP. Check Settings > Apps > EUC Planet > " +
                    "Picture-in-picture, and that the phone is not in battery saver.",
            )
        }.onFailure {
            android.util.Log.w(TAG_PIP, "PIP request threw", it)
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        com.eried.eucplanet.util.PipHost.inPip.value = isInPictureInPictureMode
    }

    override fun onPause() {
        // Nobody can show a permission prompt from behind another app.
        voiceCommands.micPrompter = null
        super.onPause()
    }

    private val storageStillFull = MutableStateFlow(false)

    /**
     * Opened with no storage left: tries the database again and, once it
     * opens, starts the app afresh. Afresh, because everything that was built
     * on the shut database is in a state nobody has tested.
     */
    private fun reopenIfThereIsRoom(sayIfNot: Boolean) {
        lifecycleScope.launch {
            val opens = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    get<com.eried.eucplanet.data.db.AppDatabase>().openHelper.writableDatabase
                }.isSuccess
            }
            if (!opens) {
                if (sayIfNot) storageStillFull.value = true
                return@launch
            }
            packageManager.getLaunchIntentForPackage(packageName)?.let {
                startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
            finishAffinity()
            Runtime.getRuntime().exit(0)
        }
    }

    /** Google's rating card. Google decides whether it really shows. */
    private fun askForPlayRating() {
        val manager = com.google.android.play.core.review.ReviewManagerFactory.create(this)
        manager.requestReviewFlow().addOnCompleteListener { request ->
            if (request.isSuccessful) {
                manager.launchReviewFlow(this, request.result)
            } else {
                android.util.Log.w("RatingPrompt", "No rating card", request.exception)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        voiceCommands.micPrompter = {
            runOnUiThread { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
        }
        ensureWatchMapService(_settings.value)
        ensureWheelService(_settings.value)
        // Pinging both watch bridges on every resume rather than only at process
        // start makes auto-launch reliable: opening the phone app brings the watch
        // app to the foreground each time, even if the watch service was killed for
        // memory after the previous session. On Garmin this fires Connect IQ's
        // openApplication() (a one-time "Always" consent on the watch, then
        // automatic), so the Garmin call is a real launch, not a no-op.
        wearBridge.pingWatchToWake()
        garminBridge.pingWatchToWake()
        // Catch permission flips done in Settings while the app was in the
        // background, the warning indicator auto-clears when the rider
        // returns having granted what was missing.
        reconcilePipWithSystem()
        // A battery-optimisation grant (and some OEM permissions) doesn't always
        // register the instant we resume: Android - MIUI/Redmi especially -
        // propagates the whitelist a beat later, so the immediate check above can
        // still read the OLD value and the "Fix" warning lingers until the next
        // check. That's why it took a second Fix tap to clear. Re-check a couple
        // of times over the next few seconds so it clears on its own.
        lifecycleScope.launch {
            kotlinx.coroutines.delay(1200)
            reconcilePipWithSystem()
            kotlinx.coroutines.delay(1500)
            reconcilePipWithSystem()
        }
        // Resume a stranded Dropbox trip sync promptly on return, not only on
        // cold start: if trips are still pending and Dropbox is linked, re-kick
        // the retry worker. It no-ops when nothing is pending, so this is a
        // cheap, guarded nudge that gets pending uploads moving again.
        lifecycleScope.launch {
            val s = settingsRepository.get()
            if (s.dropboxSyncPending && s.dropboxAccessToken.isNotBlank()) {
                syncManager.reconcilePendingDropboxSync()
            }
        }
    }

    /**
     * Guards [requestMissingPermissions] so we only ever fire it once per
     * MainActivity instance, even though the LaunchedEffect that drives it
     * may recompose. False until the first prompt has been shown.
     */
    private var permissionsAsked = false

    /**
     * Reads an Android Share / VIEW intent for an address or geo: URI,
     * parses it via [IncomingShareRepository.parse], and stashes the
     * result for the Navigator to pick up. Returns true if anything
     * usable was found, so onCreate / onNewIntent can decide whether to
     * route to the Builder.
     */
    private fun consumeShareIntent(intent: Intent?): Boolean {
        intent ?: return false
        // Dropbox OAuth (PKCE) bounces back as `db-<APPKEY>://1/connect?
        // code=...`. Intercept those before the generic share handler so
        // the code never gets fed to the geocoder.
        val data = intent.data
        if (intent.action == Intent.ACTION_VIEW && data != null &&
            data.scheme == "db-${com.eried.eucplanet.data.repository.DropboxRepository.APP_KEY}"
        ) {
            // Exchange the code for a token, then tell the rider whether the
            // link actually took. Without this the OAuth result is silent, so a
            // failed token exchange (e.g. no internet) looks identical to a
            // success and the rider is left wondering why Dropbox features stay
            // greyed out.
            lifecycleScope.launch {
                val ok = dropboxRepository.handleAuthCallback(data)
                appNotifier.post(
                    getString(if (ok) R.string.dropbox_link_ok else R.string.dropbox_link_failed)
                )
                // Linking is a rider saying "bring my trips over", so the pull
                // is requested here and the worker carries it out in the
                // background - conflicts left alone, cancellable, and picked up
                // again if the app is killed halfway. Nothing downloads without
                // this having been asked for.
                if (ok) syncManager.requestDropboxPull()
            }
            return true
        }
        // A live location share link. It doubles as a web page for riders
        // without the app, so the App Link filter is what routes it here.
        // The room key lives in the URL fragment, which intent.data keeps.
        // Checked before the generic handler below, which would otherwise
        // try to geocode the link.
        if (intent.action == Intent.ACTION_VIEW && data != null &&
            data.toString().startsWith(com.eried.eucplanet.share.ShareLinks.BASE)
        ) {
            val link = com.eried.eucplanet.share.ShareLinks.parse(data.toString())
            if (link == null) {
                appNotifier.post(getString(R.string.share_link_invalid))
            } else {
                pendingShareJoin.offer(link)
            }
            return true
        }
        val raw = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.data?.toString()
            else -> null
        }?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val parsed = com.eried.eucplanet.data.repository
            .IncomingShareRepository.parse(raw) ?: return false
        incomingShareRepository.offer(parsed)
        return true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // MainActivity is singleTask, so a share or link that arrives while
        // it is running lands here instead of in onCreate.
        consumeShareIntent(intent)
        consumeWeatherIntent(intent)
        consumeChargingIntent(intent)
        consumeLeaderboardIntent(intent)
    }

    /** The crew pass dialog found no leaderboard profile: take the rider to where one is made. */
    private fun consumeLeaderboardIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(
                com.eried.eucplanet.ui.settings.LeaderboardSetupLaunch.EXTRA_OPEN_LEADERBOARD,
                false,
            ) == true
        ) {
            com.eried.eucplanet.ui.settings.LeaderboardSetupLaunch.request()
            intent.removeExtra(
                com.eried.eucplanet.ui.settings.LeaderboardSetupLaunch.EXTRA_OPEN_LEADERBOARD
            )
        }
    }

    /** A charge alert was tapped: go where the number came from. */
    private fun consumeChargingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(
                com.eried.eucplanet.service.WheelService.EXTRA_OPEN_CHARGING, false,
            ) == true
        ) {
            com.eried.eucplanet.ui.charging.ChargingMonitorLaunch.request()
            intent.removeExtra(com.eried.eucplanet.service.WheelService.EXTRA_OPEN_CHARGING)
        }
    }

    /** A weather widget was tapped: ask the dashboard to unfold the panel. */
    private fun consumeWeatherIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(
                com.eried.eucplanet.widget.WeatherWidgetBase.EXTRA_OPEN_WEATHER, false,
            ) == true
        ) {
            com.eried.eucplanet.ui.dashboard.WeatherPanelLaunch.request()
            // Cleared so a rotation, which redelivers the same intent, does
            // not re-open a panel the rider has since closed.
            intent.removeExtra(com.eried.eucplanet.widget.WeatherWidgetBase.EXTRA_OPEN_WEATHER)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        consumeShareIntent(intent)
        consumeWeatherIntent(intent)
        consumeChargingIntent(intent)
        consumeLeaderboardIntent(intent)
        // requestMissingPermissions() is intentionally NOT called here.
        // On a clean install, asking before setContent runs means the runtime
        // permission dialogs come up over a black activity, the rider thinks
        // the app crashed, and the system has been seen to drop the empty-
        // looking activity while they are still reading the rationale. The
        // LaunchedEffect inside setContent below fires once the first frame is
        // composed, so the dialog always lands on top of a real UI.

        // The Play rating card, once, after a ride ends: only while this screen
        // is on and nothing is recording, so it never interrupts a ride. The
        // rules (Play install, ten rides, no recent crash) are in RatingPrompt.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                kotlinx.coroutines.flow.combine(
                    ratingPrompt.rideEnded,
                    tripRepository.recording,
                ) { ended, recording -> ended && !recording }.collect { due ->
                    if (!due) return@collect
                    // Let the stop finish writing the ride it is about to count.
                    kotlinx.coroutines.delay(2000)
                    if (!tripRepository.recording.value && ratingPrompt.takeIfDue()) askForPlayRating()
                }
            }
        }

        lifecycleScope.launch {
            // True for the first settings emission this activity sees. Counted
            // here, not read off _settings being null: the synchronous seed
            // below usually fills _settings before the first emission lands.
            var firstEmission = true
            settingsRepository.settings.collect {
                val first = firstEmission
                firstEmission = false
                // Session-only theme widget: on the first load of a fresh process,
                // clear any persisted "on" (and mask this emission so it never
                // flashes on). In-session toggles after this pass through normally.
                val effective = if (!widgetSessionReset) {
                    widgetSessionReset = true
                    if (it.themeEditorEnabled) themeController.setEditorEnabled(false)
                    it.copy(themeEditorEnabled = false)
                } else it
                _settings.value = effective
                ensureWatchMapService(effective)
                // Honour the "keep screen on" toggle. Setting the window flag
                // is idempotent so we don't need a delta check.
                if (it.phoneKeepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                // Show over the lock screen. When on, the dashboard stays visible
                // when the screen turns back on, so the rider doesn't have to
                // unlock to see it again. setShowWhenLocked shows the activity
                // over the keyguard WITHOUT dismissing it, so the phone stays
                // secure underneath (this is how nav / media / alarm apps behave).
                // Idempotent, so no delta check. minSdk 29 >= API 27 (O_MR1) where
                // setShowWhenLocked landed, so no version guard is needed.
                setShowWhenLocked(it.phoneShowOverLockScreen)
                // Detect a default app language as soon as we see a blank
                // `settings.language`, not only on the very first settings
                // emission, so a language that turns up blank later (a reset,
                // a restored file) is filled in too and the picker is never
                // empty. The process-level languageReconciled flag stops this
                // re-firing every time settings update.
                if (it.language.isBlank() && !languageReconciled) {
                    languageReconciled = true
                    val detected = com.eried.eucplanet.util.LocaleHelper.detectSystemLanguage()
                    // Defensive: detectSystemLanguage already falls back to
                    // "en" for unrecognised system locales, but guard against
                    // a future regression that returns blank.
                    val safe = detected.ifBlank { "en" }
                    settingsRepository.update(it.copy(language = safe))
                }
                if (first) {
                    // Prime the location stream on cold launches where the
                    // permission was already granted on a previous run -- on
                    // a freshly-granted launch the permissionLauncher
                    // callback above handles this, but on subsequent launches
                    // no callback fires and the Dashboard would otherwise sit
                    // without a fix until the rider opens Navigator / Studio.
                    if (hasLocationPermission()) {
                        tripRepository.startLocationUpdates()
                    }
                    // Settings.language and the OS-level per-app locale can
                    // drift (e.g. user changes language via Android System
                    // Settings -> Languages, bypassing our in-app picker).
                    // Reconcile to whatever AppCompatDelegate actually has
                    // applied so the in-app language picker shows the truth,
                    // not a stale column. The blank-language path is handled
                    // separately above.
                    if (it.language.isNotBlank()) {
                        val applied = com.eried.eucplanet.util.LocaleHelper.current()
                        if (applied.isNotBlank()) {
                            val normalized = com.eried.eucplanet.util.LocaleHelper.normalizeToSupportedTag(applied)
                            if (normalized != it.language) {
                                settingsRepository.update(it.copy(language = normalized))
                            }
                        }
                    }
                }
                // The headset button's manifest claim, kept in step with the
                // setting. Here rather than only in the settings row because a
                // value can also arrive from a Dropbox restore or another
                // device, and a claim that only ever changed when someone
                // tapped the switch would be wrong on exactly those launches.
                com.eried.eucplanet.voice.VoiceTriggerGate.apply(
                    this@MainActivity, it.voiceCommands.headsetButton,
                )
                // Deliberately outside the `first` gate above. Evaluated on
                // every emission so the service starts on each launch and also
                // when the rider switches a feature on mid-session.
                ensureWheelService(it)
            }
        }

        // Seed the saved settings synchronously so the FIRST composed frame
        // already carries the rider's custom theme. Without this, _settings is
        // null for one frame and the app flashes the system-default theme before
        // DataStore loads. Best-effort + time-boxed: on failure _settings stays
        // null and the theme falls back to the resolved/seeded built-in.
        if (_settings.value == null) {
            runCatching {
                kotlinx.coroutines.runBlocking {
                    kotlinx.coroutines.withTimeoutOrNull(700) { settingsRepository.get() }
                }
            }.getOrNull()?.let {
                _settings.value = it.copy(themeEditorEnabled = false)
                // The active theme now lives in ThemeController (resolved async),
                // so seed it synchronously from the just-loaded name too -- else a
                // process-death resume flashes pure black before the async resolve
                // lands. Built-ins seed instantly; saved themes finish async.
                themeController.seedSync(it.activeThemeName)
            }
        }

        // koinViewModel() below finds the graph started in EucPlanetApp by
        // itself in Koin 4.2, so no KoinContext wrapper is needed.
        setContent {
            val s by _settings.collectAsState()
            // Ask for the BLE / location / notification permissions on the
            // first composition. Doing it from Compose (instead of onCreate)
            // means the activity is fully drawn before the system dialog
            // appears, see the comment on permissionsAsked.
            androidx.compose.runtime.LaunchedEffect(Unit) {
                if (!permissionsAsked) {
                    permissionsAsked = true
                    requestMissingPermissions()
                }
            }
            // The active theme's resolved colors come from ThemeController (held in
            // memory, re-derived from the persisted theme NAME on launch). The live
            // editor preview overrides them so the whole app re-skins instantly
            // while a slider drags; the target tool's pulse wins over both.
            androidx.compose.runtime.LaunchedEffect(Unit) { themeController.ensureResolved() }
            val resolvedColors = themeController.activeColors.collectAsState().value
            val liveColors = themeController.live.collectAsState().value
            val pulseColors = themeController.pulse.collectAsState().value
            val themeColors = pulseColors ?: liveColors ?: resolvedColors
            // The system bars' icons follow the app's theme, not the phone's
            // dark mode: a light theme on a phone in dark mode drew white
            // icons on the white bar. The iPhone does the same (StatusBarHost).
            val barsView = androidx.compose.ui.platform.LocalView.current
            androidx.compose.runtime.LaunchedEffect(themeColors.isLight) {
                androidx.core.view.WindowCompat.getInsetsController(window, barsView).apply {
                    isAppearanceLightStatusBars = themeColors.isLight
                    isAppearanceLightNavigationBars = themeColors.isLight
                }
            }
            EucPlanetTheme(colors = themeColors) {
                // Opened with no storage left and the database would not open:
                // say so and nothing else, until there is room. See
                // StorageFullStartScreen for why the dashboard is not shown.
                val noData by com.eried.eucplanet.util.StorageStart.dataUnavailable.collectAsState()
                if (noData) {
                    val stillFull by storageStillFull.collectAsState()
                    // Looked at again whenever the rider comes back, from the
                    // phone's storage settings above all.
                    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
                        reopenIfThereIsRoom(sayIfNot = false)
                        onPauseOrDispose { }
                    }
                    com.eried.eucplanet.ui.common.StorageFullStartScreen(
                        stillFull = stillFull,
                        onFreeSpace = {
                            get<com.eried.eucplanet.data.repository.AppHealthRepository>().openStorage()
                        },
                        onRetry = { reopenIfThereIsRoom(sayIfNot = true) },
                    )
                    return@EucPlanetTheme
                }
                // In PIP the navigation tree is replaced rather than overlaid:
                // the window is a fraction of the screen and a scaled-down app
                // is unreadable. The rest stays in composition, so leaving PIP
                // returns to exactly the screen the rider left.
                val inPip by com.eried.eucplanet.util.PipHost.inPip.collectAsState()
                if (inPip) {
                    s?.let { PipContent(settings = it) }
                    return@EucPlanetTheme
                }
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val navController = rememberNavController()
                    // Main-thread scope for the service overlay's settings/wheel
                    // action hooks (toggle units, mute, reset trip), nav actions
                    // run synchronously on the click thread and don't need it.
                    val overlayScope = androidx.compose.runtime.rememberCoroutineScope()
                    // A charge alert was tapped before the graph existed;
                    // now it does, so honour it.
                    val pendingCharge by com.eried.eucplanet.ui.charging
                        .ChargingMonitorLaunch.pending.collectAsState()
                    androidx.compose.runtime.LaunchedEffect(pendingCharge) {
                        if (com.eried.eucplanet.ui.charging.ChargingMonitorLaunch.consume()) {
                            runCatching {
                                navController.navigate(
                                    com.eried.eucplanet.ui.navigation.Screen.ChargingMonitor.createRoute()
                                ) { launchSingleTop = true }
                            }
                        }
                    }
                    // Same road, for a rider sent here by the crew pass dialog with no
                    // leaderboard profile: open Settings already on the section that makes one.
                    val pendingLeaderboard by com.eried.eucplanet.ui.settings
                        .LeaderboardSetupLaunch.pending.collectAsState()
                    androidx.compose.runtime.LaunchedEffect(pendingLeaderboard) {
                        if (com.eried.eucplanet.ui.settings.LeaderboardSetupLaunch.consume()) {
                            runCatching {
                                navController.navigate(
                                    com.eried.eucplanet.ui.navigation.Screen.Settings.createRoute(
                                        com.eried.eucplanet.ui.settings
                                            .LeaderboardSetupLaunch.SETTINGS_TAB_CLOUD
                                    )
                                ) { launchSingleTop = true }
                            }
                        }
                    }
                    // When a Share-to-app intent dropped a pending stop into
                    // the repository (see consumeShareIntent), jump straight
                    // to the route builder. The Builder's own LaunchedEffect
                    // then consumes the request and either drops the pin or
                    // surfaces a snackbar.
                    val pendingShare by incomingShareRepository.pending
                        .collectAsState()
                    androidx.compose.runtime.LaunchedEffect(pendingShare) {
                        if (pendingShare != null) {
                            runCatching {
                                navController.navigate("route_builder") {
                                    launchSingleTop = true
                                }
                            }
                        }
                    }
                    // A tapped live-share link travels the same road: jump
                    // to the navigator, which asks the rider whether to join
                    // that group and clears the slot either way.
                    val pendingJoinLink by pendingShareJoin.pending.collectAsState()
                    androidx.compose.runtime.LaunchedEffect(pendingJoinLink) {
                        if (pendingJoinLink != null) {
                            runCatching {
                                navController.navigate("route_builder") {
                                    launchSingleTop = true
                                }
                            }
                        }
                    }
                    // The navigation popup floats above the whole nav graph so
                    // turn cues stay visible on any screen while guiding,
                    // EXCEPT on the navigator map itself -- the map already
                    // shows the cue (and the rider doesn't want a popup
                    // covering the very thing they came here to see). The
                    // watch keeps receiving cues regardless of the phone
                    // overlay being suppressed, so the wrist still vibrates
                    // / updates when the rider's on the map screen.
                    val currentRoute by navController.currentBackStackEntryAsState()
                    val onMapScreen = currentRoute?.destination?.route == "route_builder"
                    // Per-screen rotation. The manifest allows rotation (fullUser);
                    // here we lock/unlock the activity per screen from settings.
                    // The main dashboard is portrait-locked by default; the
                    // navigator and other screens default to allowing rotation.
                    val routeNow = currentRoute?.destination?.route
                    val lockdownArmedForRotation by legalLockdown.engaged.collectAsState()
                    androidx.compose.runtime.LaunchedEffect(
                        routeNow, s?.rotateDashboard, s?.rotateNavigator,
                        s?.rotateOtherScreens, s?.rotateSettings, s?.rotateTripDetail,
                        s?.rotateTripList, s?.blockUpsideDown, s?.ignoreSystemRotateLock,
                        lockdownArmedForRotation
                    ) {
                        // Legal Mode Lockdown pins the screen to portrait. It
                        // reads none of the rotate* settings and writes none of
                        // them, so the rider's own rotation behaviour is exactly
                        // what it was once they unlock.
                        if (legalLockdown.isEngaged()) {
                            this@MainActivity.requestedOrientation =
                                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            return@LaunchedEffect
                        }
                        val allow = when (routeNow) {
                            Screen.Dashboard.route, null -> s?.rotateDashboard ?: false
                            Screen.RouteBuilder.route -> s?.rotateNavigator ?: true
                            // The Studio is a fixed-portrait surface by design:
                            // its round buttons rotate their icons in place,
                            // camera-app style, and reflowing the layout breaks
                            // the recording canvas. Never rotate it.
                            Screen.OverlayStudio.route -> false
                            Screen.Settings.route -> s?.rotateSettings ?: false
                            // Trip screens each carry their own toggle: the detail
                            // view rotates by default (landscape split layout), the
                            // recorder list stays portrait unless the rider opts in.
                            Screen.TripDetail.route -> s?.rotateTripDetail ?: true
                            Screen.Recording.route -> s?.rotateTripList ?: false
                            else -> s?.rotateOtherScreens ?: true
                        }
                        // SENSOR variants follow the accelerometer even when the
                        // system auto-rotate toggle is off (mounted-phone case);
                        // USER variants respect the system toggle. The non-FULL
                        // forms exclude reverse portrait, the upside-down lockout.
                        val ignoreLock = s?.ignoreSystemRotateLock == true
                        val noUpsideDown = s?.blockUpsideDown == true
                        this@MainActivity.requestedOrientation = when {
                            !allow -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            ignoreLock && noUpsideDown ->
                                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR
                            ignoreLock ->
                                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                            noUpsideDown ->
                                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER
                            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER
                        }
                    }
                    val lockdownArmed by legalLockdown.engaged.collectAsState()
                    if (lockdownArmed) {
                        // Legal Mode Lockdown replaces the whole graph rather
                        // than changing its start destination. Only these two
                        // routes exist while armed, so every other screen is
                        // genuinely unreachable instead of merely not-the-start.
                        // The navigation overlay and the service-mode overlay
                        // are outside this branch, so neither can draw here.
                        val lockdownNav = androidx.navigation.compose.rememberNavController()
                        androidx.navigation.compose.NavHost(
                            navController = lockdownNav,
                            startDestination = "legal_lockdown"
                        ) {
                            composable("legal_lockdown") {
                                com.eried.eucplanet.ui.lockdown.LegalLockdownScreen(
                                    onNavigateToScan = {
                                        runCatching {
                                            lockdownNav.navigate(Screen.Scan.route) {
                                                launchSingleTop = true
                                            }
                                        }
                                    },
                                    viewModel = org.koin.compose.viewmodel.koinViewModel(),
                                    host = com.eried.eucplanet.ui.lockdown.AndroidLegalLockdownHost,
                                )
                            }
                            composable(Screen.Scan.route) {
                                com.eried.eucplanet.ui.scan.ScanScreen(
                                    onDeviceSelected = { runCatching { lockdownNav.popBackStack() } },
                                    onBack = { runCatching { lockdownNav.popBackStack() } },
                                    viewModel = org.koin.compose.viewmodel.koinViewModel(),
                                    host = com.eried.eucplanet.ui.scan.rememberAndroidScanHost(),
                                )
                            }
                        }
                    } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NavGraph(navController = navController)
                        com.eried.eucplanet.ui.navigator.NavigationOverlay(
                            onOpenMap = {
                                runCatching {
                                    navController.navigate("route_builder") {
                                        launchSingleTop = true
                                    }
                                }
                            },
                            suppressOnPhone = onMapScreen,
                            viewModel = org.koin.compose.viewmodel.koinViewModel(),
                        )
                        // Service-mode debug overlay, opens on volume key
                        // when DiagnosticsLogger is enabled. Sits at the
                        // top of the activity composition so it floats
                        // above every screen (dashboard, settings, etc).
                        val serviceOpen by ServiceOverlayState.open.collectAsState()
                        val serviceSnapshot by ServiceOverlayState.snapshot.collectAsState()
                        val activeSnapshot = serviceSnapshot
                        if (serviceOpen && activeSnapshot != null) {
                            ServiceModeOverlay(
                                snapshot = activeSnapshot,
                                onFireAction = { key ->
                                    // Same unified dispatch the dashboard tiles use:
                                    // dashboard-only actions run through this overlay's
                                    // ActionUi (it has the navController), everything
                                    // else falls through to the physical-surface path.
                                    dispatchAction(
                                        key,
                                        ui = object : ActionUi {
                                            override fun openNavigation() {
                                                navController.navigate(Screen.RouteBuilder.route) { launchSingleTop = true }
                                                ServiceOverlayState.dismiss()
                                            }
                                            override fun openStudio() {
                                                navController.navigate(Screen.OverlayStudio.createRoute(null)) { launchSingleTop = true }
                                                ServiceOverlayState.dismiss()
                                            }
                                            // OPEN_ABOUT / OPEN_SERVICE are dashboard-local
                                            // dialogs, so post the request to the dashboard
                                            // via the bus, then navigate there to open it.
                                            override fun openAbout() {
                                                com.eried.eucplanet.ui.dashboard.DashboardDialogBus.open("about")
                                                navController.navigate(Screen.Dashboard.route) { launchSingleTop = true }
                                                ServiceOverlayState.dismiss()
                                            }
                                            override fun openService() {
                                                com.eried.eucplanet.ui.dashboard.DashboardDialogBus.open("service")
                                                navController.navigate(Screen.Dashboard.route) { launchSingleTop = true }
                                                ServiceOverlayState.dismiss()
                                            }
                                            override fun openTrips() {
                                                navController.navigate(Screen.Recording.route) { launchSingleTop = true }
                                                ServiceOverlayState.dismiss()
                                            }
                                            override fun openWeather() {
                                                com.eried.eucplanet.ui.dashboard.DashboardDialogBus.open("weather")
                                                navController.navigate(Screen.Dashboard.route) { launchSingleTop = true }
                                                ServiceOverlayState.dismiss()
                                            }
                                            override fun openCharging() {
                                                navController.navigate(
                                                    com.eried.eucplanet.ui.navigation.Screen.ChargingMonitor.createRoute()
                                                ) { launchSingleTop = true }
                                                ServiceOverlayState.dismiss()
                                            }
                                            override fun toggleUnits() {
                                                overlayScope.launch {
                                                    settingsRepository.update(settingsRepository.get().withUnitsToggled())
                                                }
                                            }
                                            override fun toggleAlarmsMuted() {
                                                overlayScope.launch {
                                                    val c = settingsRepository.get()
                                                    settingsRepository.update(c.copy(alarmsMuted = !c.alarmsMuted))
                                                }
                                            }
                                            override fun cycleSpeedSplits() {
                                                overlayScope.launch {
                                                    val c = settingsRepository.get()
                                                    val next = com.eried.eucplanet.data.model.AccelSplitMode.of(c.accelSplit).next()
                                                    settingsRepository.update(c.copy(accelSplit = next.applyTo(c.accelSplit)))
                                                }
                                            }
                                            override fun resetMetrics() {
                                                overlayScope.launch { metricsReset.resetAll() }
                                            }
                                        },
                                        fallback = { flicManager.dispatchActionByName(it) }
                                    )
                                    // Re-snapshot so the action-status readout reflects
                                    // any toggle that just flipped. The dispatch path is
                                    // async, so the rider can press Fire again to re-read.
                                    ServiceOverlayState.refresh(buildServiceOverlaySnapshot())
                                },
                                onRefresh = { ServiceOverlayState.refresh(buildServiceOverlaySnapshot()) },
                                onDismiss = { ServiceOverlayState.dismiss() }
                            )
                        }
                        // Floating theme editor, only mounted (and so only
                        // costing anything) when the rider enables it in
                        // Settings -> Display -> Theme editor.
                        if (s?.themeEditorEnabled == true) {
                            com.eried.eucplanet.ui.theme.ThemeEditorWidget(
                                vm = org.koin.compose.viewmodel.koinViewModel(),
                                surface = com.eried.eucplanet.ui.theme.rememberAndroidThemeEditorSurface(),
                            )
                        }
                        // Root-level snackbar host for app-global transient
                        // messages posted from background code (services,
                        // repositories, the OAuth intent handler) via
                        // AppNotifier. Floats above every screen so these
                        // show as Material 3 snackbars instead of Toasts,
                        // no matter which screen is on top. Per-screen
                        // snackbars (LocalSnackbar) are unaffected.
                        val rootSnackbar = androidx.compose.runtime.remember {
                            androidx.compose.material3.SnackbarHostState()
                        }
                        androidx.compose.runtime.LaunchedEffect(Unit) {
                            appNotifier.messages.collect { msg ->
                                rootSnackbar.showSnackbar(msg)
                            }
                        }
                        // A voice session's one line. Each new line replaces
                        // the last (collectLatest cancels the showing one,
                        // which dismisses it), and it stays up exactly as
                        // long as the session is in that state.
                        androidx.compose.runtime.LaunchedEffect(Unit) {
                            voiceCommands.toast.collectLatest { line ->
                                if (line.isEmpty()) return@collectLatest
                                rootSnackbar.currentSnackbarData?.dismiss()
                                rootSnackbar.showSnackbar(
                                    line,
                                    duration = androidx.compose.material3.SnackbarDuration.Indefinite,
                                )
                            }
                        }
                        androidx.compose.material3.SnackbarHost(
                            hostState = rootSnackbar,
                            modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter).imePadding()
                        )
                    }
                    }
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // Service-mode override: while diagnostics is enabled, volume-UP
        // opens the debug overlay instead of firing its bound action.
        // Volume-DOWN deliberately falls through to the normal volume-key
        // handling below, so the rider can still bind an action to it (or
        // just change phone volume) while the overlay is up. The overlay
        // snapshots wheel state + history so the rider can inspect raw
        // values and fire any catalog action without needing a Flic button.
        // Service mode is a developer-only state behind the "Enter"
        // confirmation in the Service Mode dialog.
        if (DiagnosticsLogger.enabled.value &&
            keyCode == KeyEvent.KEYCODE_VOLUME_UP &&
            event?.repeatCount == 0
        ) {
            ServiceOverlayState.show(buildServiceOverlaySnapshot())
            return true
        }
        val s = _settings.value
        if (s != null && s.volumeKeysEnabled &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            val now = System.currentTimeMillis()
            if (event?.repeatCount == 0) {
                when (keyCode) {
                    KeyEvent.KEYCODE_VOLUME_UP -> { volumeUpDownTime = now; volumeUpHoldFired = false }
                    KeyEvent.KEYCODE_VOLUME_DOWN -> { volumeDownDownTime = now; volumeDownHoldFired = false }
                }
            } else {
                when (keyCode) {
                    KeyEvent.KEYCODE_VOLUME_UP ->
                        if (!volumeUpHoldFired && now - volumeUpDownTime >= holdThresholdMs) {
                            volumeUpHoldFired = true
                            flicManager.dispatchActionByName(s.volumeUpHold)
                        }
                    KeyEvent.KEYCODE_VOLUME_DOWN ->
                        if (!volumeDownHoldFired && now - volumeDownDownTime >= holdThresholdMs) {
                            volumeDownHoldFired = true
                            flicManager.dispatchActionByName(s.volumeDownHold)
                        }
                }
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        // Service mode swallows the volume-UP key-up too, otherwise opening
        // the overlay on KeyDown would still fire the bound click-action on
        // KeyUp and the rider would get both the dialog and a HORN beep.
        // Volume-DOWN is left alone so its normal binding still works.
        if (DiagnosticsLogger.enabled.value &&
            keyCode == KeyEvent.KEYCODE_VOLUME_UP
        ) {
            return true
        }
        val s = _settings.value
        if (s != null && s.volumeKeysEnabled &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP ->
                    if (!volumeUpHoldFired) flicManager.dispatchActionByName(s.volumeUpClick)
                KeyEvent.KEYCODE_VOLUME_DOWN ->
                    if (!volumeDownHoldFired) flicManager.dispatchActionByName(s.volumeDownClick)
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /** Builds a fresh snapshot for the service-mode debug overlay. Called when the overlay opens and after every Fire so the action-status readout updates. */
    private fun buildServiceOverlaySnapshot(): ServiceOverlaySnapshot {
        val s = _settings.value
        return ServiceOverlaySnapshot(
            wheel = wheelRepository.wheelData.value,
            history = wheelRepository.fullHistory.value,
            tripRecording = tripRepository.recording.value,
            imperialUnits = s?.let { com.eried.eucplanet.util.Units.unitSystemOf(it) == com.eried.eucplanet.util.Units.UnitSystem.IMPERIAL } ?: false,
            safetyActive = wheelRepository.safetySpeedActive.value,
            alarmsMuted = s?.alarmsMuted ?: false,
            speedSplitsOn = s?.accelSplit?.enabled ?: false,
            connections = buildServiceConnections(s)
        )
    }

    /** Snapshot of every transport for the overlay's Connections tab, read
     *  from the repositories / bridges this activity already injects. */
    private fun buildServiceConnections(s: AppSettings?): List<ConnectionInfo> = buildList {
        add(
            ConnectionInfo(
                label = "Wheel (BLE)",
                state = wheelRepository.connectionState.value.name,
                detail = buildString {
                    append("device: ").append(wheelRepository.connectedDeviceName.value ?: "-").append('\n')
                    append("family: ").append(wheelRepository.connectedFamilyId ?: "-")
                    append("\n\n── all wheel data ──\n")
                    append(com.eried.eucplanet.diagnostics.reflectFields(wheelRepository.wheelData.value))
                }
            )
        )
        val nodes = wearBridge.pairedNodes.value
        add(
            ConnectionInfo(
                label = "Watch (Wear)",
                state = if (nodes.isEmpty()) "none" else "${nodes.size} node(s)",
                detail = if (nodes.isEmpty()) "no paired watch" else nodes.joinToString("\n")
            )
        )
        val amazfit = amazfitBridge.pairedDevices.value
        add(
            ConnectionInfo(
                label = "Watch (Amazfit)",
                state = if (amazfit.isEmpty()) "none" else "polling",
                detail = if (amazfit.isEmpty()) "no watch polling" else amazfit.joinToString("\n")
            )
        )
        val flics = flicManager.pairedButtons.value
        add(
            ConnectionInfo(
                label = "Flic buttons",
                state = if (flics.isEmpty()) "none" else "${flics.size} paired",
                detail = if (flics.isEmpty()) "no buttons paired"
                else flics.joinToString("\n\n") { b ->
                    buildString {
                        append("name:  ").append(b.name ?: "?").append('\n')
                        append("addr:  ").append(b.bdAddr).append('\n')
                        // Flic2Button.connectionState: 0=disconnected 1=connecting
                        // 2=starting 3=ready.
                        append("state: ").append(b.connectionState)
                    }
                }
            )
        )
        add(
            ConnectionInfo(
                label = "HUD",
                state = if (s?.hudServerEnabled == true) "enabled" else "off",
                // No live HUD counters are exposed to the activity, so this is the
                // HUD config we have (endpoint + which screens / map style).
                detail = buildString {
                    // In AUTO the saved hudIp is not dialled at all, so printing
                    // it as "endpoint" pointed a support engineer at an address
                    // the app was ignoring. FIXED dials it, BOTH uses it as a
                    // fallback hint.
                    append("endpoint: ")
                    val saved = s?.hudIp.orEmpty()
                    when (s?.hudDiscoveryMode ?: com.eried.eucplanet.data.model.HudDiscoveryMode.AUTO) {
                        com.eried.eucplanet.data.model.HudDiscoveryMode.FIXED ->
                            append(saved.ifBlank { "not set" })
                        com.eried.eucplanet.data.model.HudDiscoveryMode.BOTH -> {
                            append("auto-find")
                            if (saved.isNotBlank()) append(" (fallback $saved)")
                        }
                        else -> {
                            append("auto-find")
                            if (saved.isNotBlank()) append(" (saved $saved unused)")
                        }
                    }
                    append(':').append(s?.hudServerPort ?: 28080).append('\n')
                    append("screens:  ").append(s?.hudScreensEnabled?.ifBlank { "(default)" } ?: "(default)").append('\n')
                    append("map:      ").append(s?.hudDisplay?.mapStyle?.ifBlank { "(default)" } ?: "(default)")
                }
            )
        )
    }

    private fun requestMissingPermissions() {
        val missing = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }
}
