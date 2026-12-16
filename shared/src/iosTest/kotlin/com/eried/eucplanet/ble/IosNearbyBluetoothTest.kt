package com.eried.eucplanet.ble

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the iPhone's "in range" scan records for one advert: the peripheral
 * UUID the wheels and accessories are stored under, and a tyre cap's payload
 * MAC, the id its row uses.
 */
class IosNearbyBluetoothTest {

    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val uuid = "6f1c2e9a-4b1d-4e0c-9a57-2b3c4d5e6f70"

    @Test fun aWheelIsInRangeByItsPeripheralId() {
        assertEquals(listOf(uuid.uppercase()), nearbyIdsOf(uuid, null))
        assertEquals(listOf(uuid.uppercase()), nearbyIdsOf(uuid, bytes("4C000215AABB")))
    }

    @Test fun anLyCapIsInRangeByItsOwnMacToo() {
        val ly = bytes("AC00" + "B37352010AA20004281111111B615B")
        assertEquals(listOf(uuid.uppercase(), "5B:61:1B:11:11:11"), nearbyIdsOf(uuid, ly))
    }
}
