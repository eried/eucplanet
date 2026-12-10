package com.eried.eucplanet.tpms

/**
 * The valve cap that advertises the short name "BR" and service 0x27A5
 * (Pecham, also sold as SYTPMS and unbranded "BR" caps).
 *
 * The layout is the one TPMS-advanced (VincentMasselis/TPMS-advanced,
 * Apache-2.0) decodes, taken as reference only. Its seven bytes are the
 * manufacturer data; the radio reads the first two as a company id, so they
 * are put back in front here:
 *
 *   [0]     flags, not decoded
 *   [1]     battery, tenths of a volt
 *   [2]     temperature, degrees C, signed
 *   [3..4]  pressure, big endian, tenths of a psi absolute
 *   [5..6]  checksum, not checked
 *
 * Absolute means the air around the tyre is in the number: 14.5 psi comes off
 * to give the gauge reading. The checksum is left alone; the name, the service
 * and the exact length together already tell this cap from everything else.
 */
object PechamTpmsDecoder {

    private const val NAME = "BR"
    /** The 16-bit service these caps advertise, also what an iPhone scans for behind the app. */
    const val SERVICE = "27a5"
    private const val PAYLOAD_LEN = 5
    private const val KPA_PER_PSI = 6.894757f

    /** True when [advert] is one of these caps. */
    fun isSensor(advert: TpmsAdvert): Boolean = bytes(advert) != null

    /** Pressure in kPa, or null when this is not one of these caps. */
    fun pressureKpa(advert: TpmsAdvert): Float? {
        val d = bytes(advert) ?: return null
        val raw = ((d[3].toInt() and 0xFF) shl 8) or (d[4].toInt() and 0xFF)
        // A cap off the valve reads the open air, a hair under 14.5 psi.
        val kpa = ((raw - 145) / 10f * KPA_PER_PSI).coerceAtLeast(0f)
        return kpa.takeIf { it < 1000f }
    }

    /** Temperature in Celsius, or null when this is not one of these caps. */
    fun temperatureC(advert: TpmsAdvert): Float? {
        val d = bytes(advert) ?: return null
        return d[2].toFloat().takeIf { it > -40f && it < 120f }
    }

    /** Battery volts, or null when this is not one of these caps. */
    fun batteryVolts(advert: TpmsAdvert): Float? {
        val d = bytes(advert) ?: return null
        return ((d[1].toInt() and 0xFF) / 10f).takeIf { it > 1.2f && it < 3.8f }
    }

    /** The seven bytes, company id back in front, or null when this is not one. */
    private fun bytes(advert: TpmsAdvert): ByteArray? {
        if (advert.name?.trim() != NAME) return null
        if (advert.serviceUuids.none { isService(it) }) return null
        val (id, payload) = advert.manufacturer.singleOrNull() ?: return null
        if (payload.size != PAYLOAD_LEN) return null
        return byteArrayOf((id and 0xFF).toByte(), ((id shr 8) and 0xFF).toByte()) + payload
    }

    /** "27A5" from iOS, "000027a5-0000-1000-8000-00805f9b34fb" from Android. */
    private fun isService(uuid: String): Boolean =
        uuid.lowercase().let { it == SERVICE || it == "0000$SERVICE-0000-1000-8000-00805f9b34fb" }
}
