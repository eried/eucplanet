package com.eried.eucplanet.ble

import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid


// Hoisted regex constants. Picking the adapter from a wheel name happens
// once per connect, but the same patterns get re-evaluated each time a
// scan result lands too -- compiling them once at class load is free.
private val RX_KS_S_LOWER = Regex("^s(?:1[6-9]|2[02])(?:\\b|[-_ ])")
private val RX_VETERAN_LK_LOWER = Regex("^lk\\d")
private val RX_NINEBOT_ZN_LOWER = Regex("^zn\\d")

/** Wheel protocol families, decided purely from the advertised BLE name. Kept
 *  top-level and pure so the connect-time routing can be unit-tested
 *  (CompositeWheelAdapterRoutingTest) without instantiating any adapter. */
enum class WheelFamily { INMOTION_V2, INMOTION_V1, KINGSONG, VETERAN, NINEBOT, BEGODE }

/** Which protocol family a connected device's name belongs to. Null / blank
 *  defaults to InMotion V2 (the cold-connect default). Mirrors the scan filter. */
internal fun wheelFamilyForName(deviceName: String?): WheelFamily {
    if (deviceName.isNullOrBlank()) return WheelFamily.INMOTION_V2
    val n = deviceName.lowercase()
    return when {
        isV1WheelName(n) -> WheelFamily.INMOTION_V1
        n.startsWith("ks-") || n.startsWith("ks ") || n.startsWith("kingsong") ||
            RX_KS_S_LOWER.containsMatchIn(n) ||
            n.startsWith("f18") || n.startsWith("f22") -> WheelFamily.KINGSONG
        "sherman" in n || "patton" in n || "abrams" in n ||
            "lynx" in n || "oryx" in n || "nosfet" in n || "leaperkim" in n ||
            RX_VETERAN_LK_LOWER.containsMatchIn(n) -> WheelFamily.VETERAN
        n.startsWith("ninebot") || n.startsWith("segway") ||
            RX_NINEBOT_ZN_LOWER.containsMatchIn(n) ||
            n.startsWith("miniplus") || n.startsWith("mini plus") -> WheelFamily.NINEBOT
        n.startsWith("gotway") || n.startsWith("begode") ||
            n.startsWith("master") || n.startsWith("rs_") || n.startsWith("rs-") ||
            n.startsWith("ex_") || n.startsWith("ex.") || n.startsWith("ex2") ||
            n.startsWith("msp") || n.startsWith("msx") ||
            n.startsWith("mten") || n.startsWith("mcm5") ||
            n.startsWith("hero") || n.startsWith("t3") || n.startsWith("t4") -> WheelFamily.BEGODE
        else -> WheelFamily.INMOTION_V2
    }
}

/** V1 protocol family detector: the pre-V11 V-series (V3/V5/V8/V10 and the
 *  rare low numbers) except V6, plus L6, Glide, Lively, Solowheel,
 *  IM<digits>. V11+ and the 2026 V6 speak V2.
 *  Pure; takes a lowercased name. */
internal fun isV1WheelName(n: String): Boolean {
    if (n.startsWith("l6") || n.startsWith("lively") || n.startsWith("glide") ||
        n.startsWith("solowheel")) return true
    if (n.startsWith("im")) {
        return n.length > 2 && n[2].isDigit()
    }
    val stripped = if (n.startsWith("inmotion-")) n.substring("inmotion-".length) else n
    if (stripped.length >= 2 && stripped[0] == 'v' && stripped[1].isDigit()) {
        var i = 1
        while (i < stripped.length && stripped[i].isDigit()) i++
        val digits = stripped.substring(1, i).toIntOrNull() ?: return false
        // Pre-V11 V-series is the V1 wire format; V11+ is V2. The 2026 V6
        // (last-mile wheel, advertises V6-XXXXXXXX) is NOT the old series:
        // it speaks the V2 family's extended dialect, so 6 routes to V2 and
        // the InMotionV2Adapter picks its dialect from the same name. A
        // device named V6 that turns out to be ancient hardware still lands
        // right: it has no Nordic UART service, and the post-connect
        // service-based rescue re-routes it to the V1 adapter.
        return digits in 1..10 && digits != 6
    }
    return false
}

/**
 * Adapter dispatcher. Holds the six per-family adapters (InMotion V2, InMotion
 * V1, KingSong, Begode/Gotway, Veteran, Ninebot) and routes every WheelAdapter
 * call to the one that matches the connected wheel's BLE-advertised name.
 *
 * Selection happens on [notifyConnectingTo]: the BLE connection manager
 * already calls this hook before the first packet, so the rest of the
 * adapter surface (poll, decode, control commands) is delegated cleanly to
 * one sub-adapter from the first packet onward.
 *
 * If no name pattern matches we fall back to the InMotion V2 adapter (the
 * verified default). That keeps existing V14 / P6 setups working unchanged
 * when a wheel name doesn't match any other family pattern.
 */
class CompositeWheelAdapter(
    private val inmotion: InMotionV2Adapter,
    private val inmotionV1: InMotionV1Adapter,
    private val kingsong: KingsongAdapter,
    private val begode: BegodeAdapter,
    private val veteran: VeteranAdapter,
    private val ninebot: NinebotAdapter
) : WheelAdapter {

    @Volatile private var active: WheelAdapter = inmotion

    /**
     * Every wheel-family adapter the Composite knows about, in the order
     * they should appear in the Service Mode wheel-family picker. Exposed
     * here so the diagnostics ViewModel can browse every family's command
     * catalogue / inspect prefixes without owning its own wiring.
     */
    val allFamilies: List<WheelAdapter> = listOf(
        inmotion, kingsong, veteran, begode, ninebot, inmotionV1
    )

    /**
     * Set the InMotion V1 (V5 / V8 / V10 / L6) BLE access PIN from Advanced
     * settings. The V1 adapter sends it in its connect init sequence; a wheel
     * with no PIN configured ignores it. No-op for every other family.
     */
    fun setInmotionV1Pin(pin: String) {
        inmotionV1.pin = pin
    }

    override val familyId: String get() = active.familyId
    override val familyDisplayName: String get() = active.familyDisplayName
    // Delegate `brand` to the active sub-adapter rather than letting the
    // interface default resolve via familyId. Model-aware sub-adapters (e.g.
    // VeteranAdapter, which switches between LeaperKim and NOSFET based on
    // the detected model) rely on their own getter running.
    override val brand: String get() = active.brand
    override val capabilities: WheelCapabilities get() = active.capabilities
    // Same reason as `brand`: only the sub-adapter knows which model it
    // detected. Without this the interface default (null) wins and the rider
    // is asked for a cell count their wheel could have stated. `seriesCells`
    // derives from this, so forwarding the voltage covers both.
    override val nominalPackVoltage: Int? get() = active.nominalPackVoltage

    override fun bleProfile(): BleProfile = active.bleProfile()

    /** The advertised name of the wheel being connected, kept for a later family swap. */
    @Volatile private var connectingName: String? = null

    /**
     * True once the active adapter has decoded real telemetry on this link.
     * The family rescues below only run before that: a wheel already reading
     * correctly is never second-guessed by bytes inside its own frames.
     */
    @Volatile private var familySettled = false

    /**
     * Protocols the rider picked by hand (Connect as), by lowercased wheel
     * name to [WheelFamily] name. Set from settings by the repository.
     */
    @Volatile private var protocolOverrides: Map<String, WheelFamily> = emptyMap()

    /** The family the rider picked for the wheel being connected, or null on Auto. */
    @Volatile private var manualFamily: WheelFamily? = null

    /** [byName] maps a wheel's Bluetooth name to a [WheelFamily] name; unknown names are ignored. */
    fun setProtocolOverrides(byName: Map<String, String>) {
        protocolOverrides = byName.mapNotNull { (name, family) ->
            val f = WheelFamily.entries.firstOrNull { it.name == family } ?: return@mapNotNull null
            name.lowercase() to f
        }.toMap()
    }

    /**
     * Sets one wheel's protocol at once ([family] null for Auto), so a
     * Connect as that follows straight away cannot beat the settings write.
     */
    fun setProtocolOverride(name: String, family: WheelFamily?) {
        val key = name.lowercase()
        protocolOverrides = if (family == null) protocolOverrides - key else protocolOverrides + (key to family)
    }

    override fun notifyConnectingTo(deviceName: String?): DecodeResult.ModelName? {
        connectingName = deviceName
        familySettled = false
        manualFamily = deviceName?.lowercase()?.let { protocolOverrides[it] }
        active = manualFamily?.let { adapterFor(it) } ?: pickAdapter(deviceName)
        return active.notifyConnectingTo(deviceName)
    }

    /**
     * Post-connect adapter rescue. Called when the name-picked adapter's service
     * is NOT present on the wheel - which on the BLE-name routing happens when
     * the wheel advertises a name we don't recognise (e.g. an S18 advertising as
     * `RW`) and we fall through to the InMotion V2 default, then can't find the
     * Nordic UART service on the actual KingSong HM-10 module.
     *
     * Looks at the GATT-discovered service UUID set and re-routes [active] to
     * whichever family matches. Returns true if the new active adapter's service
     * is among [discoveredServiceUuids] (caller can proceed); false if the wheel
     * doesn't expose any service we know about.
     *
     * Priority order matches uniqueness: Nordic UART -> InMotion V2 (single
     * brand). InMotion V1 split-service (FFE0+FFE5) -> InMotion V1. Bare HM-10
     * (FFE0+FFE1) is ambiguous between KingSong / Begode / Veteran; we default
     * to KingSong because the failing case (`RW`-named S18, blank-named KS) is
     * the common one. Names like `Sherman` / `Begode_*` match in
     * [wheelFamilyForName] and never reach this path. A Veteran wheel that
     * lands on the wrong HM-10 adapter is rescued in [onRawNotification] by
     * its `DC 5A 5C` magic.
     */
    override fun pickAdapterByDiscoveredServices(
        discoveredServiceUuids: Set<Uuid>,
        deviceName: String?
    ): Boolean {
        // V1 exposes BOTH the bare HM-10 0xFFE0 service AND a second 0xFFE5
        // service for writes; presence of FFE5 is the unambiguous tell.
        val v1WriteServiceUuid = Uuid.parse("0000ffe5-0000-1000-8000-00805f9b34fb")
        // A protocol picked by hand is never swapped: the connect goes ahead
        // only when that family's service is there.
        if (manualFamily != null) return active.bleProfile().serviceUuid in discoveredServiceUuids
        val newActive = when {
            BleProfile.NORDIC_UART.serviceUuid in discoveredServiceUuids -> inmotion
            v1WriteServiceUuid in discoveredServiceUuids -> inmotionV1
            BleProfile.HM10.serviceUuid in discoveredServiceUuids -> kingsong
            else -> return false
        }
        if (newActive !== active) {
            active = newActive
            // Give the newly-active adapter a chance to pre-select a sub-model
            // from the BLE name, the same hook the cold-connect path uses.
            active.notifyConnectingTo(deviceName)
        }
        return true
    }

    override fun initSequence(): List<ByteArray> = active.initSequence()
    override fun pollRealtime(): ByteArray = active.pollRealtime()
    override fun pollSettings(): ByteArray = active.pollSettings()
    override fun pollStats(): ByteArray? = active.pollStats()

    override fun horn(): ByteArray? = active.horn()
    override fun hornFollowup(): ByteArray? = active.hornFollowup()
    override fun setLight(on: Boolean): ByteArray? = active.setLight(on)
    override fun setLightFollowup(on: Boolean): ByteArray? = active.setLightFollowup(on)
    override fun setMaxSpeed(tiltbackKmh: Float, alarmKmh: Float): ByteArray? =
        active.setMaxSpeed(tiltbackKmh, alarmKmh)
    override fun setMaxSpeedCommit(tiltbackKmh: Float): ByteArray? =
        active.setMaxSpeedCommit(tiltbackKmh)
    override fun setAlarmSpeedCommit(alarmKmh: Float): ByteArray? =
        active.setAlarmSpeedCommit(alarmKmh)

    override fun setVolume(percent: Int): ByteArray? = active.setVolume(percent)
    override fun setDRL(on: Boolean): ByteArray? = active.setDRL(on)
    override fun setLock(locked: Boolean): ByteArray? = active.setLock(locked)
    override fun setLockFollowup(locked: Boolean): ByteArray? = active.setLockFollowup(locked)
    override fun provideLockCode(code: String) = active.provideLockCode(code)
    override fun provideLockPassword(password: String) = active.provideLockPassword(password)
    override fun lockPrelude(): ByteArray? = active.lockPrelude()
    override fun resetTripMeter(): ByteArray? = active.resetTripMeter()
    override fun setBeeperVolume(level: Int): List<ByteArray>? = active.setBeeperVolume(level)

    override fun requestAuthKey(): ByteArray? = active.requestAuthKey()
    override fun verifyAuth(encryptedKey: ByteArray): ByteArray? = active.verifyAuth(encryptedKey)

    // Without this the composite answered the interface default (false) and
    // the repository never ran the connect handshake, however loudly the
    // family adapter asked for it. The V6's session keepalive hangs off
    // this flag.
    override fun requiresConnectAuth(): Boolean = active.requiresConnectAuth()

    override fun onRawNotification(rawBytes: ByteArray): List<DecodeResult> {
        // Post-connect family rescue. Veteran wheels (Sherman / Patton /
        // Lynx / Lynx S / Abrams / Oryx) share the HM-10 BLE profile with
        // KingSong and Begode, so when a Veteran wheel advertises a name
        // we don't recognise as Veteran (Lynx S in the wild has shipped
        // with names that don't contain "lynx"), the name-based router in
        // [pickAdapter] sticks us on the wrong adapter and the realtime
        // stream parses to zeros. The Veteran magic `DC 5A 5C` is unique
        // enough across the three HM-10 families to swap on first sight:
        // KingSong frames start with `AA 55`, Begode frames start with
        // `55 AA`. We only swap *away from* non-Veteran adapters so we
        // never bounce back and forth on stray bytes that happen to look
        // like the magic.
        //
        // Only from the other two HM-10 families, and only until telemetry has
        // decoded. A P6 sends its voltage first, and near full charge that
        // reads `DC 5A`; with the next byte `5C` (1 frame in 256) the magic
        // matched inside an InMotion frame and switched a working P6 to the
        // Veteran decoder for good: frozen readings on a link that still
        // looked connected. Encrypted Ninebot Z frames could match the same way.
        if (!familySettled && manualFamily == null &&
            (active is KingsongAdapter || active is BegodeAdapter) &&
            containsVeteranMagic(rawBytes)
        ) {
            active = veteran
            active.notifyConnectingTo(null)
        }
        // The same rescue for Begode. A Begode whose name is not in our list
        // (the Panther, issue #34) falls through the name router, and the
        // HM-10 fallback in [pickAdapterByDiscoveredServices] guesses KingSong:
        // it connected and showed nothing, every reading blank. The first
        // frame settles it. A KingSong notification always opens `AA 55`, so one that opens
        // `55 AA` is a Begode frame and cannot be anything KingSong sends.
        // Only away from the KingSong guess, never back, like the swap above.
        if (manualFamily == null && active is KingsongAdapter && startsWithBegodeHeader(rawBytes)) {
            active = begode
            active.notifyConnectingTo(connectingName)
        }
        val results = active.onRawNotification(rawBytes)
        if (!familySettled && results.any { it is DecodeResult.Telemetry }) familySettled = true
        return results
    }

    private fun startsWithBegodeHeader(bytes: ByteArray): Boolean =
        bytes.size >= 2 && bytes[0] == 0x55.toByte() && bytes[1] == 0xAA.toByte()

    private fun containsVeteranMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 3) return false
        var i = 0
        val end = bytes.size - 2
        while (i < end) {
            if (bytes[i] == 0xDC.toByte() &&
                bytes[i + 1] == 0x5A.toByte() &&
                bytes[i + 2] == 0x5C.toByte()
            ) return true
            i++
        }
        return false
    }

    override fun onDisconnect() {
        active.onDisconnect()
        familySettled = false
        // Reset the dispatch back to the verified default so the next
        // connect attempt starts from a clean state if the user picks a
        // different wheel.
        active = inmotion
    }

    // Connect-time protocol routing. The name -> family decision is the pure,
    // unit-tested [wheelFamilyForName]; here we only map the family to the
    // injected adapter instance.
    private fun pickAdapter(deviceName: String?): WheelAdapter = adapterFor(wheelFamilyForName(deviceName))

    private fun adapterFor(family: WheelFamily): WheelAdapter =
        when (family) {
            WheelFamily.INMOTION_V1 -> inmotionV1
            WheelFamily.KINGSONG -> kingsong
            WheelFamily.VETERAN -> veteran
            WheelFamily.NINEBOT -> ninebot
            WheelFamily.BEGODE -> begode
            WheelFamily.INMOTION_V2 -> inmotion
        }
}
