package com.eried.eucplanet.ui.settings.btdevices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.eried.eucplanet.resources.action_close
import com.eried.eucplanet.resources.bt_devices_auto
import com.eried.eucplanet.resources.bt_devices_away
import com.eried.eucplanet.resources.bt_devices_in_range
import com.eried.eucplanet.resources.bt_devices_protocol
import com.eried.eucplanet.resources.connection_connected
import com.eried.eucplanet.resources.disconnect
import com.eried.eucplanet.resources.lockdown_connect
import com.eried.eucplanet.resources.tpms_forget
import com.eried.eucplanet.ui.settings.DropdownSelect
import com.eried.eucplanet.ui.theme.appColors
import org.jetbrains.compose.resources.stringResource

/**
 * One device, from the Bluetooth devices list or Scan's long-press: its
 * state and what is known about it, the protocol for a wheel, then what can
 * be done with it. A null action leaves its button out.
 */
@Composable
fun BtDeviceDialog(
    row: BtRow,
    details: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    onConnect: (() -> Unit)? = null,
    onDisconnect: (() -> Unit)? = null,
    /** A wheel's protocol picked by hand, null for Auto; [autoLabel] names what Auto picks now. */
    onProtocol: ((WheelFamily?) -> Unit)? = null,
    autoLabel: String? = null,
    onForget: (() -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.appColors.dialog,
        title = {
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
        },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                details.forEach { (label, value) ->
                    Row(verticalAlignment = Alignment.Top) {
                        Text(label, fontSize = 14.sp, color = MaterialTheme.appColors.textSecondary,
                            modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(12.dp))
                        Text(value, fontSize = 14.sp, color = MaterialTheme.appColors.textPrimary,
                            textAlign = TextAlign.End, modifier = Modifier.weight(1.4f))
                    }
                }
                if (onProtocol != null) {
                    val auto = stringResource(Res.string.bt_devices_auto)
                    val autoText = autoLabel?.let { "$auto ($it)" } ?: auto
                    val options = listOf("" to autoText) + CONNECT_AS_FAMILIES.map { it.name to it.label() }
                    DropdownSelect(
                        label = stringResource(Res.string.bt_devices_protocol),
                        selected = row.protocol?.label() ?: autoText,
                        options = options,
                        onSelect = { v -> onProtocol(WheelFamily.entries.firstOrNull { it.name == v }) },
                        modifier = Modifier.fillMaxWidth(),
                        notchFill = MaterialTheme.appColors.dialog,
                    )
                }
            }
        },
        confirmButton = {
            val connected = row.status == BtStatus.CONNECTED && onDisconnect != null
            if (onConnect != null || onDisconnect != null) {
                Button(
                    onClick = { if (connected) onDisconnect?.invoke() else onConnect?.invoke() },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.appColors.primary,
                        contentColor = MaterialTheme.appColors.onPrimary,
                    ),
                ) {
                    Text(stringResource(if (connected) Res.string.disconnect else Res.string.lockdown_connect))
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(Res.string.action_close), color = MaterialTheme.appColors.textPrimary)
                }
            }
        },
        dismissButton = onForget?.let { forget ->
            {
                TextButton(onClick = forget) {
                    Text(stringResource(Res.string.tpms_forget), color = MaterialTheme.appColors.statusDanger)
                }
            }
        },
    )
}
