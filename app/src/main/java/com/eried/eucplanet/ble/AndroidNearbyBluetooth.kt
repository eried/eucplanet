package com.eried.eucplanet.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.util.Log
import com.eried.eucplanet.ui.settings.btdevices.NearbyBluetooth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * The "in range" icons of Bluetooth devices: a low-power scan that runs only
 * while that section is open, remembering which addresses advertised in the
 * last [WINDOW_MS]. Without the scan permission it stays empty.
 */
class AndroidNearbyBluetooth(private val context: Context) : NearbyBluetooth {

    private val _seen = MutableStateFlow<Set<String>>(emptySet())
    override val seen: StateFlow<Set<String>> = _seen.asStateFlow()

    private val lastHeard = ConcurrentHashMap<String, Long>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pruneJob: Job? = null
    private var users = 0

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            lastHeard[result.device.address.uppercase()] = System.currentTimeMillis()
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            val now = System.currentTimeMillis()
            results.forEach { lastHeard[it.device.address.uppercase()] = now }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "nearby scan failed: $errorCode")
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    override fun start() {
        users++
        if (users > 1) return
        val scanner = scanner() ?: return
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        runCatching { scanner.startScan(null, settings, callback) }
            .onFailure { Log.w(TAG, "nearby scan not started: ${it.message}") }
        pruneJob = scope.launch {
            while (isActive) {
                val cutoff = System.currentTimeMillis() - WINDOW_MS
                lastHeard.entries.removeIf { it.value < cutoff }
                _seen.value = lastHeard.keys.toSet()
                delay(TICK_MS)
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    override fun stop() {
        if (users == 0) return
        users--
        if (users > 0) return
        pruneJob?.cancel()
        pruneJob = null
        scanner()?.let { s -> runCatching { s.stopScan(callback) } }
        lastHeard.clear()
        _seen.value = emptySet()
    }

    private fun scanner() =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
            ?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner

    private companion object {
        const val TAG = "NearbyBluetooth"
        const val WINDOW_MS = 15_000L
        const val TICK_MS = 2_000L
    }
}
