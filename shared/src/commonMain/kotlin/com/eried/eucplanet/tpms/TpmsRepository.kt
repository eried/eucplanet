package com.eried.eucplanet.tpms

import com.eried.eucplanet.data.repository.TyrePressureFeed
import com.eried.eucplanet.platform.System
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.Volatile

/**
 * The one place that knows the tyre's pressure, whoever measured it.
 *
 * Pressure used to have exactly one producer: [com.eried.eucplanet.ble
 * .InMotionV2Parser] reading the P6's realtime frame, straight onto WheelData
 * where every surface picked it up. That works until there are two sources,
 * and then "the tire pressure" needs somewhere to be decided rather than being
 * whatever wrote last.
 *
 * Sources push in here ([submitWheel], [submitPaired]) and [current] answers.
 * The rules live in [TpmsPolicy] so they are testable without a sensor.
 *
 * This is the value the dashboard reads: WheelRepository submits the wheel's
 * relayed pressure here on every frame and copies [current] back into
 * WheelData, so every tile, alarm, widget and HUD sees whichever source won.
 */
class TpmsRepository(
    private val pairing: TpmsPairingStore,
    private val readings: TpmsReadingCache = TpmsReadingCache.None,
) : TyrePressureFeed {

    /** For tests, which want the rules without a settings store behind them. */
    constructor() : this(TpmsPairingStore.None)

    /** Guards adopt, forget and mutate, as @Synchronized on this did. */
    private val lock = SynchronizedObject()

    // Written from the BLE callback thread, read from wherever recompute
    // happens to run.
    @Volatile private var wheelReading: TpmsReading? = null
    @Volatile private var pairedReading: TpmsReading? = null

    private val _pairedAddress = MutableStateFlow<String?>(null)

    /**
     * The first paired sensor, or null when none is paired. The scanner
     * follows it to start and stop monitoring.
     */
    val pairedAddress: StateFlow<String?> = _pairedAddress.asStateFlow()

    fun adopt(address: String): Unit = synchronized(lock) {
        if (_sensors.value.any { it.address == address }) return
        _sensors.value = _sensors.value + SensorState(address)
        _pairedAddress.value = _sensors.value.firstOrNull()?.address
        pairing.saveAll(_sensors.value.map { it.address })
    }

    /** Forget one cap, leaving the rider's other wheels alone. */
    fun forget(address: String, nowMs: Long = System.currentTimeMillis()): Unit = synchronized(lock) {
        _sensors.value = _sensors.value.filterNot { it.address == address }
        // Clear the last addressless reading too, or recompute's fallback
        // resurrects the cap that was just deleted and keeps publishing its
        // pressure.
        if (_sensors.value.isEmpty()) pairedReading = null
        _pairedAddress.value = _sensors.value.firstOrNull()?.address
        pairing.saveAll(_sensors.value.map { it.address })
        persist()
        // The clock is passed in like everywhere else here, so the handover
        // back to the wheel can be argued with in a test instead of depending
        // on what time it happens to be.
        recompute(nowMs)
    }

    private val _current = MutableStateFlow<TpmsReading?>(null)

    /** The reading to show, or null when nothing fresh is reporting. */
    override val current: StateFlow<TpmsReading?> = _current.asStateFlow()

    /**
     * Everything one cap is currently saying.
     *
     * Temperature and battery sit beside the pressure rather than folded into
     * it: a cap measures the air it sits in, so a hot tyre reads high, and a
     * rider looking at a pressure that drifted wants to know whether the tyre
     * or the weather moved.
     *
     * [kpa] is null until the sensor has spoken since the app started. That is
     * not a fault: these caps transmit when the pressure moves and stay quiet
     * on a settled tyre, so a fresh app legitimately has a paired sensor and
     * no number for it.
     */
    data class SensorState(
        val address: String,
        val kpa: Float? = null,
        val tempC: Float? = null,
        val volts: Float? = null,
        /** Battery 0..100: the cap's own, or worked out from [volts] by [TpmsBattery]. */
        val batteryPercent: Int? = null,
        /** What the cap says it is doing; only leakage and inflation matter. */
        val state: LyTpmsDecoder.State? = null,
        val atMs: Long = 0L,
        /** The cap reports at a fixed interval, see [TpmsFamilies.speaksOnAClock]. */
        val onClock: Boolean = false,
    )

    private val _sensors = MutableStateFlow<List<SensorState>>(emptyList())

    /** Every paired cap, in the order the rider added them. */
    val sensors: StateFlow<List<SensorState>> = _sensors.asStateFlow()

    /**
     * Brings back each paired cap's last reading from before the app closed,
     * while it is still young enough to have been kept in memory.
     *
     * A parked cap can stay quiet for minutes, so without this a fresh app
     * showed nothing and announced nothing until the cap happened to speak.
     * A cap that was forgotten, a reading from the future (a clock that moved
     * back) and one older than a reading heard since launch are skipped.
     */
    internal fun restore(saved: List<SensorState>, nowMs: Long) {
        synchronized(lock) {
            val list = _sensors.value.toMutableList()
            for (s in saved) {
                if (s.kpa == null || s.atMs > nowMs) continue
                if (nowMs - s.atMs >= TpmsPolicy.PAIRED_STALE_AFTER_MS) continue
                val i = list.indexOfFirst { it.address == s.address }
                if (i < 0 || list[i].atMs >= s.atMs) continue
                list[i] = s.copy(state = null)
            }
            _sensors.value = list
        }
        recompute(nowMs)
    }

    /** Hands every cap that has a reading to the cache. */
    private fun persist() = readings.save(_sensors.value.filter { it.kpa != null })

    private fun mutate(address: String, block: (SensorState) -> SensorState): Unit = synchronized(lock) {
        val list = _sensors.value
        val i = list.indexOfFirst { it.address == address }
        _sensors.value =
            if (i >= 0) list.toMutableList().also { it[i] = block(it[i]) }
            else list + block(SensorState(address))
    }

    fun submitPairedTemp(address: String, celsius: Float?) {
        if (celsius == null) return
        mutate(address) { it.copy(tempC = celsius) }
        republishExtras()
        persist()
    }

    fun submitPairedVolts(address: String, volts: Float?) {
        if (volts == null) return
        mutate(address) { it.copy(volts = volts, batteryPercent = TpmsBattery.percentOf(volts)) }
        republishExtras()
        persist()
    }

    /** A cap that sends its battery as a percent rather than volts. */
    fun submitPairedPercent(address: String, percent: Int?) {
        if (percent == null) return
        mutate(address) { it.copy(batteryPercent = percent) }
        republishExtras()
        persist()
    }

    fun submitPairedState(address: String, state: LyTpmsDecoder.State?) {
        if (state != null) mutate(address) { it.copy(state = state) }
    }

    /**
     * Puts the active cap's battery and temperature on the published reading.
     *
     * Both arrive just after the pressure in the same packet, so without this
     * they would wait for the next pressure. Which sensor is active is not
     * looked at again here; that stays [recompute]'s job.
     */
    private fun republishExtras() {
        val cur = _current.value ?: return
        val address = _activeAddress.value ?: return
        if (cur.source != TpmsSource.PAIRED) return
        val s = _sensors.value.firstOrNull { it.address == address } ?: return
        if (s.batteryPercent != cur.batteryPercent || s.tempC != cur.tempC) {
            _current.value = cur.copy(batteryPercent = s.batteryPercent, tempC = s.tempC)
        }
    }

    /** Convenience for the surfaces that only want a number; 0 when silent. */
    val pressureKpa: StateFlow<Float>
        get() = _pressureKpa.asStateFlow()
    private val _pressureKpa = MutableStateFlow(0f)

    /** The wheel relayed a value from a sensor bound to it. */
    override fun submitWheel(kpa: Float, nowMs: Long) {
        wheelReading = TpmsPolicy.readingOf(kpa, TpmsSource.WHEEL, nowMs) ?: wheelReading
        recompute(nowMs)
    }

    /** A directly paired sensor reported. An unknown address is adopted, a known one updates its row. */
    fun submitPaired(
        kpa: Float,
        address: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        onClock: Boolean = false,
    ) {
        if (address != null) {
            // Every paired cap is heard, not just the first one. A rider with
            // three wheels has three caps, and the one that just spoke is the
            // one with something to say.
            if (_sensors.value.none { it.address == address }) adopt(address)
            mutate(address) { it.copy(kpa = kpa, atMs = nowMs, onClock = onClock) }
            persist()
        }
        pairedReading = TpmsPolicy.readingOf(kpa, TpmsSource.PAIRED, nowMs) ?: pairedReading
        recompute(nowMs)
    }

    /**
     * Forget a paired sensor, so the wheel's own is believed again.
     *
     * Unpairing is the one thing that should fall back, because the rider
     * asked for it. A paired sensor going quiet must not.
     */
    fun forgetPaired(nowMs: Long = System.currentTimeMillis()) {
        pairedReading = null
        _sensors.value = emptyList()
        _pairedAddress.value = null
        // Forgetting has to outlive the app too, or a deleted sensor comes
        // back on the next launch.
        pairing.saveAll(emptyList())
        readings.save(emptyList())
        recompute(nowMs)
    }

    /**
     * Re-evaluate without new data, so a sensor that stopped reporting stops
     * being shown. Called on a tick by whoever is watching.
     */
    fun refresh(nowMs: Long = System.currentTimeMillis()) = recompute(nowMs)

    /**
     * The sensor currently speaking for the tyre: a cap's address, or null
     * when it is the wheel's own relayed reading (or nothing at all).
     */
    private val _activeAddress = MutableStateFlow<String?>(null)
    val activeAddress: StateFlow<String?> = _activeAddress.asStateFlow()

    /** True while the wheel's own reading is the one being shown. */
    private val _wheelIsActive = MutableStateFlow(false)
    val wheelIsActive: StateFlow<Boolean> = _wheelIsActive.asStateFlow()

    /**
     * What the wheel itself is reporting, whether or not it is the one being
     * believed.
     *
     * Separate from [current] because the settings section has to draw the
     * wheel's own row - and whether to draw it at all - while a paired cap is
     * the one answering. Reading the merged value there would put the cap's
     * pressure on the wheel's row, on a wheel with no sensor in it.
     */
    private val _wheelSensor = MutableStateFlow<TpmsReading?>(null)
    val wheelSensor: StateFlow<TpmsReading?> = _wheelSensor.asStateFlow()

    private fun recompute(nowMs: Long) {
        // Which source speaks for the tyre. Sticky on purpose: see
        // TpmsPolicy.pickActive.
        val capCandidates = _sensors.value
            .filter { it.kpa != null }
            .map { TpmsPolicy.Candidate(it.address, TpmsSource.PAIRED, it.atMs) }
            // A reading submitted without an address still counts as external.
            // Not every caller has one, and dropping it here would quietly
            // hand the tyre back to the wheel.
            .ifEmpty {
                listOfNotNull(
                    pairedReading?.let { TpmsPolicy.Candidate(null, TpmsSource.PAIRED, it.atMs) }
                )
            }
        val candidates = capCandidates +
            listOfNotNull(wheelReading?.let { TpmsPolicy.Candidate(null, TpmsSource.WHEEL, it.atMs) })
        val active = TpmsPolicy.pickActive(candidates, nowMs, _activeAddress.value)
        _activeAddress.value = active?.address
        _wheelIsActive.value = active?.source == TpmsSource.WHEEL

        // The published reading follows whichever sensor is active, so every
        // surface agrees with the badge in settings.
        val picked = when {
            active == null -> null
            active.source == TpmsSource.WHEEL -> wheelReading
            active.address == null -> pairedReading
            else -> _sensors.value.firstOrNull { it.address == active.address }
                ?.let { s ->
                    s.kpa?.let {
                        TpmsReading(
                            it, TpmsSource.PAIRED, s.atMs, s.batteryPercent, s.tempC,
                            quiet = TpmsPolicy.isQuiet(s.onClock, s.atMs, nowMs),
                        )
                    }
                }
        }
        _current.value = picked
        _pressureKpa.value = picked?.kpa ?: 0f
        // Aged by the same rule, so a wheel that stopped reporting stops
        // having a row rather than freezing one.
        _wheelSensor.value = wheelReading?.takeIf {
            nowMs - it.atMs < TpmsPolicy.STALE_AFTER_MS
        }
    }

    init {
        // Last in the class on purpose: initialisers run in declaration
        // order, and a store that answers straight away runs restore() and
        // recompute() from here, which read every field declared above.
        // Loading from up beside the constructor threw exactly that way.
        //
        // A sensor paired on a previous run is still the rider's sensor.
        // Merged into whatever a scan adopted while this was still loading.
        pairing.load { saved ->
            // Merged, not "only if empty". The read comes back on an IO
            // thread and a scan can adopt before it lands, and the old rule
            // then dropped every stored cap on the floor.
            if (saved.isNotEmpty()) {
                val known = _sensors.value.map { it.address }.toSet()
                _sensors.value = _sensors.value + saved.filterNot { it in known }.map { SensorState(it) }
                _pairedAddress.value = _sensors.value.firstOrNull()?.address
            }
            // After the pairing, so a saved reading finds its cap listed.
            readings.load { restore(it, System.currentTimeMillis()) }
        }
    }
}
