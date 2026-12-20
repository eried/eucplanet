package com.eried.eucplanet.ui.settings.btdevices

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.eried.eucplanet.resources.Res
import com.eried.eucplanet.resources.action_back
import com.eried.eucplanet.resources.bt_devices_title
import com.eried.eucplanet.ui.theme.appColors
import org.jetbrains.compose.resources.stringResource

/** Bluetooth devices on its own, opened by holding the dashboard's Bluetooth icon. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BluetoothDevicesScreen(
    viewModel: BluetoothDevicesViewModel,
    onBack: () -> Unit,
    onAddWheel: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.appColors.appBackground,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.bt_devices_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.action_back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.appColors.appBackground,
                    titleContentColor = MaterialTheme.appColors.textPrimary,
                    navigationIconContentColor = MaterialTheme.appColors.textPrimary,
                ),
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
        ) {
            BluetoothDevicesSection(viewModel, onAddWheel)
        }
    }
}
