package com.eried.eucplanet.ui.navigation

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.eried.eucplanet.data.model.AccelSplitMode
import com.eried.eucplanet.data.model.ActionUi
import com.eried.eucplanet.data.model.dispatchAction
import com.eried.eucplanet.data.model.withUnitsToggled
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.diagnostics.ServiceModeOverlay
import com.eried.eucplanet.diagnostics.ServiceOverlaySnapshot
import com.eried.eucplanet.diagnostics.ServiceOverlayState
import com.eried.eucplanet.ui.dashboard.DashboardDialogBus
import com.eried.eucplanet.ui.lockdown.LegalLockdownHost
import com.eried.eucplanet.ui.lockdown.LegalLockdownScreen
import com.eried.eucplanet.ui.lockdown.LegalLockdownViewModel
import com.eried.eucplanet.ui.navigator.NavigationOverlay
import com.eried.eucplanet.ui.navigator.NavigationOverlayViewModel
import com.eried.eucplanet.ui.scan.ScanHost
import com.eried.eucplanet.ui.scan.ScanScreen
import com.eried.eucplanet.ui.scan.ScanViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** What the layer over every screen needs from the phone. */
interface AppOverlayHost {
    val settings: SettingsRepository

    /** Notices from code with no screen (AppNotifier). */
    val notices: Flow<String>

    /** The voice session's one line; empty clears it. */
    val voiceToast: Flow<String>

    @Composable fun navigationOverlayViewModel(): NavigationOverlayViewModel

    /** What Service mode's overlay shows, read now. */
    fun serviceSnapshot(): ServiceOverlaySnapshot

    /** Service mode's Reset metrics action. */
    suspend fun resetMetrics()

    /** Any other catalog action, as a physical button would run it. */
    fun dispatchActionByName(name: String)
}

/**
 * The layer over every screen but the locked one, the same on both phones:
 * the turn cue (not over the navigator's own map), Service mode's debug
 * overlay, [themeEditor] (each phone mounts its own), and the root snackbar
 * for notices and the voice session's line.
 */
@Composable
fun BoxScope.AppOverlays(
    navController: NavHostController,
    host: AppOverlayHost,
    themeEditor: @Composable () -> Unit = {},
) {
    val currentEntry by navController.currentBackStackEntryAsState()
    val onMapScreen = currentEntry?.destination?.route == Screen.RouteBuilder.route
    fun go(route: String) {
        runCatching { navController.navigate(route) { launchSingleTop = true } }
    }
    // The cue floats over every screen while guiding, except the navigator's
    // map, which already shows it. The watch keeps getting cues either way.
    NavigationOverlay(
        onOpenMap = { go(Screen.RouteBuilder.route) },
        suppressOnPhone = onMapScreen,
        viewModel = host.navigationOverlayViewModel(),
    )

    // Service mode's debug overlay, opened by volume-up on Android and a shake on the iPhone.
    val serviceOpen by ServiceOverlayState.open.collectAsState()
    val serviceSnapshot by ServiceOverlayState.snapshot.collectAsState()
    val scope = rememberCoroutineScope()
    val snapshot = serviceSnapshot
    if (serviceOpen && snapshot != null) {
        fun open(route: String) {
            go(route)
            ServiceOverlayState.dismiss()
        }
        // The dashboard's own dialogs: posted to it, then go there.
        fun dashboardDialog(name: String) {
            DashboardDialogBus.open(name)
            open(Screen.Dashboard.route)
        }
        val settings = host.settings
        ServiceModeOverlay(
            snapshot = snapshot,
            onFireAction = { key ->
                // The dashboard tiles' dispatch: screen actions through this
                // ActionUi, everything else as a physical button runs it.
                dispatchAction(
                    key,
                    ui = object : ActionUi {
                        override fun openNavigation() = open(Screen.RouteBuilder.route)
                        override fun openStudio() = open(Screen.OverlayStudio.createRoute(null))
                        override fun openAbout() = dashboardDialog("about")
                        override fun openService() = dashboardDialog("service")
                        override fun openTrips() = open(Screen.Recording.route)
                        override fun openWeather() = dashboardDialog("weather")
                        override fun openCharging() = open(Screen.ChargingMonitor.createRoute())
                        override fun toggleUnits() {
                            scope.launch { settings.update(settings.get().withUnitsToggled()) }
                        }
                        override fun toggleAlarmsMuted() {
                            scope.launch {
                                val c = settings.get()
                                settings.update(c.copy(alarmsMuted = !c.alarmsMuted))
                            }
                        }
                        override fun cycleSpeedSplits() {
                            scope.launch {
                                val c = settings.get()
                                val next = AccelSplitMode.of(c.accelSplit).next()
                                settings.update(c.copy(accelSplit = next.applyTo(c.accelSplit)))
                            }
                        }
                        override fun resetMetrics() {
                            scope.launch { host.resetMetrics() }
                        }
                    },
                    fallback = { host.dispatchActionByName(it) },
                )
                // Read again so the status readout shows a toggle that just flipped.
                ServiceOverlayState.refresh(host.serviceSnapshot())
            },
            onRefresh = { ServiceOverlayState.refresh(host.serviceSnapshot()) },
            onDismiss = { ServiceOverlayState.dismiss() },
        )
    }

    themeEditor()

    // Notices from code with no screen, as Material snackbars over every
    // screen. The voice line replaces the last one and stays up while the
    // session is in that state. Per-screen snackbars are their own.
    val rootSnackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        host.notices.collect { msg -> rootSnackbar.showSnackbar(msg) }
    }
    LaunchedEffect(Unit) {
        host.voiceToast.collectLatest { line ->
            if (line.isEmpty()) return@collectLatest
            rootSnackbar.currentSnackbarData?.dismiss()
            rootSnackbar.showSnackbar(line, duration = SnackbarDuration.Indefinite)
        }
    }
    SnackbarHost(
        hostState = rootSnackbar,
        modifier = Modifier.align(Alignment.BottomCenter).imePadding(),
    )
}

/** What Legal Mode Lockdown's two screens need from the phone. */
interface LockdownNavHost {
    @Composable fun lockdownViewModel(): LegalLockdownViewModel
    val lockdownHost: LegalLockdownHost
    @Composable fun scanViewModel(): ScanViewModel
    @Composable fun scanHost(): ScanHost
}

/**
 * Legal Mode Lockdown replaces the whole graph rather than changing its
 * start: only the locked screen and the scan screen exist while it is
 * engaged, so every other screen is out of reach, not merely not the start.
 * The overlays are not drawn over it.
 */
@Composable
fun LockdownGraph(host: LockdownNavHost) {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = LOCKDOWN_ROUTE) {
        composable(LOCKDOWN_ROUTE) {
            LegalLockdownScreen(
                onNavigateToScan = {
                    runCatching { nav.navigate(Screen.Scan.route) { launchSingleTop = true } }
                },
                viewModel = host.lockdownViewModel(),
                host = host.lockdownHost,
            )
        }
        composable(Screen.Scan.route) {
            ScanScreen(
                onDeviceSelected = { runCatching { nav.popBackStack() } },
                onBack = { runCatching { nav.popBackStack() } },
                viewModel = host.scanViewModel(),
                host = host.scanHost(),
            )
        }
    }
}

private const val LOCKDOWN_ROUTE = "legal_lockdown"
