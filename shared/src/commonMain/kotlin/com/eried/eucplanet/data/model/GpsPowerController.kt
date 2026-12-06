package com.eried.eucplanet.data.model

import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.service.AutoRecordPolicy
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

/**
 * The phone's own location service, as [GpsPowerController] drives it.
 * Android maps a tier to a fused request with its interval settings, the
 * iPhone to a CoreLocation accuracy and distance filter.
 */
interface LocationEngine {
    /**
     * Switches the platform request to [tier]. False when it could not, so
     * the tier in force stays what it was and the next recompute tries again.
     */
    fun apply(tier: GpsTier): Boolean

    /** Stop all: the stream ends until the next request. */
    fun stop()

    /** Updates keep going with the app in the background (iPhone only). */
    fun keepInBackground(on: Boolean) {}

    /** Location may be used now (Android: a location permission is granted). */
    fun canLocate(): Boolean = true

    /** The phone still holds a current position, for the signal watch. */
    fun havePosition(): Boolean
}

/** What needs a position, read live at every recompute. */
interface GpsDemand {
    val recording: Boolean
    val navigating: Boolean
    val connected: Boolean
    val appVisible: Boolean
    val sharing: Boolean
    val watchMapVisible: Boolean
    val hudMapLinked: Boolean
}

/**
 * Where the two phones' tier wiring differs. Each phone keeps its own, so
 * moving the wiring here changed neither.
 */
class GpsPowerRules(
    /**
     * A settings change re-issues the request at the tier in force. Android:
     * its intervals live in the request. It also re-enters the idle grace
     * from OFF, as Android always has.
     */
    val reissueOnSettings: Boolean,
    /**
     * The engine is told whether updates keep going in the background, from
     * the tier the policy wants with the app hidden. iPhone: CoreLocation
     * only keeps going if this was allowed before the app left the front.
     */
    val backgroundKeepAlive: Boolean,
    /**
     * iPhone: the signal watch follows the tier in force after every
     * recompute and every switch, and Stop all stops it. Android: it follows
     * each tier the idle step applies, even a repeat, and Stop all leaves it.
     */
    val signalFollowsTierInForce: Boolean,
) {
    companion object {
        val ANDROID = GpsPowerRules(
            reissueOnSettings = true,
            backgroundKeepAlive = false,
            signalFollowsTierInForce = false,
        )
        val IPHONE = GpsPowerRules(
            reissueOnSettings = false,
            backgroundKeepAlive = true,
            signalFollowsTierInForce = true,
        )
    }
}

/**
 * The GPS power tiers, wired once for both phones: what needs a position
 * ([GpsDemand]), the parked wheel ([ParkedDetector]), the idle grace
 * ([GpsIdleOff]) and the signal watch ([GpsSignalWatch]) pick a [GpsTier]
 * through [GpsPowerPolicy] and hand it to the phone's [LocationEngine].
 *
 * Nothing runs until a consumer calls [request]. Every input change calls
 * [recompute]; one lock covers it all, since the inputs arrive on different
 * threads on Android.
 */
class GpsPowerController(
    private val engine: LocationEngine,
    private val demand: GpsDemand,
    private val rules: GpsPowerRules,
    /** Monotonic milliseconds for the parked timer, the phone's own clock. */
    private val clock: () -> Long,
    /** Runs the block after the delay; the function it returns cancels it. */
    after: (delayMs: Long, block: () -> Unit) -> () -> Unit,
    /** The "GPS acquired / lost" state machine this controller tracks. */
    val signal: GpsSignalWatch,
) {
    constructor(
        engine: LocationEngine,
        demand: GpsDemand,
        rules: GpsPowerRules,
        clock: () -> Long,
        scope: CoroutineScope,
    ) : this(
        engine, demand, rules, clock,
        after = { ms, block ->
            val job: Job = scope.launch { delay(ms); block() }
            ({ job.cancel() })
        },
        signal = GpsSignalWatch(scope),
    )

    private val lock = SynchronizedObject()

    // The idle grace ends under the lock too, like any other input.
    private val idleOff = GpsIdleOff { ms, block -> after(ms) { synchronized(lock) { block() } } }

    @Volatile private var requested = false
    @Volatile private var current: GpsTier? = null
    // Seconds of idle before GPS is fully released; 0 = immediately.
    @Volatile private var idleOffDelaySec = 30
    // Seconds a connected wheel stands still before it counts as parked; 0 = never.
    @Volatile private var parkedDelaySec = 120
    private val parkedDetector = ParkedDetector()
    @Volatile private var parked = false
    // The detector's last reading, so the tier is looked at only when it flips.
    private var lastParkedReading: Boolean? = null

    /** The tier in force, null before the first one or after Stop all. */
    val tier: GpsTier? get() = current

    /** A consumer wants positions. True on the first request since a Stop all. */
    fun request(): Boolean = synchronized(lock) {
        val first = !requested
        requested = true
        recompute()
        first
    }

    /** Stop all, until the next [request]. A pending idle off still runs. */
    fun release() {
        synchronized(lock) {
            requested = false
            current = null
            if (rules.signalFollowsTierInForce) followSignal()
            engine.stop()
            if (rules.backgroundKeepAlive) engine.keepInBackground(false)
        }
    }

    /** The rider's idle grace and parked delay. */
    fun onSettings(idleOffDelaySec: Int, parkedDelaySec: Int) {
        synchronized(lock) {
            this.idleOffDelaySec = idleOffDelaySec.coerceAtLeast(0)
            this.parkedDelaySec = parkedDelaySec.coerceAtLeast(0)
            if (rules.reissueOnSettings) current = null
            recompute()
        }
    }

    /**
     * The wheel's connection changed. Parked belongs to one connection: a
     * wheel that just connected has to stand still for the full delay again.
     */
    fun onConnection(connected: Boolean) {
        synchronized(lock) {
            if (!connected) {
                parkedDetector.reset()
                parked = false
            }
            recompute()
        }
    }

    /**
     * One telemetry frame. Parked or not, from every frame, so the first one
     * that moves brings the full rate back. The tier is only looked at again
     * when the reading flips.
     */
    fun onWheelFrame(speedKmh: Float, chargeStatus: ChargeStatus) {
        synchronized(lock) {
            val reading = parkedDetector.update(
                nowMs = clock(),
                moving = AutoRecordPolicy.isMoving(speedKmh),
                charging = chargeStatus == ChargeStatus.Charging || chargeStatus == ChargeStatus.Full,
                stillMs = parkedDelaySec * 1000L,
            )
            if (reading == lastParkedReading) return
            lastParkedReading = reading
            parked = reading && demand.connected
            recompute()
        }
    }

    /** Picks the tier for the current demand and hands it to the engine. */
    fun recompute() {
        synchronized(lock) {
            if (!requested || !engine.canLocate()) return
            if (rules.backgroundKeepAlive) {
                // Follows what the policy wants in the background, not the
                // tier in force now.
                val hidden = tierFor(appVisible = false)
                engine.keepInBackground(hidden == GpsTier.HIGH || hidden == GpsTier.PARKED)
            }
            // OFF goes through the idle grace (a LOW fix, then released); any
            // other tier cancels a pending off.
            idleOff.decide(tierFor(demand.appVisible), current, idleOffDelaySec, ::apply)
            if (rules.signalFollowsTierInForce) followSignal()
        }
    }

    /**
     * Collects the inputs both phones share, in this order: each trigger,
     * the connection, the telemetry, the settings. [beforeSettings] runs
     * first on every settings value (Android's intervals).
     */
    fun bind(
        scope: CoroutineScope,
        triggers: List<Flow<*>>,
        connectionState: StateFlow<ConnectionState>,
        wheelData: Flow<WheelData>,
        chargeStatus: StateFlow<ChargeStatus>,
        settings: Flow<AppSettings>,
        beforeSettings: (AppSettings) -> Unit = {},
    ) {
        for (trigger in triggers) scope.launch { trigger.collect { recompute() } }
        scope.launch { connectionState.collect { onConnection(it == ConnectionState.CONNECTED) } }
        scope.launch { wheelData.collect { onWheelFrame(it.speed, chargeStatus.value) } }
        scope.launch {
            settings.collect {
                beforeSettings(it)
                onSettings(it.gpsIdleOffDelaySec, it.gpsParkedDelaySec)
            }
        }
    }

    private fun tierFor(appVisible: Boolean) = GpsPowerPolicy.tierFor(
        recording = demand.recording,
        navigating = demand.navigating,
        connected = demand.connected,
        appVisible = appVisible,
        sharing = demand.sharing,
        watchMapVisible = demand.watchMapVisible,
        hudMapLinked = demand.hudMapLinked,
        parked = parked,
    )

    private fun apply(tier: GpsTier) {
        // Android: the signal voice runs only while a trip records or
        // guidance runs, re-checked on every tier the idle step applies. HIGH
        // only because a wheel is connected in the background stays silent:
        // OEM doze throttles fixes there in 10-30 s bursts, which the loss
        // watchdog would read as a stream of "signal lost / acquired".
        if (!rules.signalFollowsTierInForce) {
            if (tier != GpsTier.OFF && (demand.recording || demand.navigating)) {
                signal.startTracking(havePosition = engine.havePosition())
            } else {
                signal.stopTracking()
            }
        }
        // The idle step never applies OFF while OFF is in force, so a repeat
        // is only ever a tier above it.
        if (tier == current) return
        if (engine.apply(tier)) current = tier
        if (rules.signalFollowsTierInForce) followSignal()
    }

    /**
     * iPhone: the signal voice runs only while a trip records or guidance
     * runs with the GPS on; GPS off is silent.
     */
    private fun followSignal() {
        val on = current != null && current != GpsTier.OFF
        if (on && (demand.recording || demand.navigating)) {
            signal.startTracking(havePosition = engine.havePosition())
        } else {
            signal.stopTracking()
        }
    }
}
