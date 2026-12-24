package com.eried.eucplanet.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import com.eried.eucplanet.ui.common.rememberScanStarter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.ble.radar.RadarScanResult
import com.eried.eucplanet.data.model.RadarFrame
import com.eried.eucplanet.data.model.ThreatLevel
import com.eried.eucplanet.ui.common.HintText
import com.eried.eucplanet.ui.metrics.radarApproachText
import com.eried.eucplanet.ui.metrics.radarDistanceText
import com.eried.eucplanet.ui.theme.appColors
import com.eried.eucplanet.ui.theme.themedSegmentedColors
import com.eried.eucplanet.ui.theme.themedSwitchColors
import com.eried.eucplanet.platform.stringResource
import com.eried.eucplanet.platform.pluralStringResource
import com.eried.eucplanet.util.Units
import com.eried.eucplanet.resources.*

/**
 * Sub-section of the Integration settings tab for pairing a rear-view radar
 * (Garmin Varia). Lives under [FlicTab] alongside Flic buttons and volume
 * keys. Twin of [ExternalGpsSection]: not-paired card → scan; paired card →
 * status + live frame debug view + Disconnect/Reconnect/Forget.
 */
@Composable
fun RadarSection(
    viewModel: RadarViewModel,
    settingsViewModel: SettingsViewModel,
) {
    val pairedAddress by viewModel.pairedAddress.collectAsState()
    val pairedName by viewModel.pairedName.collectAsState()
    val scanning by viewModel.scanning.collectAsState()
    val scanResults by viewModel.scanResults.collectAsState()
    val connectionState by viewModel.connectionState.collectAsState()
    val frame by viewModel.currentFrame.collectAsState()
    val settings by settingsViewModel.settings.collectAsState()
    // Scans ask to turn Bluetooth on rather than reporting that it is off.
    val startScan = rememberScanStarter()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (pairedAddress == null) {
            HintText(stringResource(Res.string.radar_caption))
            UnpairedRadarCard(
                scanning = scanning,
                results = scanResults,
                onStartScan = { startScan { viewModel.startScan() } },
                onStopScan = { viewModel.stopScan() },
                onPick = { viewModel.pair(it) }
            )
        } else {
            PairedRadarCard(
                deviceName = pairedName ?: pairedAddress!!,
                connectionState = connectionState,
                frame = frame,
                speedUnit = settings?.let { Units.effectiveSpeedUnit(it) } ?: "kmh",
                altitudeUnit = settings?.let { Units.effectiveAltitudeUnit(it) } ?: "m"
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (connectionState == ConnectionState.CONNECTED) {
                    Button(
                        onClick = { viewModel.disconnect() },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        com.eried.eucplanet.ui.common.SearchableText(stringResource(Res.string.radar_disconnect))
                    }
                } else {
                    Button(
                        onClick = { viewModel.reconnect() },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        com.eried.eucplanet.ui.common.SearchableText(stringResource(Res.string.radar_reconnect))
                    }
                }
                Button(
                    onClick = { viewModel.unpair() },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.appColors.statusDanger),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    com.eried.eucplanet.ui.common.SearchableText(stringResource(Res.string.radar_unpair))
                }
            }
        }

        // The overlay settings are the app's, not one radar's, so they can be
        // set before a radar is paired. Collapsed, so the scan card stays first.
        AdvancedCollapsable(
            titleRes = Res.string.radar_customize,
            stateKey = "radar_customize"
        ) {
            RadarOverlaySettings(viewModel, settingsViewModel)
        }
    }
}

@Composable
private fun RadarOverlaySettings(viewModel: RadarViewModel, settingsViewModel: SettingsViewModel) {
    val settings by settingsViewModel.settings.collectAsState()
    val s = settings ?: return

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            stringResource(Res.string.radar_show_overlay),
            style = MaterialTheme.typography.bodyLarge
        )
        Switch(
            checked = s.radarShowOverlay,
            onCheckedChange = { viewModel.updateShowOverlay(it) },
            colors = themedSwitchColors(),
        )
    }
    HintText(stringResource(Res.string.radar_show_overlay_desc))

    if (s.radarShowOverlay) {
        val sideOptions = listOf(
            "LEFT" to stringResource(Res.string.radar_overlay_left),
            "BOTH" to stringResource(Res.string.radar_overlay_both),
            "RIGHT" to stringResource(Res.string.radar_overlay_right)
        )
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            sideOptions.forEachIndexed { i, (key, label) ->
                SegmentedButton(
                    modifier = Modifier.fillMaxHeight(),
                    selected = key == s.radarOverlaySide,
                    onClick = { viewModel.updateOverlaySide(key) },
                    shape = SegmentedButtonDefaults.itemShape(i, sideOptions.size, baseShape = RoundedCornerShape(12.dp)),
                    colors = themedSegmentedColors(),
                ) { Text(label) }
            }
        }
    }
}

@Composable
private fun UnpairedRadarCard(
    scanning: Boolean,
    results: List<RadarScanResult>,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onPick: (RadarScanResult) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        results.forEach { result ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(result.device.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${result.vendor.displayName}  ·  ${result.device.rssi} dBm",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(onClick = { onPick(result) }, shape = RoundedCornerShape(12.dp)) {
                        com.eried.eucplanet.ui.common.SearchableText(stringResource(Res.string.radar_pair_action))
                    }
                }
            }
        }
        if (scanning) {
            CircularProgressIndicator(modifier = Modifier.padding(vertical = 4.dp))
            LeftAlignedScanButton(
                label = stringResource(Res.string.radar_stop_scan),
                onClick = onStopScan,
                containerColor = MaterialTheme.appColors.statusDanger
            )
        } else {
            LeftAlignedScanButton(
                label = stringResource(Res.string.radar_pair_button),
                onClick = onStartScan
            )
        }
    }
}

@Composable
private fun PairedRadarCard(
    deviceName: String,
    connectionState: ConnectionState,
    frame: RadarFrame?,
    speedUnit: String,
    altitudeUnit: String
) {
    val stateLabel = when (connectionState) {
        ConnectionState.CONNECTED -> stringResource(Res.string.radar_state_connected)
        ConnectionState.CONNECTING, ConnectionState.INITIALIZING, ConnectionState.SCANNING ->
            stringResource(Res.string.radar_state_connecting)
        ConnectionState.DISCONNECTED -> stringResource(Res.string.radar_state_disconnected)
    }
    val stateColor = when (connectionState) {
        ConnectionState.CONNECTED -> MaterialTheme.appColors.statusGood
        ConnectionState.CONNECTING, ConnectionState.INITIALIZING, ConnectionState.SCANNING ->
            MaterialTheme.colorScheme.onSurfaceVariant
        ConnectionState.DISCONNECTED -> MaterialTheme.appColors.statusDanger
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                deviceName,
                style = MaterialTheme.typography.titleMedium
            )
            val battery = frame?.batteryPercent
            val combined = buildString {
                append(stateLabel)
                if (connectionState == ConnectionState.CONNECTED && battery != null) {
                    append("  ·  ")
                    append(stringResource(Res.string.radar_battery_fmt, battery))
                }
            }
            Text(combined, style = MaterialTheme.typography.bodyMedium, color = stateColor)

            if (connectionState == ConnectionState.CONNECTED && frame != null) {
                if (frame.threats.isEmpty()) {
                    Text(
                        stringResource(Res.string.radar_clear),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.appColors.statusGood
                    )
                } else {
                    // Per-target list so the rider can see what the radar
                    // reports. Fixed-height scroll area
                    // so the card stays a constant size while threat count
                    // bounces around in demo / busy-road mode.
                    Text(
                        pluralStringResource(
                            Res.plurals.radar_threats_count, frame.threats.size, frame.threats.size
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Column(
                        modifier = Modifier
                            .heightIn(max = 132.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        frame.threats.sortedBy { it.distanceM }.forEach { t ->
                            val color = when (t.threatLevel) {
                                ThreatLevel.FAST_APPROACH -> MaterialTheme.appColors.statusDanger
                                ThreatLevel.APPROACHING -> MaterialTheme.appColors.statusWarn
                                ThreatLevel.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Text(
                                "#${t.id}  ·  ${radarDistanceText(t.distanceM, altitudeUnit)}  ·  " +
                                    radarApproachText(t.approachSpeedKmh, speedUnit),
                                style = MaterialTheme.typography.bodySmall,
                                color = color
                            )
                        }
                    }
                }
            }
        }
    }
}
