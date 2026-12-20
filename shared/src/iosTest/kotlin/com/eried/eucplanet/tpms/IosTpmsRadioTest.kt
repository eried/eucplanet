package com.eried.eucplanet.tpms

import com.eried.eucplanet.platform.Locale
import com.eried.eucplanet.platform.format
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the iPhone's tyre radio makes of an advert, without a CoreBluetooth
 * central: the company id split off as Android hands it over, the cap's MAC
 * from its payload as the address, and the address filter CoreBluetooth
 * cannot apply.
 */
class IosTpmsRadioTest {

    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val uuid = "6F1C2E9A-4B1D-4E0C-9A57-2B3C4D5E6F70"

    /** CoreBluetooth's blob: company 0x00AC little endian, then the rider's LY cap at 3.6 bar. */
    private val lyBlob = bytes("AC00" + "B37352010AA20004281111111B615B")

    /** Company 0x0001, then the published ZEEPIN packet. */
    private val zeepinBlob = bytes("0100" + "83 EA CA 40 61 81 C8 1C 04 00 0B 0B 00 00 4B 00")

    private class Heard : TpmsRadio.Listener {
        val adverts = ArrayList<TpmsAdvert>()
        override fun onAdvert(advert: TpmsAdvert) { adverts += advert }
        override fun onFailed(errorCode: Int) = Unit
    }

    @Test fun anLyCapIsKnownByItsOwnMac() {
        val advert = tpmsAdvertOf(uuid, null, -60, lyBlob)
        assertEquals("5B:61:1B:11:11:11", advert.address)
        val (id, payload) = advert.manufacturer.single()
        assertEquals(LyTpmsDecoder.COMPANY_ID, id)
        assertEquals(15, payload.size)
        // What TpmsScanner.record then checks: a sensor, with a pressure.
        assertTrue(TpmsSignature.isSensor(id, payload, advert.address))
        assertEquals(361.6f, LyTpmsDecoder.pressureKpa(id, payload, advert.address)!!, absoluteTolerance = 0.1f)
    }

    @Test fun aZeepinCapIsKnownByItsOwnMac() {
        val advert = tpmsAdvertOf(uuid, "BR", -70, zeepinBlob)
        assertEquals("83:EA:CA:40:61:81", advert.address)
        assertEquals(ZeepinTpmsDecoder.COMPANY_ID, advert.manufacturer.single().first)
        assertEquals("BR", advert.name)
    }

    @Test fun anythingElseKeepsThePeripheralId() {
        assertEquals(uuid, tpmsAdvertOf(uuid, "Phone", -50, bytes("4C000215AABB")).address)
        assertEquals(uuid, tpmsAdvertOf(uuid, null, -50, null).address)
        assertTrue(tpmsAdvertOf(uuid, null, -50, bytes("4C")).manufacturer.isEmpty())
    }

    @Test fun aMonitorHearsOnlyItsOwnCaps() {
        val listeners = TpmsListeners()
        val monitor = Heard()
        val search = Heard()
        listeners.add(monitor, listOf("5B:61:1B:11:11:11"))
        listeners.add(search, null)
        listeners.hear(tpmsAdvertOf(uuid, null, -60, lyBlob))
        listeners.hear(tpmsAdvertOf(uuid, null, -60, zeepinBlob))
        listeners.hear(tpmsAdvertOf(uuid, "Phone", -50, null))
        assertEquals(listOf("5B:61:1B:11:11:11"), monitor.adverts.map { it.address })
        assertEquals(3, search.adverts.size)
    }

    @Test fun aClosedScanHearsNothing() {
        val listeners = TpmsListeners()
        val heard = Heard()
        listeners.add(heard, null)
        assertTrue(listeners.remove(heard))
        assertTrue(listeners.isEmpty())
        assertEquals(false, listeners.remove(heard))
        listeners.hear(tpmsAdvertOf(uuid, null, -60, lyBlob))
        assertTrue(heard.adverts.isEmpty())
    }

    /** A captured "BR" cap (Pecham): 7 bytes of manufacturer data, service 27A5 as CoreBluetooth spells it. */
    private val brBlob = bytes("101B0F026AB017")
    private val brService = "000027a5-0000-1000-8000-00805f9b34fb"

    @Test fun aBrCapKeepsThePeripheralIdAndDecodes() {
        // No MAC in its payload, so the id is the per-phone UUID, not Android's MAC.
        val advert = tpmsAdvertOf(uuid, "BR", -60, brBlob, serviceUuids = listOf(brService))
        assertEquals(uuid, advert.address)
        assertTrue(PechamTpmsDecoder.isSensor(advert))
        assertEquals(326.1f, PechamTpmsDecoder.pressureKpa(advert)!!, absoluteTolerance = 0.1f)
        assertEquals(15f, PechamTpmsDecoder.temperatureC(advert))
        assertEquals(2.7f, PechamTpmsDecoder.batteryVolts(advert)!!, absoluteTolerance = 0.001f)
        assertEquals(75, TpmsBattery.percentOf(PechamTpmsDecoder.batteryVolts(advert)))
    }

    @Test fun behindTheAppOnlyTheBrServiceIsScanned() {
        assertNull(tpmsScanServices(inBackground = false))
        val behind = tpmsScanServices(inBackground = true)!!
        assertEquals(listOf("27A5"), behind)
        // What the decoder then sees from that scan still counts as its service.
        val advert = tpmsAdvertOf(uuid, "BR", -60, brBlob, serviceUuids = listOf(brService))
        assertTrue(PechamTpmsDecoder.isSensor(advert))
    }

    @Test fun theCapRowPrintsVoltsWithThePercentOnTheIphone() {
        // TpmsSection's text, through the iPhone's own String.format.
        assertEquals("2.88 V (100%)", "%.2f V (%d%%)".format(Locale.US, 2.88f, TpmsBattery.percentOf(2.88f)))
        assertEquals("2.80 V (75%)", "%.2f V (%d%%)".format(Locale.US, 2.80f, TpmsBattery.percentOf(2.80f)))
    }
}
