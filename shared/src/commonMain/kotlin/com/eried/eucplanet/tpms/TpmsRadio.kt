package com.eried.eucplanet.tpms

/**
 * One advertisement as the radio heard it, before anything decides what it is.
 *
 * Everything [TpmsScanner] reads off a scan result, in plain types so the
 * scanner's rules run on any phone.
 */
class TpmsAdvert(
    val address: String,
    /** The advertised name, or the name the phone already knows the device by. */
    val name: String?,
    val rssi: Int,
    /**
     * Manufacturer id and payload, company-id bytes already stripped, in the
     * order the radio lists them (by id on Android).
     */
    val manufacturer: List<Pair<Int, ByteArray>>,
    /** Service UUID text and its payload. */
    val serviceData: List<Pair<String, ByteArray>>,
    /** Advertised service UUIDs, which carry no payload of their own. */
    val serviceUuids: List<String>,
)

/**
 * The phone's Bluetooth scan, as the tyre monitor needs it. Android:
 * AndroidTpmsRadio in :app. iOS: IosTpmsRadio in iosMain.
 */
interface TpmsRadio {

    /** Hears what one open scan picks up. */
    interface Listener {
        fun onAdvert(advert: TpmsAdvert)

        /** The platform ended the scan by itself with [errorCode]. */
        fun onFailed(errorCode: Int)
    }

    /** True when a scan could open now: there is a radio and it is on. */
    fun isOn(): Boolean

    /**
     * Open a scan that reports to [listener] until [stopScan].
     *
     * [lowPower] is the background monitor with no wheel connected (a
     * balanced mode that catches some of a cap's short bursts); false is
     * full duty, for the rider's search and for the monitor during a ride.
     * [addresses] limits the scan to those devices, plus anything
     * carrying one of the [TpmsFamilies] ids; when null, or when the platform
     * refuses one of them, the scan hears everything. Throws when the scan
     * cannot start.
     */
    fun startScan(listener: Listener, lowPower: Boolean, addresses: List<String>?)

    /** Close the scan [listener] was opened with. */
    fun stopScan(listener: Listener)

    /** Calls [onChange] with false when Bluetooth turns (or is turning) off, true when it is back on. */
    fun watchBluetooth(onChange: (Boolean) -> Unit)
}

/**
 * What every cap family the app decodes puts in its advert, so the background
 * scan can listen for a paired cap by content as well as by address.
 *
 * An address alone missed a Wicarlink cap for a whole ride. Android's address
 * filter means a public address, these caps use a random one, and the phone's
 * Bluetooth chip can drop the packet before the app sees it. The scanner still
 * ignores every cap that is not paired.
 */
object TpmsFamilies {
    /** Manufacturer ids: Wicarlink / LY and Zeepin. */
    val companyIds: List<Int> = listOf(LyTpmsDecoder.COMPANY_ID, ZeepinTpmsDecoder.COMPANY_ID)

    /** 16-bit advertised services, as four hex digits: the "BR" caps. */
    val serviceUuids16: List<String> = listOf(PechamTpmsDecoder.SERVICE)

    /**
     * True for a cap that reports at a fixed interval whatever the pressure
     * does, so its silence means something. Only the Wicarlink / LY family is
     * measured: one burst every 200.2 s at steady pressure.
     */
    fun speaksOnAClock(manufacturer: List<Pair<Int, ByteArray>>, address: String): Boolean =
        manufacturer.any { (id, raw) -> LyTpmsDecoder.pressureKpa(id, raw, address) != null }
}
