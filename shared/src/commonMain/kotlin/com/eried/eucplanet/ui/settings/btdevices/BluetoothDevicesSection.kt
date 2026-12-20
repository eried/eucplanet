package com.eried.eucplanet.ui.settings.btdevices

import com.eried.eucplanet.data.model.knownWheels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eried.eucplanet.ble.WheelFamily
import com.eried.eucplanet.resources.Res
import com.eried.eucplanet.resources.bt_devices_add_wheel
import com.eried.eucplanet.resources.bt_devices_auto
import com.eried.eucplanet.resources.bt_devices_away
import com.eried.eucplanet.resources.bt_devices_connect_as
import com.eried.eucplanet.resources.bt_devices_glasses
import com.eried.eucplanet.resources.bt_devices_forget_title
import com.eried.eucplanet.resources.flic_forget_body
import com.eried.eucplanet.resources.disconnect
import com.eried.eucplanet.resources.action_cancel
import com.eried.eucplanet.resources.bt_devices_in_range
import com.eried.eucplanet.resources.bt_devices_manual
import com.eried.eucplanet.resources.bt_devices_others
import com.eried.eucplanet.resources.tpms_family_ly
import com.eried.eucplanet.resources.bt_devices_wheels
import com.eried.eucplanet.resources.connection_connected
import com.eried.eucplanet.resources.lockdown_connect
import com.eried.eucplanet.resources.section_flic_buttons
import com.eried.eucplanet.resources.section_tpms
import com.eried.eucplanet.resources.studio_element_radar
import com.eried.eucplanet.resources.tpms_forget
import com.eried.eucplanet.resources.trip_chart_legend_gps
import com.eried.eucplanet.resources.nav_ocm_address
import com.eried.eucplanet.resources.bt_devices_added
import com.eried.eucplanet.resources.bt_devices_presses
import com.eried.eucplanet.resources.bt_devices_last_connected
import com.eried.eucplanet.resources.bt_devices_serial
import com.eried.eucplanet.resources.bt_devices_firmware
import com.eried.eucplanet.resources.recording_stat_trips
import com.eried.eucplanet.resources.recording_stat_distance
import com.eried.eucplanet.resources.lockdown_vehicle_model
import com.eried.eucplanet.resources.charging_cells_count
import com.eried.eucplanet.resources.battery_capacity_label
import com.eried.eucplanet.resources.units_pressure
import com.eried.eucplanet.resources.metric_temperature
import com.eried.eucplanet.resources.metric_battery
import com.eried.eucplanet.resources.sources_last_update
import com.eried.eucplanet.resources.metric_chip_gps_accuracy
import com.eried.eucplanet.resources.sources_fresh_just_now
import com.eried.eucplanet.resources.sources_fresh_seconds_fmt
import com.eried.eucplanet.resources.sources_fresh_minutes_fmt
import com.eried.eucplanet.resources.sources_fresh_hours_fmt
import com.eried.eucplanet.util.Units
import com.eried.eucplanet.platform.formatMediumDateShortTime
import androidx.compose.runtime.LaunchedEffect
import kotlin.math.roundToInt
import com.eried.eucplanet.ui.settings.LeftAlignedScanButton
import com.eried.eucplanet.ui.theme.appColors
import org.jetbrains.compose.resources.stringResource

/**
 * The Bluetooth devices list (Settings, Advanced): every device the app
 * links over Bluetooth, its state as an icon, and for a wheel a menu to
 * connect it, pick its protocol, or forget it.
 */
@Composable
fun BluetoothDevicesSection(viewModel: BluetoothDevicesViewModel, onAddWheel: () -> Unit) {
    val settings by viewModel.settings.collectAsState()
    val links by viewModel.links.collectAsState()
    val nearby by viewModel.nearby.collectAsState()
    val models by viewModel.wheelModels.collectAsState()
    DisposableEffect(viewModel) {
        viewModel.startNearby()
        onDispose { viewModel.stopNearby() }
    }
    val devices = buildBtDevices(
        settings, links, nearby,
        capFamily = stringResource(Res.string.tpms_family_ly),
        radarLabel = stringResource(Res.string.studio_element_radar),
        gpsLabel = stringResource(Res.string.trip_chart_legend_gps),
        glassesLabel = stringResource(Res.string.bt_devices_glasses),
        models = models,
    )
    // Forget always asks first: a forgotten wheel loses its protocol, a cap or button its pairing.
    var forgetting by remember { mutableStateOf<BtRow?>(null) }
    forgetting?.let { row ->
        ForgetDialog(row.name, onConfirm = { viewModel.forget(row); forgetting = null },
            onDismiss = { forgetting = null })
    }
    var open by remember { mutableStateOf<BtRow?>(null) }
    // Rows rebuild as states change; the sheet follows the row with the same address.
    val all = devices.wheels + devices.tyreSensors + devices.flicButtons + devices.others
    open?.let { picked ->
        val row = all.firstOrNull { it.address == picked.address && it.kind == picked.kind } ?: picked
        val details = rememberBtDetails(row, viewModel, settings)
        BtDeviceDialog(
            row = row,
            details = details,
            onDismiss = { open = null },
            onConnect = when (row.kind) {
                BtKind.WHEEL -> ({ open = null; viewModel.connect(row.address, row.nameOrNull()) })
                BtKind.RADAR, BtKind.GPS -> ({ viewModel.connectAccessory(row.kind) })
                else -> null
            },
            onDisconnect = if (row.kind == BtKind.WHEEL || row.kind == BtKind.RADAR || row.kind == BtKind.GPS) {
                { viewModel.disconnectAccessory(row.kind) }
            } else null,
            onProtocol = if (row.kind == BtKind.WHEEL) {
                { f -> viewModel.setProtocol(row.address, row.nameOrNull(), f) }
            } else null,
            autoLabel = wheelFamilyForNameLabel(row),
            onForget = { open = null; forgetting = row },
        )
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val tappable: @Composable (BtRow) -> Unit = { row ->
            BtRowContent(row, Modifier.clickable { open = row })
        }
        BtGroup(stringResource(Res.string.bt_devices_wheels), devices.wheels, tappable)
        LeftAlignedScanButton(
            label = stringResource(Res.string.bt_devices_add_wheel),
            leadingIcon = Icons.Default.Add,
            onClick = onAddWheel,
        )
        BtGroup(stringResource(Res.string.section_tpms), devices.tyreSensors, tappable)
        BtGroup(stringResource(Res.string.section_flic_buttons), devices.flicButtons, tappable)
        BtGroup(stringResource(Res.string.bt_devices_others), devices.others, tappable)
    }
}

/** A row's name when it has one of its own; an address-only wheel has none. */
private fun BtRow.nameOrNull(): String? = name.takeIf { it != address }

@Composable
private fun BtGroup(title: String, rows: List<BtRow>, row: @Composable (BtRow) -> Unit) {
    if (rows.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            title.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp, color = MaterialTheme.appColors.textSecondary,
        )
        Column(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.appColors.surfaceVariant, RoundedCornerShape(12.dp))
        ) {
            rows.forEachIndexed { i, r ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.appColors.divider)
                row(r)
            }
        }
    }
}

@Composable
private fun BtRowContent(row: BtRow, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(row.name, color = MaterialTheme.appColors.textPrimary, fontSize = 15.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (row.detail.isNotEmpty() || row.protocol != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (row.protocol != null) {
                        Text(
                            stringResource(Res.string.bt_devices_manual),
                            fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.appColors.onPrimary,
                            modifier = Modifier
                                .background(MaterialTheme.appColors.primary, RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(row.detail, fontSize = 12.sp, color = MaterialTheme.appColors.textSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        StatusIcon(row.status)
    }
}

@Composable
internal fun StatusIcon(status: BtStatus) {
    val (icon, tint, label) = when (status) {
        BtStatus.CONNECTED -> Triple(Icons.Default.BluetoothConnected, MaterialTheme.appColors.statusGood,
            stringResource(Res.string.connection_connected))
        BtStatus.IN_RANGE -> Triple(Icons.Default.Bluetooth, MaterialTheme.appColors.primary,
            stringResource(Res.string.bt_devices_in_range))
        BtStatus.AWAY -> Triple(Icons.Default.BluetoothDisabled, MaterialTheme.appColors.textDisabled,
            stringResource(Res.string.bt_devices_away))
    }
    Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
}

@Composable
private fun ForgetDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.appColors.dialog,
        titleContentColor = MaterialTheme.appColors.textPrimary,
        textContentColor = MaterialTheme.appColors.textSecondary,
        title = { Text(stringResource(Res.string.bt_devices_forget_title)) },
        text = { Text(stringResource(Res.string.flic_forget_body, name)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(Res.string.tpms_forget), color = MaterialTheme.appColors.statusDanger)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(Res.string.action_cancel), color = MaterialTheme.appColors.textPrimary)
            }
        },
    )
}

/** What is known about [row], label and value, in the rider's units. */
@Composable
private fun rememberBtDetails(
    row: BtRow,
    viewModel: BluetoothDevicesViewModel,
    settings: com.eried.eucplanet.data.model.AppSettings,
): List<Pair<String, String>> {
    val out = mutableListOf(stringResource(Res.string.nav_ocm_address) to row.address)
    settings.bluetooth.addedMs?.entries?.firstOrNull { it.key.equals(row.address, ignoreCase = true) }
        ?.value?.takeIf { it > 0 }
        ?.let { out += stringResource(Res.string.bt_devices_added) to formatMediumDateShortTime(it) }
    when (row.kind) {
        BtKind.WHEEL -> {
            var info by remember(row.address) {
                mutableStateOf<Pair<BtWheelHistory, com.eried.eucplanet.data.model.WheelProfile?>?>(null)
            }
            LaunchedEffect(row.address) { info = viewModel.wheelInfo(row.address, row.nameOrNull()) }
            settings.knownWheels.firstOrNull { it.address.equals(row.address, ignoreCase = true) }
                ?.lastConnectedMs?.takeIf { it > 0 }
                ?.let { out += stringResource(Res.string.bt_devices_last_connected) to formatMediumDateShortTime(it) }
            info?.let { (h, profile) ->
                if (h.trips > 0) {
                    out += stringResource(Res.string.recording_stat_trips) to h.trips.toString()
                    val unit = Units.effectiveDistanceUnit(settings)
                    out += stringResource(Res.string.recording_stat_distance) to
                        "${Units.distance(h.km, unit).roundToInt()} ${Units.distanceUnit(unit)}"
                }
                h.model?.let { out += stringResource(Res.string.lockdown_vehicle_model) to it }
                h.serial?.let { out += stringResource(Res.string.bt_devices_serial) to it }
                h.firmware?.let { out += stringResource(Res.string.bt_devices_firmware) to it }
                profile?.let { p ->
                    out += stringResource(Res.string.charging_cells_count) to "${p.seriesCells}S"
                    if (p.batteryCapacityWh > 0) {
                        out += stringResource(Res.string.battery_capacity_label) to "${p.batteryCapacityWh} Wh"
                    }
                }
            }
        }
        BtKind.TYRE_SENSOR -> {
            val sensors by viewModel.tyreSensors.collectAsState()
            sensors.firstOrNull { it.address == row.address }?.let { s ->
                s.kpa?.let { out += stringResource(Res.string.units_pressure) to Units.formatPressure(it, Units.effectivePressureUnit(settings)) }
                s.tempC?.let {
                    val unit = Units.effectiveTempUnit(settings)
                    out += stringResource(Res.string.metric_temperature) to "${Units.temperature(it, unit).roundToInt()} ${Units.tempUnit(unit)}"
                }
                s.batteryPercent?.let { out += stringResource(Res.string.metric_battery) to "$it%" }
                if (s.atMs > 0) out += stringResource(Res.string.sources_last_update) to ageText(s.atMs)
            }
        }
        BtKind.RADAR -> {
            settings.radarVendor?.let { v ->
                val name = com.eried.eucplanet.data.model.RadarVendor.entries.firstOrNull { it.name == v }?.displayName ?: v
                out += stringResource(Res.string.lockdown_vehicle_model) to name
            }
            val battery by viewModel.radarBattery.collectAsState()
            if (row.status == BtStatus.CONNECTED) battery?.let { out += stringResource(Res.string.metric_battery) to "$it%" }
        }
        BtKind.GPS -> {
            settings.externalGpsSource?.let { v ->
                val name = com.eried.eucplanet.data.model.ExternalGpsSource.entries.firstOrNull { it.name == v }?.displayName ?: v
                out += stringResource(Res.string.lockdown_vehicle_model) to name
            }
            val accuracy by viewModel.gpsAccuracyM.collectAsState()
            if (row.status == BtStatus.CONNECTED) accuracy?.let {
                out += stringResource(Res.string.metric_chip_gps_accuracy) to "\u00B1 ${it.roundToInt()} m"
            }
        }
        BtKind.FLIC -> {
            val info = remember(row.address) { viewModel.flicDetails(row.address) }
            info?.batteryPercent?.let { out += stringResource(Res.string.metric_battery) to "$it%" }
            info?.pressCount?.let { out += stringResource(Res.string.bt_devices_presses) to it.toString() }
            info?.serial?.let { out += stringResource(Res.string.bt_devices_serial) to it }
            info?.firmware?.let { out += stringResource(Res.string.bt_devices_firmware) to it.toString() }
        }
        BtKind.GLASSES -> Unit
    }
    return out
}

/** "just now", "5 min ago" for the last day, the date after that. */
@Composable
private fun ageText(atMs: Long): String {
    val elapsed = (com.eried.eucplanet.platform.System.currentTimeMillis() - atMs).coerceAtLeast(0L)
    return when {
        elapsed < 1500L -> stringResource(Res.string.sources_fresh_just_now)
        elapsed < 60_000L -> stringResource(Res.string.sources_fresh_seconds_fmt, (elapsed / 1000).toInt())
        elapsed < 3_600_000L -> stringResource(Res.string.sources_fresh_minutes_fmt, (elapsed / 60_000).toInt())
        elapsed < 86_400_000L -> stringResource(Res.string.sources_fresh_hours_fmt, (elapsed / 3_600_000).toInt())
        else -> formatMediumDateShortTime(atMs)
    }
}

/** For a wheel on Auto: the family its name picks now, shown beside Auto in the protocol box. */
private fun wheelFamilyForNameLabel(row: BtRow): String? =
    if (row.kind == BtKind.WHEEL) com.eried.eucplanet.ble.wheelFamilyForName(row.nameOrNull()).shortLabel() else null
