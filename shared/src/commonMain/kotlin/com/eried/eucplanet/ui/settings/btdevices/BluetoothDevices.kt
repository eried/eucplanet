package com.eried.eucplanet.ui.settings.btdevices

import com.eried.eucplanet.data.model.knownWheels
import com.eried.eucplanet.ble.WheelFamily
import com.eried.eucplanet.ble.wheelFamilyForName
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.KnownWheel
import kotlinx.coroutines.flow.StateFlow

/** How a listed device stands right now, drawn as an icon. */
enum class BtStatus { CONNECTED, IN_RANGE, AWAY }

/** One device in Bluetooth devices. [protocol] is set only for a wheel whose protocol was picked by hand. */
data class BtRow(
    val address: String,
    val name: String,
    val detail: String,
    val status: BtStatus,
    val protocol: WheelFamily? = null,
    val kind: BtKind = BtKind.WHEEL,
)

/** What a row is, which picks its menu: Connect as for a wheel, Connect for radar and GPS, Forget for all. */
enum class BtKind { WHEEL, TYRE_SENSOR, FLIC, RADAR, GPS, GLASSES }

/** Everything the section draws, one list per group; a group with no devices is left out. */
data class BtDevices(
    val wheels: List<BtRow> = emptyList(),
    val tyreSensors: List<BtRow> = emptyList(),
    val flicButtons: List<BtRow> = emptyList(),
    val others: List<BtRow> = emptyList(),
)

/**
 * Addresses of Bluetooth devices heard nearby in the last few seconds, for
 * the "in range" icon. Listens only between [start] and [stop], while the
 * section is on screen.
 */
interface NearbyBluetooth {
    val seen: StateFlow<Set<String>>
    fun start()
    fun stop()
}

/** Names of the wheel families, as the menu and the rows show them. Brands, so not translated. */
fun WheelFamily.label(): String = when (this) {
    WheelFamily.VETERAN -> "Veteran / LeaperKim / NOSFET"
    WheelFamily.INMOTION_V2 -> "InMotion V11+"
    WheelFamily.INMOTION_V1 -> "InMotion V5-V10"
    WheelFamily.KINGSONG -> "KingSong"
    WheelFamily.BEGODE -> "Begode / Extreme Bull"
    WheelFamily.NINEBOT -> "Ninebot"
}

/** The order families are offered in Connect as. */
val CONNECT_AS_FAMILIES = listOf(
    WheelFamily.VETERAN, WheelFamily.INMOTION_V2, WheelFamily.INMOTION_V1,
    WheelFamily.KINGSONG, WheelFamily.BEGODE, WheelFamily.NINEBOT,
)

/** The short family name for a row: the first brand of [label]. */
internal fun WheelFamily.shortLabel(): String = label().substringBefore(" / ")

/** The live link states the section shows, gathered from each device's own link. */
data class BtLinks(
    val wheelAddress: String? = null,
    val radarConnected: Boolean = false,
    val gpsConnected: Boolean = false,
    val engoConnected: Boolean = false,
    /** Tyre caps heard recently, with the detail to show (battery). */
    val capsHeard: Map<String, String> = emptyMap(),
)

/** The wheels to list: the remembered ones, or the last wheel for a rider who has not connected since this list began. */
fun knownWheelsOf(s: AppSettings): List<KnownWheel> =
    s.knownWheels.ifEmpty {
        val a = s.lastDeviceAddress ?: return@ifEmpty emptyList()
        listOf(KnownWheel(a, s.lastDeviceName))
    }

/**
 * Builds the section from settings and the live states. Pure, so the rules
 * (what counts as connected, in range, manual) are tested without Bluetooth.
 * The labels are the names used when a device has none of its own. [models]
 * is each wheel's model as its saved trips recorded it, by address.
 */
fun buildBtDevices(
    s: AppSettings,
    links: BtLinks,
    nearby: Set<String>,
    capFamily: String,
    radarLabel: String,
    gpsLabel: String,
    glassesLabel: String,
    models: Map<String, String> = emptyMap(),
): BtDevices {
    fun status(address: String, connected: Boolean) = when {
        connected -> BtStatus.CONNECTED
        nearby.any { it.equals(address, ignoreCase = true) } -> BtStatus.IN_RANGE
        else -> BtStatus.AWAY
    }
    val wheels = knownWheelsOf(s).map { w ->
        val manual = w.protocol?.let { p -> WheelFamily.entries.firstOrNull { it.name == p } }
        val family = manual ?: wheelFamilyForName(w.name)
        BtRow(
            address = w.address,
            name = w.name?.takeIf { it.isNotBlank() } ?: w.address,
            // The model the rider knows, then the protocol the app speaks to
            // it, which is the family name: a V6 is spoken to as a V11.
            detail = wheelDetail(models[w.address], family),
            status = status(w.address, links.wheelAddress.equals(w.address, ignoreCase = true)),
            protocol = manual,
        )
    }
    val caps = s.tpms.pairedAddresses.map { a ->
        val heard = links.capsHeard[a]
        // Named as in Tyre pressure and in the cap's own app, not translated
        // and not by the address tail: this family ends every address in
        // 11:11:11, so the tail named every cap the same.
        BtRow(a, "$capFamily (${com.eried.eucplanet.ui.settings.capShortId(a)})", heard.orEmpty(),
            if (heard != null) BtStatus.CONNECTED else status(a, false), kind = BtKind.TYRE_SENSOR)
    }
    val flics = listOf(
        s.flic1Address to s.flic1Name, s.flic2Address to s.flic2Name,
        s.flic3Address to s.flic3Name, s.flic4Address to s.flic4Name,
    ).mapNotNull { (a, n) -> a?.let { BtRow(it, n, "", status(it, false), kind = BtKind.FLIC) } }
    val others = buildList {
        s.radarAddress?.let { add(BtRow(it, s.radarName ?: radarLabel, radarLabel, status(it, links.radarConnected), kind = BtKind.RADAR)) }
        s.externalGpsAddress?.let { add(BtRow(it, s.externalGpsName ?: gpsLabel, gpsLabel, status(it, links.gpsConnected), kind = BtKind.GPS)) }
        s.engoHud.pairedAddress?.let { add(BtRow(it, s.engoHud.pairedName ?: glassesLabel, glassesLabel, status(it, links.engoConnected), kind = BtKind.GLASSES)) }
    }
    return BtDevices(wheels, caps, flics, others)
}

/** "InMotion V6 · InMotion V11+": the model when known, then the protocol family, once if they match. */
internal fun wheelDetail(model: String?, family: WheelFamily): String {
    val protocol = family.shortLabel()
    val m = model?.trim()?.takeIf { it.isNotEmpty() } ?: return protocol
    return if (m.equals(protocol, ignoreCase = true)) protocol else "$m · $protocol"
}

/** Hands a Connect as pick to the adapter router at once, ahead of the connect it precedes. */
fun applyProtocolNow(adapter: com.eried.eucplanet.ble.WheelAdapter, name: String?, family: WheelFamily?) {
    val n = name?.takeIf { it.isNotBlank() } ?: return
    (adapter as? com.eried.eucplanet.ble.CompositeWheelAdapter)?.setProtocolOverride(n, family)
}

/** What the saved trips say about one wheel: how much it was ridden and what it reported. */
data class BtWheelHistory(
    val trips: Int = 0,
    val km: Float = 0f,
    val model: String? = null,
    val serial: String? = null,
    val firmware: String? = null,
)

/**
 * The trips ridden on the wheel at [address] (named [name]), newest first as
 * the trip list keeps them. A trip names its wheel by MAC; an older trip with
 * no MAC counts when its Bluetooth name matches. Model, serial and firmware
 * come from the newest trip that has them.
 */
fun wheelHistory(trips: List<com.eried.eucplanet.data.model.TripRecord>, address: String, name: String?): BtWheelHistory {
    fun norm(a: String) = a.replace(":", "").replace("-", "").uppercase()
    val mac = norm(address)
    var count = 0; var km = 0f
    var model: String? = null; var serial: String? = null; var firmware: String? = null
    for (t in trips) {
        val o = t.wheelMetaJson?.let { runCatching { com.eried.eucplanet.platform.JSONObject(it) }.getOrNull() } ?: continue
        fun s(k: String) = o.optString(k).takeIf { it.isNotBlank() }
        val tripMac = s("ble_mac")?.let(::norm)
        val mine = if (tripMac != null) tripMac == mac else name != null && s("ble_name") == name
        if (!mine) continue
        count++; km += t.distanceKm
        if (model == null) model = s("model")
        if (serial == null) serial = s("serial")
        if (firmware == null) firmware = s("firmware")
    }
    return BtWheelHistory(count, km, model, serial, firmware)
}

/** What Auto picks for a wheel named [name], for the protocol box. */
fun autoFamilyLabel(name: String?): String = com.eried.eucplanet.ble.wheelFamilyForName(name).shortLabel()
