package com.eried.eucplanet.tpms

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The "BR" caps, from whole advertisements a rider captured for
 * TPMS-advanced (VincentMasselis/TPMS-advanced, Apache-2.0), with the values
 * that project reads from them. Ours differ by under 2 kPa: it drops the
 * tenths of a psi, this keeps them.
 */
class PechamTpmsDecoderTest {

    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2)
        .map { it.toInt(16).toByte() }.toByteArray()

    private val androidUuid = "000027a5-0000-1000-8000-00805f9b34fb"

    /**
     * The advertisement as Android hands it over: the seven bytes after the
     * 0xFF marker, the first two taken as a little-endian company id.
     */
    private fun advert(
        record: String,
        name: String? = "BR",
        uuids: List<String> = listOf(androidUuid),
    ): TpmsAdvert {
        val all = bytes(record)
        val data = all.copyOfRange(10, all.size)
        val id = (data[0].toInt() and 0xFF) or ((data[1].toInt() and 0xFF) shl 8)
        return TpmsAdvert(
            address = "D8:42:00:00:E7:68",
            name = name,
            rssi = -60,
            manufacturer = listOf(id to data.copyOfRange(2, data.size)),
            serviceData = emptyList(),
            serviceUuids = uuids,
        )
    }

    private val rearLeft = advert("0303A5270308425208FF101B0F026AB017")
    private val flat = advert("0303A5270308425208FF401C1400921A7F")
    private val low = advert("0303a5270308425208ff28201a01032fec")

    @Test fun `a captured cap reads as the tyre it was on`() {
        // 0x026A = 618 tenths absolute, 47.3 psi on the gauge.
        assertEquals(326.1f, PechamTpmsDecoder.pressureKpa(rearLeft)!!, absoluteTolerance = 0.1f)
        assertEquals(15f, PechamTpmsDecoder.temperatureC(rearLeft))
        assertEquals(2.7f, PechamTpmsDecoder.batteryVolts(rearLeft)!!, absoluteTolerance = 0.001f)
    }

    @Test fun `a flat tyre reads zero, not nothing`() {
        assertEquals(0f, PechamTpmsDecoder.pressureKpa(flat)!!, absoluteTolerance = 1f)
        assertEquals(20f, PechamTpmsDecoder.temperatureC(flat))
    }

    @Test fun `a soft tyre and a fresh cell`() {
        // 0x0103 = 259, 11.4 psi; TPMS-advanced reads 11 psi, 75.8 kPa.
        assertEquals(78.6f, PechamTpmsDecoder.pressureKpa(low)!!, absoluteTolerance = 0.1f)
        assertEquals(3.2f, PechamTpmsDecoder.batteryVolts(low)!!, absoluteTolerance = 0.001f)
    }

    @Test fun `the iPhone's short service id counts too`() {
        assertTrue(PechamTpmsDecoder.isSensor(advert("0303A5270308425208FF101B0F026AB017", uuids = listOf("27A5"))))
    }

    @Test fun `the name, the service and the length are all needed`() {
        val r = "0303A5270308425208FF101B0F026AB017"
        assertTrue(PechamTpmsDecoder.isSensor(advert(r)))
        assertFalse(PechamTpmsDecoder.isSensor(advert(r, name = null)))
        assertFalse(PechamTpmsDecoder.isSensor(advert(r, name = "BRX")))
        assertFalse(PechamTpmsDecoder.isSensor(advert(r, uuids = emptyList())))
        assertFalse(PechamTpmsDecoder.isSensor(advert(r, uuids = listOf("0000fbb0-0000-1000-8000-00805f9b34fb"))))
        assertFalse(PechamTpmsDecoder.isSensor(advert("0303A5270308425208FF101B0F026AB01700")))
        assertNull(PechamTpmsDecoder.pressureKpa(advert(r, name = null)))
    }

    @Test fun `the other families are not taken for this one`() {
        // The LY cap and the ZEEPIN packet their own tests use, even under
        // this cap's name and service, are the wrong length.
        val ly = TpmsAdvert(
            address = "5B:61:1B:11:11:11", name = "BR", rssi = -60,
            manufacturer = listOf(0x00AC to bytes("B30052000A8200BB281111111B615B")),
            serviceData = emptyList(), serviceUuids = listOf(androidUuid),
        )
        val zeepin = ly.copyWith(0x0001, bytes("83EACA406181C81C04000B0B00004B00"))
        assertFalse(PechamTpmsDecoder.isSensor(ly))
        assertFalse(PechamTpmsDecoder.isSensor(zeepin))
    }

    @Test fun `this cap is not taken for the other families`() {
        val (id, payload) = rearLeft.manufacturer.single()
        assertFalse(TpmsSignature.isSensor(id, payload, rearLeft.address))
        assertNull(ZeepinTpmsDecoder.pressureKpa(id, payload))
        assertNull(LyTpmsDecoder.pressureKpa(id, payload, rearLeft.address))
    }

    private fun TpmsAdvert.copyWith(id: Int, payload: ByteArray) = TpmsAdvert(
        address, name, rssi, listOf(id to payload), serviceData, serviceUuids,
    )
}
