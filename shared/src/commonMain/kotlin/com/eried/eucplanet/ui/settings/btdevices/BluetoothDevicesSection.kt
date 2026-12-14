package com.eried.eucplanet.ui.settings.btdevices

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
import com.eried.eucplanet.resources.bt_devices_tire_sensor
import com.eried.eucplanet.resources.bt_devices_wheels
import com.eried.eucplanet.resources.connection_connected
import com.eried.eucplanet.resources.lockdown_connect
import com.eried.eucplanet.resources.section_flic_buttons
import com.eried.eucplanet.resources.section_tpms
import com.eried.eucplanet.resources.studio_element_radar
import com.eried.eucplanet.resources.tpms_forget
import com.eried.eucplanet.resources.trip_chart_legend_gps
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
    DisposableEffect(viewModel) {
        viewModel.startNearby()
        onDispose { viewModel.stopNearby() }
    }
    val devices = buildBtDevices(
        settings, links, nearby,
        tyreSensorLabel = stringResource(Res.string.bt_devices_tire_sensor),
        radarLabel = stringResource(Res.string.studio_element_radar),
        gpsLabel = stringResource(Res.string.trip_chart_legend_gps),
        glassesLabel = stringResource(Res.string.bt_devices_glasses),
    )
    // Forget always asks first: a forgotten wheel loses its protocol, a cap or button its pairing.
    var forgetting by remember { mutableStateOf<BtRow?>(null) }
    forgetting?.let { row ->
        ForgetDialog(row.name, onConfirm = { viewModel.forget(row); forgetting = null },
            onDismiss = { forgetting = null })
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BtGroup(stringResource(Res.string.bt_devices_wheels), devices.wheels) { row ->
            WheelRow(row, onConnect = { viewModel.connect(row.address, row.nameOrNull()) },
                onConnectAs = { f -> viewModel.connectAs(row.address, row.nameOrNull(), f) },
                onForget = { forgetting = row })
        }
        LeftAlignedScanButton(
            label = stringResource(Res.string.bt_devices_add_wheel),
            leadingIcon = Icons.Default.Add,
            onClick = onAddWheel,
        )
        val accessory: @Composable (BtRow) -> Unit = { row ->
            AccessoryRow(row,
                onConnect = { viewModel.connectAccessory(row.kind) },
                onDisconnect = { viewModel.disconnectAccessory(row.kind) },
                onForget = { forgetting = row })
        }
        BtGroup(stringResource(Res.string.section_tpms), devices.tyreSensors, accessory)
        BtGroup(stringResource(Res.string.section_flic_buttons), devices.flicButtons, accessory)
        BtGroup(stringResource(Res.string.bt_devices_others), devices.others, accessory)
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
private fun StatusIcon(status: BtStatus) {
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
private fun WheelRow(
    row: BtRow,
    onConnect: () -> Unit,
    onConnectAs: (WheelFamily?) -> Unit,
    onForget: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        BtRowContent(row, Modifier.clickable { open = true })
        WheelMenu(
            expanded = open,
            title = row.name,
            address = row.address,
            current = row.protocol,
            onDismiss = { open = false },
            onConnect = { open = false; onConnect() },
            onConnectAs = { open = false; onConnectAs(it) },
            onForget = { open = false; onForget() },
        )
    }
}

/**
 * Connect, Connect as and Forget for one wheel. Shared with Scan's
 * long-press, which leaves Forget out ([onForget] null). [current] is the
 * protocol picked by hand, null on Auto.
 */
@Composable
fun WheelMenu(
    expanded: Boolean,
    title: String,
    address: String?,
    current: WheelFamily?,
    onDismiss: () -> Unit,
    onConnect: () -> Unit,
    onConnectAs: (WheelFamily?) -> Unit,
    onForget: (() -> Unit)?,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.appColors.menuBackground,
    ) {
        MenuHeader(title, address, null)
        DropdownMenuItem(
            text = { Text(stringResource(Res.string.lockdown_connect), color = MaterialTheme.appColors.textPrimary) },
            onClick = onConnect,
        )
        HorizontalDivider(color = MaterialTheme.appColors.divider)
        Text(
            stringResource(Res.string.bt_devices_connect_as).uppercase(), fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp,
            color = MaterialTheme.appColors.textSecondary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp),
        )
        val choices: List<Pair<WheelFamily?, String>> =
            listOf<Pair<WheelFamily?, String>>(null to stringResource(Res.string.bt_devices_auto)) +
                CONNECT_AS_FAMILIES.map { it to it.label() }
        choices.forEach { (family, label) ->
            DropdownMenuItem(
                text = { Text(label, color = MaterialTheme.appColors.textPrimary) },
                trailingIcon = {
                    if (family == current) Icon(Icons.Default.Check, contentDescription = null,
                        tint = MaterialTheme.appColors.primary)
                },
                onClick = { onConnectAs(family) },
            )
        }
        if (onForget != null) {
            HorizontalDivider(color = MaterialTheme.appColors.divider)
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.tpms_forget), color = MaterialTheme.appColors.statusDanger) },
                onClick = onForget,
            )
        }
    }
}

/** The menu's top: the device name, its address, and what it reports now (battery, family). */
@Composable
private fun MenuHeader(title: String, address: String?, detail: String?) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.appColors.textPrimary)
        if (address != null && address != title) {
            Text(address, fontSize = 12.sp, color = MaterialTheme.appColors.textSecondary)
        }
        if (!detail.isNullOrBlank()) {
            Text(detail, fontSize = 12.sp, color = MaterialTheme.appColors.textSecondary)
        }
    }
}

/** A tyre sensor, Flic button, radar, GPS or glasses: its details, Connect or Disconnect where it has a link, and Forget. */
@Composable
private fun AccessoryRow(row: BtRow, onConnect: () -> Unit, onDisconnect: () -> Unit, onForget: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        BtRowContent(row, Modifier.clickable { open = true })
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = MaterialTheme.appColors.menuBackground,
        ) {
            MenuHeader(row.name, row.address, row.detail.takeIf { it != row.name })
            if (row.kind == BtKind.RADAR || row.kind == BtKind.GPS) {
                val connected = row.status == BtStatus.CONNECTED
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(if (connected) Res.string.disconnect else Res.string.lockdown_connect),
                            color = MaterialTheme.appColors.textPrimary,
                        )
                    },
                    onClick = { open = false; if (connected) onDisconnect() else onConnect() },
                )
            }
            HorizontalDivider(color = MaterialTheme.appColors.divider)
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.tpms_forget), color = MaterialTheme.appColors.statusDanger) },
                onClick = { open = false; onForget() },
            )
        }
    }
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
