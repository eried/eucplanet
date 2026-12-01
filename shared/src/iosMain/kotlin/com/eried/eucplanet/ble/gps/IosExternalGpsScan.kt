package com.eried.eucplanet.ble.gps

import com.eried.eucplanet.ble.IosAccessoryScan

/**
 * The CoreBluetooth side of [ExternalGpsScan], Android's ExternalGpsScanner:
 * the shared accessory scan, with the GPS box [adapters] deciding which names
 * are a GPS box.
 */
class IosExternalGpsScan(private val adapters: Set<ExternalGpsAdapter>) : ExternalGpsScan {
    private val core = IosAccessoryScan { name, device ->
        adapters.firstOrNull { it.matches(name) }?.let { ExternalGpsScanResult(device = device, source = it.source) }
    }

    override fun scan() = core.scan()
    override fun isBluetoothEnabled(): Boolean = core.isBluetoothEnabled()
    override fun stop() = core.stop()
    override fun watchBluetooth(listener: (Boolean) -> Unit): () -> Unit = core.watchBluetooth(listener)
}
