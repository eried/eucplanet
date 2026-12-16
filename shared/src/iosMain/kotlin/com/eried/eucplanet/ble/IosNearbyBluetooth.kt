@file:OptIn(ExperimentalForeignApi::class)

package com.eried.eucplanet.ble

import com.eried.eucplanet.platform.toByteArray
import com.eried.eucplanet.tpms.TpmsPayloadAddress
import com.eried.eucplanet.ui.settings.btdevices.NearbyBluetooth
import kotlinx.cinterop.ExperimentalForeignApi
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
import platform.CoreBluetooth.CBAdvertisementDataManufacturerDataKey
import platform.CoreBluetooth.CBCentralManager
import platform.CoreBluetooth.CBCentralManagerDelegateProtocol
import platform.CoreBluetooth.CBCentralManagerScanOptionAllowDuplicatesKey
import platform.CoreBluetooth.CBManagerStatePoweredOn
import platform.CoreBluetooth.CBPeripheral
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSNumber
import platform.Foundation.timeIntervalSince1970
import platform.darwin.NSObject

/**
 * The iOS side of [NearbyBluetooth], AndroidNearbyBluetooth's twin: a scan of
 * its own that runs only while Bluetooth devices is open, remembering what
 * advertised in the last [WINDOW_MS].
 *
 * iOS never shows a MAC, so a device is known by its per-phone peripheral
 * UUID, the same id this phone stored its wheels and accessories under. A
 * tyre cap is stored under the MAC its payload carries
 * ([TpmsPayloadAddress]), so that is recorded too.
 */
class IosNearbyBluetooth : NearbyBluetooth {

    private val _seen = MutableStateFlow<Set<String>>(emptySet())
    override val seen: StateFlow<Set<String>> = _seen.asStateFlow()

    private val lastHeard = HashMap<String, Long>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var pruneJob: Job? = null
    private var users = 0

    private val delegate = Delegate()
    private var central: CBCentralManager? = null

    override fun start() {
        users++
        if (users > 1) return
        // Made on first use, so the app asks for nothing before the section opens.
        val c = central ?: CBCentralManager(delegate, null).also { central = it }
        if (c.state == CBManagerStatePoweredOn) scan(c)
        pruneJob = scope.launch {
            while (isActive) {
                val cutoff = nowMs() - WINDOW_MS
                lastHeard.entries.removeAll { it.value < cutoff }
                _seen.value = lastHeard.keys.toSet()
                delay(TICK_MS)
            }
        }
    }

    override fun stop() {
        if (users == 0) return
        users--
        if (users > 0) return
        pruneJob?.cancel()
        pruneJob = null
        central?.stopScan()
        lastHeard.clear()
        _seen.value = emptySet()
    }

    private fun scan(c: CBCentralManager) {
        c.scanForPeripheralsWithServices(
            null,
            mapOf<Any?, Any?>(CBCentralManagerScanOptionAllowDuplicatesKey to true),
        )
    }

    private inner class Delegate : NSObject(), CBCentralManagerDelegateProtocol {
        override fun centralManagerDidUpdateState(central: CBCentralManager) {
            // The state arrives after the manager is made: start the scan then.
            if (users > 0 && central.state == CBManagerStatePoweredOn) scan(central)
        }

        override fun centralManager(
            central: CBCentralManager,
            didDiscoverPeripheral: CBPeripheral,
            advertisementData: Map<Any?, *>,
            RSSI: NSNumber,
        ) {
            if (users == 0) return
            val now = nowMs()
            nearbyIdsOf(
                didDiscoverPeripheral.identifier.UUIDString,
                (advertisementData[CBAdvertisementDataManufacturerDataKey] as? NSData)?.toByteArray(),
            ).forEach { lastHeard[it] = now }
        }
    }

    private companion object {
        const val WINDOW_MS = 15_000L
        const val TICK_MS = 2_000L
        fun nowMs(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()
    }
}

/**
 * The ids one advert counts as "in range" under: the peripheral UUID, upper
 * case as Android's addresses are compared, and a tyre cap's payload MAC.
 */
internal fun nearbyIdsOf(peripheralId: String, manufacturerData: ByteArray?): List<String> {
    val ids = arrayListOf(peripheralId.uppercase())
    if (manufacturerData != null && manufacturerData.size >= 2) {
        val id = (manufacturerData[0].toInt() and 0xFF) or ((manufacturerData[1].toInt() and 0xFF) shl 8)
        TpmsPayloadAddress.fromManufacturer(id, manufacturerData.copyOfRange(2, manufacturerData.size))
            ?.let { ids += it }
    }
    return ids
}
