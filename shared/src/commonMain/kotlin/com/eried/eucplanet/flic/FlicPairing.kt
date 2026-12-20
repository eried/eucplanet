package com.eried.eucplanet.flic

import kotlinx.coroutines.flow.StateFlow

/** A paired Flic button, by its Bluetooth address (the key the settings bind actions to). */
data class FlicButtonInfo(
    val address: String,
    val name: String?,
    /** From the button itself when the Flic library has it, for Bluetooth devices. */
    val batteryPercent: Int? = null,
    val serial: String? = null,
    val firmware: Int? = null,
    val pressCount: Int? = null,
)

/**
 * Pairing Flic buttons, for the Flic settings screen: the Flic SDK on each
 * phone (FlicManager on Android, flic2lib through the Swift bridge on iOS).
 */
interface FlicPairing {
    val scanning: StateFlow<Boolean>
    /** What the scan is doing, in the rider's language; empty when idle. */
    val scanStatus: StateFlow<String>
    val pairedButtons: StateFlow<List<FlicButtonInfo>>
    fun startScan()
    fun stopScan()
    fun forget(address: String)

    /** What the button reports now: battery, serial, firmware, presses. */
    fun details(address: String): FlicButtonInfo? = pairedButtons.value.firstOrNull { it.address == address }
}
