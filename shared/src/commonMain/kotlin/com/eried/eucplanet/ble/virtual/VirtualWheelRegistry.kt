package com.eried.eucplanet.ble.virtual

/**
 * Registry of the virtual wheels (InMotion V14, P6, V6, V8S, Begode Master,
 * KingSong 18XL, NOSFET Aeon and Xeno). The pseudo-address
 * "VIRTUAL:<id>" is what BleConnectionManager.connect() recognises to route
 * to the simulator instead of real GATT.
 */
object VirtualWheelRegistry {

    /** Builds a fresh wheel each time so internal state is reset on every connect. */
    private val factories: Map<String, () -> VirtualWheel> = mapOf(
        "V14" to ::V14VirtualWheel,
        "P6" to ::P6VirtualWheel,
        // Replays the real V6 dialect bytes end to end, see V6VirtualWheel.
        "V6" to ::V6VirtualWheel,
        "V8S" to { InMotionV1VirtualWheel() },
        "MASTER" to ::BegodeMasterVirtualWheel,
        // The same Master on a pack that sags under load, discharges at a
        // real rate and jitters frame to frame: the ride a battery filter has
        // to survive, on a phone with no wheel in the room.
        "MASTER_SAG" to ::BegodeMasterSaggingVirtualWheel,
        // A KS-18XL replaying the frames of the issue #19 capture, with the
        // lock handshake (0x5D / 0x5E / 0x5F) and the code "123456".
        "KS18XL" to ::KingsongVirtualWheel,
        // NOSFET wheels from the Aeon capture and the #41/#43 firmware
        // findings: the Aeon names itself generically and is identified from
        // telemetry, the Xeno by name. See NosfetVirtualWheel.
        "NOSFET_AEON" to NosfetVirtualWheel::aeon,
        "NOSFET_XENO" to NosfetVirtualWheel::xeno,
    )

    fun all(): List<VirtualWheelInfo> =
        factories.keys.map { id ->
            // Build once just to extract the display name; cheap.
            val sample = factories.getValue(id)()
            VirtualWheelInfo(id = id, displayName = sample.displayName)
        }

    fun create(id: String): VirtualWheel? = factories[id]?.invoke()

    fun pseudoAddress(id: String): String = "$ADDRESS_PREFIX$id"

    fun parsePseudoAddress(address: String): String? =
        if (address.startsWith(ADDRESS_PREFIX)) address.removePrefix(ADDRESS_PREFIX) else null

    const val ADDRESS_PREFIX = "VIRTUAL:"
}

data class VirtualWheelInfo(val id: String, val displayName: String)
