package com.eried.eucplanet.ui.dashboard

import androidx.compose.material.icons.filled.Check
import com.eried.eucplanet.resources.scan_title
import com.eried.eucplanet.resources.auto_connect_on_start
import com.eried.eucplanet.resources.disconnect
import com.eried.eucplanet.resources.bt_devices_title
import com.eried.eucplanet.platform.PlatformFeature
import com.eried.eucplanet.platform.available
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.platform.format
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.platform.stringResource
import com.eried.eucplanet.resources.*
import org.jetbrains.compose.resources.getString
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.paddingFromBaseline
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.GpsNotFixed
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Map
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.model.MetricCatalog
import com.eried.eucplanet.data.model.SparklineStyle
import com.eried.eucplanet.data.model.arrowAngleDeg
import com.eried.eucplanet.ui.theme.appColors
import com.eried.eucplanet.ui.theme.remap
import kotlin.math.absoluteValue
import kotlin.math.cos
import kotlin.math.sin
import com.eried.eucplanet.ui.theme.themedFieldColors
import com.eried.eucplanet.ui.common.appMenuItemColors

/** How long the wheel must have been at standstill before charging-rising-edge
 *  is allowed to trigger the Battery monitor auto-open. Short enough that a
 *  rider who just stopped and plugged in still gets the auto-open within a
 *  few seconds, long enough that regen-while-rocking and balance corrections
 *  can't slip through. */
private const val AUTO_OPEN_STILL_MS = 3000L


/**
 * Formats a RAW buffered stat value (WheelData canonical units) into the
 * compact string a dashboard corner chip or composite cell shows, applying
 * the rider's unit conversion so a MAX / AVG chip reads in the same units as
 * the live tile. Mirrors displayValueFor's per-key formatting and the
 * MetricDetailScreen conversions. Any key without a dedicated unit falls back
 * to one decimal. Shared by the standalone-tile corner stats and the
 * composite cell renderer so both agree.
 */
private fun formatMetricStatValue(
    key: String,
    raw: Float,
    speedUnit: String,
    speedUnitLabel: String,
    tempUnit: String,
    tempUnitLabel: String,
    distanceUnit: String,
    pressureUnit: String,
    altitudeUnit: String = "",
): String = com.eried.eucplanet.data.model.MetricValueFormat.format(
    key, raw, speedUnit, speedUnitLabel, tempUnit, tempUnitLabel, distanceUnit, pressureUnit, altitudeUnit,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DashboardScreen(
    onNavigateToScan: () -> Unit,
    /** Holding the Bluetooth icon: the Bluetooth devices list. */
    onNavigateToBluetoothDevices: () -> Unit,
    onNavigateToSettings: (Int?) -> Unit,
    onNavigateToRecording: () -> Unit,
    onNavigateToStudio: () -> Unit = {},
    onNavigateToNavigator: () -> Unit = {},
    onNavigateToFlic: () -> Unit = {},
    onNavigateToTripDetail: (Long) -> Unit = {},
    onNavigateToMetric: (String) -> Unit = {},
    onNavigateToCharging: () -> Unit = {},
    /** Long-press on the battery icon: charging monitor, details already up. */
    onNavigateToChargingDetails: () -> Unit = {},
    onNavigateToTripMeter: () -> Unit = {},
    viewModel: DashboardViewModel,
    host: DashboardHost,
) {
    DisposableEffect(Unit) {
        Log.i("EucDash", "DashboardScreen ENTER")
        onDispose { Log.i("EucDash", "DashboardScreen DISPOSE") }
    }
    // The wheel-rate flows stop while the app is in the background: collected
    // plainly, every frame recomposed a dashboard nobody could see.
    // The wheel's data reaches the screen on the dashboard's 30-a-second
    // clock, the same one the dial glides on, so the two repaint together.
    val stepClock = rememberStepClock()
    val wheelData by rememberPaced(viewModel.wheelData, stepClock)
    val connectionState by viewModel.connectionState.collectAsState()
    // Quake-style console cheat (set via Settings search-bar). Multiplies ONLY the
    // displayed speed on the gauge, the underlying wheelData.speed stays accurate
    // for recording, alarms, voice announcements, motor sound, etc.
    val cheatSpeedMult by viewModel.cheatState.speedDisplayMultiplier.collectAsState()
    val safetyActive by viewModel.safetySpeedActive.collectAsState()
    val locked by viewModel.locked.collectAsState()
    val lockBusy by viewModel.lockBusy.collectAsState()
    val autoLockEnabled by viewModel.autoLockEnabled.collectAsState()
    val lightBusy by viewModel.lightBusy.collectAsState()
    val recording by viewModel.recording.collectAsState()
    val gpsExtra by viewModel.gpsExtraSpeed.collectAsStateWithLifecycle()
    val externalGpsSpeed = gpsExtra?.first
    val externalGpsBattery by viewModel.externalGpsBatteryPercent.collectAsState()
    val externalGpsAccent = when (gpsExtra?.second) {
        "EXTERNAL" -> MaterialTheme.appColors.metricPosition
        "PHONE" -> MaterialTheme.appColors.metricVoltage
        else -> MaterialTheme.appColors.metricPosition
    }
    val externalGpsPaired by viewModel.externalGpsPaired.collectAsState()
    val tripCount by viewModel.tripCount.collectAsState()
    val tiltbackSpeed by viewModel.tiltbackSpeed.collectAsState()
    val safetyTiltbackSpeed by viewModel.safetyTiltbackSpeed.collectAsState()
    val history by viewModel.history.collectAsStateWithLifecycle()
    // Full (Stats-length window) buffer for corner / composite STAT MATH, so a
    // tile's Min/Max/Avg matches the metric-detail screen. `history` above is
    // capped to SPARKLINE_SIZE (5 min) for drawing the wave; using it for stats
    // made the tile disagree with the detail when Stats length was > 5 min.
    val statHistory by viewModel.fullHistory.collectAsStateWithLifecycle()
    val modelName by viewModel.modelName.collectAsState()
    val connectedDeviceName by viewModel.connectedDeviceName.collectAsState()
    val connectedBrand by viewModel.connectedBrand.collectAsState()
    val wheelNameDisplay by viewModel.wheelNameDisplay.collectAsState()
    val firmwareVersion by viewModel.firmwareVersion.collectAsState()
    // Model name with the brand word dropped from the front ("InMotion V14
    // 50GB" -> "V14 50GB"). Brand tokens baked into the model id (e.g. KS-S22)
    // aren't a leading "<brand> " word, so they're left intact.
    val modelNameShort = modelName?.let { m ->
        val stripped = connectedBrand?.let { b -> m.removePrefix("$b ") } ?: m
        // If the name was only the brand word, stripping leaves nothing , 
        // fall back to the original so the bar never goes blank.
        stripped.ifBlank { m }
    }
    val speedUnit by viewModel.speedUnit.collectAsState()
    val distanceUnit by viewModel.distanceUnit.collectAsState()
    val tempUnit by viewModel.tempUnit.collectAsState()
    val pressureUnit by viewModel.pressureUnit.collectAsState()
    val altitudeUnit by viewModel.altitudeUnit.collectAsState()
    val splitMode by viewModel.accelSplitMode.collectAsState()
    val metricsResetAvailable by viewModel.metricsResetAvailable.collectAsState()
    val accentKey by viewModel.accentKey.collectAsState()
    val showGaugeColorBand by viewModel.showGaugeColorBand.collectAsState()
    val gaugeOrangePct by viewModel.gaugeOrangePct.collectAsState()
    val gaugeRedPct by viewModel.gaugeRedPct.collectAsState()
    val currentMode by viewModel.currentDisplayMode.collectAsState()

    // Auto-open the Battery monitor when charging starts (rising edge), if
    // enabled. Standstill debounce: only allow the auto-open when the wheel
    // has been stationary for at least AUTO_OPEN_STILL_MS. Charging while
    // moving (or just-stopped) is almost certainly a false positive, regen
    // while rocking the wheel, balance corrections on a parked wheel, a
    // momentary current dip the inference layer latched on, etc. Without
    // this the rider could be coasting down the street and have the Battery
    // monitor steal the dashboard, which is both wrong and unsafe.
    val chargeStatusForAutoOpen by viewModel.chargeStatus.collectAsState()
    // Drives the listening tile's active state.
    val voiceCommandState by viewModel.voiceCommandState.collectAsState()

    val chargingAutoOpen by viewModel.chargingAutoOpen.collectAsState()
    var lastChargeStatus by remember { mutableStateOf(chargeStatusForAutoOpen) }
    // Entering the screen counts as motion, as it did when this timer was
    // local: a charge that starts in the first seconds here must not steal
    // the screen. The moving stamp itself lives in the ViewModel, fed by one
    // collector, instead of an effect restarted on every speed change.
    val enteredAt = remember { System.currentTimeMillis() }
    LaunchedEffect(chargeStatusForAutoOpen, chargingAutoOpen) {
        val started = chargeStatusForAutoOpen == com.eried.eucplanet.data.model.ChargeStatus.Charging &&
            lastChargeStatus != com.eried.eucplanet.data.model.ChargeStatus.Charging
        lastChargeStatus = chargeStatusForAutoOpen
        val stillForLongEnough =
            System.currentTimeMillis() - maxOf(enteredAt, viewModel.lastMovingAtMs) >= AUTO_OPEN_STILL_MS
        if (started && chargingAutoOpen && stillForLongEnough) onNavigateToCharging()
    }
    // Customizable dashboard layout, falls back to the catalog defaults
    // (BATTERY, TEMPERATURE, VOLTAGE, CURRENT, LOAD, TRIP) when the
    // saved order is blank or has fewer than 6 entries.
    val dashboardMetricOrderRaw by viewModel.dashboardMetricOrder.collectAsState()
    val dashboardMetricStatsJson by viewModel.dashboardMetricStats.collectAsState()
    val dashboardMetricsColumnsSetting by viewModel.dashboardMetricsColumns.collectAsState()
    val dashboardCompositesJson by viewModel.dashboardCompositeMetrics.collectAsState()
    val dashboardCustomTilesJson by viewModel.dashboardCustomTiles.collectAsState()
    val dashboardActionOrderRaw by viewModel.dashboardActionOrder.collectAsState()
    val dashboardActionGroupsJson by viewModel.dashboardActionGroups.collectAsState()
    // Screen geometry: compact-mode activation, cover lens cutout side and
    // the optional gauge ring in compact.
    val compactModeWhen by viewModel.compactModeWhen.collectAsState()
    val coverCameraCutout by viewModel.coverCameraCutout.collectAsState()
    val compactSpeedoStyle by viewModel.compactSpeedoStyle.collectAsState()
    val landscapeSpeedoStyle by viewModel.landscapeSpeedoStyle.collectAsState()
    val landscapeMirrored by viewModel.landscapeMirrored.collectAsState()
    val advancedVars by viewModel.advanced.collectAsState()
    val headlightButton = rememberHeadlightButtonState(
        wheelData, connectionState == ConnectionState.CONNECTED, advancedVars.headlightReadbackMaxAgeMs,
    )
    val dashboardCustomBleJson by viewModel.dashboardCustomBle.collectAsState()
    // Phone-battery and GPS feeds for the catalog metrics that aren't
    // sourced from WheelData. Both update lazily; the value pipeline
    // just reads the latest StateFlow snapshot on each recomposition.
    val phoneBatteryPct by viewModel.phoneBatteryPercent.collectAsState()
    val gpsLocation by viewModel.currentLocation.collectAsState()
    val hasFlic by viewModel.hasFlicConfigured.collectAsState()
    val flicShowOnDashboard by viewModel.flicShowOnDashboard.collectAsState()
    val wheelMaxSpeedCap by viewModel.wheelMaxSpeedCap.collectAsState()
    // Navigation state, drives the dashboard's navigator button (the singleton
    // engine behind this VM is shared with the floating navigation overlay).
    val navOverlayVm = host.rememberNavigation()
    val navState by navOverlayVm.navState.collectAsState()
    val currentRoute by navOverlayVm.currentRoute.collectAsState()
    val flicFlashAt by viewModel.flicFlashAt.collectAsState()
    val latestTripId by viewModel.latestTripId.collectAsState()
    val currentTripId by viewModel.currentTripId.collectAsState()
    val tripMeterState by viewModel.tripMeterState.collectAsState()
    val gpsFix by viewModel.gpsFix.collectAsState()
    val locationGranted by viewModel.locationPermissionGranted.collectAsState()
    var showQuitDialog by remember { mutableStateOf(false) }
    var showDisconnectDialog by remember { mutableStateOf(false) }
    var showNoTripsDialog by remember { mutableStateOf(false) }
    var showSourcesSheet by remember { mutableStateOf(false) }
    var showSettingsMenu by remember { mutableStateOf(false) }
    // Lifted from the bottom-info-row block so OPEN_ABOUT (when bound
    // to an action grid slot) can open the same dialog the version-text
    // tap opens.
    var showAboutDialog by remember { mutableStateOf(false) }
    var showWarningsDialog by remember { mutableStateOf(false) }
    var showDiagnosticsDialog by remember { mutableStateOf(false) }
    var showWeatherMenu by remember { mutableStateOf(false) }
    var showWeatherFlyout by remember { mutableStateOf(false) }
    // The service-mode overlay floats outside the dashboard, so it can't flip
    // the local dialog state above directly. Instead it posts a request to
    // DashboardDialogBus and navigates here; we honor it and clear the bus.
    val dialogRequest by DashboardDialogBus.pending.collectAsState()
    androidx.compose.runtime.LaunchedEffect(dialogRequest) {
        when (dialogRequest) {
            "about" -> { showAboutDialog = true; DashboardDialogBus.consume() }
            "service" -> { showDiagnosticsDialog = true; DashboardDialogBus.consume() }
            // The Needs attention list, for scripted runs (EUC_DIALOG=warnings).
            "warnings" -> { showWarningsDialog = true; DashboardDialogBus.consume() }
            // The Data sources sheet, for scripted runs (the iPhone's EUC_SOURCES).
            "sources" -> { showSourcesSheet = true; DashboardDialogBus.consume() }
            // The panel is dashboard state rather than a dialog, but it
            // arrives the same way: fired from a surface that had to navigate
            // here first.
            "weather" -> {
                showWeatherFlyout = true
                viewModel.refreshWeather()
                DashboardDialogBus.consume()
            }
        }
    }
    // Holds the CustomTile whose SHOW_QR action was just tapped on the
    // live dashboard. Null when the QR popup is dismissed.
    var showQrForTile by remember { mutableStateOf<com.eried.eucplanet.ui.settings.CustomTile?>(null) }
    // Text-display dialog for NONE-action custom tiles that the rider gave
    // a label/note. Mirrors showQrForTile's lifecycle so the rider can tap
    // a text tile to read the full note in a scrollable box rather than
    // squinting at the truncated tile face.
    var showTextForTile by remember { mutableStateOf<com.eried.eucplanet.ui.settings.CustomTile?>(null) }
    var showDiagnosticsConfirm by remember { mutableStateOf(false) }
    var showMapMenu by remember { mutableStateOf(false) }
    // Tapping a home screen weather widget lands here: open the panel and
    // refresh it, the same as tapping the dashboard's own weather icon.
    val weatherLaunchPending by WeatherPanelLaunch.pending.collectAsState()
    LaunchedEffect(weatherLaunchPending) {
        if (WeatherPanelLaunch.consume()) {
            showWeatherFlyout = true
            viewModel.refreshWeather()
        }
    }
    var weatherWindowOverride by remember { mutableStateOf<Int?>(null) }
    val weatherSettings by viewModel.weatherSettings.collectAsState()
    val weatherHours by viewModel.weatherHours.collectAsState()
    val weatherRefreshing by viewModel.weatherRefreshing.collectAsState()
    val weatherError by viewModel.weatherError.collectAsState()
    val weatherFetchedAt by viewModel.weatherFetchedAt.collectAsState()
    val weatherUnits by viewModel.weatherUnits.collectAsState()
    val weatherUseDest by viewModel.weatherUseDest.collectAsState()
    val weatherDestHours by viewModel.weatherDestHours.collectAsState()
    val weatherDest by viewModel.weatherDest.collectAsState()
    val weatherPlace by viewModel.weatherPlace.collectAsState()
    var showStudioMenu by remember { mutableStateOf(false) }
    var showGpsMenu by remember { mutableStateOf(false) }
    var showRestoreConfirmDialog by remember { mutableStateOf(false) }
    val hasSyncFolder by viewModel.hasSyncFolder.collectAsState()
    // Material3 snackbar host, styled like Overlay Studio / Navigator /
    // Settings (no system icon, swipe-to-dismiss).
    val snackbar = remember { androidx.compose.material3.SnackbarHostState() }
    // The live transcript and the answer are not shown here: the root host in
    // MainActivity shows a voice session as one line that replaces itself
    // (VoiceCommandController.toast), on every screen.
    val snackbarScope = rememberCoroutineScope()
    // What this phone does not have yet (PlatformFeature) stays on screen,
    // muted, and a tap says so. Android has them all.
    val notYet: () -> Unit = {
        snackbarScope.launch { snackbar.showSnackbar(getString(Res.string.platform_feature_not_yet)) }
    }
    val navAvailable = PlatformFeature.NAVIGATION.available
    val sourcesAvailable = PlatformFeature.GPS_SENSORS.available
    val studioAvailable = PlatformFeature.CAMERA_STUDIO.available
    LaunchedEffect(Unit) {
        viewModel.cloudToasts.collect { resId ->
            // Backup/restore failures get a Retry action that re-runs the op.
            val retry: (() -> Unit)? = when (resId) {
                Res.string.cloud_backup_failed -> ({ viewModel.backupSettingsNow() })
                Res.string.cloud_restore_failed -> ({ viewModel.restoreSettingsNow() })
                else -> null
            }
            snackbarScope.launch {
                if (retry == null) {
                    snackbar.showSnackbar(getString(resId))
                } else {
                    val res = snackbar.showSnackbar(
                        getString(resId),
                        actionLabel = getString(Res.string.action_retry),
                        duration = SnackbarDuration.Short
                    )
                    if (res == SnackbarResult.ActionPerformed) retry()
                }
            }
        }
    }

    val backAction by viewModel.backButtonAction.collectAsState()

    // Reliable "Stop all" exit. Three things compound to make
    // `viewModel.stopEverything(); activity?.finish()` flaky in practice:
    //  (a) `activity?.finish()` no-ops when LocalContext.current isn't an
    //      Activity at click time (it can be a ContextWrapper across some
    //      recompositions, particularly under config changes). The rider
    //      then sees "back triggered the dialog but Stop all did nothing".
    //  (b) `finish()` alone leaves the task entry in recents, so the user
    //      sees the app card still there and assumes the exit didn't take.
    //  (c) `showQuitDialog` is never set false on the confirm path, so if
    //      finish() loses the race, the dialog state lives on and reopens.
    // Centralising the exit flow here means both the direct STOP_ALL back
    // action and the AlertDialog confirm button go through the same proven
    // shutdown sequence.
    val performStopAllAndExit: () -> Unit = {
        showQuitDialog = false
        // The service now SIGKILLs the process from inside its own
        // onDestroy when ACTION_STOP_ALL_AND_KILL is delivered. That
        // happens at the natural end of cleanup, no arbitrary timer
        // here -- the activity just signals + finishes its task.
        viewModel.stopEverything()
        host.exitApp()
    }

    if (showNoTripsDialog) {
        AlertDialog(
            onDismissRequest = { showNoTripsDialog = false },
            shape = RoundedCornerShape(12.dp),
            title = { Text(stringResource(Res.string.no_trips_title)) },
            text = { Text(stringResource(Res.string.no_trips_body)) },
            confirmButton = {
                TextButton(onClick = { showNoTripsDialog = false }, shape = RoundedCornerShape(12.dp)) {
                    Text(stringResource(Res.string.action_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showNoTripsDialog = false
                    onNavigateToRecording()
                }, shape = RoundedCornerShape(12.dp)) {
                    Text(stringResource(Res.string.no_trips_action_recorder))
                }
            }
        )
    }

    if (showWarningsDialog) {
        val warnings by viewModel.warnings.collectAsState()
        // Auto-dismiss when the rider has fixed every issue (e.g. they
        // granted the missing permission via Settings and came back).
        if (warnings.isEmpty()) {
            LaunchedEffect(Unit) { showWarningsDialog = false }
        }
        AlertDialog(
            onDismissRequest = { showWarningsDialog = false },
            shape = RoundedCornerShape(12.dp),
            // Themed rather than Material3's default, which paints a pale
            // lavender panel over a dark dashboard.
            containerColor = MaterialTheme.appColors.dialog,
            titleContentColor = MaterialTheme.appColors.textPrimary,
            textContentColor = MaterialTheme.appColors.textPrimary,
            // usePlatformDefaultWidth = false breaks Material3's default
            // ~280–560 dp cap so the dialog can stretch closer to the screen
            // edges, gives each warning card a useful body-text width and
            // keeps the inline Fix button from getting squeezed.
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false
            ),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .padding(vertical = 24.dp),
            title = { Text(stringResource(Res.string.warnings_dialog_title)) },
            text = {
                androidx.compose.foundation.layout.Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    warnings.forEach { w ->
                        androidx.compose.material3.Card(
                            colors = androidx.compose.material3.CardDefaults.cardColors(
                                containerColor = MaterialTheme.appColors.surfaceVariant
                            )
                        ) {
                            // Row layout, title/body in a weighted column on
                            // the left, Fix button hugging the right edge so
                            // the rider sees the call-to-action without
                            // scanning down past the body text.
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                androidx.compose.foundation.layout.Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        stringResource(w.titleRes),
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    val bodyArgs = w.bodyArgs.map { arg ->
                                        if (arg is com.eried.eucplanet.data.repository.WarningTextRes) {
                                            stringResource(arg.res)
                                        } else arg
                                    }
                                    Text(
                                        stringResource(w.bodyRes, *bodyArgs.toTypedArray()),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.appColors.textSecondary
                                    )
                                }
                                // Primary filled Button, solid accent colour
                                // so the call-to-action is unmissable on
                                // every warning card. Close stays a neutral
                                // TextButton, matching Material guidance
                                // (one emphasised action per dialog, the
                                // dismissive button is muted).
                                com.eried.eucplanet.ui.common.FixButton(
                                    onClick = {
                                        // A warning fixed inside the app closes
                                        // the dialog on the way out, or the
                                        // rider returns from Settings to find it
                                        // still sitting open behind them.
                                        val tab = w.settingsTab
                                        if (tab != null) {
                                            showWarningsDialog = false
                                            // Its own action too: a warning
                                            // that only needs reading takes
                                            // itself away here.
                                            w.fix()
                                            onNavigateToSettings(tab)
                                        } else {
                                            w.fix()
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showWarningsDialog = false }, shape = RoundedCornerShape(12.dp)) {
                    Text(stringResource(Res.string.action_close))
                }
            }
        )
    }

    if (showRestoreConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showRestoreConfirmDialog = false },
            shape = RoundedCornerShape(12.dp),
            title = { Text(stringResource(Res.string.cloud_restore_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(Res.string.cloud_restore_confirm_body_p1))
                    Text(stringResource(Res.string.cloud_restore_confirm_body_p2))
                }
            },
            confirmButton = {
                Button(onClick = {
                    showRestoreConfirmDialog = false
                    viewModel.restoreSettingsNow()
                }, shape = RoundedCornerShape(12.dp)) { Text(stringResource(Res.string.action_restore)) }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreConfirmDialog = false }, shape = RoundedCornerShape(12.dp)) {
                    Text(stringResource(Res.string.action_cancel))
                }
            }
        )
    }

    if (showDisconnectDialog) {
        val wheelLabel = modelNameShort ?: connectedDeviceName
            ?: stringResource(Res.string.wheel_generic)
        AlertDialog(
            onDismissRequest = { showDisconnectDialog = false },
            shape = RoundedCornerShape(12.dp),
            title = { Text(stringResource(Res.string.disconnect)) },
            text = { Text(stringResource(Res.string.disconnect_from, wheelLabel)) },
            confirmButton = {
                TextButton(onClick = {
                    showDisconnectDialog = false
                    viewModel.disconnect()
                }, shape = RoundedCornerShape(12.dp)) {
                    Text(stringResource(Res.string.disconnect), color = MaterialTheme.appColors.statusDanger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDisconnectDialog = false }, shape = RoundedCornerShape(12.dp)) {
                    Text(stringResource(Res.string.action_cancel))
                }
            }
        )
    }

    if (showQuitDialog) {
        AlertDialog(
            onDismissRequest = { showQuitDialog = false },
            shape = RoundedCornerShape(12.dp),
            title = { Text(stringResource(Res.string.exit_title)) },
            text = { Text(stringResource(Res.string.exit_body)) },
            confirmButton = {
                TextButton(onClick = performStopAllAndExit, shape = RoundedCornerShape(12.dp)) {
                    Text(stringResource(Res.string.exit_stop_all), color = MaterialTheme.appColors.statusDanger)
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showQuitDialog = false }, shape = RoundedCornerShape(12.dp)) {
                        Text(stringResource(Res.string.action_cancel))
                    }
                    TextButton(onClick = {
                        // "Background" should send the task to the back so
                        // the service + notification stay alive. The previous
                        // activity?.finish() killed the activity AND removed
                        // the task, which is silently a Stop-all-lite. The
                        // BackHandler's BACKGROUND branch already does the
                        // right moveTaskToBack(true); this button just
                        // matches it.
                        showQuitDialog = false
                        host.moveToBackground()
                    }, shape = RoundedCornerShape(12.dp)) {
                        Text(stringResource(Res.string.exit_background))
                    }
                }
            }
        )
    }

    // First-launch welcome tour. Targets register their bounds via
    // Modifier.coachmarkTarget below; the overlay (after the Scaffold, inside
    // this Box so it can dim the top bar too) spotlights each in turn. Shown
    // only while the persisted flag is still false; Skip / Done set it.
    val coachmark = rememberCoachmarkState()
    val welcomeTutorialSeen by viewModel.welcomeTutorialSeen.collectAsState()
    var tourDismissed by remember { mutableStateOf(false) }
    // Latch the show decision at first composition. Restoring a settings backup
    // from the wizard's own dev tools can flip welcomeTutorialSeen to true
    // mid-flow, which must not yank the wizard away; only the wizard's own
    // Finish / Skip (tourDismissed) closes it.
    val tourOpenAtStart = remember { !welcomeTutorialSeen }
    val showWelcomeTour = tourOpenAtStart && !tourDismissed

    // Back closes what is open over the dashboard before the dashboard's own
    // Back action runs. Without that, Back on the weather panel asked to quit,
    // or with "Stop all" ended the ride, just to close a panel. Here, below
    // the tour's state, so one handler can see all of it.
    host.BackHandler {
        when {
            showWeatherFlyout -> showWeatherFlyout = false
            showWelcomeTour && coachmark.stepIndex > 0 -> coachmark.stepIndex--
            else -> when (backAction) {
                "BACKGROUND" -> host.moveToBackground()
                "STOP_ALL" -> performStopAllAndExit()
                else -> showQuitDialog = true   // "ASK" (default) or anything we don't recognise
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    androidx.compose.runtime.CompositionLocalProvider(
        com.eried.eucplanet.ui.common.LocalSnackbar provides snackbar,
        com.eried.eucplanet.ui.common.LocalSnackbarScope provides snackbarScope
    ) {
    Scaffold(
        snackbarHost = {
            SnackbarHost(snackbar, modifier = Modifier.imePadding()) {
                androidx.compose.material3.Snackbar(
                    it,
                    containerColor = MaterialTheme.appColors.snackbarBackground,
                    contentColor = MaterialTheme.appColors.snackbarText,
                    actionContentColor = MaterialTheme.appColors.snackbarAction
                )
            }
        },
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        modifier = Modifier.padding(start = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ConnectionDot(connectionState)
                        Spacer(Modifier.width(8.dp))
                        val connectedLabel = stringResource(Res.string.connection_connected)
                        val connectingLabel = stringResource(Res.string.connection_connecting)
                        val initLabel = stringResource(Res.string.connection_initializing)
                        val scanningLabel = stringResource(Res.string.connection_scanning)
                        val disconnectedLabel = stringResource(Res.string.connection_disconnected)
                        Text(
                            text = when (connectionState) {
                                ConnectionState.CONNECTED -> when (wheelNameDisplay) {
                                    "NONE" -> connectedLabel
                                    "BRAND" -> connectedBrand ?: connectedDeviceName ?: connectedLabel
                                    else -> modelNameShort ?: connectedDeviceName ?: connectedLabel
                                }
                                ConnectionState.CONNECTING -> connectingLabel
                                ConnectionState.INITIALIZING -> initLabel
                                ConnectionState.SCANNING -> scanningLabel
                                ConnectionState.DISCONNECTED -> disconnectedLabel
                            },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                },
                actions = {
                    val warnings by viewModel.warnings.collectAsState()
                    if (warnings.isNotEmpty()) {
                        IconButton(onClick = { showWarningsDialog = true }) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.WarningAmber,
                                    contentDescription = stringResource(Res.string.warnings_indicator_desc),
                                    tint = MaterialTheme.appColors.statusWarn
                                )
                                if (warnings.size > 1) {
                                    Text(
                                        text = warnings.size.toString(),
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(top = 2.dp, end = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                    if (flicShowOnDashboard) {
                        FlicIndicator(
                            hasFlic = hasFlic,
                            flashAt = flicFlashAt,
                            onClick = onNavigateToFlic
                        )
                    }
                    // Battery spark, tap opens the Battery monitor; visibility is a
                    // setting. Tint signals charging (accent) vs not (muted).
                    val chargeStatus by viewModel.chargeStatus.collectAsState()
                    val showChargingIcon by viewModel.chargingDashboardIcon.collectAsState()
                    if (showChargingIcon) {
                        // Not an IconButton: it has no long-press. A tap opens
                        // the charging monitor as before; holding opens it with
                        // the details flyout already up, skipping the extra tap
                        // for the rider who came for the graphs.
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .combinedClickable(
                                    onClick = onNavigateToCharging,
                                    onLongClick = onNavigateToChargingDetails,
                                )
                        ) {
                            val chargingNow = chargeStatus == com.eried.eucplanet.data.model.ChargeStatus.Charging ||
                                chargeStatus == com.eried.eucplanet.data.model.ChargeStatus.Full
                            Icon(
                                // Vertical battery: with the charging bolt while charging,
                                // plain full battery otherwise. Neutral tint (no green).
                                imageVector = if (chargingNow) Icons.Filled.BatteryChargingFull else Icons.Filled.BatteryFull,
                                contentDescription = stringResource(Res.string.charging_monitor),
                                tint = MaterialTheme.appColors.textSecondary,
                            )
                        }
                    }
                    // Tap: Scan, or disconnect when connected. Hold: a menu with
                    // Connect to wheel, the last wheel or Disconnect, and the manager.
                    var btMenu by remember { mutableStateOf(false) }
                    val lastWheel by viewModel.lastWheelName.collectAsState()
                    Box {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .coachmarkTarget(coachmark, TutorialTarget.BLUETOOTH)
                            .size(48.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .combinedClickable(
                                role = androidx.compose.ui.semantics.Role.Button,
                                onClick = {
                                    if (connectionState == ConnectionState.CONNECTED) {
                                        showDisconnectDialog = true
                                    } else {
                                        onNavigateToScan()
                                    }
                                },
                                onLongClick = { btMenu = true },
                            )
                    ) {
                        Icon(
                            if (connectionState == ConnectionState.DISCONNECTED)
                                Icons.AutoMirrored.Filled.BluetoothSearching
                            else Icons.Default.Bluetooth,
                            contentDescription = stringResource(Res.string.connection),
                        )
                    }
                    androidx.compose.material3.DropdownMenu(
                        expanded = btMenu,
                        onDismissRequest = { btMenu = false },
                        containerColor = MaterialTheme.appColors.menuBackground,
                    ) {
                        val itemColor = MaterialTheme.appColors.textPrimary
                        val autoConnect by viewModel.autoConnect.collectAsState()
                        // The first items repeat the tap: Disconnect while connected,
                        // otherwise Connect to wheel and the last wheel.
                        if (connectionState == ConnectionState.CONNECTED) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(Res.string.disconnect), color = itemColor) },
                                onClick = { btMenu = false; showDisconnectDialog = true },
                            )
                        } else {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(Res.string.scan_title), color = itemColor) },
                                onClick = { btMenu = false; onNavigateToScan() },
                            )
                            if (connectionState == ConnectionState.DISCONNECTED) {
                                lastWheel?.let { name ->
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = { Text(name, color = itemColor) },
                                        onClick = { btMenu = false; viewModel.connectToLastDevice() },
                                    )
                                }
                            }
                        }
                        // A check like the other menus' toggles, next to the connect it affects.
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(Res.string.auto_connect_on_start), color = itemColor) },
                            onClick = { btMenu = false; viewModel.setAutoConnect(!autoConnect) },
                            trailingIcon = {
                                if (autoConnect) Icon(Icons.Filled.Check, contentDescription = null, tint = itemColor)
                            },
                        )
                        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.appColors.divider)
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(Res.string.bt_devices_title), color = itemColor) },
                            onClick = { btMenu = false; onNavigateToBluetoothDevices() },
                        )
                    }
                    }
                    Box {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .combinedClickable(
                                    onClick = { onNavigateToSettings(null) },
                                    onLongClick = { showSettingsMenu = true }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Settings,
                                contentDescription = stringResource(Res.string.settings)
                            )
                        }
                        DropdownMenu(
                            expanded = showSettingsMenu,
                            onDismissRequest = { showSettingsMenu = false },
                            shape = RoundedCornerShape(12.dp),
                            containerColor = MaterialTheme.appColors.menuBackground
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.section_cloud_settings)) },
                                onClick = {
                                    showSettingsMenu = false
                                    onNavigateToSettings(4)
                                }
                            )
                            if (hasSyncFolder) {
                                androidx.compose.material3.HorizontalDivider(
                                    color = MaterialTheme.appColors.divider.copy(alpha = 0.2f)
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.cloud_backup_now)) },
                                    onClick = {
                                        showSettingsMenu = false
                                        viewModel.backupSettingsNow()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.cloud_restore)) },
                                    onClick = {
                                        showSettingsMenu = false
                                        showRestoreConfirmDialog = true
                                    }
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.appColors.topBar
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Experimental-build banner, flush to the screen edges, above all other content.
            host.ExperimentalBanner(
                state = viewModel.experimentalBannerState,
                detectedWheelName = modelName,
                detectedFirmware = firmwareVersion
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
            val effectiveTiltback = if (safetyActive) safetyTiltbackSpeed else tiltbackSpeed
            // Floor the gauge at 30 km/h so a bogus/zero tiltback (e.g. when
            // a wheel doesn't report tiltback over BLE) still gives a usable
            // speedo. Without the floor we'd get ((0/10)+1)*10 = 10 km/h max,
            // which renders as ~6 mph and looks completely broken.
            //
            // Cap the dial at the detected wheel's hardware max (+5 km/h
            // breathing room) so a Mten3/Mten4 owner doesn't see a 110 km/h
            // dial just because they bumped tilt-back high, the dial is
            // useless if 80% of it is unreachable. The cap only applies
            // when we actually KNOW the wheel's max (model detected and
            // its enum sets maxSpeedKmh); for unrecognised wheels the cap
            // sits at WheelRepository.DEFAULT_MAX_SPEED_KMH (90), which we
            // treat as "unknown, don't constrain" so a high-end wheel we
            // failed to identify (or a rider on a new/protocol-unsupported
            // model) keeps the rider-tilt-back-driven scale they had
            // before.
            val rawGaugeMax = (((effectiveTiltback / 10f).toInt() + 1) * 10f).coerceAtLeast(30f)
            val knownModelCapped = wheelMaxSpeedCap < 90f
            val gaugeMax = if (knownModelCapped) {
                minOf(rawGaugeMax, wheelMaxSpeedCap + 5f)
            } else rawGaugeMax
            val pwm = wheelData.pwm.absoluteValue

            // Foldables / tablets: cap the speedo and use a 3-column stat grid so
            // the whole dashboard fits without the footer falling off-screen.
            val geometry = com.eried.eucplanet.ui.common.screenGeometry()
            val wideStats = geometry.widthDp >= 600
            // Landscape: micro metrics on one side, the dial in the middle,
            // buttons on the other side. Driven off orientation, so tablets
            // get it too.
            val landscape = geometry.landscape
            // Compact mode, the flip-cover layout: speedo plus one swipeable
            // buttons / micro-metrics area, info footer hidden. AUTO detects
            // cover-class panels (both dimensions tiny, ~360 x 374 dp, where
            // neither the portrait stack nor the landscape split fits); the
            // Advanced Screen geometry setting can force it on or off.
            val tinyScreen = when (compactModeWhen) {
                "ALWAYS" -> true
                "NEVER" -> false
                else -> geometry.widthDp < advancedVars.compactMaxScreenDp &&
                    geometry.heightDp < advancedVars.compactMaxScreenDp
            }

            // Speed gauge, wide arc dial (tap opens history)
            val useAccent = !com.eried.eucplanet.ui.theme.isDefaultAccent(accentKey)
            val primary = MaterialTheme.colorScheme.primary
            // BoxWithConstraints with weight(1f, fill=true): the dial Box
            // absorbs ALL leftover vertical space so the ODO footer stays
            // pinned just below the action buttons. On phones the dial is a
            // near-square at ratio 1.05; on tablets it becomes a wide-arc
            // car-dash style speedo (ratio 2.0) so the extra horizontal real
            // estate is actually used. Width is capped on phones at 0.85 of
            // screen, on tablets at 0.95 to leave a small margin.
            val speedoBlock: @Composable (androidx.compose.ui.Modifier) -> Unit = { speedoModifier ->
            BoxWithConstraints(
                modifier = speedoModifier
            ) {
                // Landscape: near-square dial in the middle panel. Portrait
                // phone keeps the ~square dial; wide tablets get the car-dash arc.
                val widthFraction =
                    if (tinyScreen) 0.92f
                    else if (landscape) 0.98f
                    else if (wideStats) 0.95f
                    else 0.85f
                val ratio =
                    if (tinyScreen) 1.2f
                    else if (landscape) 1.15f
                    else if (wideStats) 2.0f
                    else 1.05f
                val candidateW = maxWidth * widthFraction
                val maxByHeight = maxHeight * ratio
                val dialW = minOf(candidateW, maxByHeight)
                // Smoothly glide the displayed speed between telemetry pushes
                // (~4-5 Hz) so the dial arc and the big number track
                // continuously instead of snapping. ~250 ms linear ≈ one
                // update interval: no lag, no stutter. When telemetry goes
                // stale and speed is forced to 0, the glide to 0 is fine.
                // On the dashboard's clock, thirty steps a second.
                //
                // Held as a State and read only by the dial's draw and by the
                // number's own small composable. Read here with `by`, it changed
                // on every display frame of a ride and recomposed this whole
                // block (dial, icons, menus) sixty or more times a second.
                val animatedSpeedState = rememberGlidingSpeed(
                    wheelData.speed.absoluteValue * cheatSpeedMult, stepClock
                )
                val animatedSpeed = remember(animatedSpeedState) { { animatedSpeedState.value } }
                // Gauge style key for this surface. Unknown keys fall back to
                // the dial so future styles (PWM-primary etc.) degrade safely
                // on older builds.
                val speedoStyle = when {
                    tinyScreen -> compactSpeedoStyle
                    landscape -> landscapeSpeedoStyle
                    else -> "DIAL"
                }
                if (speedoStyle == "NUMBER") {
                    // NUMBER: the plain speed value, no gauge ring. Compact
                    // default; opt-in for landscape. Same colour rule as the
                    // dial: band tiers win when the band is on.
                    SpeedNumber(
                        speed = animatedSpeed,
                        gaugeMax = gaugeMax,
                        speedUnit = speedUnit,
                        showColorBand = showGaugeColorBand,
                        orangePct = gaugeOrangePct,
                        redPct = gaugeRedPct,
                        // Bigger than the dial's centre number and nudged up:
                        // with no ring the number owns the whole box, only the
                        // unit label below needs clearance. Scale is an
                        // Advanced registry knob.
                        fontSize = (dialW.value * advancedVars.simpleSpeedoScalePct / 100f).sp,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .offset(y = (-(dialW.value * 0.06f)).dp)
                            .coachmarkTarget(coachmark, TutorialTarget.SPEED_DIAL)
                    )
                } else SpeedGauge(
                    speed = animatedSpeed,
                    maxSpeed = gaugeMax,
                    speedUnit = speedUnit,
                    showColorBand = showGaugeColorBand,
                    orangeThresholdPct = gaugeOrangePct,
                    redThresholdPct = gaugeRedPct,
                    // Speed-arc fill = the gaugeFill token. When the color band is
                    // on, the warn/danger tiers still override it as safety signals.
                    safeBandColor = MaterialTheme.appColors.gaugeFill,
                    // Extra GPS overlay (dot on the dial). Colour depends on
                    // which source is active per user's GPS preferences.
                    externalSpeed = externalGpsSpeed,
                    externalAccentColor = externalGpsAccent,
                    modifier = Modifier
                        .width(dialW)
                        .aspectRatio(ratio)
                        .align(Alignment.Center)
                        .coachmarkTarget(coachmark, TutorialTarget.SPEED_DIAL)
                )
                // Unit label ("mph" / "km/h") aligned to the same bottom line
                // as the Map / Camera glyphs below, so when the experimental
                // banner squeezes the BoxWithConstraints they all move up
                // together instead of the unit text falling onto the cards.
                Text(
                    text = stringResource(com.eried.eucplanet.util.Units.speedUnitRes(speedUnit)),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // Scale with the gauge so phones and tablets see a
                    // proportional unit label, matching the prominence the
                    // old Canvas-drawn version had.
                    fontSize = (dialW.value * 0.15f).sp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        // paddingFromBaseline pins the BASELINE of the text
                        // (the bottom of 'm' and 'h'), not the descender bottom
                        // of 'p', to 10dp above the parent's bottom edge --
                        // matching the Map icon's bottom padding so all three
                        // sit on the same line.
                        .paddingFromBaseline(bottom = 10.dp)
                )
                // Only the centre of the dial opens speed history, the empty
                // corners of the gauge's bounding box no longer steal taps
                // meant for the P/D, GPS, map and camera glyphs.
                Box(
                    Modifier
                        .size(dialW * 0.5f)
                        .align(Alignment.Center)
                        .clip(CircleShape)
                        .clickable { onNavigateToMetric("SPEED") }
                )
                // Car-dashboard status cluster, top-left: P (park) / D (drive).
                // Hidden on tiny cover screens: next to the shrunken dial the
                // fixed-size letters dominate, and the cover is glance-only.
                val live = connectionState == ConnectionState.CONNECTED
                if (!tinyScreen) Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .coachmarkTarget(coachmark, TutorialTarget.PARK_DRIVE)
                        // The P / D cluster is one tap target, it opens the
                        // wheel speed settings.
                        .clickable { onNavigateToSettings(2) }
                        .padding(top = 8.dp, start = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DashIndicatorLetter(
                        "P", active = live && wheelData.pcMode != 1,
                        activeColor = if (useAccent) primary else MaterialTheme.colorScheme.onSurface
                    )
                    DashIndicatorLetter(
                        "D", active = live && wheelData.pcMode == 1,
                        activeColor = if (useAccent) primary else MaterialTheme.appColors.statusGood
                    )
                }
                // GPS indicator, top-right. The icon glyph + colour speak for
                // the phone's GPS:
                //   no permission  -> GpsOff (dim)
                //   no fix yet     -> GpsNotFixed (dim)
                //   locked         -> GpsFixed (green)
                // A small "E" badge sits beneath the icon when a paired
                // external GPS (RaceBox today) is actively sending samples,
                // so the rider sees at a glance whether ground-truth speed
                // is coming from their box vs the phone. Tapping anywhere
                // opens the multi-source live data sheet.
                val gpsIcon = when {
                    !locationGranted -> Icons.Default.GpsOff
                    gpsFix -> Icons.Default.GpsFixed
                    else -> Icons.Default.GpsNotFixed
                }
                val externalLive = gpsExtra?.second == "EXTERNAL"
                // Hidden on tiny cover screens: the short speedo box makes the
                // GPS glyph collide with the camera glyph below it, and the
                // cover is glance-only anyway.
                if (!tinyScreen) Column(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .coachmarkTarget(coachmark, TutorialTarget.GPS_BUTTON)
                        .offset(x = 4.dp)
                        .padding(top = 8.dp)
                        .combinedClickable(
                            onClick = { if (sourcesAvailable) showSourcesSheet = true else notYet() },
                            onLongClick = { showGpsMenu = true }
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DashIndicatorIcon(
                        icon = gpsIcon,
                        active = gpsFix && locationGranted,
                        activeColor = if (useAccent) primary else MaterialTheme.appColors.statusGood,
                        modifier = Modifier
                    )
                    // E badge only when an external GPS is paired at all. Dim
                    // when paired but stale, lit when actively sending. Hidden
                    // entirely for riders without a RaceBox or similar so the
                    // dashboard stays clean for the common case.
                    if (externalGpsPaired) {
                        DashIndicatorLetter(
                            "E",
                            active = externalLive,
                            activeColor = if (useAccent) primary else MaterialTheme.appColors.statusGood
                        )
                    }
                    val gpsItemInk = if (sourcesAvailable) Color.Unspecified
                    else MaterialTheme.appColors.textDisabled
                    DropdownMenu(
                        expanded = showGpsMenu,
                        onDismissRequest = { showGpsMenu = false },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = MaterialTheme.appColors.menuBackground
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(stringResource(Res.string.dash_external_gps_settings), color = gpsItemInk)
                            },
                            onClick = {
                                showGpsMenu = false
                                if (sourcesAvailable) onNavigateToSettings(10) else notYet()
                                // External GPS lives in GPS & sensors, which
                                // no tab number could reach; 7 landed on
                                // Integration instead.
                            }
                        )
                    }
                }
                // Overlay Studio, same indicator styling as the GPS / P-D
                // glyphs (no chrome, accent colour), mirroring the GPS column
                // in the dial's bottom-right corner.
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .coachmarkTarget(coachmark, TutorialTarget.CAMERA_BUTTON)
                ) {
                    DashIndicatorIcon(
                        icon = Icons.Default.PhotoCamera,
                        active = true,
                        activeColor = if (studioAvailable) MaterialTheme.appColors.dashIcon
                        else MaterialTheme.appColors.textDisabled,
                        modifier = Modifier
                            .offset(x = 4.dp)
                            .padding(bottom = 8.dp)
                            .combinedClickable(
                                onClickLabel = stringResource(Res.string.studio_open),
                                onClick = { if (studioAvailable) onNavigateToStudio() else notYet() },
                                onLongClick = { if (studioAvailable) showStudioMenu = true else notYet() }
                            )
                    )
                    DropdownMenu(
                        expanded = showStudioMenu,
                        onDismissRequest = { showStudioMenu = false },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = MaterialTheme.appColors.menuBackground
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.dash_view_video_gallery)) },
                            onClick = {
                                showStudioMenu = false
                                if (!host.openGallery(video = true)) {
                                    snackbarScope.launch {
                                        snackbar.showSnackbar(getString(Res.string.dash_no_gallery_app))
                                    }
                                }
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.dash_view_photo_gallery)) },
                            onClick = {
                                showStudioMenu = false
                                if (!host.openGallery(video = false)) {
                                    snackbarScope.launch {
                                        snackbar.showSnackbar(getString(Res.string.dash_no_gallery_app))
                                    }
                                }
                            }
                        )
                    }
                }
                // Navigator entry point, bottom-left, a bare icon styled to
                // match the P / D indicators above it (same left column). While
                // guidance runs it turns into a green arrow rotating toward the
                // next point; otherwise it follows the rider's accent colour.
                // Tapping it during guidance re-opens the navigation popup so
                // the rider can act on it; otherwise it opens the route builder.
                val navActive = navState.active
                val navBtnAngle by animateFloatAsState(
                    if (navActive) navState.arrowAngleDeg() else 0f,
                    label = "navBtnArrow"
                )
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // Weather / ridability entry, stacked over the map button
                    // and only present when the module is enabled in
                    // Navigation & weather. Tap toggles the forecast flyout;
                    // hold offers the other windows and the settings.
                    if (weatherSettings.enabled) {
                        Box {
                            Icon(
                                imageVector = PartlyCloudyDayIcon,
                                contentDescription = stringResource(Res.string.weather_icon_desc),
                                // GPS-style freshness tint: lit while the
                                // forecast sits inside its half-hour validity,
                                // neutral once it goes stale.
                                tint = if (weatherFetchedAt?.let { System.currentTimeMillis() - it < 30 * 60_000L } == true)
                                    (if (useAccent) primary else MaterialTheme.appColors.statusGood)
                                else MaterialTheme.appColors.dashIcon.copy(alpha = 0.45f),
                                modifier = Modifier
                                    .padding(start = 4.dp, bottom = 12.dp)
                                    .size(28.dp)
                                    .combinedClickable(
                                        onClick = {
                                            weatherWindowOverride = null
                                            showWeatherFlyout = !showWeatherFlyout
                                            if (showWeatherFlyout) viewModel.refreshWeather()
                                        },
                                        onLongClick = { showWeatherMenu = true }
                                    )
                            )
                            DropdownMenu(
                                expanded = showWeatherMenu,
                                onDismissRequest = { showWeatherMenu = false },
                                shape = RoundedCornerShape(12.dp),
                                containerColor = MaterialTheme.appColors.menuBackground
                            ) {
                                listOf(
                                    // A temporary view, not the setting: these
                                    // set the override only. The first one
                                    // matches the shipped default window.
                                    8 to Res.string.weather_window_8h,
                                    24 to Res.string.weather_window_24h,
                                    72 to Res.string.weather_window_3d,
                                    168 to Res.string.weather_window_1w,
                                ).forEach { (h, res) ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(res)) },
                                        onClick = {
                                            showWeatherMenu = false
                                            weatherWindowOverride = h
                                            showWeatherFlyout = true
                                            viewModel.refreshWeather()
                                        }
                                    )
                                }
                                if (weatherDest != null) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(
                                                    if (weatherUseDest) Res.string.weather_src_current
                                                    else Res.string.weather_src_destination
                                                )
                                            )
                                        },
                                        onClick = {
                                            showWeatherMenu = false
                                            viewModel.toggleWeatherSource()
                                            showWeatherFlyout = true
                                        }
                                    )
                                }
                                androidx.compose.material3.HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.weather_settings_entry)) },
                                    onClick = {
                                        showWeatherMenu = false
                                        // 11, not 8: the weather block, not
                                        // the top of Navigation.
                                        onNavigateToSettings(11)
                                    }
                                )
                            }
                        }
                    }
                    Icon(
                        imageVector = if (navActive) Icons.Default.Navigation
                        else Icons.Default.Map,
                        contentDescription = stringResource(Res.string.nav_open),
                        tint = if (navAvailable) MaterialTheme.appColors.dashIcon
                        else MaterialTheme.appColors.textDisabled,
                        modifier = Modifier
                            // The tutorial spotlights this icon alone, not the
                            // column it shares with the weather entry above.
                            .coachmarkTarget(coachmark, TutorialTarget.MAP_BUTTON)
                            .padding(start = 4.dp, bottom = 10.dp)
                            .size(32.dp)
                            .combinedClickable(
                                onClick = {
                                    if (!navAvailable) notYet()
                                    else if (navActive) navOverlayVm.requestPopup()
                                    else onNavigateToNavigator()
                                },
                                onLongClick = { if (navAvailable) showMapMenu = true else notYet() }
                            )
                            .rotate(if (navActive) navBtnAngle else 0f)
                    )
                    }
                    DropdownMenu(
                        expanded = showMapMenu,
                        onDismissRequest = { showMapMenu = false },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = MaterialTheme.appColors.menuBackground
                    ) {
                        // a) Start / Stop, shown only when there is an active
                        // session to stop, or a saved route to start.
                        if (navActive) {
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.nav_stop_short)) },
                                onClick = {
                                    showMapMenu = false
                                    navOverlayVm.endNavigation()
                                }
                            )
                            // Tap shows the cue popup while navigating, so the
                            // map is one entry away here.
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.nav_open)) },
                                onClick = {
                                    showMapMenu = false
                                    onNavigateToNavigator()
                                }
                            )
                            androidx.compose.material3.HorizontalDivider()
                        } else if (currentRoute != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.nav_start_short)) },
                                onClick = {
                                    showMapMenu = false
                                    navOverlayVm.startCurrentRoute()
                                }
                            )
                            androidx.compose.material3.HorizontalDivider()
                        }
                        // b) Quick jump to the navigation settings.
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.nav_setting_params)) },
                            onClick = {
                                showMapMenu = false
                                onNavigateToSettings(8)
                            }
                        )
                    }
                }
                // Radar mini lanes. Horizontal bias -1 / +1 = same as
                // CenterStart / CenterEnd. Vertical bias +0.45 drops them
                // a bit below the dial centre so they sit above the Map
                // and Studio corner glyphs rather than crowding the
                // top P/D and GPS clusters.
                //
                // The right lane gets a +9 dp horizontal offset to line
                // up with the Studio camera glyph's centre ,  the Studio
                // icon is offset(x=4.dp) past the parent edge (32 dp wide,
                // right edge at parent+4) so its centre sits at
                // parent_width - 12 dp. The radar lane is 42 dp wide
                // including its outer padding; at bias +1 its centre lands
                // at parent_width - 21 dp, leaving a 9 dp shortfall. The
                // offset closes that gap.
                //
                // Tap opens the radar pairing section of the Integration
                // settings (tab 7).
                host.RadarMini(
                    targetSide = "LEFT",
                    modifier = Modifier.align(androidx.compose.ui.BiasAlignment(-1f, 0.45f)),
                    onOpenSettings = { onNavigateToSettings(7) }
                )
                host.RadarMini(
                    targetSide = "RIGHT",
                    modifier = Modifier
                        .align(androidx.compose.ui.BiasAlignment(1f, 0.45f))
                        .offset(x = 9.dp),
                    onOpenSettings = { onNavigateToSettings(7) }
                )
            }
            }

            // Stats grid, 3 rows of 2. Alert tiers only apply when connected (disconnected values are 0).
            val live = connectionState == ConnectionState.CONNECTED
            // Each metric tile colors its number with its own family token
            // (independent of the theme accent), keeping the warn/danger
            // overrides below so battery/temp/load still go yellow/red. Read the
            // family colors into vals once so the tile lambdas reference a Color
            // rather than re-reading the theme inline; that keeps this very large
            // dashboard composable under the bytecode-verifier method limit.
            val metricVoltageColor = MaterialTheme.appColors.metricVoltage
            val metricBatteryColor = MaterialTheme.appColors.metricBattery
            val metricTempColor = MaterialTheme.appColors.metricTemp
            val battColor = when {
                live && wheelData.batteryPercent < 20 -> MaterialTheme.appColors.statusDanger
                live && wheelData.batteryPercent < 40 -> MaterialTheme.appColors.statusWarn
                else -> metricBatteryColor
            }
            // EUC motor temperature tiers. The stored value is always °C, so
            // the thresholds are unit-independent, the display layer converts
            // to °F for imperial users but the color rule reads the same °C
            // value. Riders pushed back: 90 °C / 195 °F is normal under load,
            // 220 °F is the natural "ease off" mark, 300 °F is true danger.
            //   below 105 °C (≈ 221 °F)             green
            //   105–149 °C (≈ 221–300 °F)           yellow
            //   ≥ 150 °C (≈ 302 °F)                 red
            val tempColor = when {
                !live || wheelData.maxTemperature <= 0f -> metricTempColor
                wheelData.maxTemperature >= 150f -> MaterialTheme.appColors.statusDanger
                wheelData.maxTemperature >= 105f -> MaterialTheme.appColors.gaugeWarn
                else -> metricTempColor
            }
            val loadGraphColor = when {
                live && pwm >= 80 -> MaterialTheme.appColors.statusDanger
                live && pwm >= 60 -> MaterialTheme.appColors.statusWarn
                else -> metricTempColor
            }
            // Braking that charges the battery reads green, but a high PWM
            // keeps its warning color either way.
            val loadColor =
                if (live && wheelData.regenActive && pwm < 60) MaterialTheme.appColors.chargingAccent
                else loadGraphColor
            val loadText = com.eried.eucplanet.ui.metrics.MetricText.twoWayPwm(wheelData)

            // No-data placeholder for tile values.
            val placeholder = "--"

            val tempValue = com.eried.eucplanet.util.Units.temperature(wheelData.maxTemperature, tempUnit)
            val tempUnitLabel = com.eried.eucplanet.util.Units.tempUnit(tempUnit)
            val showWatts = currentMode == "WATTS"
            val ampsLabel = stringResource(Res.string.stat_amps)
            val wattsLabel = stringResource(Res.string.stat_watts)
            val currentValue = if (showWatts) wheelData.voltage * wheelData.current else wheelData.current
            val currentText = when {
                !live -> placeholder
                showWatts -> "%.0fW".format(currentValue)
                else -> "%.1fA".format(currentValue)
            }
            val tripValue = com.eried.eucplanet.util.Units.distance(wheelData.tripDistance, distanceUnit)
            val distUnit = com.eried.eucplanet.util.Units.distanceUnit(distanceUnit)
            // Short unit string for the WHEEL_MAX_SPEED / WHEEL_ALARM_SPEED
            // tiles. Mirrors the dashboard's existing speed-unit-label
            // pattern but only the suffix, no context lookup, so the
            // composite renderer (which doesn't have a Compose Context in
            // its closure) can use it straight.
            val speedUnitLabel = when (speedUnit) {
                "mph" -> "mph"
                "ms" -> "m/s"
                "kn" -> "kn"
                else -> "km/h"
            }

            // A connected wheel that hasn't sent telemetry yet leaves these
            // fields at the WheelData defaults (0). Showing "0%" or "0.0V"
            // looks like a real reading; the placeholder makes it obvious
            // we're waiting for the wheel to talk.
            // Read the rider's customized metric order. Falls back to
            // the catalog defaults (BATTERY, TEMPERATURE, VOLTAGE,
            // CURRENT, LOAD, TRIP) when blank or short, guarantees the
            // out-of-box layout is byte-identical to the old hardcoded
            // 6-card grid.
            val activeMetricKeys = remember(dashboardMetricOrderRaw) {
                val parsed = dashboardMetricOrderRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                val defaults = listOf("BATTERY", "TEMPERATURE", "VOLTAGE", "CURRENT", "LOAD", "TRIP")
                (parsed + defaults).distinct().take(6)
            }
            // Tablets force 3 columns. Phones use the rider's setting (2 or 3).
            val metricColumns = if (wideStats) 3
                else dashboardMetricsColumnsSetting.coerceIn(2, 3)
            val metricRows = (activeMetricKeys.size + metricColumns - 1) / metricColumns

            // Per-slot sparkline-enabled flag. JSON shape mirrors
            // SettingsViewModel.parseSlotStats: { "<KEY>": { "spark": Bool, "l": Stat, "r": Stat } }
            // Sparkline defaults to true so unconfigured tiles match
            // today's always-on rendering.
            fun sparkEnabledFor(key: String): Boolean = try {
                val root = com.eried.eucplanet.platform.JSONObject(dashboardMetricStatsJson.ifBlank { "{}" })
                root.optJSONObject(key)?.optBoolean("spark", true) ?: true
            } catch (_: Exception) { true }

            // Per-slot corner-stat parser. Same JSON shape as SettingsViewModel's
            // parseSlotStats: { "<KEY>": { "spark": Bool, "l": Stat, "c": Stat, "r": Stat } }
            // Returns a triple of (left, center, right) stats; unconfigured slots
            // get NONE for the corners (no readout) and CURRENT for the center
            // (live value, today's default).
            data class SlotStatsTriple(
                val left: com.eried.eucplanet.ui.settings.DashboardStat,
                val center: com.eried.eucplanet.ui.settings.DashboardStat,
                val right: com.eried.eucplanet.ui.settings.DashboardStat
            )
            fun slotStatsFor(key: String): SlotStatsTriple {
                return try {
                    val root = com.eried.eucplanet.platform.JSONObject(dashboardMetricStatsJson.ifBlank { "{}" })
                    val node = root.optJSONObject(key) ?: return SlotStatsTriple(
                        com.eried.eucplanet.ui.settings.DashboardStat.NONE,
                        com.eried.eucplanet.ui.settings.DashboardStat.CURRENT,
                        com.eried.eucplanet.ui.settings.DashboardStat.NONE
                    )
                    fun parseStat(jsonKey: String, default: com.eried.eucplanet.ui.settings.DashboardStat) =
                        runCatching {
                            com.eried.eucplanet.ui.settings.DashboardStat.valueOf(
                                node.optString(jsonKey, default.name)
                            )
                        }.getOrDefault(default)
                    SlotStatsTriple(
                        left = parseStat("l", com.eried.eucplanet.ui.settings.DashboardStat.NONE),
                        center = parseStat("c", com.eried.eucplanet.ui.settings.DashboardStat.CURRENT),
                        right = parseStat("r", com.eried.eucplanet.ui.settings.DashboardStat.NONE)
                    )
                } catch (_: Exception) {
                    SlotStatsTriple(
                        com.eried.eucplanet.ui.settings.DashboardStat.NONE,
                        com.eried.eucplanet.ui.settings.DashboardStat.CURRENT,
                        com.eried.eucplanet.ui.settings.DashboardStat.NONE
                    )
                }
            }

            // Compute a corner-stat value for a metric key from its full
            // stats history. Returns a pre-formatted string like "82%" /
            // "27°" / "84.1V" so the tile can drop it straight into a corner
            // chip without re-deriving units.
            //
            // Returns null ONLY when the stat itself is NONE or CURRENT (those
            // paths don't render a corner chip / don't override the centre).
            // When the rider has picked a real stat but the history buffer is
            // empty (cold boot, no wheel connected yet), returns the
            // placeholder dash, that way the rider sees confirmation the
            // setting took effect on the tile, with the value filling in
            // once samples start flowing.
            // Each chip's stat is kept until the history gives it a new list.
            val statCache = remember { com.eried.eucplanet.ui.settings.DashboardStatCache() }
            fun cornerStatValueFor(
                key: String,
                stat: com.eried.eucplanet.ui.settings.DashboardStat
            ): String? {
                if (stat == com.eried.eucplanet.ui.settings.DashboardStat.NONE ||
                    stat == com.eried.eucplanet.ui.settings.DashboardStat.CURRENT ||
                    stat == com.eried.eucplanet.ui.settings.DashboardStat.EMPTY) return null
                // CURRENT can be toggled to watts, but its history buffer holds
                // amps and can't be re-expressed as watts per sample. Suppress the
                // computed stat in watts mode rather than label amps as watts; the
                // tile falls back to the live watts value.
                if (key == "CURRENT" && showWatts) return null
                // Legacy six use their typed lists; every other supportsStats
                // metric rides in the keyed extras map (POWER, GPS_SPEED,
                // MOTOR_TEMP, ...). A key with no buffer resolves to an empty
                // list -> placeholder, same as a cold-boot legacy buffer.
                // Read the FULL window (statHistory), not the SPARKLINE_SIZE
                // view, so the corner Min/Max/Avg matches the metric-detail.
                val samples = when (key) {
                    "BATTERY" -> statHistory.battery
                    "TEMPERATURE" -> statHistory.temperature
                    "VOLTAGE" -> statHistory.voltage
                    "CURRENT" -> statHistory.current
                    "LOAD" -> statHistory.load
                    "SPEED" -> statHistory.speed
                    else -> statHistory.extras[key].orEmpty()
                }
                if (samples.isEmpty()) return placeholder
                val raw = statCache.value(key, stat, samples) ?: return placeholder
                return formatMetricStatValue(
                    key, raw, speedUnit, speedUnitLabel, tempUnit, tempUnitLabel,
                    distanceUnit, pressureUnit, altitudeUnit
                )
            }

            // Short stat label for the corner chip, "MAX", "MIN", "AVG",
            // "P50", etc. Mirrors statShortLabel in SettingsScreen so the
            // tile reads the same as the editor preview.
            fun shortStatLabel(stat: com.eried.eucplanet.ui.settings.DashboardStat): String =
                when (stat) {
                    com.eried.eucplanet.ui.settings.DashboardStat.NONE -> ""
                    com.eried.eucplanet.ui.settings.DashboardStat.CURRENT -> ""
                    // EMPTY is a reserved placeholder -- no visible label or
                    // value, but the tile renderer still reserves its slot.
                    com.eried.eucplanet.ui.settings.DashboardStat.EMPTY -> ""
                    com.eried.eucplanet.ui.settings.DashboardStat.MIN -> "MIN"
                    com.eried.eucplanet.ui.settings.DashboardStat.MAX -> "MAX"
                    com.eried.eucplanet.ui.settings.DashboardStat.AVG -> "AVG"
                    com.eried.eucplanet.ui.settings.DashboardStat.SUSTAINED_PEAK -> "PEAK"
                    com.eried.eucplanet.ui.settings.DashboardStat.MEDIAN -> "P50"
                    com.eried.eucplanet.ui.settings.DashboardStat.P75 -> "P75"
                    com.eried.eucplanet.ui.settings.DashboardStat.P95 -> "P95"
                    com.eried.eucplanet.ui.settings.DashboardStat.P99 -> "P99"
                }

            // Per-slot value resolver, turns any metric key into its
            // current displayable value. Reused by composite tiles to
            // populate each of their 2-3 cells. Static metric formatting
            // mirrors the default-6 cards above; new metric keys fall
            // back to placeholder until their value path lands.
            val metricInputs = com.eried.eucplanet.ui.metrics.MetricTextInputs(
                live = live, wheel = wheelData, speedUnit = speedUnit, distanceUnit = distanceUnit,
                tempUnit = tempUnit, pressureUnit = pressureUnit, altitudeUnit = altitudeUnit,
                currentAsWatts = showWatts,
                tripMeterKm = tripMeterState.distanceKm, phoneBatteryPct = phoneBatteryPct,
                externalGpsBatteryPct = externalGpsBattery,
                gpsAltitudeM = gpsLocation?.altitude,
                gpsSpeedKmh = gpsLocation?.takeIf { it.hasSpeed() }?.let { it.speed * 3.6f },
                gpsBearingDeg = gpsLocation?.takeIf { it.hasBearing() }?.bearing,
                gpsAccuracyM = gpsLocation?.takeIf { it.hasAccuracy() }?.accuracy,
            )
            fun displayValueFor(metricKey: String): String =
                if (metricKey == "LOAD" && live) loadText
                else com.eried.eucplanet.ui.metrics.MetricText.of(metricKey, metricInputs)

            // Lookup composite definition by id from the JSON blob the
            // editor writes. Returns null if the id isn't found (which
            // means the rider deleted it but the order entry still
            // points at it, render an empty placeholder in that case).
            fun compositeFor(id: String): com.eried.eucplanet.ui.settings.MetricComposite? = try {
                val root = com.eried.eucplanet.platform.JSONObject(dashboardCompositesJson.ifBlank { "{}" })
                val node = root.optJSONObject(id) ?: return@compositeFor null
                val layout = runCatching {
                    com.eried.eucplanet.ui.settings.CompositeLayout.valueOf(
                        node.optString("layout", com.eried.eucplanet.ui.settings.CompositeLayout.ROW2.name)
                    )
                }.getOrDefault(com.eried.eucplanet.ui.settings.CompositeLayout.ROW2)
                val cellsArr = node.optJSONArray("cells")
                val cells = if (cellsArr != null) {
                    (0 until cellsArr.length()).mapNotNull {
                        cellsArr.optString(it).takeIf { s -> s.isNotEmpty() }
                    }
                } else emptyList()
                val statsArr = node.optJSONArray("cellStats")
                val cellStats: List<com.eried.eucplanet.ui.settings.DashboardStat> = if (statsArr != null) {
                    (0 until statsArr.length()).map { idx ->
                        runCatching {
                            com.eried.eucplanet.ui.settings.DashboardStat.valueOf(
                                statsArr.optString(idx, com.eried.eucplanet.ui.settings.DashboardStat.CURRENT.name)
                            )
                        }.getOrDefault(com.eried.eucplanet.ui.settings.DashboardStat.CURRENT)
                    }
                } else List(cells.size) { com.eried.eucplanet.ui.settings.DashboardStat.CURRENT }
                com.eried.eucplanet.ui.settings.MetricComposite(layout, cells, cellStats)
            } catch (_: Exception) { null }

            fun customTileFor(id: String): com.eried.eucplanet.ui.settings.CustomTile? = try {
                val root = com.eried.eucplanet.platform.JSONObject(dashboardCustomTilesJson.ifBlank { "{}" })
                val node = root.optJSONObject(id) ?: return@customTileFor null
                val text = node.optString("text", "")
                val icon = node.optString("icon", "")
                val url = node.optString("url", "")
                val action = runCatching {
                    com.eried.eucplanet.ui.settings.CustomTileAction.valueOf(
                        node.optString("action", com.eried.eucplanet.ui.settings.CustomTileAction.NONE.name)
                    )
                }.getOrDefault(com.eried.eucplanet.ui.settings.CustomTileAction.NONE)
                com.eried.eucplanet.ui.settings.CustomTile(text, icon, action, url)
            } catch (_: Exception) { null }

            // Hoisted above restBlock so both the odo footer (inside restBlock)
            // and the About / diagnostics dialogs (below the layout branch) can
            // read them.
            val versionName = host.versionName
            val versionRevision = host.versionCode
            // Metric grid, portrait only: 2 or 3 columns under the dial.
            // Landscape and compact use micro tiles.
            val metricsBlock: @Composable () -> Unit = {
            for (rowIdx in 0 until metricRows) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        // Spotlight the WHOLE metrics grid: each row unions into
                        // one rect for the welcome tour.
                        .coachmarkTargetUnion(coachmark, TutorialTarget.METRICS),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (colIdx in 0 until metricColumns) {
                        val slotIdx = rowIdx * metricColumns + colIdx
                        val rawKey = activeMetricKeys.getOrNull(slotIdx)
                        // EMPTY_SLOT_KEY = intentional blank from a move-and-
                        // empty drop in the editor. Render the same blank
                        // weight-1 spacer the missing-key path renders so the
                        // grid columns stay aligned.
                        val key = if (rawKey == com.eried.eucplanet.ui.settings.EMPTY_SLOT_KEY) null else rawKey
                        if (key == null) {
                            Box(modifier = Modifier.weight(1f))
                            continue
                        }
                        val spec = MetricCatalog.byKey(key)
                        // Both helpers parse the whole stats blob; remembered
                        // per slot so a telemetry frame does not re-parse it.
                        val sparklineEnabled = remember(dashboardMetricStatsJson, key) {
                            sparkEnabledFor(key)
                        }
                        // Per-slot corner-stat config. Standalone tiles honor
                        // these (centre overrides the big number; left/right
                        // render small "MAX 94" / "MIN 78" chips at the bottom
                        // corners). Composite (MULTI) tiles ignore this layer
                        // and route through their per-cell stat list below.
                        val slotStats = remember(dashboardMetricStatsJson, key) {
                            slotStatsFor(key)
                        }
                        val centerOverride = cornerStatValueFor(key, slotStats.center)
                        val centerStatLabel = shortStatLabel(slotStats.center).takeIf { it.isNotEmpty() }
                        val cornerLeftLabel = shortStatLabel(slotStats.left).takeIf { it.isNotEmpty() }
                        val cornerLeftValue = cornerStatValueFor(key, slotStats.left)
                        val cornerRightLabel = shortStatLabel(slotStats.right).takeIf { it.isNotEmpty() }
                        val cornerRightValue = cornerStatValueFor(key, slotStats.right)
                        // Per-key value / colour / click ingredients.
                        // The default 6 keys preserve every quirk of the
                        // original fixed tiles, long-press on CURRENT toggles
                        // A↔W, tap on TRIP opens the latest trip detail.
                        // New / customized keys still render via the
                        // catalog with a placeholder value where the
                        // dashboard hasn't extended the value path yet.
                        when (key) {
                            "BATTERY" -> Box(modifier = Modifier.weight(1f)) {
                                // Tap → Battery monitor; long-press → pick monitor or history.
                                var batteryMenuOpen by remember { mutableStateOf(false) }
                                LiveMetricTile(
                                    label = stringResource(Res.string.stat_battery),
                                    value = centerOverride ?: if (live && wheelData.batteryPercent > 0)
                                        "${wheelData.batteryPercent}%" else placeholder,
                                    accent = battColor,
                                    sparkData = history.battery,
                                    sparkStyle = spec?.sparkline ?: SparklineStyle.AREA,
                                    sparklineEnabled = sparklineEnabled,
                                    bipolarBaseline = spec?.bipolarBaseline ?: 0f,
                                    bipolarNegativeAccent = spec?.bipolarNegativeAccent,
                                    cornerLeftLabel = cornerLeftLabel,
                                    cornerLeftValue = cornerLeftValue,
                                    cornerRightLabel = cornerRightLabel,
                                    cornerRightValue = cornerRightValue,
                                    leftReservesSlot = slotStats.left == com.eried.eucplanet.ui.settings.DashboardStat.EMPTY,
                                    rightReservesSlot = slotStats.right == com.eried.eucplanet.ui.settings.DashboardStat.EMPTY,
                                    centerStatLabel = centerStatLabel,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { onNavigateToCharging() },
                                    onLongClick = { batteryMenuOpen = true },
                                )
                                DropdownMenu(
                                    expanded = batteryMenuOpen,
                                    onDismissRequest = { batteryMenuOpen = false },
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.charging_monitor)) },
                                        onClick = { batteryMenuOpen = false; onNavigateToCharging() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.battery_history)) },
                                        onClick = { batteryMenuOpen = false; onNavigateToMetric("BATTERY") },
                                    )
                                }
                            }
                            "TEMPERATURE" -> {
                                val tempUnknown = wheelData.maxTemperature <= 0f
                                LiveMetricTile(
                                    label = stringResource(Res.string.stat_temp),
                                    value = centerOverride ?: if (live && !tempUnknown)
                                        "%.0f%s".format(tempValue, tempUnitLabel) else placeholder,
                                    accent = tempColor,
                                    sparkData = history.temperature,
                                    sparkStyle = spec?.sparkline ?: SparklineStyle.AREA,
                                    sparklineEnabled = sparklineEnabled,
                                    cornerLeftLabel = cornerLeftLabel,
                                    cornerLeftValue = cornerLeftValue,
                                    cornerRightLabel = cornerRightLabel,
                                    cornerRightValue = cornerRightValue,
                                    leftReservesSlot = slotStats.left == com.eried.eucplanet.ui.settings.DashboardStat.EMPTY,
                                    rightReservesSlot = slotStats.right == com.eried.eucplanet.ui.settings.DashboardStat.EMPTY,
                                    centerStatLabel = centerStatLabel,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onNavigateToMetric("TEMPERATURE") }
                                )
                            }
                            "VOLTAGE" -> LiveMetricTile(
                                label = stringResource(Res.string.stat_voltage),
                                value = centerOverride ?: if (live && wheelData.voltage > 0f)
                                    "%.1fV".format(wheelData.voltage) else placeholder,
                                accent = metricVoltageColor,
                                sparkData = history.voltage,
                                sparkStyle = spec?.sparkline ?: SparklineStyle.LINE,
                                sparklineEnabled = sparklineEnabled,
                                cornerLeftLabel = cornerLeftLabel,
                                cornerLeftValue = cornerLeftValue,
                                cornerRightLabel = cornerRightLabel,
                                cornerRightValue = cornerRightValue,
                                leftReservesSlot = slotStats.left == com.eried.eucplanet.ui.settings.DashboardStat.EMPTY,
                                rightReservesSlot = slotStats.right == com.eried.eucplanet.ui.settings.DashboardStat.EMPTY,
                                centerStatLabel = centerStatLabel,
                                modifier = Modifier.weight(1f),
                                onClick = { onNavigateToMetric("VOLTAGE") }
                            )
                            "CURRENT" -> LiveMetricTile(
                                label = if (showWatts) wattsLabel else ampsLabel,
                                value = centerOverride ?: currentText,
                                // Negative current = charge or regen flowing in:
                                // tint with the charging token so the direction
                                // is readable at a glance. The value already
                                // prints its sign; parsers report signed amps.
                                accent = when {
                                    live && wheelData.current < -0.2f -> MaterialTheme.appColors.chargingAccent
                                    live && wheelData.current > 20 -> MaterialTheme.appColors.statusWarn
                                    else -> metricVoltageColor
                                },
                                sparkData = history.current,
                                sparkStyle = spec?.sparkline ?: SparklineStyle.AREA_BIPOLAR,
                                sparklineEnabled = sparklineEnabled,
                                bipolarBaseline = spec?.bipolarBaseline ?: 0f,
                                bipolarNegativeAccent = spec?.bipolarNegativeAccent ?: MaterialTheme.appColors.statusGood,
                                cornerLeftLabel = cornerLeftLabel,
                                cornerLeftValue = cornerLeftValue,
                                cornerRightLabel = cornerRightLabel,
                                cornerRightValue = cornerRightValue,
                                leftReservesSlot = slotStats.left == com.eried.eucplanet.ui.settings.DashboardStat.EMPTY,
                                rightReservesSlot = slotStats.right == com.eried.eucplanet.ui.settings.DashboardStat.EMPTY,
                                centerStatLabel = centerStatLabel,
                                modifier = Modifier.weight(1f),
                                onClick = { onNavigateToMetric("CURRENT") },
                                onLongClick = { viewModel.toggleCurrentDisplayMode() }
                            )
                            "LOAD" -> LiveMetricTile(
                                label = stringResource(Res.string.stat_load),
                                value = centerOverride ?: if (live) loadText else placeholder,
                                accent = if (centerOverride == null) loadColor else loadGraphColor,
                                // Two-way where the wheel says which way the
                                // battery current flows, plain everywhere else.
                                sparkData = history.loadTwoWay.ifEmpty { history.load },
                                sparkStyle = if (history.loadTwoWay.isEmpty())
                                    spec?.sparkline ?: SparklineStyle.AREA else SparklineStyle.AREA_BIPOLAR,
                                sparkAccent = loadGraphColor,
                                bipolarNegativeAccent = MaterialTheme.appColors.chargingAccent,
                                sparklineEnabled = sparklineEnabled,
                                cornerLeftLabel = cornerLeftLabel,
                                cornerLeftValue = cornerLeftValue,
                                cornerRightLabel = cornerRightLabel,
                                cornerRightValue = cornerRightValue,
                                leftReservesSlot = slotStats.left == com.eried.eucplanet.ui.settings.DashboardStat.EMPTY,
                                rightReservesSlot = slotStats.right == com.eried.eucplanet.ui.settings.DashboardStat.EMPTY,
                                centerStatLabel = centerStatLabel,
                                modifier = Modifier.weight(1f),
                                onClick = { onNavigateToMetric("LOAD") }
                            )
                            "TRIP" -> LiveMetricTile(
                                label = stringResource(Res.string.stat_trip),
                                value = if (live) "%.1f %s".format(tripValue, distUnit) else placeholder,
                                accent = metricBatteryColor,
                                sparkData = emptyList(),
                                sparkStyle = SparklineStyle.NONE,
                                sparklineEnabled = false,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    val targetTripId = currentTripId ?: latestTripId
                                    if (targetTripId != null) onNavigateToTripDetail(targetTripId)
                                    else showNoTripsDialog = true
                                }
                            )
                            else -> when {
                                // Composite metric instance, render via
                                // the shared CompositeMetricBody so the
                                // live dashboard, the editor preview,
                                // and the pool pill all draw the tile
                                // the same way. Cell values come from
                                // displayValueFor so each sub-metric
                                // gets the same formatting it would in
                                // a standalone slot.
                                key.startsWith("M:") -> {
                                    val composite = remember(dashboardCompositesJson, key) {
                                        compositeFor(key)
                                    }
                                    // Tap-side detection: derive which
                                    // cell the rider hit so the History
                                    // popup opens on that cell's tab.
                                    // COL3 splits horizontally into
                                    // thirds, COL2 in halves, ROW2 splits
                                    // vertically.
                                    // Only real-metric cells become History tabs and tap targets.
                                    // Drop "(none)"/text ("TEXT:...") and reserved "BLANK:" spacers so
                                    // this list matches what CompositeMetricBody actually renders; the
                                    // old `isNotBlank()` kept those sentinels and opened a bogus empty
                                    // tab (or the wrong metric) when the rider tapped a cell.
                                    val allCells = remember(composite) {
                                        composite?.cells
                                            ?.take(composite.layout.cellCount)
                                            ?.filter {
                                                it.isNotBlank() &&
                                                    !it.startsWith(com.eried.eucplanet.ui.settings.COMPOSITE_TEXT_PREFIX) &&
                                                    !it.startsWith(com.eried.eucplanet.ui.settings.COMPOSITE_CELL_BLANK)
                                            }.orEmpty()
                                    }
                                    val tileSize = remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
                                    fun openTabsStartingAt(cellIdx: Int) {
                                        if (allCells.isEmpty()) {
                                            onNavigateToMetric(key)
                                            return
                                        }
                                        val safeIdx = cellIdx.coerceIn(0, allCells.lastIndex)
                                        // Keep the original cell order so
                                        // the History tab strip looks the
                                        // same whichever cell the rider
                                        // tapped. The "|<index>" suffix
                                        // tells the History screen which
                                        // tab to pre-select.
                                        val payload = allCells.joinToString(",") + "|" + safeIdx
                                        onNavigateToMetric(payload)
                                    }
                                    // Per-cell renderer: applies the
                                    // cell's chosen stat (Now / Min /
                                    // Max / Avg / percentiles) over the
                                    // matching history buffer when
                                    // available. CURRENT short-circuits
                                    // to displayValueFor for live wheel
                                    // values.
                                    // Full window for stat math, matching the corner chips and the
                                    // metric-detail screen (not the SPARKLINE_SIZE-capped `history`).
                                    val historySnapshot = statHistory
                                    // The body passes each cell's OWN stat, so we
                                    // apply it directly. Deriving the stat from the
                                    // key (indexOf) was wrong: a composite can hold
                                    // the same metric twice (AVG SPEED + MAX SPEED),
                                    // and indexOf always returned the first cell, so
                                    // MAX SPEED wrongly showed the AVG value.
                                    val cellRenderer: (String, com.eried.eucplanet.ui.settings.DashboardStat) -> String =
                                        cellRenderer@ { metricKey, stat ->
                                            if (stat == com.eried.eucplanet.ui.settings.DashboardStat.CURRENT) {
                                                return@cellRenderer displayValueFor(metricKey)
                                            }
                                            val buf = when (metricKey) {
                                                "BATTERY" -> historySnapshot.battery
                                                "TEMPERATURE" -> historySnapshot.temperature
                                                "VOLTAGE" -> historySnapshot.voltage
                                                "CURRENT" -> historySnapshot.current
                                                "LOAD" -> historySnapshot.load
                                                "SPEED" -> historySnapshot.speed
                                                // Any other supportsStats cell
                                                // (POWER, GPS_SPEED, MOTOR_TEMP,
                                                // ...) reads its extras buffer.
                                                else -> historySnapshot.extras[metricKey].orEmpty()
                                            }
                                            // One sample is enough (matches cornerStatValueFor); a
                                            // <2 guard here made a composite cell read "--" while the
                                            // standalone chip showed a value on the same buffer.
                                            if (buf.isEmpty()) return@cellRenderer placeholder
                                            // buf is already List<MetricSample> from the full window.
                                            val value = statCache.value("cell/$metricKey", stat, buf)
                                                ?: return@cellRenderer placeholder
                                            // Same unit-correct formatting the
                                            // standalone corner chip uses so a
                                            // composite MAX/AVG cell reads right.
                                            formatMetricStatValue(
                                                metricKey, value, speedUnit, speedUnitLabel,
                                                tempUnit, tempUnitLabel, distanceUnit,
                                                pressureUnit, altitudeUnit
                                            )
                                        }
                                    // A composite always occupies one standard slot
                                    // (61 dp), exactly like every other dashboard tile.
                                    // A 2-cell ROW2 stacks its two reads WITHIN that
                                    // height rather than doubling to 122 dp -- the
                                    // double-height tile blew out the row it shared and
                                    // broke the front-of-app grid alignment.
                                    val compositeHeight = 61.dp
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(compositeHeight)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .onGloballyPositioned { coords ->
                                                tileSize.value = coords.size
                                            }
                                            .pointerInput(composite?.layout, allCells) {
                                                detectTapGestures { offset ->
                                                    val sz = tileSize.value
                                                    if (sz.width == 0 || sz.height == 0 || allCells.isEmpty()) {
                                                        openTabsStartingAt(0); return@detectTapGestures
                                                    }
                                                    // Split by the COLLAPSED visible count (allCells),
                                                    // not the raw layout: CompositeMetricBody drops
                                                    // empty cells and shares the tile evenly over the
                                                    // survivors, so mapping by raw thirds/halves opened
                                                    // the wrong cell's history.
                                                    val n = allCells.size
                                                    val idx = if (n <= 1) 0 else when (composite?.layout) {
                                                        com.eried.eucplanet.ui.settings.CompositeLayout.ROW2 ->
                                                            (offset.y / (sz.height / n)).toInt().coerceIn(0, n - 1)
                                                        else ->
                                                            (offset.x / (sz.width / n)).toInt().coerceIn(0, n - 1)
                                                    }
                                                    openTabsStartingAt(idx)
                                                }
                                            }
                                    ) {
                                        if (composite != null) {
                                            com.eried.eucplanet.ui.settings.CompositeMetricBody(
                                                composite = composite,
                                                valueOf = cellRenderer
                                            )
                                        }
                                    }
                                }
                                // Custom tile, rider's icon + text label.
                                key.startsWith("C:") -> {
                                    val tile = remember(dashboardCustomTilesJson, key) {
                                        customTileFor(key)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(61.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .clickable {
                                                when (tile?.action) {
                                                    com.eried.eucplanet.ui.settings.CustomTileAction.OPEN_URL -> {
                                                        // Pass whatever the rider typed straight to the
                                                        // browser intent. Auto-prepend https:// only when
                                                        // the input clearly looks like a host (no scheme,
                                                        // not empty); a blank URL opens about:blank so a
                                                        // mis-configured tile lands the rider in a browser
                                                        // rather than silently navigating to history.
                                                        val raw = tile.url.trim()
                                                        val target = when {
                                                            raw.isEmpty() -> "about:blank"
                                                            raw.contains("://") -> raw
                                                            else -> "https://$raw"
                                                        }
                                                        host.openUrl(target)
                                                    }
                                                    com.eried.eucplanet.ui.settings.CustomTileAction.SHOW_QR -> {
                                                        showQrForTile = tile
                                                    }
                                                    // NONE-action: tile is either a text note (show
                                                    // dialog with the text) or truly empty (toast).
                                                    // Used to silently navigate to MetricDetailScreen
                                                    // for a 'C:<uuid>' key which is nonsense; the
                                                    // tile owns its content here.
                                                    else -> {
                                                        val hasText = tile?.text?.isNotBlank() == true
                                                        if (hasText) {
                                                            showTextForTile = tile
                                                        } else {
                                                            snackbarScope.launch {
                                                                snackbar.showSnackbar(
                                                                    getString(
                                                                        Res.string.dashboard_custom_tile_empty_toast
                                                                    )
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                    ) {
                                        if (tile != null) {
                                            com.eried.eucplanet.ui.settings.CustomTileBody(tile)
                                        }
                                    }
                                }
                                else -> {
                                    // Catalog-driven tile for any other metric.
                                    // Corner stats and the sparkline come from
                                    // the metric's extras buffer, empty until
                                    // its first sample.
                                    // By name, as Android's getIdentifier did.
                                    val tileLabelOverrideId = remember(key) {
                                        Res.allStringResources["metric_chip_${key.lowercase()}_tile"]
                                    }
                                    LiveMetricTile(
                                        label = when {
                                            tileLabelOverrideId != null -> stringResource(tileLabelOverrideId)
                                            spec != null -> stringResource(spec.labelRes)
                                            else -> key
                                        },
                                        value = centerOverride ?: displayValueFor(key),
                                        accent = spec?.accent?.let { MaterialTheme.appColors.remap(it) } ?: primary,
                                        sparkData = history.extras[key].orEmpty(),
                                        sparkStyle = spec?.sparkline ?: SparklineStyle.NONE,
                                        sparklineEnabled = sparklineEnabled,
                                        bipolarBaseline = spec?.bipolarBaseline ?: 0f,
                                        bipolarNegativeAccent = spec?.bipolarNegativeAccent,
                                        cornerLeftLabel = cornerLeftLabel,
                                        cornerLeftValue = cornerLeftValue,
                                        cornerRightLabel = cornerRightLabel,
                                        cornerRightValue = cornerRightValue,
                                        centerStatLabel = centerStatLabel,
                                        modifier = Modifier.weight(1f),
                                        // TRIP_METER opens its own distance-split
                                        // detail view, not the generic min/max/avg one.
                                        onClick = {
                                            if (key == "TRIP_METER") onNavigateToTripMeter()
                                            else onNavigateToMetric(key)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                if (rowIdx < metricRows - 1) Spacer(Modifier.height(10.dp))
            }
            }  // end metricsBlock

            // Action buttons as their own block. Portrait: 2 rows of 3 under the
            // metrics. Landscape: a 2 x 3 grid forming the right-hand column.
            // heightOverride: landscape passes the shared row height so the
            // three button rows fill the whole column; null keeps the fixed
            // per-form-factor heights.
            val buttonsBlock: @Composable (Int?) -> Unit = { actionHeightOverride ->
            // Compact screens get short icon-only buttons (ActionButton hides
            // the label below 64 dp).
            val actionHeight: Int? = actionHeightOverride
                ?: if (tinyScreen) 55 else if (wideStats) 88 else 104

            // Read the rider's customized action order. Falls back to the
            // catalog defaults (HORN / LIGHT / VOICE / SAFETY / LOCK /
            // RECORD) when blank, out-of-box layout stays byte-identical
            // to the old hardcoded 6-button arrangement.
            val activeActionKeys = remember(dashboardActionOrderRaw) {
                val parsed = dashboardActionOrderRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                val defaults = listOf(
                    "HORN", "LIGHT_TOGGLE", "VOICE_ANNOUNCE",
                    "SAFETY_TOGGLE", "LOCK_TOGGLE", "RECORD_TOGGLE"
                )
                (parsed + defaults).distinct().take(6)
            }
            val periodicVoiceOn by viewModel.voicePeriodicEnabled.collectAsState()
            // The vocabulary is reachable from the tile that listens, not only
            // from Settings: a rider who has forgotten what to say is holding
            // that button, not browsing settings.
            var vocabularyOpen by remember { mutableStateOf(false) }
            // Saying "what can I say" puts the list on screen as well as
            // speaking three examples: the examples are what fits in an
            // answer, the list is what was asked for.
            LaunchedEffect(Unit) {
                viewModel.showVocabulary.collect { vocabularyOpen = true }
            }
            if (vocabularyOpen) {
                val commandLanguage by viewModel.voiceCommandLanguage.collectAsState()
                host.VoiceVocabularyDialog(
                    onDismiss = { vocabularyOpen = false },
                    languageTag = commandLanguage,
                )
            }
            val lockAtAnySpeed by viewModel.cheatState.lockAtAnySpeed.collectAsState()
            val lockMaxSpeedKmh by viewModel.lockMaxSpeedKmh.collectAsState()
            val lockBlockedBySpeed = !locked && kotlin.math.abs(wheelData.speed) >= lockMaxSpeedKmh && !lockAtAnySpeed
            val wheelHasLock by viewModel.wheelHasLock.collectAsState()
            val lockKnown by viewModel.lockKnown.collectAsState()
            val wheelHasSpeedLimit by viewModel.wheelHasSpeedLimit.collectAsState()

            // Portrait and compact: two rows of 3. Landscape: three rows of 2,
            // forming a side column.
            val buttonCols = if (tinyScreen) 3 else if (landscape) 2 else 3
            val buttonRows = if (tinyScreen) 2 else if (landscape) 3 else 2
            for (rowIdx in 0 until buttonRows) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        // Spotlight ALL action buttons: each row unions into one
                        // rect for the welcome tour.
                        .coachmarkTargetUnion(coachmark, TutorialTarget.ACTIONS),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (colIdx in 0 until buttonCols) {
                        val slotIdx = rowIdx * buttonCols + colIdx
                        val rawKey = activeActionKeys.getOrNull(slotIdx)
                        // Same EMPTY_SLOT_KEY handling as the metric grid.
                        val key = if (rawKey == com.eried.eucplanet.ui.settings.EMPTY_SLOT_KEY) null
                            else rawKey?.let {
                                // A Listen tile synced from a phone with spoken
                                // commands draws as the voice report here.
                                com.eried.eucplanet.data.model.ActionCatalog.tileKeyOn(it, host.supportsVoiceCommands)
                            }
                        if (key == null) {
                            Box(modifier = Modifier.weight(1f))
                            continue
                        }
                        // Per-key bridge: today's 6 defaults preserve
                        // every quirk (active highlights, submenus,
                        // lock-in-motion toast, trip-count label, etc.).
                        // Any other key the rider drops in renders as a
                        // catalog-driven generic tile that fires through
                        // FlicManager via the standard onAction handler.
                        when (key) {
                            "HORN" -> ActionButton(
                                Icons.Default.Campaign,
                                stringResource(Res.string.action_horn),
                                enabled = connectionState == ConnectionState.CONNECTED,
                                onClick = { viewModel.onHornPress() },
                                modifier = Modifier.weight(1f),
                                heightDp = actionHeight
                            )
                            "LIGHT_TOGGLE" -> ActionTile(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Default.FlashlightOn,
                                label = stringResource(headlightButton.labelRes),
                                active = headlightButton.active,
                                activeColor = if (useAccent) primary else MaterialTheme.appColors.gaugeWarn,
                                enabled = connectionState == ConnectionState.CONNECTED && !lightBusy,
                                onClick = { viewModel.onLightToggle() },
                                heightDp = actionHeight,
                                menu = { dismiss ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.menu_auto_lights)) },
                                        onClick = { dismiss(); onNavigateToSettings(6) }
                                    )
                                }
                            )
                            // The two voice tiles are a pair sharing one slot
                            // and one icon. Whichever owns the slot, both are
                            // one hold away, so the switch only decides what a
                            // tap does and what the eyes-free surfaces bind.
                            "VOICE_LISTEN" -> {
                                // While this tile is in front of the rider it
                                // lights up when listening, from any button,
                                // so the "Listening" snackbar stays out.
                                androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
                                    val done = viewModel.showingListeningCue()
                                    onPauseOrDispose { done() }
                                }
                                ActionTile(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Default.Mic,
                                label = stringResource(Res.string.action_chip_voice_listen),
                                onClick = { viewModel.onVoiceListen() },
                                active = voiceCommandState !is
                                    com.eried.eucplanet.voice.VoiceCommandUiState.Idle,
                                heightDp = actionHeight,
                                menu = { dismiss ->
                                    // One menu for both voice tiles. They
                                    // are a pair sharing a slot, so a rider
                                    // holding either should find the same
                                    // things in the same order; the only
                                    // difference is which one the switch
                                    // offers. No icons: nothing else in these
                                    // menus has them, and two glyphs in a list
                                    // of plain rows reads as decoration.
                                    // One row that always opens a fresh window,
                                    // whatever voice is doing. Stopping is a
                                    // tap on the tile, which toggles.
                                    if (host.supportsVoiceCommands) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(Res.string.menu_voice_ask)) },
                                            onClick = { dismiss(); viewModel.onVoiceAsk() }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.menu_voice_speak_report)) },
                                        onClick = { dismiss(); viewModel.onVoiceAnnounce() }
                                    )
                                    androidx.compose.material3.HorizontalDivider(
                                        color = MaterialTheme.appColors.divider.copy(alpha = 0.2f)
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.menu_switch_to_voice_report)) },
                                        onClick = {
                                            dismiss()
                                            viewModel.switchVoiceTile("VOICE_LISTEN", "VOICE_ANNOUNCE")
                                        }
                                    )
                                    androidx.compose.material3.HorizontalDivider(
                                        color = MaterialTheme.appColors.divider.copy(alpha = 0.2f)
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.tab_voice)) },
                                        onClick = { dismiss(); onNavigateToSettings(3) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.tab_alarms)) },
                                        onClick = { dismiss(); onNavigateToSettings(5) }
                                    )
                                    androidx.compose.material3.HorizontalDivider(
                                        color = MaterialTheme.appColors.divider.copy(alpha = 0.2f)
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (periodicVoiceOn) stringResource(Res.string.menu_voice_periodic_off)
                                                else stringResource(Res.string.menu_voice_periodic_on)
                                            )
                                        },
                                        onClick = { dismiss(); viewModel.toggleVoicePeriodic() }
                                    )
                                }
                            )
                            }
                            "VOICE_ANNOUNCE" -> ActionTile(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Default.RecordVoiceOver,
                                label = stringResource(Res.string.action_voice),
                                onClick = { viewModel.onVoiceAnnounce() },
                                heightDp = actionHeight,
                                menu = { dismiss ->
                                    // One menu for both voice tiles. They
                                    // are a pair sharing a slot, so a rider
                                    // holding either should find the same
                                    // things in the same order; the only
                                    // difference is which one the switch
                                    // offers. No icons: nothing else in these
                                    // menus has them, and two glyphs in a list
                                    // of plain rows reads as decoration.
                                    // One row that always opens a fresh window,
                                    // whatever voice is doing. Stopping is a
                                    // tap on the tile, which toggles.
                                    if (host.supportsVoiceCommands) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(Res.string.menu_voice_ask)) },
                                            onClick = { dismiss(); viewModel.onVoiceAsk() }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.menu_voice_speak_report)) },
                                        onClick = { dismiss(); viewModel.onVoiceAnnounce() }
                                    )
                                    androidx.compose.material3.HorizontalDivider(
                                        color = MaterialTheme.appColors.divider.copy(alpha = 0.2f)
                                    )
                                    // A tile that would only sit there where commands do not run.
                                    if (host.supportsVoiceCommands) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(Res.string.menu_switch_to_voice_command)) },
                                            onClick = {
                                                dismiss()
                                                viewModel.switchVoiceTile("VOICE_ANNOUNCE", "VOICE_LISTEN")
                                            }
                                        )
                                        androidx.compose.material3.HorizontalDivider(
                                            color = MaterialTheme.appColors.divider.copy(alpha = 0.2f)
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.tab_voice)) },
                                        onClick = { dismiss(); onNavigateToSettings(3) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.tab_alarms)) },
                                        onClick = { dismiss(); onNavigateToSettings(5) }
                                    )
                                    androidx.compose.material3.HorizontalDivider(
                                        color = MaterialTheme.appColors.divider.copy(alpha = 0.2f)
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (periodicVoiceOn) stringResource(Res.string.menu_voice_periodic_off)
                                                else stringResource(Res.string.menu_voice_periodic_on)
                                            )
                                        },
                                        onClick = { dismiss(); viewModel.toggleVoicePeriodic() }
                                    )
                                }
                            )
                            "SAFETY_TOGGLE" -> ActionTile(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Default.Shield,
                                label = if (safetyActive) stringResource(Res.string.action_legal_on)
                                    else stringResource(Res.string.action_legal_mode),
                                active = safetyActive,
                                activeColor = if (useAccent) primary else MaterialTheme.appColors.statusWarn,
                                enabled = connectionState == ConnectionState.CONNECTED && wheelHasSpeedLimit,
                                onClick = { viewModel.onSafetySpeedToggle() },
                                heightDp = actionHeight,
                                menu = { dismiss ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.section_legal_mode_speed)) },
                                        onClick = { dismiss(); onNavigateToSettings(2) }
                                    )
                                }
                            )
                            "LOCK_TOGGLE" -> ActionTile(
                                modifier = Modifier.weight(1f),
                                icon = if (locked) Icons.Default.Lock else Icons.Default.LockOpen,
                                label = if (locked) stringResource(Res.string.action_locked)
                                    else stringResource(Res.string.action_lock_wheel),
                                active = locked,
                                activeColor = if (useAccent) primary else MaterialTheme.appColors.statusDanger,
                                enabled = connectionState == ConnectionState.CONNECTED && !lockBusy && wheelHasLock && lockKnown,
                                onClick = {
                                    if (lockBlockedBySpeed) {
                                        snackbarScope.launch {
                                            snackbar.showSnackbar(getString(Res.string.lock_blocked_in_motion_toast))
                                        }
                                    } else {
                                        // No warning snackbar here: the rider's
                                        // choice stands, the automation suspends
                                        // itself for the session (onLockToggle),
                                        // and Needs attention carries the Fix.
                                        viewModel.onLockToggle()
                                    }
                                },
                                heightDp = actionHeight,
                                menu = { dismiss ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.menu_auto_lock_settings)) },
                                        onClick = { dismiss(); onNavigateToSettings(6) }
                                    )
                                    androidx.compose.material3.HorizontalDivider(
                                        color = MaterialTheme.appColors.divider.copy(alpha = 0.2f)
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (autoLockEnabled) stringResource(Res.string.menu_auto_lock_off)
                                                else stringResource(Res.string.menu_auto_lock_on)
                                            )
                                        },
                                        onClick = { dismiss(); viewModel.toggleAutoLock() }
                                    )
                                }
                            )
                            "RECORD_TOGGLE" -> ActionTile(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Default.FiberManualRecord,
                                label = when {
                                    tripCount == 1 -> stringResource(Res.string.action_recorder_trips_one, tripCount)
                                    tripCount > 1 -> stringResource(Res.string.action_recorder_trips, tripCount)
                                    else -> stringResource(Res.string.action_recorder)
                                },
                                active = recording,
                                activeColor = if (useAccent) primary else MaterialTheme.appColors.statusDanger,
                                onClick = { onNavigateToRecording() },
                                heightDp = actionHeight,
                                menu = { dismiss ->
                                    val targetTripId = currentTripId ?: latestTripId
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.action_trip_backup_options)) },
                                        onClick = { dismiss(); onNavigateToSettings(4) }
                                    )
                                    androidx.compose.material3.HorizontalDivider(
                                        color = MaterialTheme.appColors.divider.copy(alpha = 0.2f)
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (recording) stringResource(Res.string.menu_view_current_trip)
                                                else stringResource(Res.string.menu_view_last_trip)
                                            )
                                        },
                                        enabled = targetTripId != null,
                                        colors = appMenuItemColors(),
                                        onClick = {
                                            dismiss()
                                            targetTripId?.let { onNavigateToTripDetail(it) }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (recording) stringResource(Res.string.menu_stop_recording)
                                                else stringResource(Res.string.menu_start_recording)
                                            )
                                        },
                                        onClick = {
                                            dismiss()
                                            if (recording) viewModel.stopRecording()
                                            else viewModel.startRecording()
                                        }
                                    )
                                }
                            )
                            else -> when {
                                key.startsWith("B:") -> {
                                    // Custom BLE command instance (B:uuid).
                                    // Reads the rider's label + icon from
                                    // dashboardCustomBleJson; tap dispatches
                                    // through the shared FlicManager path,
                                    // which family-gates the raw frames.
                                    val parsedBle = remember(dashboardCustomBleJson, key) {
                                        try {
                                            val root = com.eried.eucplanet.platform.JSONObject(
                                                dashboardCustomBleJson.ifBlank { "{}" }
                                            )
                                            val node = root.optJSONObject(key)
                                            val lbl = node?.optString("label", "") ?: ""
                                            val ic = node?.optString("icon", "BOLT") ?: "BOLT"
                                            Pair(lbl, ic)
                                        } catch (_: Exception) {
                                            Pair("", "BOLT")
                                        }
                                    }
                                    val (bleLabel, bleIcon) = parsedBle
                                    val bleDefault = stringResource(
                                        Res.string.dashboard_custom_ble_default_name
                                    )
                                    Box(modifier = Modifier.weight(1f)) {
                                        ActionButton(
                                            icon = com.eried.eucplanet.ui.settings.groupIconFor(
                                                bleIcon.ifBlank { "BOLT" }
                                            ),
                                            label = bleLabel.ifBlank { bleDefault },
                                            enabled = true,
                                            onClick = { viewModel.dispatchActionByName(key) },
                                            modifier = Modifier.fillMaxWidth(),
                                            heightDp = actionHeight
                                        )
                                    }
                                }
                                key.startsWith("G:") -> {
                                    // Parse the group definition once per
                                    // change to the groups JSON. Name +
                                    // icon drive the tile face; the
                                    // actions list drives the popover.
                                    val parsedGroup = remember(dashboardActionGroupsJson, key) {
                                        try {
                                            val root = com.eried.eucplanet.platform.JSONObject(
                                                dashboardActionGroupsJson.ifBlank { "{}" }
                                            )
                                            val node = root.optJSONObject(key)
                                            val name = node?.optString("name", "") ?: ""
                                            val iconKey = node?.optString("icon", "") ?: ""
                                            val actionsArr = node?.optJSONArray("actions")
                                            val actions = if (actionsArr != null) {
                                                (0 until actionsArr.length()).mapNotNull {
                                                    actionsArr.optString(it).takeIf { s -> s.isNotEmpty() }
                                                }
                                            } else emptyList()
                                            Triple(name, iconKey, actions)
                                        } catch (_: Exception) {
                                            Triple("", "", emptyList<String>())
                                        }
                                    }
                                    val (groupName, groupIcon, groupActions) = parsedGroup
                                    val defaultGroupLabel = stringResource(
                                        Res.string.dashboard_group_default_name
                                    )
                                    // Capture the anchor tile's measured
                                    // size so the popover can render its
                                    // sub-action buttons at exactly the
                                    // same width and height as the
                                    // dashboard action row.
                                    var anchorSizePx by remember {
                                        mutableStateOf(androidx.compose.ui.unit.IntSize.Zero)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .onGloballyPositioned { coords ->
                                                anchorSizePx = coords.size
                                            }
                                    ) {
                                        var popoverOpen by remember { mutableStateOf(false) }
                                        ActionButton(
                                            icon = if (groupIcon.isNotBlank())
                                                com.eried.eucplanet.ui.settings.groupIconFor(groupIcon)
                                            else Icons.Default.Campaign,
                                            label = groupName.ifBlank { defaultGroupLabel },
                                            enabled = true,
                                            onClick = {
                                                if (groupActions.isNotEmpty()) {
                                                    popoverOpen = true
                                                } else {
                                                    // Empty group used to silently no-op, which
                                                    // looked like a broken tile. Now an explicit
                                                    // Snackbar confirms the tap landed and tells
                                                    // the rider why nothing happened.
                                                    snackbarScope.launch {
                                                        snackbar.showSnackbar(
                                                            getString(
                                                                Res.string.dashboard_group_empty_toast
                                                            )
                                                        )
                                                    }
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                            heightDp = actionHeight
                                        )
                                        if (popoverOpen) {
                                            ActionGroupPopover(
                                                actions = groupActions,
                                                anchorSizePx = anchorSizePx,
                                                onPick = { subKey ->
                                                    viewModel.dispatchActionByName(subKey)
                                                    popoverOpen = false
                                                },
                                                onDismiss = { popoverOpen = false }
                                            )
                                        }
                                    }
                                }
                                else -> {
                                    // Catalog-driven generic action. Dashboard-only
                                    // actions (OPEN_*, unit toggle, alarms-mute,
                                    // reset-trip) need handles the FlicManager
                                    // service doesn't have (navController, snackbar,
                                    // settings writer); those are supplied via the
                                    // ActionUi below. Everything else falls through
                                    // to the shared physical-surface dispatch. This
                                    // is the same ActionUi the service-mode overlay
                                    // builds, so both surfaces fire the full catalog.
                                    val actionSpec = com.eried.eucplanet.data.model.ActionCatalog.byKey(key)
                                    // The splits tile says which of its four states it
                                    // is in, the way Legal ON and the recorder's trip
                                    // count do, since a cycle with no readout is a
                                    // guessing game.
                                    val isSplits = key == "SPEED_SPLITS"
                                    val labelText = when {
                                        isSplits -> stringResource(splitMode.tileLabelRes)
                                        else -> actionSpec?.let { stringResource(it.labelRes) } ?: key
                                    }
                                    val tap: () -> Unit = {
                                        com.eried.eucplanet.data.model.dispatchAction(
                                            key,
                                            ui = object : com.eried.eucplanet.data.model.ActionUi {
                                                override fun openNavigation() = onNavigateToNavigator()
                                                override fun openStudio() = onNavigateToStudio()
                                                override fun openAbout() { showAboutDialog = true }
                                                override fun openService() { showDiagnosticsDialog = true }
                                                override fun openTrips() = onNavigateToRecording()
                                                // Both are right here, so no
                                                // bus hop like the overlay needs.
                                                override fun openWeather() {
                                                    showWeatherFlyout = true
                                                    viewModel.refreshWeather()
                                                }
                                                override fun openCharging() = onNavigateToCharging()
                                                override fun toggleUnits() {
                                                    viewModel.toggleUnits()
                                                    snackbarScope.launch {
                                                        snackbar.showSnackbar(
                                                            getString(Res.string.action_chip_toggle_units)
                                                        )
                                                    }
                                                }
                                                override fun toggleAlarmsMuted() { viewModel.toggleAlarmsMuted() }
                                                override fun cycleSpeedSplits() { viewModel.cycleSpeedSplits() }
                                                override fun resetMetrics() {
                                                    snackbarScope.launch {
                                                        // Always resets the app's trip meter and
                                                        // metric history; the wheel's own odometer
                                                        // only on families with a command for it,
                                                        // so the message says which happened
                                                        // rather than reporting a failure to
                                                        // everyone else.
                                                        val r = viewModel.resetMetrics()
                                                        snackbar.showSnackbar(
                                                            getString(
                                                                if (r.wheelTripCleared)
                                                                    Res.string.action_reset_metrics_wheel_done
                                                                else Res.string.action_reset_metrics_done
                                                            )
                                                        )
                                                    }
                                                }
                                            },
                                            fallback = { viewModel.dispatchActionByName(it) }
                                        )
                                    }
                                    val offlineSafe = key.startsWith("OPEN_") ||
                                            key == "TOGGLE_UNITS" || key == "MUTE_ALARMS" ||
                                            // Resets the app's own counters, so it
                                            // works with no wheel in earshot.
                                            key == "RESET_TRIP" ||
                                            // A settings write; arm it in the hall.
                                            isSplits ||
                                            key.startsWith("MEDIA_") || key == "MUSIC_START"
                                    if (isSplits) {
                                        // Long-press opens its settings, which sit
                                        // far down the Voice tab, like the lock and
                                        // Legal tiles open theirs.
                                        ActionTile(
                                            modifier = Modifier.weight(1f),
                                            icon = actionSpec?.icon ?: Icons.Default.Campaign,
                                            label = labelText,
                                            active = splitMode != com.eried.eucplanet.data.model.AccelSplitMode.OFF,
                                            onClick = tap,
                                            heightDp = actionHeight,
                                            menu = { dismiss ->
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(Res.string.section_accel_splits)) },
                                                    onClick = { dismiss(); onNavigateToSettings(12) }
                                                )
                                            }
                                        )
                                    } else {
                                        // A tile for a feature this phone lacks yet: muted, says so.
                                        val notHere = PlatformFeature.forAction(key)?.available == false
                                        ActionButton(
                                            icon = actionSpec?.icon ?: Icons.Default.Campaign,
                                            label = labelText,
                                            // Reset metrics also greys out with nothing to clear.
                                            enabled = (connectionState == ConnectionState.CONNECTED || offlineSafe) &&
                                                (key != "RESET_TRIP" || metricsResetAvailable),
                                            muted = notHere,
                                            onClick = if (notHere) notYet else tap,
                                            modifier = Modifier.weight(1f),
                                            heightDp = actionHeight
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (rowIdx < buttonRows - 1) Spacer(Modifier.height(8.dp))
            }
            }  // end buttonsBlock

            // Bottom info row: ODO + wheel model + firmware + version (tap for About)
            // (showAboutDialog / showDiagnosticsDialog hoisted to the top of
            // the screen so OPEN_ABOUT action bindings can trigger them.
            // context / versionName / versionRevision are hoisted above.)
            val infoBlock: @Composable () -> Unit = {
            val diagEnabled by com.eried.eucplanet.diagnostics.DiagnosticsLogger.enabled.collectAsState()
            WheelInfoBox(
                odoKm = wheelData.totalDistance,
                distanceUnit = distanceUnit,
                firmwareVersion = firmwareVersion,
                versionName = if (versionRevision > 0) "$versionName-$versionRevision" else versionName,
                diagnosticsActive = diagEnabled,
                onVersionClick = {
                    if (diagEnabled) showDiagnosticsDialog = true
                    else showAboutDialog = true
                },
                // Spotlight only the version (right side), not the whole ODO row.
                versionModifier = Modifier.coachmarkTarget(coachmark, TutorialTarget.VERSION)
            )
            }  // end infoBlock

            // Plain catalog keys from the rider's metric order, minus the
            // composite / custom IDs a micro cell cannot render. Shared by the
            // compact pager and the landscape side grid, which both draw the
            // metrics as thin micro tiles (label + value only).
            val plainMetricKeys = remember(dashboardMetricOrderRaw) {
                val parsed = dashboardMetricOrderRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                val defaults = listOf("BATTERY", "TEMPERATURE", "VOLTAGE", "CURRENT", "LOAD", "TRIP")
                (parsed + defaults).distinct()
                    .filter { !it.contains(":") && it != com.eried.eucplanet.ui.settings.EMPTY_SLOT_KEY }
                    .take(6)
            }
            val microChargingAccent = MaterialTheme.appColors.chargingAccent
            val microTripAccent = MaterialTheme.appColors.statusGood
            val microDefaultAccent = MaterialTheme.appColors.tileLabel
            val microAccentFor: (String) -> Color = { key ->
                when (key) {
                    "BATTERY" -> battColor
                    "TEMPERATURE" -> tempColor
                    "VOLTAGE" -> metricVoltageColor
                    "CURRENT" ->
                        if (live && wheelData.current < -0.2f) microChargingAccent
                        else metricVoltageColor
                    "LOAD" -> loadColor
                    "TRIP" -> microTripAccent
                    else -> microDefaultAccent
                }
            }
            val microTileFor: @Composable (String, Modifier) -> Unit = { key, mod ->
                MicroMetricTile(
                    label = com.eried.eucplanet.ui.settings.metricChipLabel(key, short = true),
                    value = displayValueFor(key),
                    accent = microAccentFor(key),
                    modifier = mod,
                    onClick = {
                        if (key == "BATTERY") onNavigateToCharging()
                        else if (key == "TRIP_METER") onNavigateToTripMeter()
                        else onNavigateToMetric(key)
                    }
                )
            }

            // Portrait: dial on top (absorbs slack), then metrics, buttons, odo
            // stacked. Landscape: thin metric grid (2 x 3) on the left, dial in
            // the middle, compact buttons (2 x 3) on the right. Compact (cover):
            // dial plus the swipeable buttons / metrics pager.
            if (tinyScreen) {
                // Cover screen: speedo absorbs the slack; below it ONE swipe
                // area the rider pages sideways: page 0 = the six buttons
                // (default), page 1 = all six metrics as 3 x 2 micro tiles
                // (label + value only, no corner stats). Stacking both blocks
                // squeezed the dial to a coin on the near-square panel.
                // Composite / custom tile IDs are skipped: a micro cell can
                // only render a plain catalog value.
                speedoBlock(Modifier.fillMaxWidth().weight(1f, fill = true))
                Spacer(Modifier.height(4.dp))
                val coverPager = androidx.compose.foundation.pager.rememberPagerState(
                    initialPage = 0, pageCount = { 2 }
                )
                androidx.compose.foundation.pager.HorizontalPager(
                    state = coverPager,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(118.dp)
                        // Cover lens cutout: keep the chosen lower corner
                        // empty, the lenses sit over the panel there and no
                        // API reports their area.
                        .padding(
                            start = if (coverCameraCutout == "LEFT") advancedVars.coverCutoutInsetDp.dp else 0.dp,
                            end = if (coverCameraCutout == "RIGHT") advancedVars.coverCutoutInsetDp.dp else 0.dp
                        )
                ) { page ->
                    if (page == 0) {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.Center
                        ) { buttonsBlock(null) }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.Center
                        ) {
                            // Same cell size as the buttons page so the two
                            // pager pages mirror each other.
                            for (microRow in 0 until 2) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().height(55.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    for (microCol in 0 until 3) {
                                        val key = plainMetricKeys.getOrNull(microRow * 3 + microCol)
                                        if (key == null) {
                                            Box(modifier = Modifier.weight(1f))
                                            continue
                                        }
                                        microTileFor(key, Modifier.weight(1f))
                                    }
                                }
                                if (microRow == 0) Spacer(Modifier.height(8.dp))
                            }
                        }
                    }
                }
                // Two-dot indicator so the metrics page is discoverable.
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    repeat(2) { i ->
                        Box(
                            Modifier
                                .padding(horizontal = 3.dp)
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(
                                    if (coverPager.currentPage == i) MaterialTheme.appColors.textSecondary
                                    else MaterialTheme.appColors.tileLabel.copy(alpha = 0.35f)
                                )
                        )
                    }
                }
            } else if (landscape) {
                // One shared row height so the metric cells and the buttons
                // are the exact same size, all three rows fill the column
                // height with no scrolling, and the odo line still fits under
                // the buttons.
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val rowGap = 8.dp
                    val infoReserve = 34.dp
                    val rowH = (maxHeight - infoReserve - rowGap * 2) / 3
                    // The two side columns, ordered by the Mirror landscape
                    // setting: metrics lead by default, buttons lead mirrored
                    // (left-hand mounts).
                    val metricsColumn: @Composable RowScope.() -> Unit = {
                        Column(
                            modifier = Modifier.weight(0.28f).fillMaxHeight(),
                            verticalArrangement = Arrangement.Center
                        ) {
                            for (microRow in 0 until 3) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().height(rowH),
                                    horizontalArrangement = Arrangement.spacedBy(rowGap)
                                ) {
                                    for (microCol in 0 until 2) {
                                        val key = plainMetricKeys.getOrNull(microRow * 2 + microCol)
                                        if (key == null) {
                                            Box(modifier = Modifier.weight(1f))
                                            continue
                                        }
                                        microTileFor(key, Modifier.weight(1f))
                                    }
                                }
                                if (microRow < 2) Spacer(Modifier.height(rowGap))
                            }
                            Spacer(Modifier.height(6.dp))
                            infoBlock()
                        }
                    }
                    val buttonsColumn: @Composable RowScope.() -> Unit = {
                        Column(
                            modifier = Modifier.weight(0.28f).fillMaxHeight(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            buttonsBlock(rowH.value.toInt())
                        }
                    }
                    Row(modifier = Modifier.fillMaxSize()) {
                        if (landscapeMirrored) buttonsColumn() else metricsColumn()
                        // Identical gaps on both sides of the dial; the small
                        // inner padding keeps the dial's corner glyphs off the
                        // neighbouring columns.
                        Spacer(Modifier.width(12.dp))
                        speedoBlock(
                            Modifier
                                .weight(0.42f)
                                .fillMaxHeight()
                                .padding(horizontal = 6.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        if (landscapeMirrored) metricsColumn() else buttonsColumn()
                    }
                }
            } else {
                speedoBlock(Modifier.fillMaxWidth().weight(1f, fill = true))
                Spacer(Modifier.height(16.dp))
                metricsBlock()
                Spacer(Modifier.height(14.dp))
                buttonsBlock(null)
                Spacer(Modifier.height(12.dp))
                infoBlock()
            }

            if (showDiagnosticsDialog) {
                host.DiagnosticsDialog(
                    onDismiss = { showDiagnosticsDialog = false }
                )
            }

            // Custom-tile text-display dialog. NONE-action tiles with a
            // non-blank text show their full note in a read-only text box
            // so the rider can read content longer than the truncated
            // tile face. Same dismiss/confirm shape as the QR dialog
            // below so the two interactions feel like siblings.
            showTextForTile?.let { textTile ->
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { showTextForTile = null },
                    shape = RoundedCornerShape(12.dp),
                    confirmButton = {
                        androidx.compose.material3.TextButton(
                            onClick = { showTextForTile = null },
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(stringResource(Res.string.action_ok)) }
                    },
                    text = {
                        androidx.compose.material3.OutlinedTextField(
                            value = textTile.text,
                            onValueChange = {},
                            readOnly = true,
                            // Allow multi-line; no maxLines cap so the
                            // whole note is visible, the dialog grows
                            // with content (Material caps the dialog
                            // height itself so it can't run off-screen).
                            modifier = Modifier.fillMaxWidth(),
                            colors = themedFieldColors(),
                        )
                    }
                )
            }

            // Custom-tile SHOW_QR action: render the URL as a centred QR
            // code in an AlertDialog so the rider can quickly hand the
            // phone to a friend or scan it themselves with a separate
            // device. Dismiss-on-outside-tap keeps it lightweight.
            showQrForTile?.let { qrTile ->
                val raw = qrTile.url.trim()
                val display = if (raw.contains("://")) raw else "https://$raw"
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { showQrForTile = null },
                    shape = RoundedCornerShape(12.dp),
                    confirmButton = {
                        androidx.compose.material3.TextButton(
                            onClick = { showQrForTile = null },
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(stringResource(Res.string.action_ok)) }
                    },
                    // Title only renders when the rider gave the tile a label;
                    // we never leak the raw URL into the dialog header so the
                    // QR is the only thing competing for attention.
                    title = if (qrTile.text.isNotBlank()) {
                        { Text(qrTile.text) }
                    } else null,
                    text = {
                        host.QrCode(content = display, sizeDp = 240)
                    }
                )
            }

            if (showSourcesSheet) {
                host.DataSourcesSheet(
                    speedUnit = speedUnit,
                    onDismiss = { showSourcesSheet = false }
                )
            }

            if (showAboutDialog) {
                val licenseText = remember {
                    try {
                        val raw = host.licenseText()
                        // LICENSE files are hard-wrapped at ~78 columns, which
                        // renders as ragged lines on a phone. Re-flow each
                        // paragraph into a single line (collapse single \n to
                        // space) while keeping blank-line paragraph breaks.
                        raw.split(Regex("\\r?\\n\\s*\\r?\\n"))
                            .joinToString("\n\n") { paragraph ->
                                paragraph
                                    .replace(Regex("\\r?\\n"), " ")
                                    .replace(Regex(" +"), " ")
                                    .trim()
                            }
                    } catch (_: Exception) { "" }
                }
                var logoPressed by remember { mutableStateOf(false) }
                val logoAlpha by animateFloatAsState(
                    targetValue = if (logoPressed) 0.55f else 1f,
                    animationSpec = tween(durationMillis = 200),
                    label = "logoHoldAlpha"
                )
                Dialog(
                    onDismissRequest = { showAboutDialog = false },
                    properties = DialogProperties(usePlatformDefaultWidth = false)
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth(0.95f)
                            .heightIn(max = 820.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                      // Wrapper Box so the debug-build stamp below can float
                      // above every tab's content.
                      Box(modifier = Modifier.fillMaxSize()) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(96.dp)
                                    .clip(CircleShape)
                                    .background(host.appLogoBackground())
                                    .align(Alignment.CenterHorizontally)
                                    .alpha(logoAlpha)
                                    .pointerInput(Unit) {
                                        awaitEachGesture {
                                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                                            logoPressed = true
                                            val pointerId = firstDown.id
                                            val deadline = System.currentTimeMillis() + 3000L
                                            // Poll pointer events while bounding each wait by the
                                            // remaining time. Three exit conditions:
                                            //  - 3s elapses with the finger still down inside the
                                            //    logo bounds  -> trigger Service Mode
                                            //  - user lifts the finger early                 -> abort
                                            //  - user drags the finger off the logo          -> abort
                                            var triggered = false
                                            while (true) {
                                                val remaining = deadline - System.currentTimeMillis()
                                                if (remaining <= 0L) {
                                                    triggered = true
                                                    break
                                                }
                                                val event = withTimeoutOrNull(remaining) {
                                                    awaitPointerEvent()
                                                }
                                                if (event == null) {
                                                    // No further event in the remaining window:
                                                    // the user is still pressing, so this is a
                                                    // successful hold.
                                                    triggered = true
                                                    break
                                                }
                                                val change = event.changes.firstOrNull { it.id == pointerId }
                                                if (change == null || !change.pressed) {
                                                    // Lifted (or another pointer took over).
                                                    break
                                                }
                                                val pos = change.position
                                                if (pos.x !in 0f..size.width.toFloat() ||
                                                    pos.y !in 0f..size.height.toFloat()
                                                ) {
                                                    // Dragged outside the logo circle.
                                                    break
                                                }
                                            }
                                            logoPressed = false
                                            if (triggered) {
                                                showDiagnosticsConfirm = true
                                            }
                                        }
                                    }
                            ) {
                                host.AppLogo(Modifier.fillMaxSize())
                            }
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "EUC Planet",
                                style = MaterialTheme.typography.headlineMedium,
                                modifier = Modifier.align(Alignment.CenterHorizontally)
                            )
                            Text(
                                buildString {
                                    append("v")
                                    append(versionName)
                                    if (versionRevision > 0) {
                                        append("-")
                                        append(versionRevision)
                                    }
                                    // Branch tag, baked in at build time. Hidden
                                    // for main / detached HEAD / unknown.
                                    val branch = host.gitBranch
                                    if (branch.isNotEmpty() && branch != "main" && branch != "HEAD") {
                                        append(" (")
                                        append(branch)
                                        append(")")
                                    }
                                    append(" · ")
                                    append(host.buildStamp)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.CenterHorizontally)
                            )
                            Text(
                                "eucplanet.ried.no",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .clickable { host.openUrl("https://eucplanet.ried.no") }
                            )
                            // The iPhone's crash log, for a tester to send (DashboardHost.hasCrashLog).
                            val hasCrashLog = remember { host.hasCrashLog() }
                            if (hasCrashLog) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    stringResource(Res.string.about_share_crash),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.appColors.link,
                                    modifier = Modifier
                                        .align(Alignment.CenterHorizontally)
                                        .clickable { host.shareCrashLog() }
                                        .padding(8.dp)
                                )
                            }
                            Spacer(Modifier.height(16.dp))

                            Text(
                                "A no-nonsense, open-source app for electric unicycles.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.CenterHorizontally)
                            )

                            Spacer(Modifier.height(12.dp))

                            var aboutTab by remember { mutableStateOf(0) }
                            TabRow(
                                selectedTabIndex = aboutTab,
                                containerColor = MaterialTheme.colorScheme.surface
                            ) {
                                // Material 3 Tab applies internal horizontal
                                // padding around the text slot; with the count
                                // suffix the slot measures narrower than the
                                // text and clips on the right even when the
                                // tab visually has room. wrapContentWidth with
                                // unbounded = true lets the Text report its
                                // intrinsic width so the label renders fully.
                                val unbounded = Modifier.wrapContentWidth(unbounded = true)
                                Tab(
                                    selected = aboutTab == 0,
                                    onClick = { aboutTab = 0 },
                                    text = {
                                        Text(
                                            stringResource(Res.string.about_thanks),
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = unbounded
                                        )
                                    }
                                )
                                Tab(
                                    selected = aboutTab == 1,
                                    onClick = { aboutTab = 1 },
                                    text = {
                                        Text(
                                            stringResource(Res.string.about_license),
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = unbounded
                                        )
                                    }
                                )
                            }

                            Box(modifier = Modifier.weight(1f).padding(top = 12.dp)) {
                                when (aboutTab) {
                                    0 -> {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .verticalScroll(rememberScrollState())
                                                    .padding(10.dp)
                                            ) {
                                                Row {
                                                    Text(
                                                        "Made by ",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                    Text(
                                                        "Erwin Ried",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.clickable {
                                                            host.openUrl("https://ried.no")
                                                        }
                                                    )
                                                    Text(
                                                        " in Norway",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                Spacer(Modifier.height(10.dp))
                                                Text(
                                                    stringResource(Res.string.about_thanks_body),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Spacer(Modifier.height(12.dp))
                                                androidx.compose.material3.HorizontalDivider(
                                                    color = MaterialTheme.appColors.divider.copy(alpha = 0.4f),
                                                    thickness = 1.dp
                                                )
                                                Spacer(Modifier.height(10.dp))
                                                Text(
                                                    "Thanks to:",
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                Spacer(Modifier.height(6.dp))
                                                // Credits table. Two columns, name on the left,
                                                // why on the right, no headers since the format
                                                // is self-evident. Hardcoded English because the
                                                // entries are proper nouns + short context.
                                                val credits = listOf(
                                                    "Gio (Wheel In Motion)" to "Promotion, suggestions and P6 testing. Stitched scalp, intact enthusiasm.",
                                                    "FlyboyEUC (Adam)" to "Mten3, E20 and EX30 testing.",
                                                    "Soolek" to "KS-16X testing.",
                                                    "Jonathan Wiesner" to "LeaperKim Lynx S testing.",
                                                    "Felix K" to "LeaperKim Oryx testing.",
                                                    "Bearkat713" to "Motoeye E6 testing.",
                                                    "PhilDaintree" to "KS-18XL testing and the BLE captures behind the KingSong lock and horn.",
                                                    "elektro-NIK" to "Garmin watch testing across nine builds, with the logs that pinned the pacing bug.",
                                                    "jeronimo701" to "KingSong S22 report and patch that led to battery percent from voltage.",
                                                    "jforssblad" to "NOSFET Aeon cell-voltage testing.",
                                                    "Dubardo" to "Odometer-in-trip bug report.",
                                                    "Amoenus" to "NOSFET compatibility.",
                                                    "Reimus" to "Sherman Max compatibility.",
                                                    "ZiraiMode" to "The Wear OS map: tile streaming from the phone and the watch-side drawing.",
                                                    "Klaus" to "InMotion V6 testing: tilt-back and the bigger watch layout. TPMS research on a lab power supply, and the ride logs behind the tire cap fix.",
                                                    "Ilya Shkolnik" to "Advice and help, and maintains DarknessBot.",
                                                    "InMotion" to "For making my awesome V14."
                                                )
                                                val dividerColor = MaterialTheme.appColors.divider.copy(alpha = 0.2f)
                                                credits.forEachIndexed { idx, (name, why) ->
                                                    if (idx > 0) {
                                                        androidx.compose.material3.HorizontalDivider(
                                                            color = dividerColor,
                                                            thickness = 0.5.dp
                                                        )
                                                    }
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(vertical = 6.dp)
                                                    ) {
                                                        Text(
                                                            name,
                                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                                fontWeight = FontWeight.SemiBold
                                                            ),
                                                            modifier = Modifier.weight(0.42f),
                                                            color = MaterialTheme.colorScheme.onSurface
                                                        )
                                                        Spacer(Modifier.width(8.dp))
                                                        Text(
                                                            why,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            modifier = Modifier.weight(0.58f),
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                }
                                                Spacer(Modifier.height(14.dp))
                                                androidx.compose.material3.HorizontalDivider(
                                                    color = MaterialTheme.appColors.divider.copy(alpha = 0.4f),
                                                    thickness = 1.dp
                                                )
                                                Spacer(Modifier.height(10.dp))
                                                Text(
                                                    "Resources & libraries:",
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                Spacer(Modifier.height(6.dp))
                                                val resources = listOf(
                                                    "WheelLog community, wheel protocols" to "Wheellog/wheellog.android, GPLv3. Public reverse-engineering of the EUC BLE protocols, used as the reference for the KingSong, Begode, Veteran, Ninebot and InMotion adapters. The implementation here is original; no WheelLog code is reused.",
                                                    "BigSoundBank, engine recordings" to "Joseph SARDIN. CC0 / public domain. The recorded engines in the Motor sound generator (V8 Cobra, V-twin Ducati, Inline-4 city car, diesel truck, small dirt bike, steam locomotive, broken exhaust, and the hidden quad, tractor, lawn mower and big diesel). The V12 is an Aston Martin Vanquish from the Internet Archive, public domain.",
                                                    "Jetpack Compose, Material 3" to "Google. Apache 2.0. UI toolkit and design system.",
                                                    "Room, WorkManager, Navigation" to "Google. Apache 2.0. Persistence, background jobs, navigation graph.",
                                                    "Koin" to "Kotzilla. Apache 2.0. Dependency injection.",
                                                    "Kotlin & coroutines" to "JetBrains. Apache 2.0. Language and structured concurrency.",
                                                    "Flic2 SDK" to "Shortcut Labs. Used for hardware Flic button integration.",
                                                    "Play services (location, wearable)" to "Google. Apache 2.0. GPS and watch companion data layer.",
                                                    "OpenStreetMap contributors" to "openstreetmap.org/copyright. ODbL. The map data under every layer in the app, surveyed and drawn by people who did it for nothing.",
                                                    "CyclOSM" to "cyclosm.org. Cycle and trail style, tiles served by OpenStreetMap France on donated hardware.",
                                                    "OpenTopoMap" to "opentopomap.org. CC-BY-SA. Topographic style with contours.",
                                                    "Humanitarian OSM Team" to "hotosm.org. HOT style, tiles served by OpenStreetMap France.",
                                                    "CARTO" to "carto.com/attributions. The Voyager and Dark basemaps.",
                                                    "Esri" to "Esri, Maxar, Earthstar Geographics. World Imagery satellite tiles.",
                                                    "Leaflet" to "leafletjs.com. BSD-2. The map component every in-app map is drawn with.",
                                                    "FOSSGIS" to "fossgis.de. The public Valhalla and OSRM routing servers.",
                                                    "BRouter" to "brouter.de. MIT. Offline routing.",
                                                    "Protomaps" to "protomaps.com. The OpenStreetMap build the offline maps come from."
                                                )
                                                resources.forEachIndexed { idx, (name, why) ->
                                                    if (idx > 0) {
                                                        androidx.compose.material3.HorizontalDivider(
                                                            color = dividerColor,
                                                            thickness = 0.5.dp
                                                        )
                                                    }
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(vertical = 6.dp)
                                                    ) {
                                                        Text(
                                                            name,
                                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                                fontWeight = FontWeight.SemiBold
                                                            ),
                                                            modifier = Modifier.weight(0.42f),
                                                            color = MaterialTheme.colorScheme.onSurface
                                                        )
                                                        Spacer(Modifier.width(8.dp))
                                                        Text(
                                                            why,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            modifier = Modifier.weight(0.58f),
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    1 -> {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                        ) {
                                            Text(
                                                if (licenseText.isNotBlank()) licenseText else "--",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                textAlign = androidx.compose.ui.text.style.TextAlign.Justify,
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .verticalScroll(rememberScrollState())
                                                    .padding(10.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = { showAboutDialog = false }, shape = RoundedCornerShape(12.dp)) {
                                    Text(stringResource(Res.string.action_ok))
                                }
                            }
                        }
                        if (host.isDebugBuild) {
                            // "DEV" stamped giant over the About panel for
                            // debug builds -- shorter than "DEBUG" so we can
                            // make it BIGGER without wrapping on a phone-
                            // width dialog. 40 % alpha so it doesn't obscure
                            // the text underneath.
                            Text(
                                "DEV",
                                fontSize = 180.sp,
                                fontWeight = FontWeight.Black,
                                color = Color.Red.copy(alpha = 0.40f),
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }
                      }  // Box (debug-overlay wrapper)
                    }
                }
                if (showDiagnosticsConfirm) {
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { showDiagnosticsConfirm = false },
                        shape = RoundedCornerShape(12.dp),
                        title = { Text(stringResource(Res.string.service_mode_title)) },
                        text = {
                            Column {
                                Text(
                                    stringResource(Res.string.service_mode_caution),
                                    color = MaterialTheme.appColors.statusDanger,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    stringResource(Res.string.service_mode_purpose),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    stringResource(Res.string.service_mode_recording),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(12.dp))
                                val linkText = stringResource(Res.string.service_mode_link)
                                val urlPart = "eucplanet.ried.no/service"
                                val linkColor = MaterialTheme.colorScheme.primary
                                val annotated = buildAnnotatedString {
                                    val idx = linkText.indexOf(urlPart)
                                    if (idx >= 0) {
                                        append(linkText.substring(0, idx))
                                        withLink(
                                            LinkAnnotation.Url(
                                                url = "https://$urlPart",
                                                styles = TextLinkStyles(
                                                    style = SpanStyle(
                                                        color = linkColor,
                                                        textDecoration = TextDecoration.Underline
                                                    )
                                                )
                                            )
                                        ) { append(urlPart) }
                                        append(linkText.substring(idx + urlPart.length))
                                    } else {
                                        append(linkText)
                                    }
                                }
                                Text(
                                    annotated,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showDiagnosticsConfirm = false
                                com.eried.eucplanet.diagnostics.DiagnosticsLogger.enable()
                                showAboutDialog = false
                                showDiagnosticsDialog = true
                            }, shape = RoundedCornerShape(12.dp)) { Text(stringResource(Res.string.service_mode_enter)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { showDiagnosticsConfirm = false }, shape = RoundedCornerShape(12.dp)) {
                                Text(stringResource(Res.string.action_cancel))
                            }
                        }
                    )
                }
            }
            }  // close inner Column (dashboard content)
        }
    }

        // Welcome tour overlay -- drawn last so it sits above the dashboard
        // (and the top bar) and can spotlight any element by its bounds.
        val wizardVoiceOn by viewModel.voicePeriodicEnabled.collectAsState()
        // Dev-only wizard tools (branch builds): reuse the Cloud-settings folder
        // picker + restore dialog so there is one implementation.
        val wizardBackupFolderSet by viewModel.backupFolderSet.collectAsState()
        val wizardHasSettingsBackup by viewModel.hasSettingsBackup.collectAsState()
        val wizardDropboxLinked by viewModel.dropboxLinked.collectAsState()
        val wizardSyncRunning by viewModel.syncRunning.collectAsState()
        val wizardLeaderboardsJoined by viewModel.leaderboardsJoined.collectAsState()
        var showWizardRestore by remember { mutableStateOf(false) }
        val wizardPickFolder = host.rememberFolderPicker { uri -> viewModel.setBackupFolder(uri) }
        androidx.compose.animation.AnimatedVisibility(
            visible = showWeatherFlyout && weatherSettings.enabled,
            enter = androidx.compose.animation.scaleIn(
                initialScale = 0.92f,
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
            ) + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.scaleOut(
                targetScale = 0.92f,
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
            ) + androidx.compose.animation.fadeOut(),
        ) {
            val winH = weatherWindowOverride ?: weatherSettings.windowHours
            val nowMs = System.currentTimeMillis()
            val baseHours = if (weatherUseDest) weatherDestHours else weatherHours
            val altBase = if (weatherUseDest) weatherHours else emptyList()
            val sliced = baseHours.filter {
                it.timeMs >= nowMs - 3_600_000L && it.timeMs <= nowMs + winH * 3_600_000L
            }
            val slicedAlt = altBase.filter {
                it.timeMs >= nowMs - 3_600_000L && it.timeMs <= nowMs + winH * 3_600_000L
            }
            // Light modal: the app darkens a touch behind the panel and a tap
            // anywhere outside dismisses it, so the panel needs no X.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.appColors.scrim.copy(alpha = 0.30f))
                    .clickable(
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null
                    ) { showWeatherFlyout = false }
                    .statusBarsPadding()
            ) {
                WeatherFlyout(
                    hours = sliced,
                    altHours = slicedAlt,
                    windowHours = winH,
                    tempF = weatherUnits.first,
                    windMph = weatherUnits.second,
                    refreshing = weatherRefreshing,
                    error = weatherError,
                    updatedAgoMin = weatherFetchedAt?.let { ((nowMs - it) / 60_000L).toInt() },
                    place = weatherPlace,
                    destName = weatherDest?.name,
                    usingDest = weatherUseDest,
                    onToggleSource = { viewModel.toggleWeatherSource() },
                    startExpanded = weatherSettings.openExpanded,
                    onRefresh = { viewModel.refreshWeather(force = true) },
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                )
            }
        }
        if (showWelcomeTour) {
            WelcomeTutorialOverlay(
                state = coachmark,
                onVoiceToggle = { on -> viewModel.setAllVoiceAnnouncements(on) },
                // Reflect the real voice state so the switch can't show "off"
                // while announcements are actually on.
                voiceCurrentlyOn = wizardVoiceOn,
                wearOsWatches = host.wearOsWatches,
                isDev = host.isDevBuild,
                onSetBackupFolder = { wizardPickFolder() },
                dropboxLinked = wizardDropboxLinked,
                onLinkDropbox = { host.linkDropbox() },
                backupFolderSet = wizardBackupFolderSet,
                hasSettingsBackup = wizardHasSettingsBackup,
                onRestoreSettings = { showWizardRestore = true },
                onJoinLeaderboards = { viewModel.joinLeaderboards() },
                leaderboardsJoined = wizardLeaderboardsJoined,
                onSyncTrips = { viewModel.syncAllTrips() },
                syncRunning = wizardSyncRunning,
            ) {
                viewModel.markWelcomeTutorialSeen()
                tourDismissed = true
            }
        }
        if (showWizardRestore) {
            com.eried.eucplanet.ui.settings.RestorePickerDialog(
                onDismiss = { showWizardRestore = false },
                loadEntries = { viewModel.listSettingsBackups() },
                onPicked = { entry ->
                    showWizardRestore = false
                    if (entry.isFactory) viewModel.restoreFactoryDefaults()
                    else viewModel.restoreSettingsFrom(entry.fileName)
                },
            )
        }
        }  // close CompositionLocalProvider
    }
}

/**
 * The plain speed number of the NUMBER speedometer style. Its own composable so
 * that the gliding [speed] recomposes these few lines and nothing around them,
 * and only when the digits or the colour tier actually change.
 */
@Composable
private fun SpeedNumber(
    speed: () -> Float,
    gaugeMax: Float,
    speedUnit: String,
    showColorBand: Boolean,
    orangePct: Int,
    redPct: Int,
    fontSize: androidx.compose.ui.unit.TextUnit,
    modifier: Modifier = Modifier,
) {
    val text by remember(speed, speedUnit) {
        androidx.compose.runtime.derivedStateOf {
            "%.0f".format(com.eried.eucplanet.util.Units.speed(speed(), speedUnit))
        }
    }
    // 0 safe, 1 approaching, 2 over: the same rule as the dial, band tiers win
    // when the band is on.
    val tier by remember(speed, gaugeMax, showColorBand, orangePct, redPct) {
        androidx.compose.runtime.derivedStateOf {
            val frac = (speed() / gaugeMax).coerceIn(0f, 1f)
            when {
                showColorBand && frac >= redPct / 100f -> 2
                showColorBand && frac >= orangePct / 100f -> 1
                else -> 0
            }
        }
    }
    Text(
        text = text,
        color = when (tier) {
            2 -> MaterialTheme.appColors.gaugeDanger
            1 -> MaterialTheme.appColors.statusWarn
            else -> MaterialTheme.appColors.gaugeFill
        },
        fontSize = fontSize,
        fontWeight = FontWeight.Bold,
        modifier = modifier,
    )
}
