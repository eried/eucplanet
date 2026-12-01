package com.eried.eucplanet.ble.radar

import com.eried.eucplanet.ble.IosAccessoryScan

/**
 * The CoreBluetooth side of [RadarScan], Android's RadarScanner: the shared
 * accessory scan, with the radar [adapters] deciding which names are a radar.
 */
class IosRadarScan(private val adapters: Set<RadarAdapter>) : RadarScan {
    private val core = IosAccessoryScan { name, device ->
        adapters.firstOrNull { it.matches(name) }?.let { RadarScanResult(device = device, vendor = it.vendor) }
    }

    override fun scan() = core.scan()
    override fun isBluetoothEnabled(): Boolean = core.isBluetoothEnabled()
    override fun stop() = core.stop()
    override fun watchBluetooth(listener: (Boolean) -> Unit): () -> Unit = core.watchBluetooth(listener)
}
