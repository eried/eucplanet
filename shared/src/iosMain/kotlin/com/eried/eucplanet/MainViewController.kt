package com.eried.eucplanet

import androidx.compose.ui.window.ComposeUIViewController
import com.eried.eucplanet.app.IosAppGraph
import com.eried.eucplanet.data.model.withUnitsToggled
import com.eried.eucplanet.app.IosAppStart
import com.eried.eucplanet.app.IosDebugSnaps
import com.eried.eucplanet.app.IosLaunchHooks
import com.eried.eucplanet.app.IosLinks
import com.eried.eucplanet.resources.Res
import com.eried.eucplanet.resources.share_link_invalid
import com.eried.eucplanet.app.getString
import com.eried.eucplanet.app.IosDisplayPrefs
import com.eried.eucplanet.app.IosThemeEditor
import com.eried.eucplanet.app.StatusBarHost
import com.eried.eucplanet.app.IosAppHealth
import com.eried.eucplanet.app.IosForeground
import com.eried.eucplanet.app.IosStorageStart
import com.eried.eucplanet.app.IosLockdown
import com.eried.eucplanet.ui.lockdown.LegalLockdownScreen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.eried.eucplanet.app.IosDashboardHost
import com.eried.eucplanet.app.IosScanHost
import com.eried.eucplanet.app.IosSettingsHost
import com.eried.eucplanet.app.IosRecordingHost
import com.eried.eucplanet.ui.recording.RecordingScreen
import com.eried.eucplanet.ui.recording.TripDetailScreen
import com.eried.eucplanet.app.IosTripDetailHost
import com.eried.eucplanet.app.rememberViewModel
import com.eried.eucplanet.app.IosCrashLog
import com.eried.eucplanet.ui.settings.SettingsScreen
import com.eried.eucplanet.ui.settings.FlicScreen
import com.eried.eucplanet.ui.settings.FlicViewModel
import com.eried.eucplanet.app.IosFlic
import com.eried.eucplanet.app.IosLocation
import com.eried.eucplanet.app.IosTrips
import com.eried.eucplanet.app.IosChargeAlerts
import com.eried.eucplanet.app.IosRideSession
import com.eried.eucplanet.app.IosChargingHost
import com.eried.eucplanet.ui.charging.ChargingMonitorLaunch
import com.eried.eucplanet.ui.charging.ChargingMonitorScreen
import com.eried.eucplanet.app.IosTripMeter
import com.eried.eucplanet.app.IosDropboxSync
import com.eried.eucplanet.app.IosEucStats
import com.eried.eucplanet.app.IosCrews
import com.eried.eucplanet.app.IosCrewsHost
import com.eried.eucplanet.app.IosBackHandler
import com.eried.eucplanet.app.IosBackSwipeBridge
import com.eried.eucplanet.crews.CrewsPairScreen
import androidx.compose.runtime.key
import com.eried.eucplanet.ui.scan.ScanScreen
import com.eried.eucplanet.ui.scan.ScanViewModel
import com.eried.eucplanet.app.RideActivity
import com.eried.eucplanet.ui.dashboard.DashboardScreen
import com.eried.eucplanet.ui.dashboard.TripMeterDetailScreen
import com.eried.eucplanet.ui.dashboard.MetricDetailRoute
import com.eried.eucplanet.ui.dashboard.MetricDetailScreen
import com.eried.eucplanet.ui.dashboard.MetricDetailViewModel
import com.eried.eucplanet.ui.dashboard.TripMeterDetailViewModel
import com.eried.eucplanet.ui.theme.EucPlanetTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.eried.eucplanet.probe.ProbeScreen
import kotlinx.coroutines.MainScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.ui.navigation.AppNavGraph
import com.eried.eucplanet.ui.navigation.Screen
import com.eried.eucplanet.ui.navigation.SETTINGS_TAB_CLOUD
import androidx.navigation.compose.currentBackStackEntryAsState
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import platform.Foundation.NSProcessInfo
import platform.UIKit.UIViewController

/** Entry point the Swift host (iosApp/SceneDelegate.swift) shows. */
@Suppress("FunctionName", "unused")
fun MainViewController(): UIViewController {
    // The services run already when the app was started without a screen
    // (a Bluetooth relaunch, AppDelegate.swift); then this only attaches to them.
    IosAppStart.start(bluetoothRelaunch = false)
    val link = IosAppGraph.link
    val wheel = IosAppGraph.wheel
    // SIMCTL_CHILD_EUC_DIALOG=service (or about) opens that dashboard dialog.
    (NSProcessInfo.processInfo.environment["EUC_DIALOG"] as? String)?.let {
        com.eried.eucplanet.ui.dashboard.DashboardDialogBus.open(it)
    }
    // SIMCTL_CHILD_EUC_NAV=1 (with EUC_SCREEN=route) starts turn-by-turn on the
    // planned stops once there is a fix, as the Start button does; =dashboard
    // then goes back to the dashboard, for the turn card over it.
    val navHook = NSProcessInfo.processInfo.environment["EUC_NAV"] as? String
    val autoNav = navHook == "1" || navHook == "dashboard"
    // SIMCTL_CHILD_EUC_TAB=1 opens the old probe screen on its backup tab,
    // the wheel protocol probe kept for diagnostics.
    val tab = (NSProcessInfo.processInfo.environment["EUC_TAB"] as? String)?.toIntOrNull()
    val startScreen = NSProcessInfo.processInfo.environment["EUC_SCREEN"] as? String
    // SIMCTL_CHILD_EUC_SCREEN_AFTER=20 starts on the dashboard and opens
    // EUC_SCREEN 20 s later, as a rider who opens it a while after the start.
    val screenAfterSecs = (NSProcessInfo.processInfo.environment["EUC_SCREEN_AFTER"] as? String)?.toIntOrNull() ?: 0
    // SIMCTL_CHILD_EUC_STUDIO_CAPTURE=photo|clip|take (with EUC_SCREEN=studio)
    // takes a photo, exports the replay clip or records a five second take
    // by itself once the studio settles, for scripted runs.
    // SIMCTL_CHILD_EUC_STUDIO_SHEET=add_element|manage_elements|layout|load_preset opens that sheet.
    val studioSheet = (NSProcessInfo.processInfo.environment["EUC_STUDIO_SHEET"] as? String)?.let { name ->
        com.eried.eucplanet.ui.studio.StudioScriptedSheet.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
    val studioCapture = (NSProcessInfo.processInfo.environment["EUC_STUDIO_CAPTURE"] as? String)?.let { name ->
        com.eried.eucplanet.ui.studio.StudioScriptedCapture.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
    // SIMCTL_CHILD_EUC_SETTINGS_TAB=4 opens Settings on a section, as the
    // dashboard's shortcuts do (initialTabSectionKey).
    val settingsTab = (NSProcessInfo.processInfo.environment["EUC_SETTINGS_TAB"] as? String)?.toIntOrNull() ?: 0
    // SIMCTL_CHILD_EUC_BACK_AT="12,18": scripted left-edge swipes (IosScriptedBack).
    val backAt = (NSProcessInfo.processInfo.environment["EUC_BACK_AT"] as? String)
        ?.split(',')?.mapNotNull { it.trim().toIntOrNull() }.orEmpty()
    val statusBar = StatusBarHost()
    // Seed the theme from the saved name before the first frame, as MainActivity
    // does, so a light or custom theme does not flash the default one at launch.
    runCatching {
        kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withTimeoutOrNull(700) { IosAppGraph.settings.get() }
        }
    }.getOrNull()?.let { IosAppGraph.theme.seedSync(it.activeThemeName) }
    val compose = ComposeUIViewController {
        if (tab != null) {
            ProbeScreen(link, wheel, tab)
        } else {
            // As MainActivity does: the resolved active theme drives everything.
            val theme = IosAppGraph.theme
            LaunchedEffect(Unit) { theme.ensureResolved() }
            val resolved by theme.activeColors.collectAsState()
            // The editor's live preview reskins the whole app while a slider
            // drags, and the identify tool's pulse wins over both, as on Android.
            val live by theme.live.collectAsState()
            val pulse by theme.pulse.collectAsState()
            val colors = pulse ?: live ?: resolved
            // The status bar's text follows the theme: dark on a light theme.
            LaunchedEffect(colors.isLight) { statusBar.lightContent = !colors.isLight }
            EucPlanetTheme(colors = colors) {
              // Opened with no storage left and the database would not open:
              // say so and nothing else until there is room, as MainActivity does.
              // Looked at again whenever the rider comes back (from Settings).
              val noData by IosStorageStart.dataUnavailable.collectAsState()
              if (noData) {
                  val stillFull by IosStorageStart.stillFull.collectAsState()
                  val visible by IosForeground.visible.collectAsState()
                  LaunchedEffect(visible) { if (visible) IosStorageStart.retry(sayIfNot = false) }
                  com.eried.eucplanet.ui.common.StorageFullStartScreen(
                      stillFull = stillFull,
                      onFreeSpace = { IosAppHealth.openSettings() },
                      onRetry = { IosStorageStart.retry(sayIfNot = true) },
                  )
                  return@EucPlanetTheme
              }
              // Legal Mode Lockdown replaces every screen, as MainActivity swaps
              // its whole graph: only the locked screen and the scan screen exist.
              val lockedDown by IosLockdown.controller.engaged.collectAsState()
              // The floating theme editor over every screen but the locked one, as MainActivity mounts it.
              IosThemeEditor.Root(allowed = { !lockedDown }) {
                // The left-edge swipe as back for dialogs too (see IosBack.kt).
                IosBackSwipeBridge()
                com.eried.eucplanet.app.IosScriptedBack(backAt)
                // One navigation graph for both phones (ui/navigation/AppNavGraph.kt),
                // as NavGraph on Android: each screen's view model lives in its back
                // stack entry, so a screen left for Settings is still there on the
                // way back, and the left-edge swipe pops the stack (NavHost's back).
                val navController = androidx.navigation.compose.rememberNavController()
                val currentEntry by navController.currentBackStackEntryAsState()
                val route = currentEntry?.destination?.route
                fun go(to: String) {
                    runCatching { navController.navigate(to) { launchSingleTop = true } }
                }
                val navHost = remember { IosAppNavHost(autoNav = autoNav, navHook = navHook, studioCapture = studioCapture, studioSheet = studioSheet) }
                // SIMCTL_CHILD_EUC_SCREEN opens a screen over the dashboard: scan, settings,
                // flic, trips, trip, trip:<id>, tripmeter, metric:<key>, charging,
                // charging:details, route, studio, studio:<trip id>. "metric:VOLTAGE"
                // takes the dashboard's route argument.
                LaunchedEffect(Unit) {
                    val start = startScreen ?: return@LaunchedEffect
                    if (screenAfterSecs > 0) kotlinx.coroutines.delay(screenAfterSecs * 1000L)
                    launchRoute(start, settingsTab)?.let { go(it) }
                }
                // A charge alert's tap opens the monitor, as MainActivity does with ChargingMonitorLaunch.
                val chargingRequested by ChargingMonitorLaunch.pending.collectAsState()
                LaunchedEffect(chargingRequested) {
                    if (ChargingMonitorLaunch.consume()) go(Screen.ChargingMonitor.createRoute())
                }
                // The crew pass sends a rider with no leaderboard profile to join one.
                val toLeaderboard by IosCrews.openLeaderboard.collectAsState()
                LaunchedEffect(toLeaderboard) {
                    if (toLeaderboard > 0) go(Screen.Settings.createRoute(SETTINGS_TAB_CLOUD))
                }
                // A share or route link opened from outside (IosLinks) goes to the
                // route builder, which asks the rider about it, as MainActivity does.
                val linkedPlace by IosAppGraph.incomingShares.pending.collectAsState()
                val linkedJoin by IosAppGraph.pendingShareJoin.pending.collectAsState()
                LaunchedEffect(linkedPlace, linkedJoin) {
                    if (linkedPlace != null || linkedJoin != null) go(Screen.RouteBuilder.route)
                }
                // Which screens may turn to landscape, from the rider's rotate
                // settings, as MainActivity sets requestedOrientation per route.
                // Lockdown and the Studio stay portrait, as there.
                val rotation by IosAppGraph.settings.settings.collectAsState(initial = null)
                // The Overlay Studio holds picture-in-picture off, as PipHost.suppressPip does.
                LaunchedEffect(route) { com.eried.eucplanet.app.IosPip.suppressed.value = route == Screen.OverlayStudio.route }
                LaunchedEffect(route, rotation, lockedDown) {
                    val s = rotation
                    statusBar.allowLandscape = !lockedDown && s != null && when (route) {
                        Screen.Dashboard.route, null -> s.rotateDashboard
                        Screen.RouteBuilder.route -> s.rotateNavigator
                        Screen.OverlayStudio.route -> false
                        Screen.Settings.route -> s.rotateSettings
                        Screen.TripDetail.route -> s.rotateTripDetail
                        Screen.Recording.route -> s.rotateTripList
                        else -> s.rotateOtherScreens
                    }
                }
                if (lockedDown) {
                    var lockScreen by remember { mutableStateOf("lockdown") }
                    if (lockScreen == "scan") {
                        val store = remember { ViewModelStore() }
                        val scanVm = remember {
                            ViewModelProvider.create(
                                store,
                                viewModelFactory { initializer { IosAppGraph.scanViewModel() } },
                            )[ScanViewModel::class]
                        }
                        DisposableEffect(store) { onDispose { store.clear() } }
                        IosBackHandler { lockScreen = "lockdown" }
                        ScanScreen(
                            onDeviceSelected = { lockScreen = "lockdown" },
                            onBack = { lockScreen = "lockdown" },
                            viewModel = scanVm,
                            host = IosScanHost,
                        )
                    } else {
                        val lockVm = rememberViewModel { IosLockdown.viewModel() }
                        LegalLockdownScreen(
                            onNavigateToScan = { lockScreen = "scan" },
                            viewModel = lockVm,
                            host = IosLockdown.Host,
                        )
                    }
                } else androidx.compose.material3.Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                ) { Box(Modifier.fillMaxSize()) {
                // The left-edge swipe pops the stack through the graph's own NavHost
                // (IosBackSwipeBridge replays it to it); a screen's own handler (a
                // recording Studio, a trip import) is newer and still wins.
                AppNavGraph(navController, navHost)
                // The turn cue popup over every screen, as MainActivity mounts it;
                // the route builder shows the cue on its own map instead.
                val overlayVm = rememberViewModel { IosAppGraph.navigationOverlayViewModel() }
                com.eried.eucplanet.ui.navigator.NavigationOverlay(
                    onOpenMap = { go(Screen.RouteBuilder.route) },
                    suppressOnPhone = route == Screen.RouteBuilder.route,
                    viewModel = overlayVm,
                )
                // Notices from code with no screen (AppNotifier), as MainActivity's
                // root snackbar host shows them over every screen but the locked one.
                val rootSnackbar = remember { SnackbarHostState() }
                LaunchedEffect(Unit) {
                    IosAppGraph.notices.messages.collect { msg ->
                        Log.i("Notice", msg)
                        rootSnackbar.showSnackbar(msg)
                    }
                }
                // A share link that did not read (IosLinks), said once this host listens.
                val badShare by IosLinks.badShare.collectAsState()
                LaunchedEffect(badShare) {
                    if (IosLinks.consumeBadShare()) {
                        IosAppGraph.notices.post(getString(Res.string.share_link_invalid))
                    }
                }
                // A voice session's one line, replacing the last and staying up
                // while the session is in that state, as MainActivity shows it.
                LaunchedEffect(Unit) {
                    com.eried.eucplanet.app.IosVoiceCommands.controller.toast.collectLatest { line ->
                        if (line.isEmpty()) return@collectLatest
                        rootSnackbar.currentSnackbarData?.dismiss()
                        rootSnackbar.showSnackbar(line, duration = androidx.compose.material3.SnackbarDuration.Indefinite)
                    }
                }
                SnackbarHost(
                    hostState = rootSnackbar,
                    modifier = Modifier.align(Alignment.BottomCenter).imePadding(),
                )
                } }
                // Service mode's debug overlay over every screen, opened with a shake
                // (StatusBarHost.onShake), as volume-up opens it on Android. Never
                // over Legal Mode Lockdown: its actions would get round the lock.
                val serviceOpen by com.eried.eucplanet.diagnostics.ServiceOverlayState.open.collectAsState()
                val serviceSnapshot by com.eried.eucplanet.diagnostics.ServiceOverlayState.snapshot.collectAsState()
                val overlayScope = androidx.compose.runtime.rememberCoroutineScope()
                serviceSnapshot?.takeIf { serviceOpen && !lockedDown }?.let { snap ->
                    val state = com.eried.eucplanet.diagnostics.ServiceOverlayState
                    // As MainActivity's overlay: navigate, then close the overlay.
                    fun open(to: String) {
                        go(to)
                        state.dismiss()
                    }
                    fun dashboardDialog(name: String) {
                        com.eried.eucplanet.ui.dashboard.DashboardDialogBus.open(name)
                        open(Screen.Dashboard.route)
                    }
                    com.eried.eucplanet.diagnostics.ServiceModeOverlay(
                        snapshot = snap,
                        onFireAction = { key ->
                            com.eried.eucplanet.data.model.dispatchAction(
                                key,
                                ui = object : com.eried.eucplanet.data.model.ActionUi {
                                    override fun openNavigation() = open(Screen.RouteBuilder.route)
                                    override fun openStudio() = open(Screen.OverlayStudio.createRoute(null))
                                    override fun openAbout() = dashboardDialog("about")
                                    override fun openService() = dashboardDialog("service")
                                    override fun openTrips() = open(Screen.Recording.route)
                                    override fun openWeather() = dashboardDialog("weather")
                                    override fun openCharging() = open(Screen.ChargingMonitor.createRoute())
                                    override fun toggleUnits() {
                                        overlayScope.launch { IosAppGraph.settings.update(IosAppGraph.settings.get().withUnitsToggled()) }
                                    }
                                    override fun toggleAlarmsMuted() {
                                        overlayScope.launch {
                                            val c = IosAppGraph.settings.get()
                                            IosAppGraph.settings.update(c.copy(alarmsMuted = !c.alarmsMuted))
                                        }
                                    }
                                    override fun cycleSpeedSplits() {
                                        overlayScope.launch {
                                            val c = IosAppGraph.settings.get()
                                            val next = com.eried.eucplanet.data.model.AccelSplitMode.of(c.accelSplit).next()
                                            IosAppGraph.settings.update(c.copy(accelSplit = next.applyTo(c.accelSplit)))
                                        }
                                    }
                                    override fun resetMetrics() {
                                        overlayScope.launch { com.eried.eucplanet.app.IosMetricsResetter(IosAppGraph.wheel, IosTripMeter.meter).resetAll() }
                                    }
                                },
                                fallback = { IosAppGraph.actions.dispatchActionByName(it) },
                            )
                            state.refresh(serviceOverlaySnapshot())
                        },
                        onRefresh = { state.refresh(serviceOverlaySnapshot()) },
                        onDismiss = { state.dismiss() },
                    )
                }
                // The crew pass, over whatever is showing, as Android's own activity is.
                val pass by IosCrews.request.collectAsState()
                pass?.let { p ->
                    key(p.id) {
                        // Last composed, so the edge swipe closes the pass before
                        // it reaches the screen under it, as Android's back
                        // finishes the pass activity.
                        IosBackHandler { IosCrews.close() }
                        CrewsPairScreen(
                            deps = IosCrews.deps,
                            initialLink = p.link,
                            onDone = { IosCrews.close() },
                            host = IosCrewsHost,
                        )
                    }
                }
              }
            }
        }
    }
    statusBar.child = compose
    statusBar.onShake = { com.eried.eucplanet.diagnostics.ServiceOverlayState.show(serviceOverlaySnapshot()) }
    return statusBar
}

/** What Service mode's overlay shows, read now, as MainActivity.buildServiceOverlaySnapshot. */
private fun serviceOverlaySnapshot(): com.eried.eucplanet.diagnostics.ServiceOverlaySnapshot {
    val s = IosAppGraph.settings.current.value
    val wheel = IosAppGraph.wheel
    return com.eried.eucplanet.diagnostics.ServiceOverlaySnapshot(
        wheel = wheel.wheelData.value,
        history = wheel.fullHistory.value,
        tripRecording = IosTrips.recording.value,
        imperialUnits = com.eried.eucplanet.util.Units.unitSystemOf(s) == com.eried.eucplanet.util.Units.UnitSystem.IMPERIAL,
        safetyActive = wheel.safetySpeedActive.value,
        alarmsMuted = s.alarmsMuted,
        speedSplitsOn = s.accelSplit.enabled,
        connections = listOf(
            com.eried.eucplanet.diagnostics.ConnectionInfo(
                label = "Wheel (BLE)",
                state = wheel.connectionState.value.name,
                detail = buildString {
                    append("device: ").append(wheel.connectedDeviceName.value ?: "-").append('\n')
                    append("family: ").append(wheel.connectedFamilyId ?: "-")
                    append("\n\n── all wheel data ──\n")
                    append(com.eried.eucplanet.diagnostics.reflectFields(wheel.wheelData.value))
                },
            ),
        ),
    )
}

/**
 * The studio's launch hooks, for scripted runs: SIMCTL_CHILD_EUC_STUDIO_PRESET
 * loads a starter ("Race") or, failing that, a saved preset of that name;
 * EUC_STUDIO_FORMAT picks the clip format (GIF, APNG, MP4) and
 * EUC_STUDIO_PHOTO the photo format (PNG, JPG, WEBP), saved like the rider's
 * pick; EUC_STUDIO_SCALE the export size in percent (25 to 100).
 */
private fun applyStudioHooks(vm: com.eried.eucplanet.ui.studio.OverlayStudioViewModel) {
    val env = NSProcessInfo.processInfo.environment
    (env["EUC_STUDIO_PRESET"] as? String)?.let { name ->
        vm.loadBundledPreset(name) { ok ->
            if (!ok) vm.loadPreset(name) { found -> Log.i("OverlayStudio", "EUC_STUDIO_PRESET $name: saved=$found") }
            else Log.i("OverlayStudio", "EUC_STUDIO_PRESET $name: starter")
        }
    }
    (env["EUC_STUDIO_FORMAT"] as? String)?.let {
        vm.setReplayVideoFormat(com.eried.eucplanet.ui.studio.ReplayVideoFormat.fromKey(it.uppercase()))
    }
    (env["EUC_STUDIO_PHOTO"] as? String)?.let {
        vm.setReplayPhotoFormat(com.eried.eucplanet.ui.studio.ReplayPhotoFormat.fromKey(it.uppercase()))
    }
    (env["EUC_STUDIO_SCALE"] as? String)?.toIntOrNull()?.let { vm.setReplayScale(it.coerceIn(25, 100)) }
}

/**
 * The route a SIMCTL_CHILD_EUC_SCREEN hook opens over the dashboard, or null
 * for the dashboard itself. [settingsTab] is EUC_SETTINGS_TAB.
 */
private fun launchRoute(hook: String, settingsTab: Int): String? {
    val name = hook.substringBefore(':')
    val arg = hook.substringAfter(':', "")
    return when (name) {
        "scan" -> Screen.Scan.route
        "settings" -> Screen.Settings.createRoute(settingsTab)
        "flic" -> Screen.Flic.route
        "trips" -> Screen.Recording.route
        "trip" -> Screen.TripDetail.createRoute(arg.toLongOrNull() ?: Screen.TripDetail.NEWEST)
        "tripmeter" -> Screen.TripMeterDetail.route
        "metric" -> Screen.MetricDetail.createRoute(arg.ifBlank { "BATTERY" })
        "charging" -> Screen.ChargingMonitor.createRoute(details = arg == "details")
        "route" -> Screen.RouteBuilder.route
        "studio" -> Screen.OverlayStudio.createRoute(arg.toLongOrNull())
        else -> null
    }
}

/** A view model made in the back stack entry that asks, as koinViewModel() on Android. */
@Composable
private inline fun <reified T : androidx.lifecycle.ViewModel> entryViewModel(
    owner: androidx.lifecycle.ViewModelStoreOwner? = null,
    noinline create: () -> T,
): T = androidx.lifecycle.viewmodel.compose.viewModel(
    viewModelStoreOwner = owner ?: checkNotNull(androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current),
) { create() }

/**
 * The iPhone's side of the shared graph: its view models from IosAppGraph
 * and its screen hosts, plus the simulator hooks ([autoNav], [navHook] and
 * the Studio's scripted runs).
 */
private class IosAppNavHost(
    private val autoNav: Boolean,
    private val navHook: String?,
    private val studioCapture: com.eried.eucplanet.ui.studio.StudioScriptedCapture?,
    private val studioSheet: com.eried.eucplanet.ui.studio.StudioScriptedSheet?,
) : com.eried.eucplanet.ui.navigation.AppNavHost {
    @Composable override fun dashboardViewModel() = entryViewModel { IosAppGraph.dashboardViewModel() }
    @Composable override fun dashboardHost(): com.eried.eucplanet.ui.dashboard.DashboardHost = remember { IosDashboardHost() }

    // The GPS icon follows the location grant, which CoreLocation reports a
    // moment after launch and whenever the rider changes it.
    @Composable
    override fun DashboardShown(viewModel: com.eried.eucplanet.ui.dashboard.DashboardViewModel) {
        LaunchedEffect(viewModel) { IosLocation.authorized.collect { viewModel.refreshLocationPermission() } }
    }

    // Cleared when the screen leaves, so the view model's onCleared re-arms auto-connect, as on Android.
    @Composable override fun scanViewModel() = entryViewModel { IosAppGraph.scanViewModel() }
    @Composable override fun scanHost(): com.eried.eucplanet.ui.scan.ScanHost = IosScanHost
    @Composable override fun settingsViewModel() = entryViewModel { IosAppGraph.settingsViewModel() }
    @Composable override fun settingsHost(): com.eried.eucplanet.ui.settings.SettingsHost = IosSettingsHost

    // SIMCTL_CHILD_EUC_SETTINGS_QUERY="microphone" opens Settings searched, to
    // reach a row below the fold on the simulator.
    override val settingsInitialQuery: String =
        (NSProcessInfo.processInfo.environment["EUC_SETTINGS_QUERY"] as? String).orEmpty()

    @Composable override fun flicViewModel() = entryViewModel { FlicViewModel(IosAppGraph.settings, IosFlic) }
    override val flicVoiceCommands = com.eried.eucplanet.ui.settings.SettingsRow.VOICE_COMMANDS !in IosSettingsHost.hiddenRows
    override val flicPhoneVolume = com.eried.eucplanet.ui.settings.SettingsRow.PHONE_VOLUME !in IosSettingsHost.hiddenRows
    override val flicMusicPlayer = IosSettingsHost.drivesMusicPlayer

    @Composable override fun studioViewModel() = entryViewModel { IosAppGraph.overlayStudioViewModel() }
    @Composable override fun studioHost(): com.eried.eucplanet.ui.studio.StudioHost = remember { com.eried.eucplanet.app.IosStudioHost() }
    override val studioScriptedCapture = studioCapture
    override val studioScriptedSheet = studioSheet

    @Composable
    override fun StudioShown(viewModel: com.eried.eucplanet.ui.studio.OverlayStudioViewModel) {
        LaunchedEffect(viewModel) { applyStudioHooks(viewModel) }
    }

    @Composable override fun routeBuilderViewModel() = entryViewModel { IosAppGraph.routeBuilderViewModel() }
    @Composable override fun routeBuilderHost(): com.eried.eucplanet.ui.navigator.RouteBuilderHost = com.eried.eucplanet.app.IosRouteBuilderHost

    // SIMCTL_CHILD_EUC_NAV=1 starts turn-by-turn on the planned stops once there
    // is a fix, as the Start button does; =dashboard then leaves the builder.
    @Composable
    override fun RouteBuilderShown(viewModel: com.eried.eucplanet.ui.navigator.RouteBuilderViewModel, onLeave: () -> Unit) {
        if (!autoNav) return
        LaunchedEffect(viewModel) {
            while (viewModel.waypoints.value.isEmpty() || viewModel.currentLocation.value == null) {
                kotlinx.coroutines.delay(500)
            }
            kotlinx.coroutines.delay(1_500)
            if (!viewModel.navRunning.value) {
                Log.i("RouteBuilder", "EUC_NAV: starting turn-by-turn")
                viewModel.startNavigation(com.eried.eucplanet.data.model.NavMode.TURN_BY_TURN, force = true) {}
            }
            if (navHook == "dashboard") {
                kotlinx.coroutines.delay(5_000)
                onLeave()
            }
        }
    }

    @Composable
    override fun recordingViewModel(owner: androidx.lifecycle.ViewModelStoreOwner?) =
        entryViewModel(owner) { IosAppGraph.recordingViewModel() }
    @Composable override fun recordingHost(): com.eried.eucplanet.ui.recording.RecordingHost = IosRecordingHost
    @Composable override fun tripDetailHost(): com.eried.eucplanet.ui.recording.TripDetailHost = IosTripDetailHost
    @Composable override fun metricDetailViewModel() = entryViewModel { MetricDetailViewModel(IosAppGraph.wheel, IosAppGraph.settings) }
    @Composable override fun tripMeterViewModel() = entryViewModel { TripMeterDetailViewModel(IosTripMeter.meter, IosAppGraph.settings) }
    @Composable override fun chargingViewModel() = entryViewModel { IosAppGraph.chargingViewModel() }
    @Composable override fun chargingHost(): com.eried.eucplanet.ui.charging.ChargingHost = IosChargingHost
}
