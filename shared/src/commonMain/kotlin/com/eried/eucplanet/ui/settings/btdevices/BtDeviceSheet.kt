package com.eried.eucplanet.ui.settings.btdevices

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eried.eucplanet.ble.WheelFamily
import com.eried.eucplanet.resources.Res
import com.eried.eucplanet.resources.bt_devices_auto
import com.eried.eucplanet.resources.bt_devices_away
import com.eried.eucplanet.resources.bt_devices_connect_as
import com.eried.eucplanet.resources.bt_devices_in_range
import com.eried.eucplanet.resources.connection_connected
import com.eried.eucplanet.resources.disconnect
import com.eried.eucplanet.resources.lockdown_connect
import com.eried.eucplanet.resources.tpms_forget
import com.eried.eucplanet.ui.theme.appColors
import org.jetbrains.compose.resources.stringResource

/**
 * One device, from the Bluetooth devices list or Scan's long-press: its
 * state and what is known about it, then what can be done with it.
 * A null action leaves its button out.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BtDeviceSheet(
    row: BtRow,
    details: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    onConnect: (() -> Unit)? = null,
    onDisconnect: (() -> Unit)? = null,
    onConnectAs: ((WheelFamily?) -> Unit)? = null,
    onForget: (() -> Unit)? = null,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.appColors.sheetBackground,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(row.name, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.appColors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        stringResource(
                            when (row.status) {
                                BtStatus.CONNECTED -> Res.string.connection_connected
                                BtStatus.IN_RANGE -> Res.string.bt_devices_in_range
                                BtStatus.AWAY -> Res.string.bt_devices_away
                            }
                        ),
                        fontSize = 13.sp, color = MaterialTheme.appColors.textSecondary,
                    )
                }
                StatusIcon(row.status)
            }
            if (details.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    details.forEach { (label, value) ->
                        Row(verticalAlignment = Alignment.Top) {
                            Text(label, fontSize = 14.sp, color = MaterialTheme.appColors.textSecondary,
                                modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(12.dp))
                            Text(value, fontSize = 14.sp, color = MaterialTheme.appColors.textPrimary,
                                textAlign = TextAlign.End, modifier = Modifier.weight(1.4f))
                        }
                    }
                }
            }
            if (onConnect != null || onDisconnect != null) {
                val connected = row.status == BtStatus.CONNECTED && onDisconnect != null
                Button(
                    onClick = { if (connected) onDisconnect?.invoke() else onConnect?.invoke() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.appColors.primary,
                        contentColor = MaterialTheme.appColors.onPrimary,
                    ),
                ) {
                    Text(stringResource(if (connected) Res.string.disconnect else Res.string.lockdown_connect))
                }
            }
            if (onConnectAs != null) {
                Column {
                    Text(
                        stringResource(Res.string.bt_devices_connect_as).uppercase(), fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp,
                        color = MaterialTheme.appColors.textSecondary,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                    val choices: List<Pair<WheelFamily?, String>> =
                        listOf<Pair<WheelFamily?, String>>(null to stringResource(Res.string.bt_devices_auto)) +
                            CONNECT_AS_FAMILIES.map { it to it.label() }
                    choices.forEachIndexed { i, (family, label) ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.appColors.divider)
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 46.dp).clickable { onConnectAs(family) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(label, fontSize = 15.sp, color = MaterialTheme.appColors.textPrimary,
                                modifier = Modifier.weight(1f))
                            if (family == row.protocol) {
                                Icon(Icons.Default.Check, contentDescription = null,
                                    tint = MaterialTheme.appColors.primary, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
            if (onForget != null) {
                OutlinedButton(
                    onClick = onForget,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.appColors.statusDanger),
                ) {
                    Text(stringResource(Res.string.tpms_forget))
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
