package com.eried.eucplanet.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStoreOwner
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import androidx.savedstate.read
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.ui.charging.ChargingHost
import com.eried.eucplanet.ui.charging.ChargingMonitorScreen
import com.eried.eucplanet.ui.charging.ChargingMonitorViewModel
import com.eried.eucplanet.ui.dashboard.DashboardHost
import com.eried.eucplanet.ui.dashboard.DashboardScreen
import com.eried.eucplanet.ui.dashboard.DashboardViewModel
import com.eried.eucplanet.ui.dashboard.MetricDetailRoute
import com.eried.eucplanet.ui.dashboard.MetricDetailScreen
import com.eried.eucplanet.ui.dashboard.MetricDetailViewModel
import com.eried.eucplanet.ui.dashboard.TripMeterDetailScreen
import com.eried.eucplanet.ui.dashboard.TripMeterDetailViewModel
import com.eried.eucplanet.ui.navigator.RouteBuilderHost
import com.eried.eucplanet.ui.navigator.RouteBuilderScreen
import com.eried.eucplanet.ui.navigator.RouteBuilderViewModel
import com.eried.eucplanet.ui.recording.RecordingHost
import com.eried.eucplanet.ui.recording.RecordingScreen
import com.eried.eucplanet.ui.recording.RecordingViewModel
import com.eried.eucplanet.ui.recording.TripDetailHost
import com.eried.eucplanet.ui.recording.TripDetailScreen
import com.eried.eucplanet.ui.scan.ScanHost
import com.eried.eucplanet.ui.scan.ScanScreen
import com.eried.eucplanet.ui.scan.ScanViewModel
import com.eried.eucplanet.ui.settings.FlicScreen
import com.eried.eucplanet.ui.settings.FlicViewModel
import com.eried.eucplanet.ui.settings.SettingsHost
import com.eried.eucplanet.ui.settings.SettingsScreen
import com.eried.eucplanet.ui.settings.SettingsViewModel
import com.eried.eucplanet.ui.studio.OverlayStudioScreen
import com.eried.eucplanet.ui.studio.OverlayStudioViewModel
import com.eried.eucplanet.ui.studio.StudioHost
import com.eried.eucplanet.ui.studio.StudioScriptedCapture
import com.eried.eucplanet.ui.studio.StudioScriptedSheet
import com.eried.eucplanet.util.MultipleEventsCutter

/** The app's screens and their routes, the same on both phones. */
sealed class Screen(val route: String) {
    data object Dashboard : Screen("dashboard")
    data object Scan : Screen("scan")
    data object Settings : Screen("settings?tab={tab}") {
        fun createRoute(tab: Int?) = if (tab == null) "settings" else "settings?tab=$tab"
    }
    data object Recording : Screen("recording")
    data object OverlayStudio : Screen("overlay_studio?tripId={tripId}") {
        fun createRoute(tripId: Long?) =
            if (tripId == null) "overlay_studio" else "overlay_studio?tripId=$tripId"
    }
    data object RouteBuilder : Screen("route_builder")
    data object Flic : Screen("flic")
    data object BluetoothDevices : Screen("bluetooth_devices")
    data object TripDetail : Screen("trip_detail/{tripId}") {
        fun createRoute(tripId: Long) = "trip_detail/$tripId"

        /** Opens the newest trip; for the iPhone's launch hooks, never a rider's tap. */
        const val NEWEST = -1L
    }
    data object MetricDetail : Screen("metric_detail/{metric}") {
        fun createRoute(metric: String) = "metric_detail/$metric"
    }
    data object TripMeterDetail : Screen("trip_meter_detail")
    data object ChargingMonitor : Screen("charging_monitor?details={details}") {
        /** details = true opens the screen with its details flyout already up. */
        fun createRoute(details: Boolean = false) =
            if (details) "charging_monitor?details=true" else "charging_monitor"
    }
}

/**
 * What each phone hands the shared graph: the screens' view models, made in
 * the back stack entry that asks (so they live as long as it does, on both
 * phones), and the screens' platform hosts.
 */
interface AppNavHost {
    @Composable fun dashboardViewModel(): DashboardViewModel
    @Composable fun dashboardHost(): DashboardHost
    @Composable fun scanViewModel(): ScanViewModel
    @Composable fun scanHost(): ScanHost
    @Composable fun settingsViewModel(): SettingsViewModel
    @Composable fun settingsHost(): SettingsHost
    @Composable fun flicViewModel(): FlicViewModel
    @Composable fun studioViewModel(): OverlayStudioViewModel
    @Composable fun studioHost(): StudioHost
    @Composable fun routeBuilderViewModel(): RouteBuilderViewModel
    @Composable fun routeBuilderHost(): RouteBuilderHost

    /** The trip list's view model; [owner] is the list's entry when the trip viewer was opened from it. */
    @Composable fun recordingViewModel(owner: ViewModelStoreOwner?): RecordingViewModel
    @Composable fun recordingHost(): RecordingHost
    @Composable fun tripDetailHost(): TripDetailHost
    @Composable fun metricDetailViewModel(): MetricDetailViewModel
    @Composable fun tripMeterViewModel(): TripMeterDetailViewModel
    @Composable fun chargingViewModel(): ChargingMonitorViewModel
    @Composable fun chargingHost(): ChargingHost

    /** Search text Settings opens with (a simulator hook on the iPhone). */
    val settingsInitialQuery: String get() = ""

    /** Which Flic actions the phone can run. */
    val flicVoiceCommands: Boolean get() = true
    val flicPhoneVolume: Boolean get() = true
    val flicMusicPlayer: Boolean get() = true

    /** Scripted Studio runs (iPhone simulator hooks). */
    val studioScriptedCapture: StudioScriptedCapture? get() = null
    val studioScriptedSheet: StudioScriptedSheet? get() = null

    /** Called once a screen's view model exists, for the phone's own hooks on it. */
    @Composable fun DashboardShown(viewModel: DashboardViewModel) {}
    @Composable fun StudioShown(viewModel: OverlayStudioViewModel) {}
    @Composable fun RouteBuilderShown(viewModel: RouteBuilderViewModel, onLeave: () -> Unit) {}
}

/** Every navigation the app does, from its screens' callbacks. One graph for both phones. */
@Composable
fun AppNavGraph(
    navController: NavHostController,
    host: AppNavHost,
    startDestination: String = Screen.Dashboard.route,
) {
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { _, dest, args ->
            Log.i("EucNav", "→ ${dest.route} args=$args")
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
    // A double tap must not navigate twice before the first screen is up.
    val navCutter = remember { MultipleEventsCutter() }
    fun NavHostController.navigateSingle(route: String) {
        val entry = currentBackStackEntry ?: return
        if (entry.lifecycle.currentState != Lifecycle.State.RESUMED) return
        navCutter.processEvent { navigate(route) { launchSingleTop = true } }
    }
    fun NavHostController.popSingle() {
        val entry = currentBackStackEntry ?: return
        if (entry.lifecycle.currentState != Lifecycle.State.RESUMED) return
        navCutter.processEvent { popBackStack() }
    }
    NavHost(
        navController = navController,
        startDestination = startDestination,
    ) {
        composable(Screen.Dashboard.route) {
            val viewModel = host.dashboardViewModel()
            host.DashboardShown(viewModel)
            DashboardScreen(
                onNavigateToScan = { navController.navigateSingle(Screen.Scan.route) },
                onNavigateToBluetoothDevices = { navController.navigateSingle(Screen.BluetoothDevices.route) },
                onNavigateToSettings = { tab ->
                    navController.navigateSingle(Screen.Settings.createRoute(tab))
                },
                onNavigateToRecording = { navController.navigateSingle(Screen.Recording.route) },
                onNavigateToStudio = {
                    navController.navigateSingle(Screen.OverlayStudio.createRoute(null))
                },
                onNavigateToNavigator = { navController.navigateSingle(Screen.RouteBuilder.route) },
                onNavigateToFlic = { navController.navigateSingle(Screen.Settings.createRoute(SETTINGS_TAB_INTEGRATION)) },
                onNavigateToTripDetail = { tripId ->
                    navController.navigateSingle(Screen.TripDetail.createRoute(tripId))
                },
                onNavigateToMetric = { metric ->
                    navController.navigateSingle(Screen.MetricDetail.createRoute(metric))
                },
                onNavigateToCharging = {
                    navController.navigateSingle(Screen.ChargingMonitor.createRoute())
                },
                onNavigateToChargingDetails = {
                    navController.navigateSingle(Screen.ChargingMonitor.createRoute(details = true))
                },
                onNavigateToTripMeter = {
                    navController.navigateSingle(Screen.TripMeterDetail.route)
                },
                viewModel = viewModel,
                host = host.dashboardHost(),
            )
        }
        composable(Screen.Scan.route) {
            ScanScreen(
                onDeviceSelected = { navController.popSingle() },
                onBack = { navController.popSingle() },
                viewModel = host.scanViewModel(),
                host = host.scanHost(),
            )
        }
        composable(
            Screen.Settings.route,
            arguments = listOf(navArgument("tab") {
                type = NavType.IntType
                defaultValue = 0
            })
        ) { backStackEntry ->
            val tab = backStackEntry.arguments?.read { getIntOrNull("tab") } ?: 0
            SettingsScreen(
                onBack = { navController.popSingle() },
                initialTab = tab,
                viewModel = host.settingsViewModel(),
                host = host.settingsHost(),
                initialQuery = host.settingsInitialQuery,
                onOpenBluetoothManager = { navController.navigateSingle(Screen.BluetoothDevices.route) },
            )
        }
        composable(Screen.BluetoothDevices.route) {
            val btVm = host.settingsHost().bluetoothDevicesViewModel()
            if (btVm == null) {
                // A phone that does not list its devices yet: back to where the rider was.
                androidx.compose.runtime.LaunchedEffect(Unit) { navController.popSingle() }
            } else {
                com.eried.eucplanet.ui.settings.btdevices.BluetoothDevicesScreen(
                    viewModel = btVm,
                    onBack = { navController.popSingle() },
                    onAddWheel = { navController.navigateSingle(Screen.Scan.route) },
                )
            }
        }
        composable(Screen.Flic.route) {
            FlicScreen(
                onBack = { navController.popSingle() },
                viewModel = host.flicViewModel(),
                voiceCommands = host.flicVoiceCommands,
                phoneVolume = host.flicPhoneVolume,
                musicPlayer = host.flicMusicPlayer,
            )
        }
        composable(
            Screen.OverlayStudio.route,
            arguments = listOf(navArgument("tripId") {
                type = NavType.LongType
                defaultValue = -1L
            })
        ) { backStackEntry ->
            val tid = backStackEntry.arguments?.read { getLongOrNull("tripId") } ?: -1L
            val viewModel = host.studioViewModel()
            host.StudioShown(viewModel)
            OverlayStudioScreen(
                onBack = { navController.popSingle() },
                onOpenBackupSettings = {
                    navController.navigateSingle(Screen.Settings.createRoute(SETTINGS_TAB_CLOUD))
                },
                replayTripId = if (tid >= 0L) tid else null,
                viewModel = viewModel,
                host = host.studioHost(),
                scriptedCapture = host.studioScriptedCapture,
                scriptedSheet = host.studioScriptedSheet,
            )
        }
        composable(Screen.RouteBuilder.route) {
            val viewModel = host.routeBuilderViewModel()
            host.RouteBuilderShown(viewModel) { navController.popSingle() }
            RouteBuilderScreen(
                onExit = { navController.popSingle() },
                onOpenNavSettings = {
                    navController.navigateSingle(Screen.Settings.createRoute(SETTINGS_TAB_NAVIGATION))
                },
                viewModel = viewModel,
                host = host.routeBuilderHost(),
            )
        }
        composable(Screen.Recording.route) {
            RecordingScreen(
                onBack = { navController.popSingle() },
                onViewTrip = { trip ->
                    navController.navigateSingle(Screen.TripDetail.createRoute(trip.id))
                },
                onOpenBackupSettings = {
                    navController.navigateSingle(Screen.Settings.createRoute(SETTINGS_TAB_CLOUD))
                },
                onReplayTrip = { id ->
                    navController.navigateSingle(Screen.OverlayStudio.createRoute(id))
                },
                viewModel = host.recordingViewModel(owner = null),
                host = host.recordingHost(),
            )
        }
        composable(
            Screen.TripDetail.route,
            arguments = listOf(navArgument("tripId") { type = NavType.LongType })
        ) { backStackEntry ->
            val tripId = backStackEntry.arguments?.read { getLongOrNull("tripId") }
            // Opened from the trip list: share its view model, as the list's
            // selection and imports belong to the same session.
            val recordingEntry = remember(backStackEntry) {
                runCatching { navController.getBackStackEntry(Screen.Recording.route) }.getOrNull()
            }
            val viewModel = host.recordingViewModel(owner = recordingEntry)
            val trips by viewModel.trips.collectAsState()
            val trip = when (tripId) {
                null -> null
                Screen.TripDetail.NEWEST -> trips.firstOrNull()
                else -> trips.find { it.id == tripId }
            }
            var notFound by remember { mutableStateOf(false) }

            LaunchedEffect(tripId, trips) {
                if (tripId == null) {
                    notFound = true
                } else if (tripId != Screen.TripDetail.NEWEST && trips.isNotEmpty() && trips.none { it.id == tripId }) {
                    val fromDb = viewModel.getTripById(tripId)
                    if (fromDb == null) notFound = true
                }
            }

            if (trip != null) {
                TripDetailScreen(
                    trip = trip,
                    onBack = { navController.popSingle() },
                    onReplayTrip = { id ->
                        navController.navigateSingle(Screen.OverlayStudio.createRoute(id))
                    },
                    viewModel = viewModel,
                    host = host.tripDetailHost(),
                )
            }
            if (notFound) {
                LaunchedEffect(Unit) {
                    Log.w("EucNav", "TripDetail: trip $tripId not found, popping back")
                    navController.popBackStack()
                }
            }
        }
        composable(
            Screen.MetricDetail.route,
            arguments = listOf(navArgument("metric") { type = NavType.StringType })
        ) { backStackEntry ->
            val metricName = backStackEntry.arguments?.read { getStringOrNull("metric") }
            if (metricName.isNullOrBlank()) {
                LaunchedEffect(metricName) {
                    Log.w("EucNav", "MetricDetail: blank metric key, popping back")
                    navController.popBackStack()
                }
            } else {
                // "BATTERY", "SPEED,BATTERY,POWER" or "SPEED,BATTERY,POWER|2"; see MetricDetailRoute.
                val route = MetricDetailRoute.parse(metricName)
                MetricDetailScreen(
                    metricKeys = route.keys,
                    initialTabIndex = route.initialIndex,
                    onBack = { navController.popSingle() },
                    viewModel = host.metricDetailViewModel(),
                )
            }
        }
        composable(Screen.TripMeterDetail.route) {
            TripMeterDetailScreen(
                onBack = { navController.popSingle() },
                viewModel = host.tripMeterViewModel(),
            )
        }
        composable(
            Screen.ChargingMonitor.route,
            arguments = listOf(navArgument("details") {
                type = NavType.BoolType
                defaultValue = false
            })
        ) { backStackEntry ->
            val details = backStackEntry.arguments?.read { getBooleanOrNull("details") } == true
            ChargingMonitorScreen(
                initialDetailsOpen = details,
                onBack = { navController.popSingle() },
                onOpenHistory = { navController.navigateSingle(Screen.MetricDetail.createRoute("BATTERY")) },
                onOpenSettings = { navController.navigateSingle(Screen.Settings.createRoute(SETTINGS_TAB_CHARGING)) },
                viewModel = host.chargingViewModel(),
                host = host.chargingHost(),
            )
        }
    }
}

/** The Settings sections the graph opens directly, by their tab order. */
const val SETTINGS_TAB_CLOUD = 4
const val SETTINGS_TAB_INTEGRATION = 7
const val SETTINGS_TAB_NAVIGATION = 8
const val SETTINGS_TAB_CHARGING = 9
