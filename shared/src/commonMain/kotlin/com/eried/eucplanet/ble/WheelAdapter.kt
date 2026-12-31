package com.eried.eucplanet.ble

import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.data.model.WheelSettings
import com.eried.eucplanet.platform.format
import com.eried.eucplanet.util.BatteryPercentEstimator
import kotlin.uuid.Uuid

/**
 * BLE GATT profile a wheel adapter binds to. Each protocol family advertises a
 * different combination: InMotion V2 uses Nordic UART, InMotion V1 uses the
 * proprietary InMotion service, KingSong uses 0xFFE0/FFE1, Gotway/Veteran also
 * use 0xFFE0/FFE1 (disambiguated by first packet bytes after connect).
 *
 * The connection manager reads this from the active adapter on service discovery.
 *
 * [writeType] picks `WRITE_TYPE_DEFAULT` (with response) vs `WRITE_TYPE_NO_RESPONSE`.
 * HM-10 modules (KingSong / Begode / Veteran / Ninebot legacy) are notorious for
 * unreliable write-with-response ACKs, so the whole family uses NO_RESPONSE.
 * V2 (Nordic UART) keeps the safer `DEFAULT` because V14 / P6 protocols have
 * application-level checksums and the Nordic firmware honors L2CAP-level ACKs
 * reliably.
 */
/**
 * The GATT write types and properties [BleProfile] uses, with the values of
 * `android.bluetooth.BluetoothGattCharacteristic` (pinned by GattCharacteristicTest).
 * The iOS link maps them to CoreBluetooth's write types.
 */
object GattCharacteristic {
    const val WRITE_TYPE_NO_RESPONSE = 1
    const val WRITE_TYPE_DEFAULT = 2
    const val PROPERTY_WRITE_NO_RESPONSE = 4
    const val PROPERTY_WRITE = 8
}

data class BleProfile(
    val serviceUuid: Uuid,
    /** Characteristic the adapter writes commands to. */
    val writeCharacteristic: Uuid,
    /** Characteristic the wheel sends notifications on. */
    val notifyCharacteristic: Uuid,
    /** GATT write type for outbound commands on this profile. */
    val writeType: Int = GattCharacteristic.WRITE_TYPE_DEFAULT,
    /**
     * Service that holds [writeCharacteristic] when it is NOT the same as
     * [serviceUuid]. Null (the common case) means notify and write share one
     * service, like Nordic UART and HM-10. InMotion V1 is the exception: it
     * splits the profile across two services (notify 0xFFE4 under 0xFFE0,
     * write 0xFFE9 under 0xFFE5), so it sets this. Resolve via
     * [effectiveWriteServiceUuid] rather than reading this directly.
     */
    val writeServiceUuid: Uuid? = null,
    /**
     * Largest write the wheel is handed in one go, or 0 for no limit.
     *
     * A frame longer than the 20 bytes a 23-byte MTU carries does not fail on
     * Android: the stack quietly turns it into a GATT long write, a Prepare
     * Write per 18 bytes plus an Execute Write, which the wheel's BLE module
     * has to buffer and commit. InMotion V1 frames are never shorter than 22
     * bytes and the MTU is never raised on that family, so every poll went out
     * that way, several times a second, and the link kept dropping where
     * WheelLog's did not. WheelLog writes each V1 frame as consecutive
     * 20-byte pieces instead, and so does this when the profile sets a limit.
     */
    val writeChunkBytes: Int = 0
) {
    /** Service that holds [writeCharacteristic]; falls back to [serviceUuid]. */
    val effectiveWriteServiceUuid: Uuid get() = writeServiceUuid ?: serviceUuid

    /**
     * [data] as the writes that go on the air, in order. One piece, the frame
     * itself, unless [writeChunkBytes] is set and the frame is longer.
     */
    fun writePieces(data: ByteArray): List<ByteArray> {
        if (writeChunkBytes <= 0 || data.size <= writeChunkBytes) return listOf(data)
        return (data.indices step writeChunkBytes).map { start ->
            data.copyOfRange(start, minOf(start + writeChunkBytes, data.size))
        }
    }

    companion object {
        /**
         * The write type to really use, given what the wheel's discovered
         * write characteristic supports.
         *
         * A characteristic advertising only WRITE_NO_RESPONSE cannot take a
         * write-with-response: the bytes never reach the firmware, so the
         * wheel stays silent and every ACK wait runs out. The InMotion V6 is
         * that wheel - its Nordic UART RX is no-response only, while the
         * V11-V14 and P6 firmware accepts both - which is why the profile
         * alone cannot decide this. Only a characteristic that genuinely
         * cannot do write-with-response is switched, so families that need
         * the ATT retransmit (InMotion V1) keep their profile setting.
         *
         * [charProperties] of 0 means the properties are unknown; the
         * profile's choice stands.
         */
        fun writeTypeFor(profileWriteType: Int, charProperties: Int): Int {
            val canWrite = charProperties and GattCharacteristic.PROPERTY_WRITE != 0
            val canWriteNoResponse =
                charProperties and GattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
            return if (!canWrite && canWriteNoResponse) {
                GattCharacteristic.WRITE_TYPE_NO_RESPONSE
            } else {
                profileWriteType
            }
        }

        /**
         * The Service Mode line saying what the write characteristic offers
         * and which write type the link uses: the first thing to check when a
         * wheel connects but says nothing. Both phones log it.
         */
        fun writeTypeNote(charProperties: Int, resolvedWriteType: Int, switched: Boolean): String =
            "Write characteristic props=0x${"%02x".format(charProperties)}" +
                " (" + buildString {
                    if (charProperties and GattCharacteristic.PROPERTY_WRITE != 0) append("write ")
                    if (charProperties and GattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
                        append("write-no-response")
                    }
                }.trim().ifEmpty { "none" } + ")" +
                ", using " +
                (if (resolvedWriteType == GattCharacteristic.WRITE_TYPE_NO_RESPONSE) {
                    "write-no-response"
                } else "write-with-response") +
                (if (switched) " (switched from the family default)" else "")

        /** Nordic UART used by the InMotion V2 family (V11/V12/V13/V14). */
        val NORDIC_UART = BleProfile(
            serviceUuid = Uuid.parse("6e400001-b5a3-f393-e0a9-e50e24dcca9e"),
            writeCharacteristic = Uuid.parse("6e400002-b5a3-f393-e0a9-e50e24dcca9e"),
            notifyCharacteristic = Uuid.parse("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        )

        /**
         * HM-10 / JNHuaMao profile shared by KingSong, Begode/Gotway and
         * Veteran wheels. Same service+characteristic UUIDs across all
         * three brands; the wheel is identified post-connect by sniffing
         * the first frame's magic bytes (`AA 55` = KingSong, `55 AA` =
         * Begode, `DC 5A 5C` = Veteran).
         *
         * Writes use NO_RESPONSE. The CC2540/CC2541 modules in these
         * wheels do not reliably deliver onCharacteristicWrite with
         * WRITE_TYPE_DEFAULT, which previously had us leaning on a
         * 200 ms writeReady-timeout fallback. NO_RESPONSE removes that race.
         */
        val HM10 = BleProfile(
            serviceUuid = Uuid.parse("0000ffe0-0000-1000-8000-00805f9b34fb"),
            writeCharacteristic = Uuid.parse("0000ffe1-0000-1000-8000-00805f9b34fb"),
            notifyCharacteristic = Uuid.parse("0000ffe1-0000-1000-8000-00805f9b34fb"),
            writeType = GattCharacteristic.WRITE_TYPE_NO_RESPONSE
        )

        /**
         * InMotion V1 (V5 / V8 / V10 / L6 / R-series / V3): proprietary
         * 0xFFEx profile split across two services. Notify characteristic
         * 0xFFE4 lives under service 0xFFE0; write characteristic 0xFFE9
         * lives under service 0xFFE5. Distinct from KingSong / Begode /
         * Veteran (all single-service 0xFFE0 / 0xFFE1) and from V2 (Nordic
         * UART). See docs/protocols/inmotion_v1.md section 1.
         */
        val INMOTION_V1 = BleProfile(
            serviceUuid = Uuid.parse("0000ffe0-0000-1000-8000-00805f9b34fb"),
            writeCharacteristic = Uuid.parse("0000ffe9-0000-1000-8000-00805f9b34fb"),
            notifyCharacteristic = Uuid.parse("0000ffe4-0000-1000-8000-00805f9b34fb"),
            // Write characteristic 0xFFE9 lives under its own service 0xFFE5,
            // NOT the 0xFFE0 notify service. Without this the write char lookup
            // returns null on service discovery and the connect is torn down,
            // so no InMotion V1 wheel (V5 / V8 / V10 / V10F / L6) could connect.
            writeServiceUuid = Uuid.parse("0000ffe5-0000-1000-8000-00805f9b34fb"),
            // The MTU stays at 23 on this family (see markReadyAndConnected), so
            // 20 bytes is what one plain write carries.
            writeChunkBytes = 20
            // Keep WRITE_TYPE_DEFAULT (write-with-response). DO NOT switch to
            // NO_RESPONSE - it is A/B PROVEN to break V8S connect: on the same
            // build where DEFAULT connects first-try, NO_RESPONSE makes the wheel
            // never ack INMOTI/PIN (no 0x0F550307), just loop 0x0F060101 until
            // status=8. Write-with-response's ATT-layer retransmit is required so
            // the password writes actually reach the wheel on this phone/link;
            // no-response writes get lost over the air. The occasional harmless
            // code-201 write collisions under DEFAULT never block connect and are
            // the lesser evil. (EUC World does use no-response, but on our stack
            // it does not deliver reliably; this was confirmed twice.)
        )
    }
}

/**
 * Per-protocol-family wheel adapter. Each BLE-protocol family (InMotion V2, V1,
 * KingSong, Gotway, Veteran, ...) has one implementation; the repository talks
 * only to this interface so the same UI can drive any wheel.
 *
 * Methods that don't apply to a given family
 * return null; the repository checks and skips silently. The UI consults
 * [capabilities] to gray out unsupported actions.
 *
 * Auth state for lock/unlock (V14-specific) is exposed as [requestAuthKey] /
 * [verifyAuth] returning packets; the repository drives the handshake. Adapters
 * without auth return null for both, and the repository's lock path handles that.
 */
interface WheelAdapter {
    val familyId: String
    val capabilities: WheelCapabilities

    /** BLE service + characteristic UUIDs the adapter binds to on connect. */
    fun bleProfile(): BleProfile = BleProfile.NORDIC_UART

    /**
     * Hook called once per connect attempt with the BLE advertised name (when
     * available). Adapters can use it to pre-select a model variant before the
     * first packet is sent, e.g., the InMotion P6 broadcasts as `P6-XXXXXXXX`
     * and uses an extended-routing-only command set, so we pick the P6 code
     * path before the legacy carType query reaches the wheel and times out.
     * Default is a no-op.
     *
     * Returns a [DecodeResult.ModelName] when the name alone is enough to
     * identify the wheel; the BLE layer emits it immediately so the slider
     * cap and other model-keyed UI bits don't have to wait for the wheel's
     * own info-bundle round-trip. Default returns null.
     */
    fun notifyConnectingTo(deviceName: String?): DecodeResult.ModelName? = null

    /**
     * Post-connect adapter rescue. The BLE layer calls this when the active
     * adapter's [bleProfile] service is NOT among the wheel's discovered GATT
     * services, signalling the name-based pre-selection was wrong (e.g. an
     * S18 advertising as `RW` falling through to the InMotion V2 default).
     *
     * The dispatcher implementation walks the discovered service UUIDs and
     * may re-route the active sub-adapter to whichever family matches.
     * Returns true if the new active adapter's service is in the wheel's
     * GATT tree (caller can retry the lookup and continue); false if no
     * known adapter matches (caller should bail and surface as disconnect).
     *
     * Default: no-op returning false. Only [CompositeWheelAdapter] overrides.
     */
    fun pickAdapterByDiscoveredServices(
        discoveredServiceUuids: Set<Uuid>,
        deviceName: String?
    ): Boolean = false

    /** Packets sent in order on first connect, before the realtime poll loop starts. */
    fun initSequence(): List<ByteArray>

    /** Sent every 250 ms during the polling loop. */
    fun pollRealtime(): ByteArray

    /** Sent occasionally during the polling loop to refresh wheel-side settings. */
    fun pollSettings(): ByteArray

    /** Sent occasionally during the polling loop to refresh extended stats
     *  (P6: the totalStats / Detailed Data response that carries motor and
     *  driver-board temperatures). Return null if the wheel doesn't have
     *  this query. */
    fun pollStats(): ByteArray? = null

    // --- Control commands. Return null if the wheel doesn't support the action. ---
    fun horn(): ByteArray?

    /**
     * Optional second frame sent immediately after [horn]. Veteran's current
     * (Lynx-class) firmware only beeps when the `LkAp` horn frame is followed
     * by an `LdAp` companion frame, so [VeteranAdapter] returns it here. Default
     * null for families whose horn is a single write.
     */
    fun hornFollowup(): ByteArray? = null

    fun setLight(on: Boolean): ByteArray?

    /**
     * Optional second frame sent immediately after [setLight], for families
     * whose headlight command is a two-frame write. Veteran drives the high
     * beam as an `LkAp` + `LdAp` pair, so [VeteranAdapter] returns the `LdAp`
     * companion here. Default null (single-write headlight).
     */
    fun setLightFollowup(on: Boolean): ByteArray? = null

    fun setMaxSpeed(tiltbackKmh: Float, alarmKmh: Float): ByteArray?

    /**
     * Optional second packet sent right after [setMaxSpeed]. Veteran sends its
     * tiltback frame here, Ninebot Z enables limited mode. Return null
     * for wheels that set the speed in a single write.
     */
    fun setMaxSpeedCommit(tiltbackKmh: Float): ByteArray? = null

    /**
     * Optional third packet for the P6: sets the alarm-speed threshold
     * separately via the same `60 3e` flash-commit opcode. Returns null
     * for wheels where the alarm threshold ships in the [setMaxSpeed]
     * packet (V14 family) or where alarm isn't a separate setting.
     */
    fun setAlarmSpeedCommit(alarmKmh: Float): ByteArray? = null

    fun setVolume(percent: Int): ByteArray?
    fun setDRL(on: Boolean): ByteArray?
    fun setLock(locked: Boolean): ByteArray?

    /**
     * Tail bytes to write immediately after [setLock], on wheels whose lock
     * frame exceeds the default ATT MTU and must be sent as two writes. The
     * caller writes [setLock] first, then this. Default null for families
     * whose lock fits in one packet. Veteran (Lynx-class, 25-byte LdAp lock
     * frame) returns the trailing 5 bytes (valueByte + CRC32) here; without
     * the split the wheel only receives the first 20 bytes and the CRC check
     * fails on the wheel side, so the lock silently no-ops, the exact
     * symptom users reported.
     */
    fun setLockFollowup(locked: Boolean): ByteArray? = null

    /** Hand the adapter the unlock code before a lock command. Only KingSong
     *  uses one (six digits, from Advanced settings; the unlock frame carries it). */
    fun provideLockCode(code: String) {}

    /** Hand the adapter the wheel's app password, "" for none. Only KingSong
     *  uses one: with a password set the wheel ignores lock and unlock until
     *  it has been sent in the session. */
    fun provideLockPassword(password: String) {}

    /** A frame to write right before a lock or unlock command, or null. The
     *  repository writes it on every lock action and the adapter may also put
     *  it in its init sequence; cheap to repeat, fatal to forget. */
    fun lockPrelude(): ByteArray? = null

    /**
     * Resets the wheel's onboard trip meter (the field reported as
     * [com.eried.eucplanet.data.model.WheelData.tripDistance]) by sending the
     * family-specific reset command. Returns null on wheels where the
     * protocol has no documented reset command, and Veteran is the only family
     * with a public one today (CLEARMETER). That is no longer a dead end for
     * anyone else: the Reset metrics action clears the app's trip meter and
     * metric history regardless, and only mentions the wheel's own odometer
     * when a command actually went out.
     */
    fun resetTripMeter(): ByteArray? = null

    /**
     * The wheel's own beeper volume, 1..9, as the writes to send in order,
     * spaced by the repository (see WheelRepository.setBeeperVolume). Null on
     * families that have none.
     */
    fun setBeeperVolume(level: Int): List<ByteArray>? = null

    // --- V14-style password auth. Adapters without auth return null. ---
    fun requestAuthKey(): ByteArray?
    fun verifyAuth(encryptedKey: ByteArray): ByteArray?

    /**
     * Whether the wheel needs the password auth handshake to be run once
     * right after [initSequence] finishes, before any control writes. Set to
     * true for wheels where the firmware silently drops control commands
     * (light, horn, max-speed) until the connect-time handshake completes.
     *
     * Confirmed case: InMotion V6, which needs the handshake repeated to
     * keep its session. The P6 is deliberately not enabled, see
     * [InMotionV2Adapter.requiresConnectAuth].
     *
     * Default false (no extra writes); the lock path runs auth on demand
     * via [requestAuthKey] / [verifyAuth] regardless of this flag.
     */
    fun requiresConnectAuth(): Boolean = false

    /**
     * Process a raw BLE notification and return zero or more decoded results.
     *
     * Each protocol family handles its own framing here: InMotion V2 reassembles
     * packets across notifications and parses the AA AA … XOR-checksum frame,
     * KingSong reads a fixed 20-byte structure, Veteran walks the DC 5A 5C state
     * machine, etc. Returning a list lets one notification carry multiple frames
     * (uncommon but possible when the wheel batches them tighter than the MTU).
     *
     * Adapters with persistent framing state (reassembly buffers) reset it in
     * [onDisconnect]; the connection manager guarantees that hook is called.
     */
    fun onRawNotification(rawBytes: ByteArray): List<DecodeResult>

    /**
     * Called by the connection manager on disconnect so adapters can reset any
     * connection-scoped state (reassembly buffers, detected model, etc.). Default
     * is a no-op for stateless adapters.
     */
    fun onDisconnect() {}

    /**
     * Per-wheel diagnostic test commands shown in the Wheel Diagnostics dialog
     * (Service Mode). Each entry becomes a tappable button; the user taps to
     * fire the bytes and watches the live log to see what the wheel does. This
     * is how we narrow down opcodes the wheel actually obeys vs. ones that
     * look right on paper but get silently dropped.
     *
     * The default empty list keeps wheels with no diagnostic guesses out of
     * the dialog; adapters override when they have hypotheses to test.
     */
    fun getDiagnosticCommands(): List<com.eried.eucplanet.diagnostics.DiagnosticCommand> = emptyList()

    /**
     * Friendly name for the wheel family. Used in Service Mode's wheel-family
     * pickers so the user can browse any family's catalogue regardless of
     * what's actually connected. Defaults to [familyId].
     */
    val familyDisplayName: String get() = familyId

    /**
     * Pack voltage at full charge for the connected wheel, in volts, once the
     * family has identified a model. Null until then, and for families whose
     * model table does not record it.
     *
     * Every family already keeps this number for its own models, so each
     * adapter just points at the one it detected rather than answering a
     * battery-specific question of its own.
     */
    val nominalPackVoltage: Int? get() = null

    /**
     * Cells in series for the connected wheel, derived from
     * [nominalPackVoltage] at 4.2 V per cell.
     *
     * Used to turn pack voltage into a per-cell voltage for the display-only
     * battery estimate; null means the rider's own setting is used instead,
     * because a live pack voltage alone cannot separate a 20S from a 30S.
     * Never sent to the wheel.
     */
    val seriesCells: Int?
        get() = nominalPackVoltage
            ?.takeIf { it > 0 }
            ?.let { BatteryPercentEstimator.seriesCellsFor(it) }

    /**
     * Brand the connected wheel belongs to, e.g. "InMotion" / "Begode".
     * Derived from [familyId] so every family resolves the same way, with no
     * model detection. The dashboard can show it as the wheel name directly.
     */
    val brand: String get() = when (familyId) {
        "begode" -> "Begode"
        "kingsong" -> "KingSong"
        // Internal familyId is the legacy "veteran" string (kept for stored
        // profiles / custom commands / settings). The brand on the chassis,
        // packaging and distributor pages is LeaperKim (Guangzhou Veteran
        // Intelligent Technology Co.); Veteran was just the original
        // product line.
        "veteran" -> "LeaperKim"
        "ninebot" -> "Ninebot"
        "inmotion_v1", "inmotion_v2" -> "InMotion"
        else -> familyDisplayName
    }

    /**
     * Service Mode "Inspect" tab subscribes to NOTE entries whose text starts
     * with one of these prefixes. Adapters that log realtime / detail bodies
     * via DiagnosticsLogger.note() should list those prefixes here so the
     * picker offers them. Default empty.
     */
    fun inspectMessageTypes(): List<String> = emptyList()
}

/**
 * Output of [WheelAdapter.onRawNotification]. The repository switches on this to update its
 * state flows (telemetry / settings / identity / auth state).
 */
sealed class DecodeResult {
    data class Telemetry(val data: WheelData) : DecodeResult()
    data class Settings(val data: WheelSettings) : DecodeResult()
    /**
     * Wheel-reported identity. [model] is the family's model enum
     * ([InMotionV2Model], [VeteranModel], ...), null if the wheel
     * reports an ID we don't recognize. Adapters keep [name] populated regardless
     * for display.
     */
    data class ModelName(val name: String, val model: Any? = null) : DecodeResult()
    /** Wheel-reported serial number. Stays out of [ModelName.name] so the
     *  eucstats upload meta keeps `model` uniform across families (e.g.
     *  "InMotion P6", never "InMotion P6 (SN12345)") and the `serial` slot
     *  carries the per-unit identifier separately. */
    data class Serial(val serial: String) : DecodeResult()
    data class Firmware(val display: String, val mainBoard: String, val driverBoard: String, val ble: String) : DecodeResult()
    data class TotalDistance(val km: Float) : DecodeResult()
    data class AuthKey(val encryptedKey: ByteArray) : DecodeResult() {
        override fun equals(other: Any?): Boolean =
            other is AuthKey && encryptedKey.contentEquals(other.encryptedKey)
        override fun hashCode(): Int = encryptedKey.contentHashCode()
    }
    data class AuthConfirm(val success: Boolean) : DecodeResult()
    /** One sub-frame of smart-BMS data. Cells arrive in rolling pages
     *  (pages 1+2+3 for single-pack, 5+6+7 for the second pack), so the
     *  caller merges successive slices into a full per-cell view. Veteran
     *  smart-BMS wheels (Lynx, Sherman L, Patton with smart BMS, Oryx,
     *  NOSFET) ship this; older models that don't have a smart BMS never
     *  emit it. */
    data class Bms(
        val packIndex: Int,
        /** Per-cell pack voltages in V, indexed by absolute cell number. Only
         *  the range this slice covered ([cellRangeStart] inclusive,
         *  length = cellVoltages.size) is meaningful. */
        val cellVoltages: List<Float>? = null,
        val cellRangeStart: Int? = null,
        val bmsTempsC: List<Float>? = null,
        val packCurrent1A: Float? = null,
        val packCurrent2A: Float? = null,
    ) : DecodeResult()
    data object Unknown : DecodeResult()
}

/**
 * What features a given wheel exposes via BLE. The UI consults this to gray out
 * action buttons and hide settings sections that don't apply to the connected
 * wheel. New capabilities should only be added when at least one wheel supports
 * them; empty defaults keep new adapters honest about declaring support.
 */
data class WheelCapabilities(
    val hasHorn: Boolean = false,
    val hasLight: Boolean = false,
    val hasLock: Boolean = false,
    val hasMaxSpeed: Boolean = false,
    val hasAlarmSpeed: Boolean = false,
    val hasVolume: Boolean = false,
    val hasDRL: Boolean = false,
    val needsAuthForLock: Boolean = false,
    /**
     * The wheel puts a real charge current on the wire, so plugging it in shows
     * up as a signed current the app can both detect and integrate.
     *
     * Both InMotion families report nothing useful: the board keeps reporting
     * its own idle draw (a V8S sits around +0.02 A through a three-hour charge)
     * and the charger's current never appears. Charge detection there falls back
     * to the percentage climbing, and charged energy to the pack size, because
     * integrating that idle draw yields the board's own consumption filed as a
     * charge - the "Used 4 Wh" a rider saw against +54 % added.
     */
    val reportsChargeCurrent: Boolean = true,
    /**
     * Positive current is known to mean drawing from the battery. False for
     * Begode and LeaperKim / NOSFET, where the sign follows the motor's wiring
     * and differs between wheels: there the ride itself tells which way is
     * consumption, see [com.eried.eucplanet.data.repository.SessionEnergy].
     */
    val currentSignKnown: Boolean = true,
    /**
     * The wheel states its lock only in reply to the app asking, never in its
     * regular telemetry. Until that reply lands after a connect the app does
     * not know the lock, so the tile waits instead of guessing "unlocked" and
     * offering to lock a wheel that already is (issue #19, KS-18XL).
     */
    val lockStateOnRequestOnly: Boolean = false,
    /** The wheel's beeper volume can be set (1..9), see [WheelAdapter.setBeeperVolume]. */
    val hasBeeperVolume: Boolean = false,
    /**
     * The alarm speed in the wheel's settings reply is real. False when the
     * wheel has no alarm speed at all (InMotion V6): the app then keeps its
     * stored alarm instead of adopting the reply's value as a wheel-side change.
     */
    val reportsAlarmSpeed: Boolean = true,
) {
    companion object {
        /** V11/V12/V13/V14: full feature set, lock requires password auth. */
        val INMOTION_V2 = WheelCapabilities(
            hasHorn = true,
            hasLight = true,
            hasLock = true,
            hasMaxSpeed = true,
            hasAlarmSpeed = true,
            hasVolume = true,
            hasDRL = true,
            needsAuthForLock = true,
            // V14 and P6 both read ~0 A while charging: the charge flag says
            // they are charging, the current never does.
            reportsChargeCurrent = false,
        )

        /**
         * InMotion V6: the V2 set, minus an alarm speed. The official app sets
         * tilt-back only, and the settings page has no alarm in it.
         */
        val INMOTION_V6 = INMOTION_V2.copy(hasAlarmSpeed = false, reportsAlarmSpeed = false)

        /**
         * InMotion V1 family (V5 / V8 / V10 / L6 / Glide 3 / R-series).
         * Horn and headlight are universal. Volume + DRL are firmware-
         * dependent (V8F / V8S / V10 family / Glide 3 only); the adapter
         * narrows them per detected model. Lock is the remote-control
         * sub-command 0x03 / 0x04. Alarm
         * speed is not user-configurable on V1; alarms are firmware
         * tilt-back triggers reported via the async alert frame.
         */
        val INMOTION_V1 = WheelCapabilities(
            hasHorn = true,
            hasLight = true,
            // A V8S capture
            // of the InMotion app shows it sending remote-control sub-commands
            // 0x03 / 0x04 and the wheel acking them. needsAuthForLock stays
            // false: V1's password handshake already ran at connect, and the
            // V14 challenge/response does not exist on this family.
            hasLock = true,
            hasMaxSpeed = true,
            hasAlarmSpeed = false,
            hasVolume = true,
            hasDRL = true,
            needsAuthForLock = false,
            // No charge current: a V8S on the charger keeps reporting the
            // board's own idle draw. V8F / V8S / V10 do state charging in
            // their work mode (InMotionV1Parser); the other models have only
            // the percentage climbing.
            reportsChargeCurrent = false,
        )

        /** KingSong KS-* wheels: lock with a six-digit unlock code, no volume control. */
        val KINGSONG = WheelCapabilities(
            hasHorn = true,
            hasLight = true,
            // 0x5D lock / unlock-with-code, 0x5E ask, 0x5F state: from the
            // KS-18XL capture in issue #19 (2026-09-16), see KingsongCommands.
            hasLock = true,
            hasMaxSpeed = true,
            hasAlarmSpeed = true,
            hasVolume = false,
            hasDRL = false,
            needsAuthForLock = false,
            lockStateOnRequestOnly = true,
        )

        /**
         * Begode/Gotway: no software lock (dismount only), no native
         * volume control. Light is 3-state (off / on / strobe); the on/off
         * toggle never selects strobe. No speed limits from
         * the app yet: the W/Y/HL/b sequence exists (BegodeCommands) but is
         * not sent outside Service Mode, so the rider sets them on the wheel
         * and the app does not offer controls that would do nothing.
         */
        val BEGODE = WheelCapabilities(
            hasHorn = true,
            hasLight = true,
            hasLock = false,
            hasMaxSpeed = false,
            hasAlarmSpeed = false,
            hasVolume = false,
            hasDRL = false,
            needsAuthForLock = false,
            hasBeeperVolume = true,
            currentSignKnown = false,
        )

        /**
         * Veteran: rich telemetry (cells, BMS) plus the LeaperKim-decoded
         * write set, horn, low + high beam, pedal stiffness, reset trip,
         * tiltback / alarm speed, and the 25-byte LdAp software-lock frame
         * captured from a Lynx S btsnoop in June 2026.
         */
        val VETERAN = WheelCapabilities(
            currentSignKnown = false,
            hasHorn = true,
            hasLight = true,
            hasLock = true,        // LdAp 25-byte frame (Lynx S capture, no PIN)
            hasMaxSpeed = true,    // LdAp 17-byte frame (decoded from a captured LeaperKim session)
            hasAlarmSpeed = true,  // LkAp 17-byte frame (same source)
            hasVolume = false,
            hasDRL = false,
            needsAuthForLock = false
        )

        /**
         * Ninebot Z (Z6 / Z10 / new-stack E+ / Mini Plus): full settings
         * surface. No documented horn opcode but lock, speed limit, three
         * alarm slots, LED, volume, and DRL via DriveFlags bit 0 are all
         * writable. The wheel does NOT enforce a PIN for lock; the
         * encrypted handshake is the security gate, so [needsAuthForLock]
         * stays false here. Spec section 19.
         */
        val NINEBOT_Z = WheelCapabilities(
            hasHorn = false,
            hasLight = true,
            hasLock = true,
            hasMaxSpeed = true,
            hasAlarmSpeed = true,
            hasVolume = true,
            hasDRL = true,
            needsAuthForLock = false
        )

        /**
         * Ninebot legacy (One E / E+ / S2 / Mini / Mini Pro): read-only
         * telemetry over BLE. The legacy stack does not expose lock,
         * alarms, lights, volume, or LED through any documented parameter
         * (spec section 16). Settings changes require the official Ninebot
         * app over a side channel we don't cover.
         */
        val NINEBOT_LEGACY = WheelCapabilities(
            hasHorn = false,
            hasLight = false,
            hasLock = false,
            hasMaxSpeed = false,
            hasAlarmSpeed = false,
            hasVolume = false,
            hasDRL = false,
            needsAuthForLock = false
        )
    }
}
