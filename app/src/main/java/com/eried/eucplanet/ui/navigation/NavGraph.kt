package com.eried.eucplanet.ui.navigation

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModelStoreOwner
import androidx.navigation.NavHostController
import com.eried.eucplanet.ui.charging.ChargingHost
import com.eried.eucplanet.ui.charging.ChargingMonitorViewModel
import com.eried.eucplanet.ui.dashboard.DashboardHost
import com.eried.eucplanet.ui.dashboard.DashboardViewModel
import com.eried.eucplanet.ui.dashboard.MetricDetailViewModel
import com.eried.eucplanet.ui.dashboard.TripMeterDetailViewModel
import com.eried.eucplanet.ui.navigator.RouteBuilderHost
import com.eried.eucplanet.ui.navigator.RouteBuilderViewModel
import com.eried.eucplanet.ui.recording.RecordingHost
import com.eried.eucplanet.ui.recording.RecordingViewModel
import com.eried.eucplanet.ui.recording.TripDetailHost
import com.eried.eucplanet.ui.scan.ScanHost
import com.eried.eucplanet.ui.scan.ScanViewModel
import com.eried.eucplanet.ui.settings.FlicViewModel
import com.eried.eucplanet.ui.settings.SettingsHost
import com.eried.eucplanet.ui.settings.SettingsViewModel
import com.eried.eucplanet.ui.studio.OverlayStudioViewModel
import com.eried.eucplanet.ui.studio.StudioHost
import org.koin.compose.viewmodel.koinViewModel

/**
 * The app's navigation: the shared graph (AppNavGraph, the same on the
 * iPhone) with Android's view models from Koin, each in its back stack
 * entry, and Android's screen hosts.
 */
@Composable
fun NavGraph(navController: NavHostController) = AppNavGraph(navController, AndroidAppNavHost)

private object AndroidAppNavHost : AppNavHost {
    @Composable override fun dashboardViewModel(): DashboardViewModel = koinViewModel()
    @Composable override fun dashboardHost(): DashboardHost = com.eried.eucplanet.ui.dashboard.rememberAndroidDashboardHost()
    @Composable override fun scanViewModel(): ScanViewModel = koinViewModel()
    @Composable override fun scanHost(): ScanHost = com.eried.eucplanet.ui.scan.rememberAndroidScanHost()
    @Composable override fun settingsViewModel(): SettingsViewModel = koinViewModel()
    @Composable override fun settingsHost(): SettingsHost = com.eried.eucplanet.ui.settings.rememberAndroidSettingsHost()
    @Composable override fun flicViewModel(): FlicViewModel = koinViewModel()
    @Composable override fun studioViewModel(): OverlayStudioViewModel = koinViewModel()
    @Composable override fun studioHost(): StudioHost = com.eried.eucplanet.ui.studio.rememberAndroidStudioHost()
    @Composable override fun routeBuilderViewModel(): RouteBuilderViewModel = koinViewModel()
    @Composable override fun routeBuilderHost(): RouteBuilderHost = com.eried.eucplanet.ui.navigator.rememberAndroidRouteBuilderHost()
    @Composable override fun recordingViewModel(owner: ViewModelStoreOwner?): RecordingViewModel =
        if (owner != null) koinViewModel(viewModelStoreOwner = owner) else koinViewModel()
    @Composable override fun recordingHost(): RecordingHost = com.eried.eucplanet.ui.recording.rememberAndroidRecordingHost()
    @Composable override fun tripDetailHost(): TripDetailHost = com.eried.eucplanet.ui.recording.rememberAndroidTripDetailHost()
    @Composable override fun metricDetailViewModel(): MetricDetailViewModel = koinViewModel()
    @Composable override fun tripMeterViewModel(): TripMeterDetailViewModel = koinViewModel()
    @Composable override fun chargingViewModel(): ChargingMonitorViewModel = koinViewModel()
    @Composable override fun chargingHost(): ChargingHost = com.eried.eucplanet.ui.charging.rememberAndroidChargingHost()
}
