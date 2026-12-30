package com.eried.eucplanet.data.repository

import com.eried.eucplanet.data.model.knownWheels
import com.eried.eucplanet.ble.WheelLink
import com.eried.eucplanet.service.addToWindow
import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.ble.DecodeResult
import com.eried.eucplanet.ble.WheelAdapter
import com.eried.eucplanet.util.BatteryPercentEstimator
import com.eried.eucplanet.data.model.BatteryPercentSettings
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.ChargeStatus
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.data.model.WheelSettings
import com.eried.eucplanet.service.ChargingEstimate
import com.eried.eucplanet.service.ChargingEstimator
import com.eried.eucplanet.platform.Locale
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.platform.format
import com.eried.eucplanet.resources.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.math.absoluteValue
import kotlin.math.roundToInt
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

data class MetricSample(val timestampMs: Long, val value: Float)

/** NaN != NaN, so plain equality would republish the tile on every tick. */
private fun Float.sameAs(other: Float): Boolean =
    (isNaN() && other.isNaN()) || this == other

/**
 * One snapshot of the running prediction. Appended to [ChargingSnapshot.predictionHistory]
 * every ~30 s while a charge session is active so the chart can plot how the
 * predicted finish times have drifted over the course of the charge -- a
 * stable cluster around the actual end time means the model was accurate;
 * spread means it was chasing reality.
 *
 * `sampleTimeMs` is when the prediction was made, the two ETAs are absolute
 * clock times for the target (e.g. 80 %) and 100 % respectively, or null if
 * the estimator wasn't warmed up at that point.
 */
data class PredictionSample(
    val sampleTimeMs: Long,
    val targetEtaMs: Long?,
    val fullEtaMs: Long?,
)

/** Persistent charging-session snapshot, lives in the singleton repository so
 *  the prediction/history survives navigating in and out of the Battery screen. */
data class ChargingSnapshot(
    val estimate: ChargingEstimate = ChargingEstimate(),
    val chargeHistory: List<MetricSample> = emptyList(),
    val voltageHistory: List<MetricSample> = emptyList(),
    val tempHistory: List<MetricSample> = emptyList(),
    /** Smoothed absolute finish time (ms) for the target / 100 %, or null. */
    val targetEtaMs: Long? = null,
    val fullEtaMs: Long? = null,
    /** Rolling log of the running prediction, see [PredictionSample]. */
    val predictionHistory: List<PredictionSample> = emptyList(),
    /** Signed Wh integrated since session start (+ into the battery, - out of it). */
    val sessionEnergyWh: Float = 0f,
    /** Wh into the battery this session: charging, plus regen while riding.
     *  Already normalised for the wheel family's sign convention by
     *  [ChargeEnergy.stepWh], so consumers must not flip it again. */
    val sessionEnergyInWh: Float = 0f,
    /** Wh out of the battery this session, as a positive magnitude. Same
     *  normalisation as [sessionEnergyInWh]. */
    val sessionEnergyOutWh: Float = 0f,
    /**
     * Charged Wh worked out from the percentage the charge added and the rider's
     * pack size, for the wheels that report no charge current to integrate
     * (both InMotion generations). 0 when the wheel measures its own charge, or
     * when the rider has not entered a pack capacity.
     *
     * An estimate, and labelled as one on screen: it inherits whatever the
     * wheel's own percentage is worth, and a real pack is not its nameplate. It
     * is still the only figure available there, and a rider watching +54 % go by
     * is better served by "about 540 Wh" than by silence.
     */
    val estimatedChargedWh: Float = 0f,
    /** Per-pack cell-spread history, one list per pack, sampled on the SAME
     *  cadence as [chargeHistory] so the X axes line up. Three parallel series
     *  per pack: min, max and average. On a smart-BMS wheel the values are
     *  whole-pack volts ("V": min / max = lowest / highest cell scaled by the
     *  cell count, avg = the pack voltage); on a non-BMS wheel min == max ==
     *  avg == the per-pack SoC ("%"), so its band is zero-thickness. */
    val packMinHistory: List<List<MetricSample>> = emptyList(),
    val packMaxHistory: List<List<MetricSample>> = emptyList(),
    val packAvgHistory: List<List<MetricSample>> = emptyList(),
    /** Unit shared by the pack histories: "V" (smart BMS) or "%" (per-pack SoC). */
    val packSeriesUnit: String = "%",
)

data class FullMetricHistory(
    val battery: List<MetricSample> = emptyList(),
    val temperature: List<MetricSample> = emptyList(),
    val voltage: List<MetricSample> = emptyList(),
    val current: List<MetricSample> = emptyList(),
    val load: List<MetricSample> = emptyList(),
    val speed: List<MetricSample> = emptyList(),
    /**
     * Rolling history for every other catalog metric the dashboard
     * displays. Indexed by metric key (MOTOR_POWER, PITCH, MOTOR_TEMP,
     * etc.) so MetricDetailScreen can graph any tile in the catalog,
     * not just the legacy 6. Same retention window as the legacy
     * buffers.
     */
    val extras: Map<String, List<MetricSample>> = emptyMap()
)

/**
 * Metric keys that are extracted from WheelData on every 1 Hz tick and
 * appended to FullMetricHistory.extras so their tiles can graph. The
 * extractor returns the raw value in WheelData's canonical units; the
 * MetricDetailScreen applies the rider's display unit conversion.
 *
 * Adding a metric here is the only step needed for its tap-to-graph to
 * start working -- no separate buffer or sample-tick code, no schema
 * change to FullMetricHistory.
 *
 * Each key reads through [com.eried.eucplanet.data.model.MetricRegistry.read],
 * so a metric's "no value" sentinel (NaN, 0 dBm, no tyre sensor, an
 * implausible or missing temperature slot) skips the sample.
 */
val EXTRA_HISTORY_METRICS: List<Pair<String, (com.eried.eucplanet.data.model.WheelData) -> Float?>> =
    listOf(
        "MOTOR_POWER",
        "BATTERY_POWER",
        // POWER is an alias of BATTERY_POWER kept for backwards-compat with
        // dashboards saved before the catalog rename; same buffer.
        "POWER",
        // The load-free battery line. NaN until the window has enough of the
        // ride to say anything, and null (skip) keeps that out of the sparkline
        // rather than plotting a zero the rider never rode.
        "BATTERY_ENVELOPE",
        "BATTERY_1",
        "BATTERY_2",
        "PITCH",
        "ROLL",
        "G_FORCE",
        "LATERAL_G",
        // Must match the FORWARD_G value the tile/detail show (forwardGFromSpeed),
        // not raw accelY, or the sparkline/stats graph a different quantity.
        "FORWARD_G",
        "TORQUE",
        "PHASE_CURRENT",
        "DYN_SPEED_LIMIT",
        "DYN_CURRENT_LIMIT",
        // Only record PLAUSIBLE temps (and skip absent sensors) so the stats match
        // the tile, which hides implausible / missing readings. null -> skip sample.
        "MOTOR_TEMP",
        "CONTROLLER_TEMP",
        "BATTERY_TEMP",
        // TPMS tire pressure, stored raw in kPa; the detail screen converts to
        // psi/bar. null (skip) while nothing is measuring, so a wheel without a
        // sensor stops recording a flat line at zero - and a cap reporting 0 kPa
        // on a flat tyre IS recorded, because that is a reading.
        "TIRE_PRESSURE",
        // The cap's battery percent; null (skip) while no cap says.
        "TPMS_BATTERY",
        // The cap's temperature in °C; null (skip) while no cap says.
        "TIRE_TEMP",
        // BLE link RSSI in dBm; null (skip) until the first read so 0 doesn't skew stats.
        "BT_RSSI",
        // Ride efficiency and range, both computed over the rider's rolling window
        // in WheelRepository and published on WheelData. NaN means "not enough to
        // say yet"; null (skip) keeps that out of the sparkline and the stats
        // instead of plotting a zero the rider never rode. WH_CONSUMED / REGEN_WH
        // have no sparkline or stats (catalog), so they need no buffer here.
        "WH_PER_KM",
        "RANGE_ESTIMATE",
    ).map { key ->
        val def = com.eried.eucplanet.data.model.MetricRegistry.def(key)
        key to { w: com.eried.eucplanet.data.model.WheelData -> def.read(w) }
    }

/**
 * The six metrics with their own typed buffer on [FullMetricHistory]. Every
 * OTHER supportsStats catalog metric rides in the keyed extras map instead.
 */
val LEGACY_STAT_METRIC_KEYS: List<String> =
    listOf("BATTERY", "TEMPERATURE", "VOLTAGE", "CURRENT", "LOAD", "SPEED")

/**
 * Stat metrics that are NOT on WheelData: they come from the phone location,
 * the phone battery, or the paired external GPS box. Sampled from those
 * injected sources on the same 1 Hz history tick as the wheel metrics.
 * Stored raw so [computeDashboardStatValue] and the tile formatter agree:
 * GPS_SPEED in km/h, altitude / accuracy in metres, batteries in percent.
 */
val SOURCE_HISTORY_METRIC_KEYS: List<String> =
    listOf("GPS_SPEED", "GPS_ALTITUDE", "GPS_ACCURACY", "PHONE_BATTERY", "EXTERNAL_GPS_BATTERY")

/**
 * Every catalog key with supportsStats = true that isn't a legacy typed
 * buffer gets an extras buffer, so min / max / avg / last resolve for it on
 * the dashboard. Wheel-sourced keys fill from [EXTRA_HISTORY_METRICS], the
 * phone / GPS keys from [SOURCE_HISTORY_METRIC_KEYS]. Any remaining stat
 * metric with no live source yet still gets an (empty) buffer, so its pill
 * shows a stable placeholder instead of silently having no stat path. Driven
 * off the catalog so a new supportsStats metric can't regress unnoticed.
 */
val STAT_BUFFER_EXTRA_KEYS: List<String> =
    (EXTRA_HISTORY_METRICS.map { it.first } +
        SOURCE_HISTORY_METRIC_KEYS +
        com.eried.eucplanet.data.model.MetricCatalog.all
            .filter { it.supportsStats }
            .map { it.key })
        .distinct()
        .filter { it !in LEGACY_STAT_METRIC_KEYS }

class WheelRepository(
    private val bleManager: WheelLink,
    private val wheelAdapter: WheelAdapter,
    private val settingsRepository: SettingsRepository,
    private val alarmEngine: WheelAlarms,
    private val tonePlayer: RouteKeepAlive,
    private val voiceService: EventAnnouncer,
    private val wheelProfileDao: WheelProfiles,
    private val cheatState: CheatFlags,
    private val phoneSensorRepository: PhoneImu,
    private val externalGpsRepository: ExternalGpsFeed,
    private val legalLockdown: LegalLockdownGate,
    /** So the wheel's own relayed tyre pressure competes with a paired cap. */
    private val tpmsRepository: TyrePressureFeed,
    private val accelSplitRepository: AccelSplitReset,
    // Lazy breaks the DI dependency cycle: TripRepository injects this
    // repository, so a direct TripRepository here would be circular. Only
    // read on the history tick to sample GPS_SPEED / GPS_ALTITUDE /
    // GPS_ACCURACY from the current location fix.
    private val tripRepositoryLazy: Lazy<RideRecording>,
    private val appNotifier: AppNotices,
    private val hornPlayer: PhoneHorn,
    /** Phone battery, the no-horn beep, and localized text. */
    private val phone: PhoneDevice,
) {
    companion object {
        private const val TAG = "WheelRepo"
        // Default wheel-poll interval (ms). Overridden per-rider by
        // AppSettings.wheelPollIntervalMs; this is only the fallback / initial
        // value. Fully decoupled from the watch feed, watchUpdateRate now paces
        // WearBridge alone. Only request/response wheels (InMotion, Ninebot)
        // honour this; push-only families ignore it (they free-run).
        private const val POLL_INTERVAL_MS = 250L
        // Default dashboard-chart sampling interval (ms); overridden by
        // AppSettings.graphSampleIntervalMs. Charts only, not alarms/recording.
        private const val HISTORY_SAMPLE_INTERVAL_MS = 1000L
        // Minimum retention for the metric history buffers (5 min). The live
        // retention is historyWindowMs, which follows the rider's rolling
        // window when that is longer.
        private const val HISTORY_WINDOW_MS = 5 * 60 * 1000L
        /** Efficiency / range tick. 1 Hz matches the telemetry rate; the window
         *  is minutes long, so a faster tick would only add samples to subtract. */
        private const val ENERGY_TICK_MS = 1000L
        private const val IMU_FRAME_MS = 120L
        // Append one PredictionSample to the charge-session log every 30 s
        // while charging. Spans a 4 h session in ~480 entries (cheap), with
        // enough resolution to see the prediction stabilise over the first
        // few minutes after warm-up.
        private const val PREDICTION_LOG_INTERVAL_MS = 30_000L
        private const val PREDICTION_LOG_MAX_ENTRIES = 600
        // Re-request settings every N realtime polls to pick up external changes
        // (lock/unlock via InMotion app or physical button). 12 * 250ms = 3s.
        private const val SETTINGS_REFRESH_INTERVAL = 12

        // Re-request extended stats (P6: motor / driver-board temps) every
        // N polls. Lands on a different cycle from auth (24) and settings (12)
        // so the three queries don't compete for the same response slot.
        // 18 * 250ms = 4.5s.
        private const val STATS_REFRESH_INTERVAL = 18

        // Re-run the connect-auth handshake every N polls for wheels that
        // require it (P6). The InMotion app re-primes ~1× per 6 s; the wheel's
        // "control endpoint primed" state expires shortly after the handshake
        // and a single one-shot prime at connect doesn't survive long enough
        // for the user's first light/horn/max-speed tap. 24 * 250ms = 6s.
        private const val CONNECT_AUTH_REFRESH_INTERVAL = 24

        // Fallback slider ceiling when no wheel is connected or when the
        // model ID isn't in our registry; 90 matches what the V14-only
        // build always showed.
        private const val DEFAULT_MAX_SPEED_KMH = 90f
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The load-free battery line for the ride in progress. */
    private val batteryEnvelope = com.eried.eucplanet.util.LiveBatteryEnvelope()

    private val _wheelData = MutableStateFlow(WheelData())
    val wheelData: StateFlow<WheelData> = _wheelData.asStateFlow()

    /** Rolling window behind the CONSUMPTION and RANGE tiles. */
    private val rideEfficiency = RideEfficiencyTracker()

    private val _wheelSettings = MutableStateFlow(WheelSettings())
    val wheelSettings: StateFlow<WheelSettings> = _wheelSettings.asStateFlow()

    private val _safetySpeedActive = MutableStateFlow(false)
    val safetySpeedActive: StateFlow<Boolean> = _safetySpeedActive.asStateFlow()

    /**
     * The only place legal mode's flag is written.
     *
     * Lockdown mode latches when legal mode comes on, and there are three paths
     * that turn it on (the toggle, the connect-time reconcile, the settings
     * readback). Routing them all through here means a fourth added later
     * cannot quietly skip the latch.
     */
    private fun setSafetyActive(active: Boolean) {
        _safetySpeedActive.value = active
        if (active) legalLockdown.onLegalModeActivated()
    }

    // Lock state derived from wheel telemetry pcMode
    private val _locked = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /**
     * The last lock state spoken aloud, so the same one is never announced
     * twice. Null while nothing has been said for this connection.
     *
     * Two paths can announce: [toggleLock] after its cooldown, once the state
     * has settled, and the telemetry handler when the wheel reports a state we
     * did not ask for. Both are needed - the first is the only one on families
     * that report no lock state, the second is the only one when the wheel is
     * locked from its own button - and for one tap both used to fire, saying it
     * twice. Worse, when a tap's command never reached the wheel, the rider
     * heard "wheel locked" twice for a lock that had not changed.
     */
    private var lastAnnouncedLocked: Boolean? = null

    /** Speak a lock state, unless that is what we last said. */
    private fun announceLockState(locked: Boolean) {
        if (lastAnnouncedLocked == locked) return
        lastAnnouncedLocked = locked
        voiceService.announceEvent(phone.text(
            if (locked) Res.string.voice_wheel_locked else Res.string.voice_wheel_unlocked
        ))
    }

    /** Cells in series the connected wheel states for itself, or null when its
     *  family cannot tell. Drives whether the battery-estimate settings ask the
     *  rider for a count. */
    private val _wheelSeriesCells = MutableStateFlow<Int?>(null)
    val wheelSeriesCells: StateFlow<Int?> = _wheelSeriesCells.asStateFlow()

    /** Whether the currently connected wheel's adapter implements a lock
     *  command. Drives the dashboard so the lock button can fall back to a
     *  "not supported on this wheel" snackbar instead of optimistically
     *  flipping the lock icon and then silently snapping back when the next
     *  settings poll resets it. False while disconnected (no adapter yet) so
     *  the button shows the same hint until a real capability is known. */
    private val _wheelHasLock = MutableStateFlow(false)
    val wheelHasLock: StateFlow<Boolean> = _wheelHasLock.asStateFlow()

    /** The connected wheel's beeper volume can be set. False while disconnected. */
    private val _wheelHasBeeperVolume = MutableStateFlow(false)
    val wheelHasBeeperVolume: StateFlow<Boolean> = _wheelHasBeeperVolume.asStateFlow()

    /** The connected wheel takes speed limits from the app (tiltback, alarm,
     *  and so Legal Mode). False while disconnected. */
    private val _wheelHasSpeedLimit = MutableStateFlow(false)
    val wheelHasSpeedLimit: StateFlow<Boolean> = _wheelHasSpeedLimit.asStateFlow()

    // Charging state, explicit firmware flag (V14/V12/KingSong) when available,
    // otherwise inferred from sustained negative current. Drives the dashboard
    // spark icon and the Charging Monitor screen.
    private val _chargeStatus = MutableStateFlow(ChargeStatus.Disconnected)
    val chargeStatus: StateFlow<ChargeStatus> = _chargeStatus.asStateFlow()

    // Hysteresis state for the current-based charging inference (families that
    // don't ship an explicit flag). Latches on after a run of negative samples,
    // off after a run of near-zero ones; the trickle band in between holds the
    // last state so the icon doesn't flicker as the charger tapers near full.
    private var chargeInferred = false
    private var chargeNegSamples = 0
    private var chargePosSamples = 0
    // Percent-climb charge inference for the families that report no charge
    // current (both InMotion generations), gated on that capability in
    // deriveChargeStatus.
    private val chargeRiseDetector = ChargeRiseDetector()
    /**
     * Held while the charge inference above is advanced or cleared. Frames
     * advance it on the telemetry thread and the disconnect handler clears
     * it from its own; a frame still in flight could count on from the old
     * run after the clear.
     */
    private val chargeDetectLock = SynchronizedObject()

    // Charging session (estimator + per-session history) lives here so the
    // prediction persists across navigation; updated each telemetry frame.
    // Taper factors and warm-up come from the rider's charging settings
    // (mirrored in init). The constructor values here only apply until the
    // first settings emission.
    private val chargingEstimator = ChargingEstimator(
        warmupMinPercentGain = 1.0f,    // wait for a stabler rate before the first prediction
        warmupMinDurationMs = 40_000L,  // two jitter windows for a steady rate
    )
    private var chargingSessionActive = false
    /** True once this session has actually seen the wheel charging. Gates the
     *  percentage-based charged-energy estimate, whose input (percent gained
     *  over the session low) reads a few points on any ride whose pack sags. */
    private var chargedThisSession = false
    private val chargePctHist = ArrayDeque<MetricSample>()
    private val chargeVoltHist = ArrayDeque<MetricSample>()
    private val chargeTempHist = ArrayDeque<MetricSample>()
    // Per-pack charging-session history: three rings per pack (min / max /
    // avg), all sampled on the SAME cadence as chargePctHist so their X
    // axes align. packHistUnit is "V" (whole-pack volts on a smart-BMS wheel) or
    // "%" (per-pack SoC on battery1/battery2 wheels, where min == max == avg). The
    // buffers reset when the unit or pack count changes so a "%" -> "V" switch
    // (BMS data arriving a few seconds after connect) never mixes units on one axis.
    private val packMinHist = mutableListOf<ArrayDeque<MetricSample>>()
    private val packMaxHist = mutableListOf<ArrayDeque<MetricSample>>()
    private val packAvgHist = mutableListOf<ArrayDeque<MetricSample>>()
    private var packHistUnit = "%"
    private var chargeLastHistMs = 0L
    // Committed finish times: chosen once (remaining rounded up to the minute),
    // counted down in real time, re-anchored toward the fresh estimate every
    // ~20 s (see commitEta) so the UI never jumps frame-to-frame.
    private var committedTargetEtaMs: Long? = null
    private var committedTargetAnchorMs = 0L
    private var committedFullEtaMs: Long? = null
    private var committedFullAnchorMs = 0L
    // Rolling log of (sampleTime, predicted ETAs) appended every
    // PREDICTION_LOG_INTERVAL_MS while a charge session is active so the
    // chart can visualise how the prediction drifted over the session.
    private val predictionHistory = ArrayDeque<PredictionSample>()

    // What the last snapshot published of the histories above. A snapshot goes
    // out on every wheel frame, and it used to copy all seven histories each
    // time (up to a thousand points each), though they gain a point every 15
    // or 30 seconds. The copies are now made when [chargeHistChanged] says one
    // of them moved, and handed out again as they are until the next change.
    // Guarded by [chargeLock] like the histories themselves.
    private var chargeHistChanged = true
    private var pubChargeHist: List<MetricSample> = emptyList()
    private var pubVoltHist: List<MetricSample> = emptyList()
    private var pubTempHist: List<MetricSample> = emptyList()
    private var pubPredictionHist: List<PredictionSample> = emptyList()
    private var pubPackMin: List<List<MetricSample>> = emptyList()
    private var pubPackMax: List<List<MetricSample>> = emptyList()
    private var pubPackAvg: List<List<MetricSample>> = emptyList()
    private var lastPredictionLogMs = 0L
    // Trapezoidal energy integral for the session, signed by
    // ChargeEnergy.stepWh: positive is into the battery.
    private var sessionEnergyWh = 0f
    // Session energy split by direction so the Battery screen can show the ride
    // loss and the charge gain separately (net = in - out). Sign-based on the
    // instantaneous power, so a V14 (~0 A while charging) still accumulates a
    // real "out" over the ride while its "in" stays ~0.
    private var sessionEnergyInWh = 0f
    private var sessionEnergyOutWh = 0f

    /**
     * InMotion V1 (V8S and family) reports discharge as POSITIVE power, so its
     * charge current is negative. Every other decoded family is the other way
     * round. Read by the energy integrator so the session buckets are filed by
     * meaning rather than by raw sign.
     */
    private val dischargeIsPositivePower: Boolean
        get() = wheelAdapter.familyId == "inmotion_v1"
    private var sessionLastEnergyMs = 0L
    private var sessionLastPowerW = 0f
    private val _chargingSnapshot = MutableStateFlow(ChargingSnapshot())
    val chargingSnapshot: StateFlow<ChargingSnapshot> = _chargingSnapshot.asStateFlow()

    private val _modelName = MutableStateFlow<String?>(null)
    val modelName: StateFlow<String?> = _modelName.asStateFlow()

    // Wheel serial number reported by the firmware (currently emitted by the
    // KingSong 0xB3 sub-cmd and the InMotion P6 0x06 info bundle). Separate
    // from modelName so eucstats meta carries them in different JSON fields
    // and the dashboard's model label stays uniform across riders.
    private val _wheelSerial = MutableStateFlow<String?>(null)
    val wheelSerial: StateFlow<String?> = _wheelSerial.asStateFlow()

    // Stitched smart-BMS state. The Veteran adapter ships BMS sub-frames as
    // DecodeResult.Bms slices covering a 12-15 cell window each; handleDecoded
    // merges successive slices into a full per-pack view. Empty packs list
    // means "no smart BMS / no data yet", the Battery monitor's Cells tab
    // gates on this so non-BMS wheels (older Sherman / KingSong / P6) don't
    // see an empty tab.
    private val _bmsState = MutableStateFlow(com.eried.eucplanet.data.model.BmsState())
    val bmsState: StateFlow<com.eried.eucplanet.data.model.BmsState> = _bmsState.asStateFlow()

    private val _firmwareVersion = MutableStateFlow<String?>(null)
    val firmwareVersion: StateFlow<String?> = _firmwareVersion.asStateFlow()

    // Upper bound for the tiltback / alarm sliders in km/h. Updated to the
    // model's [InMotionV2Model.maxSpeedKmh] when the wheel reports its
    // identity. Default is the historical 90 until detection lands; it
    // also serves as the fallback when the wheel reports an InMotion
    // model ID we don't yet recognize.
    private val _maxSpeedCap = MutableStateFlow(DEFAULT_MAX_SPEED_KMH)
    val maxSpeedCap: StateFlow<Float> = _maxSpeedCap.asStateFlow()

    val connectionState: StateFlow<ConnectionState> = bleManager.connectionState

    /** Connected wheel's BLE name (with " (virtual)" for simulators), or null. */
    val connectedDeviceName: StateFlow<String?> = bleManager.connectedDeviceName

    /** When the current connection began, or 0 when disconnected. */
    val connectedSinceMs: StateFlow<Long> = bleManager.connectedSinceMs

    /** Connected wheel's brand (InMotion / Begode / ...), or null. */
    val connectedBrand: StateFlow<String?> = bleManager.connectedBrand

    // --- Persistent metric history (survives navigation and disconnects,
    // cleared for a different wheel or by Reset metrics) ---
    private val battHist = mutableListOf<MetricSample>()
    private val tempHist = mutableListOf<MetricSample>()
    private val voltHist = mutableListOf<MetricSample>()
    private val ampsHist = mutableListOf<MetricSample>()
    private val loadHist = mutableListOf<MetricSample>()
    private val speedHist = mutableListOf<MetricSample>()
    // One buffer per non-legacy stat metric (wheel-sourced, phone / GPS
    // sourced, plus any not-yet-sourced supportsStats key). Keys mirror the
    // catalog so the metric-detail screen and the dashboard corner stats can
    // fish the right list out by name without a hard-coded switch per metric.
    private val extrasHist: MutableMap<String, MutableList<MetricSample>> =
        STAT_BUFFER_EXTRA_KEYS.associateWith { mutableListOf<MetricSample>() }
            .toMutableMap()
    private var lastHistorySampleMs = 0L

    /**
     * Held for every read and change of the history buffers above. Samples
     * are added on the telemetry thread and the Reset buttons clear from the
     * screen's thread; a clear landing in the middle of a sample broke the
     * list under the loop that was reading it.
     */
    private val historyLock = SynchronizedObject()

    private val _fullHistory = MutableStateFlow(FullMetricHistory())
    val fullHistory: StateFlow<FullMetricHistory> = _fullHistory.asStateFlow()

    /**
     * Clears the in-memory rolling history buffer for one metric key.
     * Used by the metric-detail Reset button so the rider can re-seed
     * a clean chart (e.g. after a recovery from a noisy connection).
     * Settings and trip records are untouched, fresh samples re-seed
     * the buffer at the next 1Hz tick.
     */
    fun resetHistory(key: String) = synchronized(historyLock) {
        val current = _fullHistory.value
        _fullHistory.value = when (key) {
            "BATTERY" -> { battHist.clear(); current.copy(battery = emptyList()) }
            "TEMPERATURE" -> { tempHist.clear(); current.copy(temperature = emptyList()) }
            "VOLTAGE" -> { voltHist.clear(); current.copy(voltage = emptyList()) }
            "CURRENT" -> { ampsHist.clear(); current.copy(current = emptyList()) }
            "LOAD" -> { loadHist.clear(); current.copy(load = emptyList()) }
            "SPEED" -> { speedHist.clear(); current.copy(speed = emptyList()) }
            else -> {
                // Extras live in the keyed map; clear that one list and
                // emit a new extras map so downstream collectors see the
                // reset. Other metrics' buffers untouched.
                extrasHist[key]?.clear()
                current.copy(extras = extrasHist.mapValues { (_, list) -> list.toList() })
            }
        }
    }

    /**
     * Zeroes the ride's running energy: Wh used, the in/out buckets behind it,
     * and the efficiency window that feeds Wh/km and the range estimate.
     *
     * Separate from [resetChargingSession], which also clears charge ETAs,
     * pack history and BMS state. Those belong to a charge rather than a ride,
     * and a rider clearing the slate before a run should not lose a charging
     * curve they were watching.
     */
    fun resetRideEnergy() {
        // The telemetry thread adds to these totals under the same lock. A
        // reset that landed between its read and its write was undone, and
        // Wh used carried on from the old total.
        synchronized(chargeLock) {
            sessionEnergyWh = 0f
            sessionEnergyInWh = 0f
            sessionEnergyOutWh = 0f
            sessionLastEnergyMs = 0L
            sessionLastPowerW = 0f
        }
        rideEfficiency.reset()
        // Publish immediately so the tiles do not read the old total for the
        // second until the next telemetry frame lands.
        _wheelData.value = _wheelData.value.copy(
            whConsumed = 0f,
            whPerKmRecent = Float.NaN,
            rangeKmEstimate = Float.NaN,
        )
    }

    /**
     * Clears every in-memory rolling history buffer.
     *
     * The buffers, not just the published snapshot. Emptying only the
     * StateFlow looked like it worked for about a second: the 1 Hz tick
     * rebuilds FullMetricHistory from battHist / tempHist / ... / extrasHist,
     * so every sparkline and every metric-detail chart came straight back and
     * Reset metrics read as a button that did nothing. [connect] has always
     * cleared both when switching wheels; this is the same clear.
     */
    fun resetAllHistory() = synchronized(historyLock) {
        battHist.clear(); tempHist.clear(); voltHist.clear()
        ampsHist.clear(); loadHist.clear(); speedHist.clear()
        extrasHist.values.forEach { it.clear() }
        _fullHistory.value = FullMetricHistory()
    }

    /**
     * Appends one sample to each phone- / GPS-derived stat buffer
     * ([SOURCE_HISTORY_METRIC_KEYS]) from its injected source. Called on the
     * wheel history tick so these metrics share the legacy buffers' timeline
     * and retention. A source with no fresh value this tick simply skips its
     * append (the buffer holds its last window of good samples). Wrapped so a
     * transient source read can never break the telemetry path.
     */
    private fun sampleSourceHistory(now: Long) {
        runCatching {
            val fix = tripRepositoryLazy.value.currentFix()
            if (fix != null) {
                fix.speedKmh?.let { extrasHist["GPS_SPEED"]?.add(MetricSample(now, it)) }
                fix.altitudeM?.let { extrasHist["GPS_ALTITUDE"]?.add(MetricSample(now, it)) }
                fix.accuracyM?.let { extrasHist["GPS_ACCURACY"]?.add(MetricSample(now, it)) }
            }
            // Phone battery: cheap in-memory system read, fine at 1 Hz.
            val phonePct = phone.batteryPercent()
            if (phonePct in 0..100) extrasHist["PHONE_BATTERY"]?.add(MetricSample(now, phonePct.toFloat()))
            // External GPS box battery, freshness-gated to 5 s like the dashboard tile.
            val ext = externalGpsRepository.currentSample.value
            val extPct = ext?.batteryPercent
            if (extPct != null && now - ext.timestamp < 5_000L) {
                extrasHist["EXTERNAL_GPS_BATTERY"]?.add(MetricSample(now, extPct.toFloat()))
            }
        }
    }

    // Auth state for lock/unlock (V14 requires password verification)
    private var pendingAuthKeyDeferred: CompletableDeferred<ByteArray>? = null
    private var pendingAuthConfirmDeferred: CompletableDeferred<Boolean>? = null

    // Serialise the lock auth handshake so rapid taps can't strand each
    // other's deferreds. Without this, two concurrent toggleLock() calls
    // both write the singleton `pendingAuthKeyDeferred`; the first call's
    // deferred is overwritten and times out without ever reaching the
    // setLock write, exactly the symptom seen on the P6 ("lock doesn't
    // work" while WIM works because WIM serialises taps in its UI).
    private val authMutex = Mutex()

    private var lastConnectedAddress: String? = null
    private var initState = 0
    private var pollingActive = false

    // True only for the first 0x20 settings packet after each (re)connect.
    // Used to reconcile stored speed limits with the wheel's actual values.
    @Volatile private var reconcileNextSettings = false
    /** Mirrors AppSettings.gpsPrioritizeExternal for the g-force source merge. */
    @Volatile private var prioritizeExternalGps = true

    /** Wall-clock of the most recent app-side speed write. Used to ignore
     *  the wheel's echo (which arrives in the next settings packet ~1-2 s
     *  later) when deciding whether a wheel-reported change came from the
     *  user pressing buttons on the wheel's own screen. */
    @Volatile private var lastSetSpeedAtMs = 0L
    private val WHEEL_SCREEN_DEBOUNCE_MS = 3000L

    /** Transient one-shot event for the UI: wheel-side change auto-applied
     *  to the user's stored settings. Consumed by the dashboard / settings
     *  screen to surface a toast/snackbar so the change isn't silent. */
    private val _externalSpeedChange = MutableSharedFlow<ExternalSpeedChange>(
        replay = 0, extraBufferCapacity = 4
    )
    val externalSpeedChange: SharedFlow<ExternalSpeedChange> = _externalSpeedChange.asSharedFlow()

    // --- Action cooldowns ---
    // Lock and Light each get a brief cooldown after the user taps them so a
    // stale settings frame can't repaint the optimistic state and so spam
    // taps don't queue up multiple auth handshakes. The button observes
    // *Busy and shows itself disabled until the cooldown elapses.
    private val _lockBusy = MutableStateFlow(false)
    val lockBusy: StateFlow<Boolean> = _lockBusy.asStateFlow()
    /** False from connect until a wheel that states its lock only on request
     *  has answered (see [WheelCapabilities.lockStateOnRequestOnly]). */
    private val _lockKnown = MutableStateFlow(true)
    val lockKnown: StateFlow<Boolean> = _lockKnown.asStateFlow()
    private var lockKnownFallbackJob: Job? = null
    private val _lightBusy = MutableStateFlow(false)
    val lightBusy: StateFlow<Boolean> = _lightBusy.asStateFlow()
    // Legal-mode (safety-speed) toggle gets the same treatment as Lock: a brief
    // cooldown after a tap so a stale mid-apply settings frame can't bounce the
    // button, and a busy flag so spam taps don't queue conflicting writes. After
    // the cooldown the wheel readback is the source of truth, so a dropped toggle
    // reverts the button (and voices legal off/on) instead of the UI lying.
    private val _safetyBusy = MutableStateFlow(false)
    val safetyBusy: StateFlow<Boolean> = _safetyBusy.asStateFlow()
    @Volatile private var lockCooldownUntilMs = 0L
    @Volatile private var safetyCooldownUntilMs = 0L
    // Last legal-mode state we actually SPOKE. The toggle flips _safetySpeedActive
    // optimistically for the UI, so comparing the confirmed state against that flag
    // would always read "no change" and never announce. Comparing against the
    // last-announced state instead means a confirmed toggle voices once, a dropped
    // toggle that reverts voices nothing, and an external change voices correctly.
    @Volatile private var lastAnnouncedSafety: Boolean = false
    // Shortened from 3000 so auto (proximity) lock/unlock and the manual lock
    // button feel snappy back-to-back. If a wheel reports its lock state slower
    // than this the icon can briefly flicker; nudge back up if that shows.
    private val LOCK_COOLDOWN_MS = 1200L
    private val LOCK_KNOWN_FALLBACK_MS = 5000L
    private val LIGHT_COOLDOWN_MS = 1500L
    private val SAFETY_COOLDOWN_MS = 1800L

    /**
     * Current speed calibration multiplier (1.0 + offsetPct / 100). Mirrored
     * from AppSettings via the init flow below so the hot telemetry path
     * reads from a volatile field instead of re-collecting the settings flow
     * on every BLE frame. Bounded to [0.85, 1.15] (matching the UI -15..+15%).
     */
    @Volatile private var speedCalibrationMultiplier: Float = 1f

    /** Display-only battery estimate settings; see [BatteryPercentEstimator]. */
    @Volatile private var batteryPercentCached: BatteryPercentSettings = BatteryPercentSettings()

    /**
     * Wheel poll interval in milliseconds, resolved from
     * AppSettings.wheelPollIntervalMs and mirrored into the hot poll path so the
     * loop never re-collects the settings flow per cycle. Independent of the
     * watch feed. Falls back to [POLL_INTERVAL_MS].
     */
    @Volatile private var pollIntervalMs: Long = POLL_INTERVAL_MS

    /**
     * Dashboard-chart sampling interval in milliseconds, resolved from
     * AppSettings.graphSampleIntervalMs. Drives only the rolling-history buffers;
     * alarms run at the full telemetry rate and trip recording has its own
     * interval. Falls back to [HISTORY_SAMPLE_INTERVAL_MS].
     */
    @Volatile private var graphSampleIntervalMs: Long = HISTORY_SAMPLE_INTERVAL_MS

    /**
     * How much rolling history to retain in the metric buffers, in ms. Follows
     * the rider's dashboard rolling-window setting (up to 15 min) but never drops
     * below [HISTORY_WINDOW_MS], so the detail charts keep a sane minimum. Fixes
     * the buffer silently capping a 10 / 15-min window at 5 min.
     */
    @Volatile private var historyWindowMs: Long = HISTORY_WINDOW_MS

    /**
     * The rider's dashboard rolling window in ms, unfloored. [historyWindowMs]
     * keeps a 5-minute minimum so the detail charts stay readable; the
     * efficiency window has to honour a rider who picked 30 s, or the tile
     * would quietly average something else than the setting says.
     */
    @Volatile private var rollingWindowMs: Long = HISTORY_WINDOW_MS

    /**
     * Riders have lock-toggle bindings on Flic buttons, the watch buttons, the
     * volume keys, and the dashboard. A misfire while moving locks the wheel
     * mid-ride and causes an instant motor cutout, so every lock-direction
     * call goes through one gate here. Unlock always proceeds (a locked wheel
     * has speed = 0 by definition). 5 km/h covers the standstill / push-assist
     * range without false rejecting at IMU noise around zero.
     */
    @Volatile private var lockMaxSpeedKmh = 5f

    private fun startCooldown(busyFlag: MutableStateFlow<Boolean>, durationMs: Long, setUntil: (Long) -> Unit) {
        val now = System.currentTimeMillis()
        setUntil(now + durationMs)
        busyFlag.value = true
        scope.launch {
            delay(durationMs)
            busyFlag.value = false
        }
    }

    /**
     * Tiltback the app most recently asked the wheel to set, in km/h. Used to
     * disambiguate settings readback: if the wheel reports a tiltback below
     * what we sent, the wheel's firmware capped our request, and the readback
     * should not be treated as the authoritative current intent. Cleared on
     * disconnect so a fresh connection can't be misled by stale state.
     */
    @Volatile private var lastSentTiltbackKmh: Float? = null

    init {
        // The adapter does its own framing + decoding; the connection manager
        // forwards already-decoded results from raw BLE notifications.
        scope.launch {
            bleManager.decodedResults.collect { result ->
                handleDecoded(result)
            }
        }

        // The tyre's pressure, from whichever sensor is speaking for it.
        //
        // Wheel frames alone are not enough: these caps report when the
        // pressure moves, not when a wheel frame lands, and a rider whose
        // wheel is off still has a tyre losing air. This is also what ages a
        // reading out, so a sensor that stopped stops being shown.
        scope.launch {
            tpmsRepository.current.collect { reading ->
                val kpa = reading?.kpa ?: 0f
                val has = reading != null
                val battery = reading?.batteryPercent ?: -1
                val tireTemp = reading?.tempC ?: Float.NaN
                val quiet = reading?.quiet ?: false
                val current = _wheelData.value
                // Only when it actually moved. A wheel relaying its own sensor
                // submits on every frame, so without this the frame the parser
                // just published would be read, copied and written back ten
                // times a second for no change at all - and each of those is a
                // chance to write back a frame that has since been replaced.
                if (current.tirePressureKpa != kpa || current.hasTirePressure != has ||
                    current.tpmsBatteryPercent != battery || current.tireReadingQuiet != quiet ||
                    // NaN never equals itself, so compare the bits.
                    current.tireTempC.toRawBits() != tireTemp.toRawBits()
                ) {
                    _wheelData.value = current.copy(
                        tirePressureKpa = kpa,
                        hasTirePressure = has,
                        tpmsBatteryPercent = battery,
                        tireTempC = tireTemp,
                        tireReadingQuiet = quiet,
                    )
                }
            }
        }

        // Tracks the "prioritize external GPS" setting so the g-force merge
        // below doesn't read settings on every IMU tick.
        scope.launch {
            settingsRepository.settings.collect { prioritizeExternalGps = it.gpsPrioritizeExternal }
        }

        // Merge accelerometer (g-force) into the telemetry stream so it shows
        // live and is recorded into the trip CSV. Paced to ~8 Hz so it
        // doesn't flood downstream collectors: a StateFlow keeps only the latest
        // reading and the pause after each frame sets the rate. A paired external box (RaceBox)
        // is mounted on the wheel, so when the rider has one and "prioritize
        // external" is on, its accelerometer wins over the phone's IMU.
        // The sensor itself is only held while a wheel is connected or a trip
        // is recording (see the gate below); with it stopped the IMU flow goes
        // quiet and this merge stops re-emitting frames for nobody.
        scope.launch {
            // A reading that says what the wheel data already says is not
            // published: see ImuPublishGate. Only this collector uses the gate.
            val gate = com.eried.eucplanet.data.model.ImuPublishGate()
            phoneSensorRepository.imu.collect { s ->
                val ext = externalGpsRepository.currentSample.value
                val useExt = prioritizeExternalGps &&
                    externalGpsRepository.connectionState.value == ConnectionState.CONNECTED &&
                    ext?.accelXG != null
                val ax: Float
                val ay: Float
                val g: Float
                if (useExt) {
                    ax = ext!!.accelXG ?: 0f
                    ay = ext.accelZG ?: 0f
                    g = kotlin.math.sqrt(ax * ax + ay * ay)
                } else {
                    g = s?.magnitude ?: 0f
                    ax = s?.xG ?: 0f
                    ay = s?.zG ?: 0f
                }
                val shown = _wheelData.value
                if (gate.shouldPublish(
                        (com.eried.eucplanet.platform.System.nanoTime() / 1_000_000L),
                        shown.gForce, shown.accelX, shown.accelY, g, ax, ay,
                    )
                ) {
                    _wheelData.value = _wheelData.value.copy(gForce = g, accelX = ax, accelY = ay)
                }
                kotlinx.coroutines.delay(IMU_FRAME_MS)
            }
        }

        // Forward-G estimated from wheel-speed change (dv/dt / g). Orientation-independent,
        // so far more reliable than the phone IMU's forward axis. Samples speed at 10 Hz and
        // takes the slope over a short window. Drives the FORWARD_G dashboard metric only;
        // the recorded IMU g-force columns are untouched.
        scope.launch {
            val buf = ArrayDeque<MetricSample>()
            val windowMs = 600L
            while (true) {
                // Only a connected wheel has a speed to differentiate; without
                // one this woke the phone ten times a second for nothing.
                if (connectionState.value != ConnectionState.CONNECTED) {
                    buf.clear()
                    if (_wheelData.value.forwardGFromSpeed != 0f) {
                        _wheelData.value = _wheelData.value.copy(forwardGFromSpeed = 0f)
                    }
                    connectionState.first { it == ConnectionState.CONNECTED }
                }
                kotlinx.coroutines.delay(100L)
                val now = System.currentTimeMillis()
                // km/h -> m/s. addToWindow starts over if the clock steps back.
                buf.addToWindow(
                    MetricSample(now, _wheelData.value.speed / 3.6f), now,
                    { it.timestampMs }, windowMs, maxCount = 64,
                )
                val fwdG = if (buf.size >= 2) {
                    val dt = (buf.last().timestampMs - buf.first().timestampMs) / 1000f
                    if (dt > 0.05f) (buf.last().value - buf.first().value) / dt / 9.80665f else 0f
                } else 0f
                val rounded = (fwdG * 100f).let { if (it.isNaN()) 0 else it.roundToInt() } / 100f
                if (rounded != _wheelData.value.forwardGFromSpeed) {
                    _wheelData.value = _wheelData.value.copy(forwardGFromSpeed = rounded)
                }
            }
        }

        // Ride efficiency and range, both over the rider's dashboard rolling
        // window. Energy and distance are read as cumulative series and
        // differenced across the same two endpoints, so the numerator can never
        // describe a different stretch of road than the denominator: the old
        // "energy since connect over the wheel's own trip meter" mixed two
        // windows and read far too low for anyone who rode before connecting.
        scope.launch {
            while (true) {
                // The readings only move while a wheel is connected.
                if (connectionState.value != ConnectionState.CONNECTED) {
                    connectionState.first { it == ConnectionState.CONNECTED }
                }
                kotlinx.coroutines.delay(ENERGY_TICK_MS)
                val wd = _wheelData.value
                // Odometer first: it is monotonic, where a trip meter resets on
                // the wheel's terms mid-ride.
                val sourceKm = if (wd.totalDistance > 0f) wd.totalDistance else wd.tripDistance
                val estimate = rideEfficiency.sample(
                    nowMs = System.currentTimeMillis(),
                    whConsumed = wd.whConsumed,
                    whRegen = wd.whRegen,
                    sourceKm = sourceKm,
                    batteryPercent = wd.batteryPercent,
                    windowMs = rollingWindowMs,
                    packCapacityWh = batteryPercentCached.capacityWh,
                    charging = _chargeStatus.value == ChargeStatus.Charging ||
                        _chargeStatus.value == ChargeStatus.Full,
                )

                val current = _wheelData.value
                if (!current.whPerKmRecent.sameAs(estimate.whPerKm) ||
                    !current.rangeKmEstimate.sameAs(estimate.rangeKm)
                ) {
                    _wheelData.value = current.copy(
                        whPerKmRecent = estimate.whPerKm,
                        rangeKmEstimate = estimate.rangeKm,
                    )
                }
            }
        }

        // Track the rider's speed calibration. We mirror it into a volatile
        // multiplier so the hot telemetry path applies it without re-reading
        // the settings flow per frame. Also persist a copy into the per-wheel
        // profile whenever the value changes, keyed by the BLE-advertised
        // name (AppSettings.lastDeviceName), so a reconnect to the same
        // wheel restores everything (tiltback, alarm, safety, calibration).
        scope.launch {
            settingsRepository.settings.collect { s ->
                lockCodeCache = String.format(Locale.US, "%06d", s.advanced.kingsongUnlockCode)
                hornCache = s.horn
                lockPasswordCache = s.advanced.kingsongPassword.let { p ->
                    if (p == 0) "" else String.format(Locale.US, "%04d", p)
                }
                // Handed over here as well as at lock time, so the adapter's
                // init sequence already carries the password on connect.
                wheelAdapter.provideLockCode(lockCodeCache)
                wheelAdapter.provideLockPassword(lockPasswordCache)
                val clamped = s.speedCalibrationOffsetPct.coerceIn(-15f, 15f)
                speedCalibrationMultiplier = 1f + clamped / 100f
                // Wheel poll + chart sampling are independent rider settings now,
                // both decoupled from the watch feed (watchUpdateRate paces only
                // WearBridge). Mirror into volatiles so the hot loops never
                // re-collect the flow per cycle.
                // Mirrored for the same reason as the rest: the estimate runs
                // on every BLE frame and must not read persistent storage.
                batteryPercentCached = s.batteryPercent
                pollIntervalMs = s.wheelPollIntervalMs.toLong()
                graphSampleIntervalMs = s.graphSampleIntervalMs.toLong()
                // Retain at least the rider's dashboard rolling window (up to
                // 15 min), floored at 5 min so a wider window has data at
                // once; what is published is cut to the window itself.
                historyWindowMs = maxOf(s.dashboardRollingWindowSeconds * 1000L, HISTORY_WINDOW_MS)
                rollingWindowMs = s.dashboardRollingWindowSeconds * 1000L
                lockMaxSpeedKmh = s.lockMaxSpeedKmh.toFloat()
                // Push the InMotion V1 access PIN to its adapter so the next
                // connect's init sequence sends it. Stored as a 6-digit number,
                // formatted back with leading zeros (0 -> "000000").
                (wheelAdapter as? com.eried.eucplanet.ble.CompositeWheelAdapter)
                    ?.setInmotionV1Pin(com.eried.eucplanet.data.model.pinFormat(s.inmotionV1Pin))
                // Protocols picked by hand in Bluetooth devices (Connect as),
                // read by the adapter router on the next connect.
                (wheelAdapter as? com.eried.eucplanet.ble.CompositeWheelAdapter)
                    ?.setProtocolOverrides(
                        s.knownWheels.mapNotNull { w ->
                            val n = w.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                            val p = w.protocol ?: return@mapNotNull null
                            n to p
                        }.toMap()
                    )
                // Push the rider's charging-ETA tuning into the live estimator; it
                // reads these each estimate() so a change applies without losing the
                // running session. Taper factors are stored x100.
                chargingEstimator.targetPercent = s.chargingTargetPercent.toFloat()
                chargingEstimator.targetTaperFactor = s.chargingTargetTaperX100 / 100f
                chargingEstimator.cvTaperFactor = s.chargingCvTaperX100 / 100f
                chargingEstimator.warmupMinPercentGain = s.chargingWarmupMinPercentGain.toFloat()
                chargingEstimator.warmupMinDurationMs = s.chargingWarmupMinDurationMs.toLong()
                chargingEstimator.windowMs = s.chargingWindowMs.toLong()
                chargingEstimator.sanityCapMinutes = s.chargingSanityCapMinutes.toFloat()
                chargingEstimator.medianFilterSize = s.chargingMedianFilterSize
                val wheelName = s.lastDeviceName
                if (wheelName != null && bleManager.connectionState.value == ConnectionState.CONNECTED) {
                    persistWheelProfile(wheelName, s)
                }
            }
        }

        // Hold the phone IMU only while the g-force it feeds can reach
        // someone: a connected wheel, or a trip recording without one. Held
        // forever, the merge above copied and re-emitted the frame ~8 times a
        // second with no wheel in sight, for every rider, all day. The
        // sensor is reference counted, so this takes exactly one start() per
        // rising edge and one stop() per falling edge; the Overlay Studio and
        // the data-sources sheet keep their own references and are never
        // touched by a disconnect. The Lazy is read inside the coroutine,
        // where TripRepository is safe to construct.
        scope.launch {
            var held = false
            combine(
                bleManager.connectionState,
                tripRepositoryLazy.value.recording,
            ) { state, recording ->
                state == ConnectionState.CONNECTED || recording
            }.distinctUntilChanged().collect { wanted ->
                if (wanted == held) return@collect
                held = wanted
                if (wanted) phoneSensorRepository.start() else phoneSensorRepository.stop()
            }
        }

        // React to connection state changes
        scope.launch {
            bleManager.connectionState.collect { state ->
                when (state) {
                    ConnectionState.CONNECTED -> {
                        reconcileNextSettings = true
                        // Hold the audio route warm while sounds are coming, so a beep
                        // or voice line doesn't carry the speaker/amp power-up pop. It
                        // rests after the rider's quiet window and re-warms on the next
                        // sound. Released a few seconds after disconnect (below) so the
                        // "wheel disconnected" voice is clean too.
                        tonePlayer.startRouteKeepAlive(
                            settingsRepository.currentOrLoad().alarmWarmRouteMs.toLong()
                        )
                        startInitSequence()
                        // Restore the per-wheel saved parameters (tiltback,
                        // alarm, safety, calibration). Profile is keyed by
                        // BLE-advertised name; if no profile exists, we save
                        // the current values as the seed.
                        scope.launch { loadOrSeedWheelProfile() }
                        // Publish per-adapter capabilities now that the BLE
                        // name has resolved which sub-adapter the Composite
                        // is routing through. `hasLock` gates the lock tile,
                        // `hasMaxSpeed` the speed-limit rows and Legal Mode.
                        _wheelHasLock.value = wheelAdapter.capabilities.hasLock
                        _wheelHasSpeedLimit.value = wheelAdapter.capabilities.hasMaxSpeed
                        _wheelHasBeeperVolume.value = wheelAdapter.capabilities.hasBeeperVolume
                        lockKnownFallbackJob?.cancel()
                        if (wheelAdapter.capabilities.lockStateOnRequestOnly) {
                            _lockKnown.value = false
                            // A wheel that never answers must not strand the
                            // tile: after this long the rider gets it back.
                            lockKnownFallbackJob = scope.launch {
                                delay(LOCK_KNOWN_FALLBACK_MS)
                                _lockKnown.value = true
                            }
                        } else {
                            _lockKnown.value = true
                        }
                    }
                    ConnectionState.DISCONNECTED -> {
                        pollingActive = false
                        invalidateHeadlightReadback()
                        // Cut any constant alarm tone immediately (telemetry stops now,
                        // so the engine won't get another tick to clear it itself).
                        alarmEngine.wheelDisconnected()
                        initState = 0
                        pendingAuthKeyDeferred = null
                        pendingAuthConfirmDeferred = null
                        lastSentTiltbackKmh = null
                        // Drop the per-connection mirror so the next wheel
                        // (a different one, possibly) gets a fresh sync from
                        // its own firmware-reported limits.
                        lastSyncedWheelMaxKmh = -1f
                        lastSyncedWheelAlarmKmh = -1f
                        // Reset states that depend on wheel connection
                        setSafetyActive(false)
                        lastAnnouncedSafety = false
                        _locked.value = false
                        // Not a state the rider is told about: the wheel did
                        // not unlock, we just stopped being able to see it.
                        // Cleared so whatever the wheel reports on reconnect is
                        // announced even if it matches what we last said.
                        lastAnnouncedLocked = null
                        _wheelHasLock.value = false
                        _wheelHasSpeedLimit.value = false
                        _wheelHasBeeperVolume.value = false
                        _wheelSeriesCells.value = null
                        _chargeStatus.value = ChargeStatus.Disconnected
                        synchronized(chargeDetectLock) {
                            chargeInferred = false
                            chargeNegSamples = 0
                            chargePosSamples = 0
                            chargeRiseDetector.reset()
                        }
                        // The charging session (charge / voltage / pack / cell
                        // history, estimator, energy) is NOT cleared here: the
                        // Battery screen keeps it frozen so a BLE drop or a
                        // plug/unplug on the SAME wheel doesn't wipe the graph.
                        // chargingSessionActive stays true so a same-wheel reconnect
                        // resumes appending; connecting a DIFFERENT wheel resets it
                        // via resetChargingSession() in connect(), and the rider can
                        // wipe it on demand from the screen's Reset data.
                        _modelName.value = null
                        _wheelSerial.value = null
                        _firmwareVersion.value = null
                        _maxSpeedCap.value = DEFAULT_MAX_SPEED_KMH
                        // Motion goes to zero too: a wheel we cannot hear is
                        // not doing 3 mph. Left alone, this emission carried
                        // the last speed into the ongoing notification and
                        // the gauge, where it sat until the next connection.
                        _wheelData.value =
                            _wheelData.value.copy(
                                totalDistance = 0f, gForce = 0f,
                                accelX = 0f, accelY = 0f,
                                speed = 0f, pwm = 0f, current = 0f,
                                phaseCurrent = 0f, torque = 0f, motorPower = 0,
                            )
                        // History is preserved across disconnects (cleared only on new wheel)
                        // Keep the audio route warm a few seconds longer so the
                        // "wheel disconnected" announcement fires into a warm route,
                        // then release it (no cost while idle). A reconnect within the
                        // grace window keeps it on (the check sees CONNECTED again).
                        scope.launch {
                            delay(8000)
                            if (bleManager.connectionState.value != ConnectionState.CONNECTED) {
                                tonePlayer.stopRouteKeepAlive()
                            }
                        }
                    }
                    else -> {}
                }
            }
        }
    }

    /**
     * Held while the charging session is updated or wiped. The update runs on
     * the telemetry thread and Reset data on the screen's thread; a wipe in
     * the middle of an update left the session half cleared, with the old
     * curve published once more after the reset.
     */
    private val chargeLock = SynchronizedObject()

    /** Call with [chargeLock] held. */
    private fun updateChargingSession(data: WheelData, status: ChargeStatus) {
        // Connection-scoped: the session runs whenever a wheel is connected (so the
        // charts / Added / Rate keep updating while riding too). A disconnect
        // freezes it; only a different wheel or Reset data clears it.
        // Charging itself only drives the prediction + green colour.
        val connected = status != ChargeStatus.Disconnected
        if (connected) {
            if (!chargingSessionActive) {
                chargingSessionActive = true
                chargingEstimator.reset()
                chargePctHist.clear(); chargeVoltHist.clear(); chargeTempHist.clear(); clearPackHist()
                chargeLastHistMs = 0L
                committedTargetEtaMs = null
                committedTargetAnchorMs = 0L
                committedFullEtaMs = null
                committedFullAnchorMs = 0L
                predictionHistory.clear()
                chargeHistChanged = true
                lastPredictionLogMs = 0L
                sessionEnergyWh = 0f
                sessionEnergyInWh = 0f
                sessionEnergyOutWh = 0f
                chargedThisSession = false
                sessionLastEnergyMs = data.timestamp
                sessionLastPowerW = data.voltage * data.current
            }
            if (status == ChargeStatus.Charging || status == ChargeStatus.Full) {
                chargedThisSession = true
            }
            val pct = batteryPercentOf(data)
            chargingEstimator.addSample(data.timestamp, pct)
            // Trapezoidal energy integration: avg(prev, now) * dt. Capped dt
            // so a long pause/clock jump doesn't accumulate a phantom bucket.
            val nowPowerW = data.voltage * data.current
            // 0 marks "no sample to integrate from": session start, or the
            // first sample after the link dropped. Without this the gap across
            // a disconnection would be integrated as if the wheel had been
            // charging the whole time.
            val dtMs = if (sessionLastEnergyMs == 0L) 0L else data.timestamp - sessionLastEnergyMs
            // Signed by the family's convention inside ChargeEnergy, so the two
            // buckets mean what they say: In = into the battery (charging),
            // Out = out of it (riding). Nothing downstream re-flips.
            val incWh = ChargeEnergy.stepWh(
                sessionLastPowerW, nowPowerW, dtMs, dischargeIsPositivePower,
                charging = status == ChargeStatus.Charging,
                measuresChargeCurrent = wheelAdapter.capabilities.reportsChargeCurrent,
            )
            if (incWh != 0f) {
                sessionEnergyWh += incWh
                if (incWh >= 0f) sessionEnergyInWh += incWh else sessionEnergyOutWh -= incWh
            }
            sessionLastEnergyMs = data.timestamp
            sessionLastPowerW = nowPowerW
            // History for the charts is downsampled so a multi-hour charge
            // still fits the rolling buffer.
            // ~15 s spacing × 1000-sample cap ≈ a 4-hour charge window in the chart.
            if (data.timestamp - chargeLastHistMs >= 15_000L) {
                chargeLastHistMs = data.timestamp
                pushHist(chargePctHist, data.timestamp, pct)
                pushHist(chargeVoltHist, data.timestamp, data.voltage)
                pushHist(chargeTempHist, data.timestamp, data.maxTemperature)
                recordPackHist(data)
            }
        } else {
            // Re-baseline the integrator on the next sample. Time with the link
            // down is not time we watched the wheel charge, and the session is
            // deliberately kept alive across a reconnect, so without this the
            // whole outage would be integrated at the last known power.
            sessionLastEnergyMs = 0L
        }
        // Disconnected keeps the session FROZEN: the buffers, estimator, energy and
        // last snapshot are all preserved so the Battery screen still shows the last
        // charge and its curve. A same-wheel reconnect resumes (chargingSessionActive
        // stays true); a different wheel or a manual Reset wipes it via
        // resetChargingSession().
        val est = chargingEstimator.estimate()
        val (te, ta) = commitEta(committedTargetEtaMs, committedTargetAnchorMs, est.minutesToTarget, data.timestamp)
        committedTargetEtaMs = te; committedTargetAnchorMs = ta
        val (fe, fa) = commitEta(committedFullEtaMs, committedFullAnchorMs, est.minutesToFull, data.timestamp)
        committedFullEtaMs = fe; committedFullAnchorMs = fa
        // Periodic prediction snapshot for the "history of predictions"
        // overlay on the Battery chart. Logged only once the estimator has
        // warmed up.
        if (connected && est.warmedUp &&
            data.timestamp - lastPredictionLogMs >= PREDICTION_LOG_INTERVAL_MS) {
            lastPredictionLogMs = data.timestamp
            predictionHistory.addLast(
                PredictionSample(
                    sampleTimeMs = data.timestamp,
                    targetEtaMs = committedTargetEtaMs,
                    fullEtaMs = committedFullEtaMs,
                )
            )
            while (predictionHistory.size > PREDICTION_LOG_MAX_ENTRIES) {
                predictionHistory.removeFirst()
            }
            chargeHistChanged = true
        }
        if (chargeHistChanged) {
            chargeHistChanged = false
            pubChargeHist = chargePctHist.toList()
            pubVoltHist = chargeVoltHist.toList()
            pubTempHist = chargeTempHist.toList()
            pubPredictionHist = predictionHistory.toList()
            pubPackMin = packMinHist.map { it.toList() }
            pubPackMax = packMaxHist.map { it.toList() }
            pubPackAvg = packAvgHist.map { it.toList() }
        }
        _chargingSnapshot.value = ChargingSnapshot(
            estimate = est,
            chargeHistory = pubChargeHist,
            voltageHistory = pubVoltHist,
            tempHistory = pubTempHist,
            targetEtaMs = committedTargetEtaMs,
            fullEtaMs = committedFullEtaMs,
            predictionHistory = pubPredictionHist,
            sessionEnergyWh = sessionEnergyWh,
            sessionEnergyInWh = sessionEnergyInWh,
            sessionEnergyOutWh = sessionEnergyOutWh,
            estimatedChargedWh = estimatedChargedWh(est),
            packMinHistory = pubPackMin,
            packMaxHistory = pubPackMax,
            packAvgHistory = pubPackAvg,
            packSeriesUnit = packHistUnit,
        )
    }

    /** Clears the per-pack session history and resets its unit. */
    private fun clearPackHist() {
        packMinHist.clear()
        packMaxHist.clear()
        packAvgHist.clear()
        packHistUnit = "%"
        chargeHistChanged = true
    }

    /**
     * Wipe the charging session and re-seed from live telemetry. Backs the Battery
     * screen's "Reset data" menu item and the different-wheel branch of [connect].
     * Mirrors the per-metric [resetHistory]: clears the in-memory buffers and emits
     * an empty snapshot; the next connected frame starts a fresh session (the
     * `!chargingSessionActive` init path in updateChargingSession).
     */
    fun resetChargingSession() = synchronized(chargeLock) {
        chargingSessionActive = false
        chargingEstimator.reset()
        chargePctHist.clear(); chargeVoltHist.clear(); chargeTempHist.clear(); clearPackHist()
        committedTargetEtaMs = null
        committedTargetAnchorMs = 0L
        committedFullEtaMs = null
        committedFullAnchorMs = 0L
        predictionHistory.clear()
        lastPredictionLogMs = 0L
        chargeLastHistMs = 0L
        sessionEnergyWh = 0f
        sessionEnergyInWh = 0f
        sessionEnergyOutWh = 0f
        chargedThisSession = false
        sessionLastEnergyMs = 0L
        sessionLastPowerW = 0f
        // The efficiency window reads the same energy series, so it restarts too.
        rideEfficiency.reset()
        _bmsState.value = com.eried.eucplanet.data.model.BmsState()
        _chargingSnapshot.value = ChargingSnapshot()
    }

    /**
     * Sample the per-pack cell spread on the charge-history cadence. A smart-BMS
     * wheel (packs with non-empty cell voltages) records each pack's whole-pack
     * voltage in "V" (min / max = the lowest / highest cell scaled by the cell
     * count, avg = the summed pack voltage), so a band's thickness is the pack's
     * internal cell spread expressed in whole-pack volts; otherwise it falls back
     * to the per-pack SoC (battery1 / battery2) in "%", where min == max == avg (a
     * zero-thickness band). All packs in one graph share a single unit. The buffers reset when
     * the unit or the pack count changes so a "%" -> "V" switch (BMS data lands a
     * few seconds after connect) never mixes units on one axis. A single-pack
     * source is simply not recorded, so the Packs graph needs at least two packs.
     */
    private fun recordPackHist(data: WheelData) {
        val bmsPacks = _bmsState.value.packs.filter { it.knownCells.isNotEmpty() }
        val mins: List<Float>
        val maxs: List<Float>
        val avgs: List<Float>
        val unit: String
        if (bmsPacks.isNotEmpty()) {
            // Whole-pack voltage, not per-cell: the graph's left axis then reads
            // the real pack voltage (~127 V) and each band = the pack's cell
            // spread expressed in whole-pack volts. min / max = the lowest /
            // highest cell scaled by the cell count; avg = the actual pack
            // voltage (the sum of its known cells).
            mins = bmsPacks.map { (it.minCellV ?: 0f) * it.knownCells.size }
            maxs = bmsPacks.map { (it.maxCellV ?: 0f) * it.knownCells.size }
            avgs = bmsPacks.map { pack -> pack.knownCells.sumOf { it.second.toDouble() }.toFloat() }
            unit = "V"
        } else {
            val soc = buildList {
                if (data.battery1Percent > 0f) add(data.battery1Percent)
                if (data.battery2Percent > 0f) add(data.battery2Percent)
            }
            mins = soc; maxs = soc; avgs = soc
            unit = "%"
        }
        if (avgs.size < 2) {
            clearPackHist()
            return
        }
        if (unit != packHistUnit || packAvgHist.size != avgs.size) {
            packMinHist.clear(); packMaxHist.clear(); packAvgHist.clear()
            packHistUnit = unit
            repeat(avgs.size) {
                packMinHist.add(ArrayDeque()); packMaxHist.add(ArrayDeque()); packAvgHist.add(ArrayDeque())
            }
        }
        val t = data.timestamp
        for (i in avgs.indices) {
            pushHist(packMinHist[i], t, mins[i])
            pushHist(packMaxHist[i], t, maxs[i])
            pushHist(packAvgHist[i], t, avgs[i])
        }
    }

    /**
     * Commit to a finish time and count it down in real time, re-anchoring toward
     * the fresh estimate every ~20 s. The step is PROPORTIONAL to the relative
     * error: a badly-wrong prediction (e.g. 12 min showing when it's really 3)
     * corrects within a minute or two, while small frame-to-frame jitter is heavily
     * damped, so it tracks reality without swinging on noise. Returns (etaMs, anchorMs).
     */
    private fun commitEta(prevEta: Long?, prevAnchorMs: Long, minutes: Float?, nowMs: Long): Pair<Long?, Long> {
        if (minutes == null || minutes < 0f) return null to 0L
        val rawRem = (minutes * 60_000f).toLong()
        if (prevEta == null) return (nowMs + ceilToMinuteMs(rawRem)) to nowMs
        if (nowMs - prevAnchorMs < 20_000L) return prevEta to prevAnchorMs
        val remPrev = (prevEta - nowMs).coerceAtLeast(0L)
        val gap = rawRem - remPrev
        val relGap = kotlin.math.abs(gap).toFloat() / remPrev.coerceAtLeast(60_000L)
        val blend = relGap.coerceIn(0.15f, 0.8f)
        val newRem = remPrev + (gap * blend).toLong()
        return (nowMs + ceilToMinuteMs(newRem)) to nowMs
    }

    private fun ceilToMinuteMs(ms: Long): Long =
        kotlin.math.ceil(ms / 60_000.0).toLong().coerceAtLeast(1L) * 60_000L

    private fun pushHist(dq: ArrayDeque<MetricSample>, t: Long, v: Float) {
        dq.addLast(MetricSample(t, v))
        while (dq.size > 1000) dq.removeFirst()
        chargeHistChanged = true
    }

    /**
     * Charged Wh from the percentage gained and the rider's pack size, for the
     * wheels with no charge current to integrate. 0 (hidden) when the wheel
     * measures its own charge, when no capacity is set, or before the charge has
     * added anything.
     *
     * Gated on the session having actually seen a charge. Its input is the
     * percentage gained over the session's low, and on a pack whose percentage
     * is worked out from voltage that reads several points on any ride, so
     * without the gate a rider mid-trip was told the wheel had charged 50 Wh.
     */
    private fun estimatedChargedWh(est: ChargingEstimate): Float {
        if (wheelAdapter.capabilities.reportsChargeCurrent) return 0f
        return ChargeEnergy.chargedWhFromPercent(
            addedPercent = est.percent - est.startPercent,
            capacityWh = batteryPercentCached.capacityWh,
            sawCharge = chargedThisSession,
        )
    }

    private fun batteryPercentOf(d: WheelData): Float = when {
        d.battery1Percent > 0f && d.battery2Percent > 0f -> (d.battery1Percent + d.battery2Percent) / 2f
        d.battery1Percent > 0f -> d.battery1Percent
        else -> d.batteryPercent.toFloat()
    }

    /**
     * Map the latest telemetry to a [ChargeStatus]. Prefers the explicit
     * firmware charging flag (InMotion V14/V12 bit 7, KingSong 0xB9); for
     * families without one, infers from sustained negative current with
     * hysteresis (latches on after 5 negative samples, off after 10 near-zero
     * ones, holds through the trickle band) so the dashboard doesn't flicker as
     * the charger tapers near full. A moving wheel is never reported charging.
     */
    private fun deriveChargeStatus(data: WheelData): ChargeStatus =
        synchronized(chargeDetectLock) { deriveChargeStatusLocked(data) }

    /** Call with [chargeDetectLock] held. */
    private fun deriveChargeStatusLocked(data: WheelData): ChargeStatus {
        if (bleManager.connectionState.value != ConnectionState.CONNECTED) {
            chargeInferred = false
            chargeNegSamples = 0
            chargePosSamples = 0
            chargeRiseDetector.reset()
            return ChargeStatus.Disconnected
        }
        when {
            data.current < -0.3f -> {
                chargeNegSamples++
                chargePosSamples = 0
                if (chargeNegSamples >= 5) chargeInferred = true
            }
            data.current > -0.05f -> {
                chargePosSamples++
                chargeNegSamples = 0
                if (chargePosSamples >= 10) chargeInferred = false
            }
            // trickle band (-0.3..-0.05 A): hold the latched state
        }
        val moving = data.speed > 1f
        // Percent-climb fallback for the families that report no charge current
        // (both InMotion generations): the pack % rising while parked is the only
        // evidence they are charging. Timing lives in ChargeRiseDetector
        // (gain-based window, 3 min to confirm).
        // Gated on the capability, so a ride's motor current can't blank detection
        // early in a post-ride charge and the current-based families are untouched.
        // A gentle CV-taper creep holds; a flat or falling % drops it.
        //
        // A wheel that does state a charge flag (V14, KingSong) never reaches the
        // detector while it is set, so this only ever adds detection where there
        // was none. It was P6-only before, which is why an InMotion V1 charge was
        // read as "idle" for its whole session.
        val flagless = !wheelAdapter.capabilities.reportsChargeCurrent && !data.charging
        val chargeRising = chargeRiseDetector.update(
            nowMs = data.timestamp,
            percent = batteryPercentOf(data),
            applicable = !moving && flagless,
        )
        val charging = !moving && (data.charging || chargeInferred || chargeRising)
        return when {
            charging && data.batteryPercent >= 100 -> ChargeStatus.Full
            charging -> ChargeStatus.Charging
            else -> ChargeStatus.Idle
        }
    }

    /**
     * On wheel connect: if a saved profile exists for the BLE-advertised
     * name, restore tiltback / alarm / safety speeds and the speed
     * calibration into the live AppSettings so the dashboard, alarms, voice
     * and recording all pick the right values up. If no profile exists,
     * seed one from the current AppSettings, that becomes the starting
     * point for this wheel and future tweaks are written back via
     * [persistWheelProfile].
     */
    private suspend fun loadOrSeedWheelProfile() {
        val s = settingsRepository.get()
        val name = s.lastDeviceName ?: return
        val existing = runCatching { wheelProfileDao.getByName(name) }.getOrNull()
        if (existing != null) {
            settingsRepository.update(
                s.copy(
                    tiltbackSpeedKmh = existing.tiltbackSpeedKmh,
                    alarmSpeedKmh = existing.alarmSpeedKmh,
                    safetyTiltbackKmh = existing.safetyTiltbackKmh,
                    safetyAlarmKmh = existing.safetyAlarmKmh,
                    speedCalibrationOffsetPct = existing.speedCalibrationOffsetPct,
                    // The pack belongs to the wheel, so the count follows the
                    // wheel rather than staying whatever the last one needed.
                    batteryPercent = s.batteryPercent.copy(
                        seriesCells = existing.seriesCells,
                        // Calibration follows the pack too: the estimate is on or
                        // off per wheel, not whatever the last wheel was set to.
                        mode = existing.batteryMode,
                        // Capacity is the pack's own size, so it seeds the range
                        // estimate from the right number on each wheel.
                        capacityWh = existing.batteryCapacityWh,
                    ),
                )
            )
        } else {
            // A wheel we've never calibrated starts with the estimate off,
            // regardless of the previous wheel, so an override never carries over.
            settingsRepository.update(
                s.copy(
                    batteryPercent = s.batteryPercent.copy(
                        mode = com.eried.eucplanet.data.model.BatteryPercentSettings.MODE_WHEEL,
                        // A pack we've never sized starts blank, not carrying the
                        // last wheel's capacity into this one's range estimate.
                        capacityWh = 0,
                    ),
                )
            )
            persistWheelProfile(name, settingsRepository.get())
        }
    }

    private suspend fun persistWheelProfile(
        wheelName: String,
        s: com.eried.eucplanet.data.model.AppSettings
    ) {
        runCatching {
            wheelProfileDao.upsert(
                com.eried.eucplanet.data.model.WheelProfile(
                    bleName = wheelName,
                    tiltbackSpeedKmh = s.tiltbackSpeedKmh,
                    alarmSpeedKmh = s.alarmSpeedKmh,
                    safetyTiltbackKmh = s.safetyTiltbackKmh,
                    safetyAlarmKmh = s.safetyAlarmKmh,
                    speedCalibrationOffsetPct = s.speedCalibrationOffsetPct,
                    seriesCells = s.batteryPercent.seriesCells,
                    batteryMode = s.batteryPercent.mode,
                    batteryCapacityWh = s.batteryPercent.capacityWh,
                    lastConnectedAt = System.currentTimeMillis()
                )
            )
        }
    }

    fun connect(address: String, name: String? = null, isAuto: Boolean = false) {
        // A connection is a ride boundary, whichever wheel it is. The envelope
        // never rises while riding, so a line carried across connections stays
        // pinned at the last ride's level: a rider who charged between two
        // rides came back to a Battery (est) still reading where they parked,
        // and an alarm that would not stop. Not every family reports charging,
        // so the charger cannot be relied on to lift it. Half a minute of
        // "not yet" after connecting is the honest price.
        batteryEnvelope.reset()
        if (lastConnectedAddress != null && lastConnectedAddress != address) {
            // Different wheel, clear history
            resetAllHistory()
            // Same rule for the Battery screen's charging session: a new wheel starts
            // fresh so its charge curve / packs / cells don't inherit the last wheel's.
            resetChargingSession()
            // And for the speed splits: another wheel is another motor, so its
            // times are not this one's to beat.
            accelSplitRepository.reset()
            // And the live frame itself. A field a frame leaves out keeps the
            // last value (the odometer most of all), so a wheel that sends its
            // odometer late, or never, showed the previous wheel's, and
            // consumption and range stayed blank on its frozen distance.
            _wheelData.value = WheelData()
        }
        lastConnectedAddress = address
        bleManager.connect(address, name, isAuto)
    }

    fun disconnect() {
        pollingActive = false
        bleManager.disconnect()
    }

    // Last wheel-reported limits we synced into AppSettings, in km/h. Cached
    // here so we don't issue a DataStore write on every telemetry frame; the
    // wheel firmware re-emits the same values continuously.
    @Volatile private var lastSyncedWheelMaxKmh: Float = -1f
    @Volatile private var lastSyncedWheelAlarmKmh: Float = -1f

    private fun syncWheelEnforcedLimits(maxKmh: Float, alarmKmh: Float) {
        // -1f from the parser means "this adapter doesn't surface the limit"
        // (every family except Veteran today). Don't touch settings in that
        // case so wheels we can write to keep their app-side value.
        val haveMax = maxKmh > 0f
        val haveAlarm = alarmKmh > 0f
        if (!haveMax && !haveAlarm) return
        val maxChanged = haveMax && kotlin.math.abs(maxKmh - lastSyncedWheelMaxKmh) > 0.05f
        val alarmChanged = haveAlarm && kotlin.math.abs(alarmKmh - lastSyncedWheelAlarmKmh) > 0.05f
        if (!maxChanged && !alarmChanged) return
        if (haveMax) lastSyncedWheelMaxKmh = maxKmh
        if (haveAlarm) lastSyncedWheelAlarmKmh = alarmKmh
        scope.launch {
            val current = settingsRepository.get()
            val newMax = if (haveMax) maxKmh else current.tiltbackSpeedKmh
            val newAlarm = if (haveAlarm) alarmKmh else current.alarmSpeedKmh
            if (newMax != current.tiltbackSpeedKmh || newAlarm != current.alarmSpeedKmh) {
                settingsRepository.update(
                    current.copy(
                        tiltbackSpeedKmh = newMax,
                        alarmSpeedKmh = newAlarm.coerceAtMost(newMax)
                    )
                )
            }
        }
    }

    // --- Control commands ---

    /**
     * Hard floor (chokepoint B) for every direct wheel-write entry path.
     * The HUD's fixed ToggleLight/Horn and Garmin's horn/light/safety call
     * these methods directly (bypassing FlicManager.executeAction), and the
     * dashboard buttons land here too. Gate all of them in one place so a
     * BLE write, or an optimistic state flip like toggleLight's lightOn,
     * never happens with no wheel connected.
     */
    private fun wheelConnected() = bleManager.connectionState.value == ConnectionState.CONNECTED

    /** The horn settings, mirrored so a press never waits on the store. */
    @Volatile private var hornCache = com.eried.eucplanet.data.model.HornSettings()

    fun sendHorn() {
        if (!wheelConnected()) return  // no wheel -> ignore (HUD/Garmin/Flic/UI all land here)
        val h = hornCache
        val plan = com.eried.eucplanet.audio.HornPlan.decide(
            mode = h.mode,
            soundReady = hornPlayer.isReady,
            headphonesOnly = h.headphonesOnly,
            externalOutput = h.headphonesOnly && hornPlayer.externalOutputActive(),
        )
        // The wheel first: its command waits in the Bluetooth queue, so the
        // phone clip started right after still lands within a beat of it.
        if (plan.wheel) sendWheelHorn()
        // A clip that fails to start after all (focus refused, pool busy)
        // must not leave a SOUND-only press silent.
        if (plan.phoneSound && !hornPlayer.play() && !plan.wheel) sendWheelHorn()
    }

    /** The wheel's own horn, or the phone beep on families without one. */
    private fun sendWheelHorn() {
        val cmd = wheelAdapter.horn()
        if (cmd != null) {
            bleManager.writeCommand(cmd)
            // Veteran (Lynx-class) needs an LdAp companion frame right after
            // the LkAp horn or the wheel stays silent; queued as a second
            // write so it lands in order. Null for every other family
            // (single-frame horn).
            wheelAdapter.hornFollowup()?.let { bleManager.writeCommand(it) }
        } else {
            // Wheel family has no horn opcode (Ninebot Z protocol 19 doesn't
            // define one, Ninebot Legacy is read-only). Fall back to a phone
            // beep + vibration so the rider gets some feedback instead of
            // tapping into the void. The audit flagged this as DANGEROUS:
            // the button rendered enabled but did absolutely nothing.
            playPhoneHornFallback()
        }
    }

    /** Phone-side fallback for wheel families that lack a horn opcode.
     *  Brief tone + vibration -- not a real horn but at least the rider
     *  knows the tap registered. Best-effort; silently catches every
     *  audio / vibrator error so a locked-down audio policy never throws
     *  out of a horn tap. */
    private fun playPhoneHornFallback() = phone.hornFallback()

    /**
     * The connected wheel's adapter family id ("veteran", "kingsong", ...), or
     * null when disconnected. Gates family-scoped custom BLE commands so raw
     * user bytes never reach a wheel they were not authored for.
     */
    val connectedFamilyId: String?
        get() = if (bleManager.connectionState.value == ConnectionState.CONNECTED) {
            wheelAdapter.familyId
        } else null

    /**
     * Set the wheel's beeper volume, 1..9. The writes go one at a time with
     * the gaps Begode's sub-menu needs (spec 6.2: about 100 ms after `W`, 200
     * after the selector), or the wheel reads them as separate commands.
     */
    fun setBeeperVolume(level: Int) {
        if (!wheelConnected()) return
        val frames = wheelAdapter.setBeeperVolume(level) ?: return
        scope.launch {
            frames.forEachIndexed { i, f ->
                if (i > 0) delay(if (i == 1) 100L else 200L)
                bleManager.writeCommand(f)
            }
        }
    }

    /** Write a custom BLE command's frames verbatim, one BLE write each, in order. */
    fun sendCustomBle(frames: List<ByteArray>) {
        if (!wheelConnected()) return  // no wheel -> ignore (HUD/Garmin/Flic/UI all land here)
        frames.forEach { if (it.isNotEmpty()) bleManager.writeCommand(it) }
    }

    /**
     * Send the family-specific "reset trip meter" command. Returns true when
     * the active adapter has a documented command (the wheel takes a frame or
     * two to zero offset 8..11 in its realtime stream); false when the
     * adapter doesn't support a trip reset, so the caller can surface
     * "not supported on this wheel" feedback.
     */
    fun resetTripMeter(): Boolean {
        if (!wheelConnected()) return false  // no wheel -> ignore (HUD/Garmin/Flic/UI all land here)
        val cmd = wheelAdapter.resetTripMeter() ?: return false
        bleManager.writeCommand(cmd)
        return true
    }

    private fun invalidateHeadlightReadback() {
        val previous = _wheelData.value
        if (previous.headlightReadback == null) return
        // Do not briefly revive the previous session's level on reconnect.
        _wheelData.value = previous.copy(
            headlightReadback = com.eried.eucplanet.data.model.HeadlightReadback(),
        )
    }

    private fun updateCommandTrackedLight(on: Boolean) {
        val previous = _wheelData.value
        if (previous.headlightReadback != null) return
        // A level-reporting wheel confirms its own state; command intent is not a measurement.
        _wheelData.value = previous.copy(lightOn = on)
    }

    fun toggleLight() {
        if (!wheelConnected()) return  // no wheel -> ignore (HUD/Garmin/Flic/UI all land here)
        if (_lightBusy.value) return  // cooldown active, ignore the spam tap
        val current = _wheelData.value.lightOn
        val next = !current
        com.eried.eucplanet.diagnostics.DiagnosticsLogger.note(
            "toggleLight: lightOn was=$current, sending $next"
        )
        val frame = wheelAdapter.setLight(next)
        // Same reasoning as toggleLock's capability gate. Without this the
        // optimistic flip below moved the button to "Light off" on a wheel that
        // was sent nothing at all (Ninebot Legacy returns null here and declares
        // hasLight = false), and the wheel's own telemetry snapped it back after
        // the cooldown: the "it worked, then un-worked" symptom. A button must
        // not change state on a command we never sent.
        if (frame == null || !wheelAdapter.capabilities.hasLight) {
            Log.d(TAG, "toggleLight: ${wheelAdapter.familyId} doesn't expose a BLE light command")
            return
        }
        bleManager.writeCommand(frame)
        // Veteran high beam needs an LdAp companion frame right after the LkAp
        // frame; queued as a second write so it lands in order. Null for the
        // ASCII low beam and every other family (single-frame headlight).
        wheelAdapter.setLightFollowup(next)?.let { bleManager.writeCommand(it) }
        updateCommandTrackedLight(next)
        startCooldown(_lightBusy, LIGHT_COOLDOWN_MS) { }
    }

    /** Drive the lock to a specific state (used by proximity auto lock/unlock).
     *  No-op if already there; toggleLock() owns the capability gate, the
     *  moving-wheel block, the cooldown and the voice announce. */
    fun setLock(target: Boolean) {
        if (_locked.value != target) toggleLock()
    }

    /** The KingSong unlock code from Advanced settings as six digits, mirrored
     *  so [toggleLock] can hand it to the adapter without suspending. */
    @Volatile private var lockCodeCache: String = ""
    /** The KingSong app password from Advanced settings, "" for none. */
    @Volatile private var lockPasswordCache: String = ""

    fun toggleLock() {
        if (!wheelConnected()) return  // no wheel -> ignore (HUD/Garmin/Flic/UI all land here)
        if (_lockBusy.value) return  // cooldown active, ignore the spam tap
        // Capability gate. Without this the optimistic `_locked.value = !..`
        // below flips the lock icon for a moment even on wheels whose
        // adapter returns null from setLock(); the next settings poll then
        // snaps it back and the rider sees a misleading "it worked, then
        // un-worked" UI. The dashboard / Flic / wear paths all land here so
        // the early-return covers every entry.
        if (!wheelAdapter.capabilities.hasLock) {
            Log.d(TAG, "toggleLock: ${wheelAdapter.familyId} doesn't expose a BLE lock command")
            return
        }
        val targetState = !_locked.value
        // KingSong unlocks with six digits; locking needs none. A wheel with no
        // rider-set code takes any digits, so the Advanced default unlocks it,
        // and a rider who set a code in the KingSong app enters it there.
        wheelAdapter.provideLockCode(lockCodeCache)
        wheelAdapter.provideLockPassword(lockPasswordCache)
        // Hard block the lock direction when the wheel is moving, any entry
        // path (Flic, watch, volume keys, dashboard) lands here. Unlock is
        // always allowed; if the wheel is already locked, speed is 0 anyway.
        if (targetState && kotlin.math.abs(_wheelData.value.speed) >= lockMaxSpeedKmh &&
            !cheatState.lockAtAnySpeed.value) {
            Log.d(TAG, "lock blocked: speed=${_wheelData.value.speed} >= $lockMaxSpeedKmh")
            return
        }
        _locked.value = targetState
        startCooldown(_lockBusy, LOCK_COOLDOWN_MS) { lockCooldownUntilMs = it }
        scope.launch {
            val success = authenticateAndLock(targetState)
            // Re-read settings so the wheel can confirm. During the cooldown
            // the settings handler will skip overwriting _locked from a stale
            // frame, so the UI stays at the requested state until the wheel
            // catches up; if the wheel still disagrees after the cooldown
            // ends, the next settings poll wins (final source of truth).
            delay(800)
            bleManager.writeCommand(wheelAdapter.pollSettings())
            if (success) {
                // Wait for the cooldown to elapse so the announcement
                // reflects the settled state, not the optimistic flip.
                delay(LOCK_COOLDOWN_MS)
                val s = settingsRepository.get()
                // Deliberately the settled state, not the requested one: if the
                // command never reached the wheel, the telemetry has already
                // put this back and there is nothing new to say.
                if (s.announceWheelLock) announceLockState(_locked.value)
            } else {
                Log.e(TAG, "Lock command failed: auth unsuccessful, awaiting wheel telemetry resync")
            }
        }
    }

    /**
     * Lock/unlock with optional password authentication. The adapter declares whether
     * auth is required (V14: yes, others: no). When required, we run the
     * requestAuthKey → receive 16-byte key → verifyAuth → receive confirm → setLock
     * handshake; otherwise we just send setLock directly.
     */
    private suspend fun authenticateAndLock(locked: Boolean): Boolean = authMutex.withLock {
        val lockPacket = wheelAdapter.setLock(locked) ?: return@withLock false
        // Lynx-class Veteran returns a second 5-byte tail because its 25-byte
        // lock frame is split across two writes; pulled IMMEDIATELY after
        // setLock so the cached full-frame in the adapter is still valid.
        // Null on every other family (single-write lock).
        val lockTail = wheelAdapter.setLockFollowup(locked)

        if (!wheelAdapter.capabilities.needsAuthForLock) {
            // KingSong: the app password first, or a wheel with one set
            // ignores what follows (issue #19 capture, 2026-09-22).
            wheelAdapter.lockPrelude()?.let { bleManager.writeCommand(it) }
            bleManager.writeCommand(lockPacket)
            lockTail?.let { bleManager.writeCommand(it) }
            return@withLock true
        }

        val authReqPacket = wheelAdapter.requestAuthKey()
        val verifyBuilder = wheelAdapter::verifyAuth
        if (authReqPacket == null) {
            // Capabilities say auth is required but adapter exposes no key request, bug.
            Log.e(TAG, "Lock: adapter requires auth but provides no requestAuthKey()")
            return@withLock false
        }

        // Step 1: Request auth key from wheel
        val keyDeferred = CompletableDeferred<ByteArray>()
        pendingAuthKeyDeferred = keyDeferred
        bleManager.writeCommand(authReqPacket)
        Log.i(TAG, "Lock: requesting auth key...")

        val key = withTimeoutOrNull(4000L) { keyDeferred.await() }
        pendingAuthKeyDeferred = null

        if (key == null) {
            Log.e(TAG, "Lock: auth key timeout")
            return@withLock false
        }
        Log.i(TAG, "Lock: got auth key (${key.size} bytes): ${key.joinToString(" ") { "%02X".format(it) }}")

        // Step 2: Verify auth by echoing the key back
        val verifyPacket = verifyBuilder(key) ?: run {
            Log.e(TAG, "Lock: adapter returned null for verifyAuth")
            return@withLock false
        }
        val confirmDeferred = CompletableDeferred<Boolean>()
        pendingAuthConfirmDeferred = confirmDeferred
        bleManager.writeCommand(verifyPacket)
        Log.i(TAG, "Lock: verifying auth...")

        val confirmed = withTimeoutOrNull(4000L) { confirmDeferred.await() } ?: false
        pendingAuthConfirmDeferred = null

        if (!confirmed) {
            Log.e(TAG, "Lock: auth verify failed or timeout")
            return@withLock false
        }
        Log.i(TAG, "Lock: auth verified, sending lock=$locked")

        // Step 3: Send lock/unlock command
        Log.i(TAG, "Lock packet (${lockPacket.size} bytes): ${lockPacket.joinToString(" ") { "%02X".format(it) }}")
        bleManager.writeCommand(lockPacket)
        lockTail?.let { bleManager.writeCommand(it) }
        true
    }

    fun setDRL(on: Boolean) {
        wheelAdapter.setDRL(on)?.let { bleManager.writeCommand(it) }
    }

    fun setSpeed(tiltbackKmh: Float, beepKmh: Float) {
        // Remember what we asked for so the settings handler can tell the
        // difference between "wheel echoed our value" and "wheel clamped it".
        // Without this, a firmware-capped V14 (e.g. 80 km/h max while we send
        // 85) would echo back 80, and if 80 happened to equal stored Legal
        // tiltback, the readback-based detector would lock the toggle on.
        lastSentTiltbackKmh = tiltbackKmh
        // Timestamp the write so the auto-sync handler doesn't mistake the
        // wheel's echo of our own write for an external change.
        lastSetSpeedAtMs = System.currentTimeMillis()
        // Hold the legal-mode toggle at its optimistic state for the write's
        // apply window (covers both the toggle and the legal-limit slider), so a
        // stale mid-apply settings frame can't bounce it. Once this elapses the
        // wheel readback decides (see the DecodeResult.Settings handler).
        safetyCooldownUntilMs = System.currentTimeMillis() + SAFETY_COOLDOWN_MS
        wheelAdapter.setMaxSpeed(tiltbackKmh, beepKmh)?.let { bleManager.writeCommand(it) }
        // P6 needs two flash-commit packets after the live drag write, one
        // for the tiltback, one for the alarm threshold. V14 returns null
        // here since both values land in the single setMaxSpeed packet.
        wheelAdapter.setMaxSpeedCommit(tiltbackKmh)?.let { bleManager.writeCommand(it) }
        wheelAdapter.setAlarmSpeedCommit(beepKmh)?.let { bleManager.writeCommand(it) }
    }

    suspend fun toggleSafetySpeed() {
        if (!wheelConnected()) return  // no wheel -> ignore (HUD/Garmin/Flic/UI all land here)
        // Legal Mode works by writing lower limits. On a wheel that takes none
        // the flag would say "limited" while the wheel is not, and legal
        // lockdown would latch on a promise nobody keeps. Every entry (tile,
        // Flic, watch, the connect-time enable) lands here, like the lock gate.
        if (!wheelAdapter.capabilities.hasMaxSpeed) {
            Log.d(TAG, "toggleSafetySpeed: ${wheelAdapter.familyId} takes no speed limits from the app")
            return
        }
        if (_safetyBusy.value) return  // cooldown active, ignore the spam tap (lock parity)
        // Legal Mode Lockdown backstop, for any caller that does not go through
        // FlicManager.executeAction. Turning the limits ON is always allowed,
        // turning them OFF while locked down never is.
        if (legalLockdown.isEngaged() && _safetySpeedActive.value) {
            Log.i(TAG, "Safety speed off refused: legal mode lockdown armed")
            return
        }
        val wantActive = !_safetySpeedActive.value
        val settings = settingsRepository.get()

        // Flip the flag to user intent immediately for a responsive UI, then hold
        // it through the cooldown (same as toggleLock). setSpeed sets the cooldown
        // window; startCooldown drives the busy flag so the button disables and
        // spam taps are ignored while the wheel confirms.
        setSafetyActive(wantActive)
        startCooldown(_safetyBusy, SAFETY_COOLDOWN_MS) { safetyCooldownUntilMs = it }

        if (wantActive) {
            setSpeed(settings.safetyTiltbackKmh, settings.safetyAlarmKmh)
        } else {
            setSpeed(settings.tiltbackSpeedKmh, settings.alarmSpeedKmh)
        }
        Log.i(TAG, "Safety speed toggle requested: active=$wantActive")

        // Confirm from the wheel just after the cooldown ends: during the
        // cooldown the settings handler holds the optimistic state, then the
        // readback becomes the source of truth. If the toggle write was dropped,
        // this poll reverts the button and voices the real state.
        delay(SAFETY_COOLDOWN_MS + 250)
        bleManager.writeCommand(wheelAdapter.pollSettings())
    }

    fun enableSafetySpeed() {
        if (!wheelConnected()) return  // no wheel -> ignore (HUD/Garmin/Flic/UI all land here)
        if (!_safetySpeedActive.value) {
            scope.launch { toggleSafetySpeed() }
        }
    }

    fun disableSafetySpeed() {
        if (legalLockdown.isEngaged()) return  // locked down, only the code lifts the limits
        if (!wheelConnected()) return  // no wheel -> ignore (HUD/Garmin/Flic/UI all land here)
        if (_safetySpeedActive.value) {
            scope.launch { toggleSafetySpeed() }
        }
    }

    // --- Initialization sequence ---

    private fun startInitSequence() {
        initState = 0
        pollingActive = true
        scope.launch { runPollingLoop() }
    }

    private suspend fun runPollingLoop() {
        // Routine telemetry, and the only writes in the app worth losing: the
        // next one is along in a poll interval. Marking them lets the link keep
        // a rider's horn ahead of them instead of behind a queue of them.
        val POLL = com.eried.eucplanet.ble.BleWriteQueue.Kind.POLL
        val initSequence = wheelAdapter.initSequence()
        var realtimeCycle = 0
        val needsConnectAuth = wheelAdapter.requiresConnectAuth()
        var initialAuthDone = !needsConnectAuth
        while (pollingActive && bleManager.connectionState.value == ConnectionState.CONNECTED) {
            if (initState < initSequence.size) {
                bleManager.writeCommand(initSequence[initState])
                initState++
            } else if (!initialAuthDone) {
                // First-connect priming for wheels that silently drop control
                // commands pre-auth (P6). Mark done even on failure so we don't
                // loop forever; the periodic re-prime below will retry.
                // Skipped while a Lock tap runs the same exchange: next cycle.
                if (runConnectAuthHandshake()) initialAuthDone = true
            } else {
                // Periodic re-prime for the P6: the wheel's "control endpoint
                // primed" state expires shortly after the handshake. The
                // InMotion app re-runs auth ~every 6 s; we mirror that so
                // light/horn/max-speed writes keep working through a session.
                if (needsConnectAuth && realtimeCycle > 0 &&
                    realtimeCycle % CONNECT_AUTH_REFRESH_INTERVAL == 0) {
                    // A Lock tap in progress re-primes the wheel itself; keep
                    // the telemetry coming this cycle.
                    if (!runConnectAuthHandshake()) {
                        bleManager.writeCommand(wheelAdapter.pollRealtime(), POLL)
                    }
                } else if (realtimeCycle > 0 &&
                    realtimeCycle % STATS_REFRESH_INTERVAL == 0) {
                    wheelAdapter.pollStats()?.let { bleManager.writeCommand(it, POLL) }
                        ?: bleManager.writeCommand(wheelAdapter.pollRealtime(), POLL)
                } else if (realtimeCycle % SETTINGS_REFRESH_INTERVAL == 0) {
                    bleManager.writeCommand(wheelAdapter.pollSettings(), POLL)
                } else {
                    bleManager.writeCommand(wheelAdapter.pollRealtime(), POLL)
                }
                realtimeCycle++
            }
            // Pace the loop by the rider's chosen update rate. Read each cycle
            // so a mid-session change takes effect on the next poll. The
            // cycle-count refresh constants are unchanged; only the wall-clock
            // pacing between writes shifts.
            delay(pollIntervalMs)
        }
    }

    /**
     * Run the password handshake right after init completes for wheels that
     * gate control writes on it (the P6). Mirrors [authenticateAndLock]'s
     * auth steps but stops after the verify ACK, there is no lock packet
     * to send. Failure is logged and ignored; the user keeps their telemetry.
     */
    private suspend fun runConnectAuthHandshake(): Boolean {
        // Under the same lock as a Lock tap ([authenticateAndLock]). Both wait
        // for the wheel's key on the same pending field, so a tap during the
        // handshake took the field over and one of the two gave up after four
        // seconds. A tap now waits for a handshake in progress. The other way
        // round this does not wait: it is called from the poll loop, and a
        // loop parked behind a Lock tap would stop the telemetry. The tap does
        // the same exchange with the wheel anyway, so this turn is skipped.
        if (!authMutex.tryLock()) return false
        try {
            connectAuthHandshakeLocked()
        } finally {
            authMutex.unlock()
        }
        return true
    }

    /** Call with [authMutex] held. */
    private suspend fun connectAuthHandshakeLocked() {
        val authReqPacket = wheelAdapter.requestAuthKey() ?: return
        val keyDeferred = CompletableDeferred<ByteArray>()
        pendingAuthKeyDeferred = keyDeferred
        bleManager.writeCommand(authReqPacket)
        Log.i(TAG, "Connect-auth: requesting auth key…")
        val key = withTimeoutOrNull(4000L) { keyDeferred.await() }
        pendingAuthKeyDeferred = null
        if (key == null) {
            Log.w(TAG, "Connect-auth: key timeout, control commands may not work until lock toggle")
            return
        }
        val verifyPacket = wheelAdapter.verifyAuth(key) ?: return
        val confirmDeferred = CompletableDeferred<Boolean>()
        pendingAuthConfirmDeferred = confirmDeferred
        bleManager.writeCommand(verifyPacket)
        val ok = withTimeoutOrNull(4000L) { confirmDeferred.await() } ?: false
        pendingAuthConfirmDeferred = null
        if (ok) Log.i(TAG, "Connect-auth: verified, control endpoint primed")
        else Log.w(TAG, "Connect-auth: verify failed, control commands may not work")
    }

    // --- Speed limits reconciliation on (re)connect ---

    /**
     * The wheel only stores one active (tiltback, alarm) pair at a time, but we keep
     * both a "normal" pair and a "legal" pair persistently. On reconnect we compare
     * what the wheel reports against both stored pairs:
     *
     *  A) wheel tilt ≈ stored legal       → legal mode on; keep both stored pairs
     *  B) wheel tilt ≈ stored normal      → normal mode; keep both stored pairs
     *  C) wheel tilt < stored legal       → user lowered legal externally; adopt as new legal
     *  D) wheel tilt > stored normal      → user raised normal externally; adopt as new normal
     *  E) wheel tilt between legal+normal → the rider lowered normal on the wheel; adopt as new normal
     *
     * In A/B we never overwrite stored values, so the other pair survives reconnects
     * even though the wheel forgets it. C, D and E adopt the wheel's value into one pair.
     */
    private suspend fun reconcileSpeedLimits(ws: WheelSettings, appSettings: AppSettings) {
        val wTilt = ws.maxSpeedKmh
        // A wheel without an alarm speed (V6) keeps the stored one.
        val reportsAlarm = wheelAdapter.capabilities.reportsAlarmSpeed
        // The wheel reports 0 when tiltback is either unsupported by the
        // adapter (some Begode/Veteran families) or explicitly disabled on
        // the wheel itself. Treat both as "don't know", overwriting the
        // user's stored tilt with 0 would silently break their dashboard
        // gauge (gaugeMax floors at 10 km/h).
        if (wTilt <= 0f) return
        val legalTilt = appSettings.safetyTiltbackKmh
        val normalTilt = appSettings.tiltbackSpeedKmh
        val tolerance = 0.5f

        val matchesLegal = kotlin.math.abs(wTilt - legalTilt) < tolerance
        val matchesNormal = kotlin.math.abs(wTilt - normalTilt) < tolerance

        val isLegalOn: Boolean
        val updated: AppSettings = when {
            matchesLegal -> {
                isLegalOn = true
                appSettings
            }
            matchesNormal -> {
                isLegalOn = false
                appSettings
            }
            wTilt < legalTilt -> {
                // User lowered their legal via another app, adopt as new legal
                isLegalOn = true
                appSettings.copy(safetyTiltbackKmh = wTilt,
                    safetyAlarmKmh = if (reportsAlarm) ws.alarmSpeedKmh else appSettings.safetyAlarmKmh)
            }
            wTilt > normalTilt + tolerance -> {
                // Wheel above stored normal, user raised normal externally; adopt
                isLegalOn = false
                appSettings.copy(tiltbackSpeedKmh = wTilt,
                    alarmSpeedKmh = if (reportsAlarm) ws.alarmSpeedKmh else appSettings.alarmSpeedKmh)
            }
            else -> {
                // wTilt is between legal and normal. Adopt it as the new
                // normal, covers the P6/V12 case where the user lowered
                // the speed on the wheel's own screen, which is the common
                // path. The V14-clamp risk this used to guard against is
                // small in practice (V14 hardware caps don't shift across
                // sessions), and a one-toast adopt is still recoverable
                // by dragging the slider.
                isLegalOn = false
                appSettings.copy(tiltbackSpeedKmh = wTilt,
                    alarmSpeedKmh = if (reportsAlarm) ws.alarmSpeedKmh else appSettings.alarmSpeedKmh)
            }
        }

        if (updated !== appSettings) {
            settingsRepository.update(updated)
        }
        setSafetyActive(isLegalOn)
        // Seed the last-spoken state to the connect-time reading so the first
        // in-session toggle is detected as a change and announced.
        lastAnnouncedSafety = isLegalOn
        // Legal Mode Lockdown can be armed with no wheel present, and a wheel
        // that was power-cycled comes back at its normal limits. Push them back.
        if (LockdownReapply.shouldReapply(legalLockdown.isEngaged(), isLegalOn)) {
            Log.i(TAG, "Lockdown armed, re-applying legal limits on connect")
            enableSafetySpeed()
        }

        Log.i(TAG, "Reconciled: wheel=$wTilt/${ws.alarmSpeedKmh} → " +
                "normal=${updated.tiltbackSpeedKmh}/${updated.alarmSpeedKmh} " +
                "legal=${updated.safetyTiltbackKmh}/${updated.safetyAlarmKmh} legalOn=$isLegalOn")

        if (isLegalOn && appSettings.announceSafetyMode) {
            voiceService.announceEvent(phone.text(Res.string.voice_legal_on))
        }
    }

    // --- Decoded packet handling ---

    private suspend fun handleDecoded(result: DecodeResult) {
        when (result) {
            is DecodeResult.ModelName -> {
                _modelName.value = result.name
                // Resize the slider ceiling to the detected model's
                // maxSpeedKmh.
                val model = result.model as? com.eried.eucplanet.ble.InMotionV2Model
                _maxSpeedCap.value = model?.maxSpeedKmh?.toFloat() ?: DEFAULT_MAX_SPEED_KMH
                // Veteran-family brand is model-dependent (NOSFET vs
                // LeaperKim). The initial brand at connect time was set
                // pre-detection; pulse the connection manager so the
                // dashboard / Settings / eucstats meta pick up the
                // correct manufacturer.
                bleManager.refreshBrand()
            }
            is DecodeResult.Firmware -> {
                _firmwareVersion.value = result.display
                Log.i(TAG, "Firmware: Main=${result.mainBoard} Drv=${result.driverBoard} BLE=${result.ble}")
            }
            is DecodeResult.Serial -> {
                _wheelSerial.value = result.serial
                Log.i(TAG, "Wheel serial: ${result.serial}")
            }
            is DecodeResult.Bms -> {
                _bmsState.value = mergeBmsSlice(_bmsState.value, result)
            }
            is DecodeResult.AuthKey -> {
                Log.i(TAG, "Auth key received: ${result.encryptedKey.joinToString(" ") { "%02X".format(it) }}")
                pendingAuthKeyDeferred?.complete(result.encryptedKey)
            }
            is DecodeResult.AuthConfirm -> {
                Log.i(TAG, "Auth verify result: ${result.success}")
                pendingAuthConfirmDeferred?.complete(result.success)
            }
            is DecodeResult.Telemetry -> {
                if (wheelAdapter.familyId == "veteran" && wheelConnected()) {
                    _wheelHasLock.value = wheelAdapter.capabilities.hasLock
                }
                val previous = _wheelData.value
                // Families whose realtime frames can't recover the headlight state
                // (P6 and V6 have no live byte). For these the optimistic lightOn is
                // authoritative, so a realtime frame must not clobber it back to
                // its false default - that was the V8S "Light switch only turns
                // on, never off" bug. InMotion V1 is one of them only until its
                // adapter has the wheel's own report from slow-info (lightReported);
                // from then on the frame carries the real state.
                val realtimeLacksLight = realtimeLacksLight(
                    _modelName.value, wheelAdapter.familyId, result.data.lightReported
                )
                // V14 etc. don't carry total distance in realtime frames, so
                // preserve whatever was set via the separate TotalDistance
                // decode. The P6 ships the lifetime odometer inline at offset
                // 58, so when the parser already filled it in we keep that
                // fresh value instead of overwriting with the stale previous.
                val totalKm = if (result.data.totalDistance > 0f) result.data.totalDistance
                              else previous.totalDistance
                // Apply the per-wheel speed calibration at the source. Every
                // downstream consumer (alarms, voice, dashboard, recording)
                // sees the calibrated value, there is no second source of
                // truth elsewhere in the app.
                val cal = speedCalibrationMultiplier
                // During the LIGHT_COOLDOWN_MS window after a manual tap, a
                // Telemetry frame the adapter emitted *before* the tap can
                // still land here and overwrite the optimistic lightOn we
                // just set in toggleLight(). That brief flip back to the old
                // value triggers a stray TTS "lights on/off" transition in
                // WheelService.checkLightTransition (race seen ~3-4 times
                // per 20 taps in tester reports). Preserve the optimistic
                // value during the cooldown for command-tracked families, the same defensive
                // pattern P6 already uses unconditionally because its parser
                // can't recover lightOn from telemetry at all.
                // Level-reporting wheels use measurements even during the command cooldown.
                val lightOn = when {
                    result.data.headlightReadback != null -> result.data.lightOn
                    realtimeLacksLight || _lightBusy.value -> previous.lightOn
                    else -> result.data.lightOn
                }
                // Motor temperature never legitimately drops to 0 mid-ride, but
                // the P6 emits the odd frame whose temp byte reads
                // "uninitialized" (parsed as 0), which would blank the dashboard
                // pill -> the tester's "temp shows at startup then disappears".
                // Hold the last valid reading instead of collapsing to 0.
                val maxTemp = if (result.data.maxTemperature > 0f) result.data.maxTemperature
                              else previous.maxTemperature
                val temps = if (result.data.temperatures.any { it > 0f }) result.data.temperatures
                            else previous.temperatures
                // The load-free battery line, fed from every frame. A rider
                // cannot read the real charge off an 84 V pack while moving,
                // because the raw percentage dives on acceleration and comes
                // back on the overrun; this is the number that only moves when
                // the charge did, and the one an alarm can be set against.
                // The percentage the rider is shown, worked out before
                // anything reads it. With the override off this is the wheel's
                // own number unchanged.
                val shownBatteryPercent = BatteryPercentEstimator.estimate(
                    voltage = result.data.voltage,
                    seriesCells = wheelAdapter.seriesCells
                        ?: batteryPercentCached.seriesCells,
                    settings = batteryPercentCached,
                    reportedPercent = result.data.batteryPercent,
                )
                // Fed the SHOWN percentage, not the raw frame. A rider who
                // overrides the wheel's number does so because they do not
                // believe it, and an alarm set on the envelope has to be about
                // the charge they are being shown. The raw frame put the alarm
                // on the number the override exists to replace.
                // Charging is the one state where the line is allowed to
                // rise, so the wheel's own flag goes in beside the reading.
                val envelope = batteryEnvelope.sample(
                    System.currentTimeMillis(),
                    shownBatteryPercent.toFloat(),
                    result.data.charging,
                )
                // A paired tyre cap outranks the wheel's own relay, and the
                // policy that decides between them needs to be told the wheel
                // is still talking. Without this the P6's row could never show
                // as the live one.
                result.data.tirePressureKpa.takeIf { it > 0f }
                    ?.let { tpmsRepository.submitWheel(it) }
                // Then read back whoever won, so the frame carries the tyre's
                // pressure rather than the wheel's opinion of it. Without this
                // the copy below put the parser's field back and a paired cap
                // reached nothing outside its own settings row.
                val tyre = tpmsRepository.current.value
                _wheelData.value = result.data.copy(
                    speed = kotlin.math.abs(result.data.speed * cal),
                    batteryEnvelope = envelope,
                    totalDistance = totalKm,
                    lightOn = lightOn,
                    maxTemperature = maxTemp,
                    temperatures = temps,
                    // Whichever sensor is speaking for the tyre. Null is
                    // silence and 0 is a flat tyre; they are not the same
                    // thing and an alarm has to be able to tell them apart.
                    tirePressureKpa = tyre?.kpa ?: 0f,
                    hasTirePressure = tyre != null,
                    tpmsBatteryPercent = tyre?.batteryPercent ?: -1,
                    tireTempC = tyre?.tempC ?: Float.NaN,
                    tireReadingQuiet = tyre?.quiet ?: false,
                    // Link RSSI comes from the GATT layer, not the wheel frame;
                    // fold in the latest read (keep the last value between reads).
                    rssiDbm = bleManager.rssiDbm.value ?: previous.rssiDbm,
                    // Connection-scoped ride energy, integrated in
                    // updateChargingSession (called just below) - the same
                    // running integral the Battery screen uses. Read here one
                    // tick behind (invisible on a slowly growing Wh counter) so
                    // the Energy / Regen / Wh-per-km tiles have a value without a
                    // second emission per frame.
                    //
                    // The family's sign convention is resolved once, in
                    // ChargeEnergy.stepWh, so the buckets already mean energy
                    // into and out of the battery. Out = consumed, In = regen
                    // while riding, on every family. Do NOT re-flip here.
                    whConsumed = sessionEnergyOutWh,
                    whRegen = sessionEnergyInWh,
                    // Display-only: the rider can have the percentage worked out
                    // from pack voltage when the wheel's own number disagrees
                    // with its display. Only this field changes; voltage, the raw
                    // frame and every command are untouched, and with the feature
                    // off the wheel's own number passes straight through.
                    batteryPercent = shownBatteryPercent,
                    // The frame is built from what the parser returned, so the
                    // fields the phone works out for itself (IMU g-force, the
                    // forward-G estimate, the ride-efficiency window) have to be
                    // carried across or every frame resets them to their default.
                ).carryPhoneSideFrom(previous)
                _wheelSeriesCells.value = wheelAdapter.seriesCells
                val newStatus = deriveChargeStatus(_wheelData.value)
                if (newStatus != _chargeStatus.value) {
                    val d = _wheelData.value
                    Log.i(TAG, "Charge status ${_chargeStatus.value} -> $newStatus (flag=${d.charging} " +
                        "pct=${d.batteryPercent} A=${d.current} speed=${d.speed})")
                }
                _chargeStatus.value = newStatus
                // Families that report lock in their telemetry rather than in a
                // settings frame. Null means the family says nothing, which must
                // not be read as "unlocked".
                //
                // Without this the lock button flips and then snaps back a
                // second later on InMotion V1: _locked is otherwise fed only by
                // WheelSettings.lockState, which that family never sends.
                // Respects the tap cooldown for the same reason the settings
                // path does, so a frame from before the wheel acted cannot
                // overwrite what the rider just asked for.
                _wheelData.value.lockedReported?.let { reported ->
                    if (!_lockKnown.value) {
                        lockKnownFallbackJob?.cancel()
                        _lockKnown.value = true
                    }
                    if (System.currentTimeMillis() >= lockCooldownUntilMs &&
                        _locked.value != reported
                    ) {
                        _locked.value = reported
                        if (settingsRepository.get().announceWheelLock) {
                            announceLockState(reported)
                        }
                    }
                }
                // Never let the charging-session bookkeeping throw out of the
                // telemetry path, telemetry/dashboard must keep flowing regardless.
                runCatching {
                    synchronized(chargeLock) { updateChargingSession(_wheelData.value, _chargeStatus.value) }
                }
                // Mirror wheel-reported tilt-back / alarm thresholds into the
                // app's settings store on adapters that surface them (Veteran),
                // so the Settings UI shows what the wheel firmware is actually
                // enforcing (set via the vendor app) instead of our local
                // default. Cached lastSyncedWheel*Kmh prevents a write on
                // every frame; we only write when the wheel's value changes.
                syncWheelEnforcedLimits(
                    result.data.wheelMaxSpeedKmh,
                    result.data.wheelAlarmSpeedKmh
                )
                // Sample history at the rider-configured graph interval
                val now = System.currentTimeMillis()
                if (now - lastHistorySampleMs >= graphSampleIntervalMs) {
                    lastHistorySampleMs = now
                    synchronized(historyLock) {
                        val d = _wheelData.value
                        battHist.add(MetricSample(now, d.batteryPercent.toFloat()))
                        tempHist.add(MetricSample(now, d.maxTemperature))
                        voltHist.add(MetricSample(now, d.voltage))
                        ampsHist.add(MetricSample(now, d.current))
                        loadHist.add(MetricSample(now, d.pwm.absoluteValue))
                        speedHist.add(MetricSample(now, d.speed.absoluteValue))
                        // Sample every extra metric on the same tick. Each
                        // EXTRA_HISTORY_METRICS entry feeds one buffer in
                        // extrasHist; the extractor is read against the same
                        // WheelData snapshot the legacy 6 use, so all rolling
                        // history is time-aligned.
                        for ((key, extractor) in EXTRA_HISTORY_METRICS) {
                            // null = "no sample this tick" (e.g. an implausible or
                            // absent temperature), so the buffer never records a
                            // value the tile itself would refuse to show.
                            extractor(d)?.let { extrasHist[key]?.add(MetricSample(now, it)) }
                        }
                        // Phone- and GPS-derived stat metrics aren't on WheelData,
                        // so sample them from their injected sources on this same
                        // tick. Store raw values (km/h, metres, percent) so the
                        // stat math and the tile formatter agree, exactly like the
                        // wheel extras above.
                        sampleSourceHistory(now)
                        // Drop anything older than the retention window from every
                        // buffer, from the front: see HistoryWindow.
                        val cutoff = now - historyWindowMs
                        listOf(battHist, tempHist, voltHist, ampsHist, loadHist, speedHist)
                            .forEach { HistoryWindow.dropOlderThan(it, cutoff) }
                        extrasHist.values.forEach { HistoryWindow.dropOlderThan(it, cutoff) }
                        // The buffers keep at least 5 min so widening the stats
                        // length has data at once, but everything that reads them
                        // (tile stats, sparklines, the detail screen, voice
                        // answers) sees only the rider's chosen window. Publishing
                        // the whole buffer made 30 s, 1, 2 and 3 min all read as
                        // 5 min.
                        val shownFrom = now - rollingWindowMs
                        fun List<MetricSample>.shown() = HistoryWindow.shownFrom(this, shownFrom)
                        _fullHistory.value = FullMetricHistory(
                            battery = battHist.shown(),
                            temperature = tempHist.shown(),
                            voltage = voltHist.shown(),
                            current = ampsHist.shown(),
                            load = loadHist.shown(),
                            speed = speedHist.shown(),
                            extras = extrasHist.mapValues { (_, list) -> list.shown() }
                        )
                    }
                }
                // Evaluate alarm rules against new telemetry
                alarmEngine.evaluate(_wheelData.value)
            }
            is DecodeResult.TotalDistance -> {
                _wheelData.value = _wheelData.value.copy(totalDistance = result.km)
            }
            is DecodeResult.Settings -> {
                val ws = result.data
                val settingsChanged = _wheelSettings.value != ws
                _wheelSettings.value = ws
                if (settingsChanged) {
                    Log.i(TAG, "Wheel settings: tiltback=${ws.maxSpeedKmh} beep=${ws.alarmSpeedKmh} lockState=${ws.lockState}")
                }

                // Settings frames arrive on every poll cycle: read the warm copy, and
                // the store itself only for the reconcile, which may write back.
                val appSettings = if (reconcileNextSettings) settingsRepository.get()
                    else settingsRepository.currentOrLoad()
                val wasLocked = _locked.value
                val isLocked = ws.lockState != 0
                // Skip the lock-state overwrite while the user's tap cooldown
                // is active. Without this, a stale settings frame from before
                // the wheel processed the lock command repaints the button as
                // unlocked for ~1 s, causing the "I locked it then it shows
                // unlocked" symptom on V14. toggleLock's own announcement
                // fires after the cooldown so the voice still matches the
                // settled state.
                val cooldownActive = System.currentTimeMillis() < lockCooldownUntilMs
                // Families that state their lock in telemetry own it outright.
                // InMotion V1 emits a settings frame on every slow-info poll and
                // never fills lockState, so it reads 0: without this guard a
                // locked V8S was unlocked by its own settings poll every dozen
                // cycles, flipped back by the next fast-info frame, and
                // announced "unlocked, locked" on a loop. Null here means the
                // family says nothing, which leaves V2 and the rest exactly as
                // they were.
                val telemetryOwnsLock = _wheelData.value.lockedReported != null
                if (!cooldownActive && !telemetryOwnsLock) {
                    _locked.value = isLocked
                    if (isLocked != wasLocked && appSettings.announceWheelLock) {
                        announceLockState(isLocked)
                    }
                }

                if (reconcileNextSettings) {
                    reconcileNextSettings = false
                    reconcileSpeedLimits(ws, appSettings)
                } else {
                    // Subsequent packet: detect Legal mode by user *intent* when
                    // the wheel echoed back a value lower than we asked for.
                    // The wheel's firmware-capped readback can collide with the
                    // stored Legal tiltback (e.g. cap=80, stored Legal=80) and
                    // freeze the toggle ON forever, using lastSentTiltbackKmh
                    // when it differs from the readback breaks that loop.
                    val sent = lastSentTiltbackKmh
                    val effectiveTilt = if (sent != null &&
                        kotlin.math.abs(ws.maxSpeedKmh - sent) > 0.5f
                    ) sent else ws.maxSpeedKmh
                    val isSafety = kotlin.math.abs(effectiveTilt - appSettings.safetyTiltbackKmh) < 0.5f

                    // InMotion V1: confirm from the wheel like the Lock toggle.
                    // V1 doesn't firmware-clamp, so once the tap cooldown ends the
                    // ACTUAL readback is trusted (a dropped toggle reverts the
                    // button + voices the real state), and during the cooldown the
                    // optimistic state is held so a stale mid-apply frame can't
                    // bounce it. Other families keep the intent-masked behaviour
                    // (V14 clamp handling) unchanged.
                    // Confirmed legal state, then announce it if it differs from
                    // what we last SPOKE (not from the optimistic UI flag, which the
                    // toggle already moved - comparing to that would never fire).
                    val confirmedSafety: Boolean? = if (wheelAdapter.familyId == "inmotion_v1") {
                        // V1: hold the optimistic state during the tap cooldown, then
                        // trust the actual readback (a dropped toggle reverts + voices
                        // the real state; V1 doesn't firmware-clamp).
                        if (System.currentTimeMillis() < safetyCooldownUntilMs) {
                            null  // still settling, don't confirm/announce yet
                        } else {
                            kotlin.math.abs(ws.maxSpeedKmh - appSettings.safetyTiltbackKmh) < 0.5f
                        }
                    } else {
                        // Other families keep the intent-masked value (V14 clamp handling).
                        isSafety
                    }
                    if (confirmedSafety != null) {
                        setSafetyActive(confirmedSafety)
                        if (LockdownReapply.shouldReapply(legalLockdown.isEngaged(), confirmedSafety)) {
                            Log.i(TAG, "Lockdown armed, re-applying legal limits after readback")
                            enableSafetySpeed()
                        }
                        if (confirmedSafety != lastAnnouncedSafety) {
                            lastAnnouncedSafety = confirmedSafety
                            if (appSettings.announceSafetyMode) {
                                voiceService.announceEvent(phone.text(
                                    if (confirmedSafety) Res.string.voice_legal_on
                                    else Res.string.voice_legal_off))
                            }
                        }
                    }

                    // Auto-sync wheel-side changes (P6/V12 let the user adjust
                    // tiltback / alarm directly on the wheel's own screen).
                    // Wait out the debounce so we don't mistake the wheel's
                    // echo of our own write for an external change.
                    //
                    // Skip entirely for InMotion V1 (V8S etc.): it has no wheel
                    // screen, so there is never a legitimate mid-session external
                    // change (EUC World can't be BLE-connected at the same time),
                    // and its slow-info reports alarm == tiltback with
                    // hasAlarmSpeed=false. Running the adopt here would (a) clobber
                    // the stored alarm with the speed value ("alarm takes the
                    // number from Speed") and (b) when a legal-toggle write is
                    // dropped or echoes late, adopt the wheel's stale tiltback into
                    // the wrong normal/legal pair - swapping the two and eventually
                    // collapsing them so the toggle can't tell them apart and snaps
                    // back on. Real external changes made in another app while we
                    // are disconnected are still picked up by reconcileSpeedLimits
                    // on the next connect.
                    val syncsFromWheelScreen = wheelAdapter.familyId != "inmotion_v1"
                    val sinceWrite = System.currentTimeMillis() - lastSetSpeedAtMs
                    if (syncsFromWheelScreen && sinceWrite > WHEEL_SCREEN_DEBOUNCE_MS) {
                        val activeTilt = if (isSafety) appSettings.safetyTiltbackKmh
                                         else appSettings.tiltbackSpeedKmh
                        val activeAlarm = if (isSafety) appSettings.safetyAlarmKmh
                                          else appSettings.alarmSpeedKmh
                        // Threshold: 1 km/h either direction. Both upward and
                        // downward wheel-side changes are honored, earlier
                        // upward-only gate was meant to defeat V14 firmware
                        // clamps but blocked legitimate P6 downward changes.
                        // V14 wheels rarely change tiltback externally so the
                        // tradeoff lands in favour of P6 / V12 behaviour.
                        val tiltChanged = kotlin.math.abs(ws.maxSpeedKmh - activeTilt) > 1f
                        val alarmChanged = wheelAdapter.capabilities.reportsAlarmSpeed &&
                            kotlin.math.abs(ws.alarmSpeedKmh - activeAlarm) > 1f
                        if (tiltChanged || alarmChanged) {
                            val newTilt = if (tiltChanged) ws.maxSpeedKmh else activeTilt
                            val newAlarm = if (alarmChanged) ws.alarmSpeedKmh else activeAlarm
                            val updated = if (isSafety) appSettings.copy(
                                safetyTiltbackKmh = newTilt,
                                safetyAlarmKmh = newAlarm
                            ) else appSettings.copy(
                                tiltbackSpeedKmh = newTilt,
                                alarmSpeedKmh = newAlarm
                            )
                            settingsRepository.update(updated)
                            _externalSpeedChange.tryEmit(
                                ExternalSpeedChange(newTilt, newAlarm, isSafety)
                            )
                            // Surface a snackbar so the silent adoption is
                            // visible no matter which screen the user is on.
                            appNotifier.post(
                                phone.text(
                                    Res.string.toast_external_speed_change,
                                    newTilt.toInt(), newAlarm.toInt()
                                )
                            )
                            com.eried.eucplanet.diagnostics.DiagnosticsLogger.note(
                                "Wheel-side speed change adopted: tiltback=$newTilt alarm=$newAlarm legal=$isSafety"
                            )
                            Log.i(TAG, "External speed change adopted: tilt=$newTilt alarm=$newAlarm legal=$isSafety")
                        }
                    }
                }
            }
            DecodeResult.Unknown -> { /* skip */ }
        }
    }
}

/** Emitted whenever the wheel reports a tiltback / alarm value the user
 *  applied directly on the wheel's own screen (no app-side write). The UI
 *  shows a transient toast/snackbar so the silent adoption is visible. */
data class ExternalSpeedChange(
    val tiltbackKmh: Float,
    val alarmKmh: Float,
    val legalMode: Boolean
)

/**
 * Stitch a fresh BMS slice into the per-pack rolling state. Each Veteran
 * smart-BMS sub-frame carries only a 12-15 cell window plus an optional
 * temp / current header; the wheel cycles through pages 1+2+3 (cells 0..41
 * for pack 0) and 5+6+7 (pack 1) at ~5 Hz so the full per-cell view
 * assembles over ~1.5 s. Fields the slice didn't carry are preserved from
 * the previous state for that pack.
 */
internal fun mergeBmsSlice(
    prev: com.eried.eucplanet.data.model.BmsState,
    slice: com.eried.eucplanet.ble.DecodeResult.Bms,
): com.eried.eucplanet.data.model.BmsState {
    val existing = prev.packs.firstOrNull { it.packIndex == slice.packIndex }
        ?: com.eried.eucplanet.data.model.BmsState.PackState(packIndex = slice.packIndex)
    // Grow the per-pack cell-voltage array as new ranges arrive. Index by
    // absolute cell number so a slice covering cells 30..41 lands in the
    // right slot without disturbing the 0..29 entries we already have.
    val cells = existing.cellVoltages.toMutableList()
    val sliceCells = slice.cellVoltages
    val rangeStart = slice.cellRangeStart
    if (sliceCells != null && rangeStart != null) {
        val needed = rangeStart + sliceCells.size
        while (cells.size < needed) cells.add(0f)
        for (i in sliceCells.indices) {
            val v = sliceCells[i]
            if (v > 0f) cells[rangeStart + i] = v
        }
    }
    // Slice 3/7 also carries 6 BMS temperatures. Slice 0/4 carries pack
    // currents (two values: one per pack). For pack 0 we use packCurrent1A;
    // for pack 1 we use packCurrent2A.
    val newCurrent = when (slice.packIndex) {
        0 -> slice.packCurrent1A ?: existing.currentA
        1 -> slice.packCurrent2A ?: existing.currentA
        else -> existing.currentA
    }
    val newTemps = slice.bmsTempsC ?: existing.temperaturesC
    val updated = existing.copy(
        cellVoltages = cells,
        temperaturesC = newTemps,
        currentA = newCurrent,
    )
    val others = prev.packs.filter { it.packIndex != slice.packIndex }
    return com.eried.eucplanet.data.model.BmsState(
        packs = (others + updated).sortedBy { it.packIndex },
        updatedAt = System.currentTimeMillis(),
    )
}

/**
 * Whether a freshly connected wheel needs the legal limits pushed back onto it.
 *
 * Split out from the connect path so the rule is testable without a BLE stack.
 * Keyed on engaged, not merely armed: an armed but still waiting lockdown must
 * not switch legal mode on by itself, that is the rider's move to make. Once it
 * has engaged, though, a power cycled wheel comes back reporting legal mode off
 * and the limits go straight back on, so the wheel is not a way out.
 */
object LockdownReapply {
    fun shouldReapply(engaged: Boolean, wheelReportsLegalOn: Boolean): Boolean =
        engaged && !wheelReportsLegalOn
}

/**
 * Whether a wheel's realtime frames say nothing about the headlight, so the
 * state the rider last asked for is the one to keep. The InMotion P6 and V6
 * have no live byte for it; their parsers always read off. Without this a
 * frame puts the switch back to off moments after a tap, and the next tap
 * sends "on" again: the light could be turned on and never off. An InMotion
 * V1 counts only until its slow-info frame has reported the light.
 */
internal fun realtimeLacksLight(modelName: String?, familyId: String, lightReported: Boolean?): Boolean =
    modelName?.contains("P6") == true ||
        modelName?.contains("V6") == true ||
        (familyId == "inmotion_v1" && lightReported == null)
