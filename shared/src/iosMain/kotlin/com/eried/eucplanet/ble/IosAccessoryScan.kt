package com.eried.eucplanet.ble

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import platform.CoreBluetooth.CBAdvertisementDataLocalNameKey
import platform.CoreBluetooth.CBCentralManager
import platform.CoreBluetooth.CBCentralManagerDelegateProtocol
import platform.CoreBluetooth.CBManagerStatePoweredOn
import platform.CoreBluetooth.CBPeripheral
import platform.Foundation.NSNumber
import platform.darwin.NSObject

/**
 * The CoreBluetooth pairing scan for an accessory found by its name (the
 * radar, the GPS box), on a central of its own, so it never disturbs the
 * wheel's. Each advertisement's name and device go to [match], which turns
 * the ones its adapters claim into a result. IosRadarScan and
 * IosExternalGpsScan are this with their own [match].
 *
 * No service filter, as on Android: the name is the safer net (a Varia does
 * not always advertise its service, a RaceBox shares Nordic UART with
 * InMotion wheels). The scan only sees anything with the app in front, which
 * is where the pairing screens are. The address is the peripheral's
 * per-phone UUID, which is all iOS gives (and what the links connect to).
 */
class IosAccessoryScan<R>(private val match: (name: String, device: BleDevice) -> R?) {

    /** Where the open scan's results go, null when none is open. */
    private var sink: ((R) -> Unit)? = null
    private val watchers = ArrayList<(Boolean) -> Unit>()
    private var wasOn: Boolean? = null

    private val delegate = Delegate()
    // Made with the graph, so CoreBluetooth has said whether it is on by the
    // time the rider taps Scan.
    private val central = CBCentralManager(delegate, null)

    fun scan(): Flow<R> = callbackFlow {
        if (!isBluetoothEnabled()) throw IllegalStateException("Bluetooth not available")
        sink = { trySend(it) }
        central.scanForPeripheralsWithServices(null, null)
        awaitClose { stop() }
    }

    fun isBluetoothEnabled(): Boolean = central.state == CBManagerStatePoweredOn

    fun stop() {
        sink = null
        central.stopScan()
    }

    fun watchBluetooth(listener: (Boolean) -> Unit): () -> Unit {
        watchers += listener
        return { watchers -= listener }
    }

    private inner class Delegate : NSObject(), CBCentralManagerDelegateProtocol {
        override fun centralManagerDidUpdateState(central: CBCentralManager) {
            val on = isBluetoothEnabled()
            if (on == wasOn) return
            wasOn = on
            // The radio took the scan with it; the view model stops its side.
            if (!on) sink = null
            watchers.toList().forEach { it(on) }
        }

        override fun centralManager(
            central: CBCentralManager,
            didDiscoverPeripheral: CBPeripheral,
            advertisementData: Map<Any?, *>,
            RSSI: NSNumber,
        ) {
            val send = sink ?: return
            // Android reads the device's name; the advert's is the fallback
            // while iOS has none cached.
            val name = didDiscoverPeripheral.name
                ?: advertisementData[CBAdvertisementDataLocalNameKey] as? String
                ?: return
            val device = BleDevice(
                name = name,
                address = didDiscoverPeripheral.identifier.UUIDString,
                rssi = RSSI.intValue,
            )
            match(name, device)?.let(send)
        }
    }
}
