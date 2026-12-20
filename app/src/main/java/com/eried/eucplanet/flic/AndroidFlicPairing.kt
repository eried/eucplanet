package com.eried.eucplanet.flic

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** FlicManager as the shared Flic settings screen's [FlicPairing]. */
class AndroidFlicPairing(private val flic: FlicManager) : FlicPairing {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val scanning = flic.scanning
    override val scanStatus = flic.scanStatus
    override val pairedButtons = flic.pairedButtons
        .map { list -> list.map { FlicButtonInfo(it.bdAddr, it.name) } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    override fun details(address: String): FlicButtonInfo? {
        val b = flic.pairedButtons.value.find { it.bdAddr == address } ?: return null
        return FlicButtonInfo(
            address = b.bdAddr,
            name = b.name,
            batteryPercent = runCatching { b.lastKnownBatteryLevel?.estimatedPercentage }.getOrNull(),
            serial = runCatching { b.serialNumber }.getOrNull()?.takeIf { it.isNotBlank() },
            firmware = runCatching { b.firmwareVersion }.getOrNull()?.takeIf { it > 0 },
            pressCount = runCatching { b.pressCount }.getOrNull(),
        )
    }

    override fun startScan() = flic.startScan()
    override fun stopScan() = flic.stopScan()

    override fun forget(address: String) {
        val button = flic.pairedButtons.value.find { it.bdAddr == address }
        if (button != null) flic.forgetButton(button)
    }
}
