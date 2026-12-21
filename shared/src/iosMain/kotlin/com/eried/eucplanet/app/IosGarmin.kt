package com.eried.eucplanet.app

import com.eried.eucplanet.amazfit.AmazfitControl
import com.eried.eucplanet.amazfit.AmazfitKeys
import com.eried.eucplanet.amazfit.AmazfitSnapshot
import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.data.model.arrowAngleDeg
import com.eried.eucplanet.diagnostics.DiagnosticsLogger
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.ui.theme.ThemeAccent
import com.eried.eucplanet.util.GpsExtraSpeed
import com.eried.eucplanet.watch.WatchWire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * What Garmin's ConnectIQ SDK does for [IosGarmin], implemented in Swift
 * (iosApp/GarminBridge.swift), as FlicSdk is for Flic.
 */
interface GarminSdk {
    /** Opens Garmin Connect Mobile to pick the watches; the answer comes back through [IosGarmin.onWatches]. */
    fun pickWatches()

    /** Sends [payload] to the EUC Planet watch app on [watchId]; [done] gets whether the SDK took it. */
    fun send(watchId: String, payload: Map<String, Any>, done: (Boolean) -> Unit)

    /** Opens the watch app on [watchId] (the first time the watch asks the rider). */
    fun openApp(watchId: String)
}

/** A watch Garmin Connect Mobile handed over. */
data class GarminWatch(val id: String, val name: String)

/**
 * The Garmin watch on the iPhone, as GarminBridge on Android: the same frames
 * (AmazfitSnapshot's keys, which are Garmin's, plus the frame number), at the
 * same capped pace, and the same controls back.
 *
 * Off until the rider picks a watch: Settings, Watch offers that only with
 * Service mode on while it is untested with a real watch, and the SDK is not
 * started before (GarminBridge.swift). Once picked, the watches are kept and
 * the bridge runs on every start.
 */
object IosGarmin {
    private const val TAG = "IosGarmin"

    /** The Connect IQ link caps near 1 Hz; faster only floods its queue (Android's issue #14). */
    private const val MIN_INTERVAL_MS = 1000L
    private const val NO_WATCH_TICK_MS = 5_000L
    private const val RATE_WINDOW_MS = 10_000L

    /** Set by the Swift side at launch; null on the simulator's unit tests. */
    var sdk: GarminSdk? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loop: Job? = null

    private var watches: List<GarminWatch> = emptyList()
    private val connected = LinkedHashSet<String>()
    private val pacing = GarminPacing()
    private val delivered = ArrayDeque<Long>()
    private var farewell = false

    private val _names = MutableStateFlow<List<String>>(emptyList())
    /** The connected watches' names, for Settings, Watch. */
    val names: StateFlow<List<String>> = _names.asStateFlow()

    private val _rateHz = MutableStateFlow(0.0)
    val rateHz: StateFlow<Double> = _rateHz.asStateFlow()

    private val _lastSuccessAtMs = MutableStateFlow(0L)
    /** The last heartbeat from a watch: the end-to-end proof it reads the frames. */
    val lastSuccessAtMs: StateFlow<Long> = _lastSuccessAtMs.asStateFlow()

    private val _clockUnsupported = MutableStateFlow<Set<String>>(emptySet())
    /** Names of the watches whose dial can't show the clock (the Instinct), from their info line. */
    val clockUnsupported: StateFlow<Set<String>> = _clockUnsupported.asStateFlow()

    /** Asks Garmin Connect Mobile for the watches. */
    fun pickWatches() {
        sdk?.pickWatches() ?: Log.w(TAG, "pick: no Garmin SDK")
    }

    /** The watches from Garmin Connect Mobile, or the saved ones at start. */
    fun onWatches(list: List<GarminWatch>) {
        watches = list
        connected.retainAll(list.map { it.id }.toSet())
        Log.i(TAG, "watches: ${list.joinToString { it.name }}")
        publishNames()
        if (list.isNotEmpty() && loop == null) loop = scope.launch { publishLoop() }
    }

    fun onWatchStatus(id: String, isConnected: Boolean) {
        val changed = if (isConnected) connected.add(id) else connected.remove(id)
        if (!changed) return
        Log.i(TAG, "watch $id ${if (isConnected) "connected" else "gone"}")
        pacing.reopen(id)
        publishNames()
    }

    /** A message from the watch app: `{"cmd": ...}`, or a bare string from an older build. */
    fun onMessage(id: String, message: Any?) {
        val map = message as? Map<*, *>
        val cmd = (map?.get(GarminControlIds.PAYLOAD_KEY) ?: message as? String)?.toString() ?: return
        val now = System.currentTimeMillis()
        when {
            cmd == GarminControlIds.ALIVE -> {
                _lastSuccessAtMs.value = now
                pacing.ack(id, map?.get(GarminControlIds.SEQ))
            }
            cmd == AmazfitControl.HORN -> IosAppGraph.wheel.sendHorn()
            cmd == AmazfitControl.LIGHT_ON || cmd == AmazfitControl.LIGHT_OFF ->
                // As the dashboard and Flic: auto-lights steps aside for the session.
                IosAppGraph.actions.dispatchActionByName("LIGHT_TOGGLE")
            cmd.startsWith(AmazfitControl.ACTION_PREFIX) ->
                IosAppGraph.actions.dispatchActionByName(cmd.removePrefix(AmazfitControl.ACTION_PREFIX))
            cmd.startsWith(AmazfitControl.DEBUG_PREFIX) ->
                DiagnosticsLogger.note("garmin input: ${cmd.removePrefix(AmazfitControl.DEBUG_PREFIX)}")
            cmd.startsWith(AmazfitControl.WATCH_INFO_PREFIX) -> {
                val info = cmd.removePrefix(AmazfitControl.WATCH_INFO_PREFIX)
                Log.i(TAG, "watch info: $info")
                DiagnosticsLogger.info("garmin: $info")
                watches.firstOrNull { it.id == id }?.name?.let { name ->
                    // Missing field (an older watch app) counts as able to show it.
                    _clockUnsupported.value =
                        if (com.eried.eucplanet.watch.WatchInfo.clockSupported(info) == false) {
                            _clockUnsupported.value + name
                        } else {
                            _clockUnsupported.value - name
                        }
                }
                // The watch app just (re)started: its frame count is back at zero.
                _lastSuccessAtMs.value = now
                pacing.reopen(id)
            }
            else -> Log.w(TAG, "unknown control: $cmd")
        }
        if (cmd != GarminControlIds.ALIVE) Log.i(TAG, "control from $id: $cmd")
    }

    /** Opens the watch app and nudges it, as Android's pingWatchToWake, when the rider allows it. */
    fun pingToWake() {
        val sdk = sdk ?: return
        if (connected.isEmpty()) return
        val s = runBlocking { IosAppGraph.settings.currentOrLoad() }
        if (!s.watchAutoStart) return
        connected.forEach { id ->
            sdk.openApp(id)
            sdk.send(id, mapOf(AmazfitKeys.KIND to KIND_WAKE)) { }
        }
    }

    /** An alarm's buzz on the wrist. */
    fun vibrate(durationMs: Int) {
        val sdk = sdk ?: return
        val payload = mapOf<String, Any>(AmazfitKeys.KIND to AmazfitKeys.KIND_VIBRATE, AmazfitKeys.VIBRATE_MS to durationMs)
        connected.forEach { sdk.send(it, payload) { } }
    }

    /** From now until the wheel is back, the frames say disconnected, as the other watches. */
    fun publishFarewell() {
        farewell = true
    }

    /** Tells the watch app to close, when the rider asked for that on exit. */
    fun sendClose() {
        val sdk = sdk ?: return
        connected.forEach { sdk.send(it, mapOf(AmazfitKeys.KIND to AmazfitKeys.KIND_QUIT)) { } }
    }

    private fun publishNames() {
        _names.value = watches.filter { it.id in connected }.map { it.name }
    }

    private suspend fun publishLoop() {
        while (scope.isActive) {
            val sdk = sdk
            if (sdk == null || connected.isEmpty()) {
                _rateHz.value = 0.0
                delay(NO_WATCH_TICK_MS)
                continue
            }
            val now = System.currentTimeMillis()
            val frame = buildFrame(now)
            for (id in connected.toList()) {
                val seq = pacing.nextSeq(id, now) ?: continue
                sdk.send(id, frame + (GarminControlIds.SEQ to seq)) { ok ->
                    pacing.sent(id)
                    if (ok) delivered.addLast(System.currentTimeMillis())
                }
            }
            while (delivered.isNotEmpty() && delivered.first() < now - RATE_WINDOW_MS) delivered.removeFirst()
            _rateHz.value = delivered.size * 1000.0 / RATE_WINDOW_MS
            val interval = IosAppGraph.settings.currentOrLoad().garminReportIntervalMs.toLong()
                .coerceAtLeast(MIN_INTERVAL_MS)
            delay(interval * garminQuietBackoff(_lastSuccessAtMs.value, System.currentTimeMillis()))
        }
    }

    /** The Android bridge's frame: the shared snapshot, less the Amazfit-only keys. */
    private suspend fun buildFrame(now: Long): Map<String, Any> {
        val s = IosAppGraph.settings.currentOrLoad()
        val wheel = IosAppGraph.wheel
        val isConnected = wheel.connectionState.value == ConnectionState.CONNECTED
        if (isConnected) farewell = false
        val goodbye = farewell && !isConnected
        val nav = IosAppGraph.navigation.navState.value
        val frame = AmazfitSnapshot.encode(
            data = if (goodbye) WheelData() else wheel.wheelData.value,
            connected = isConnected && !goodbye,
            wheelName = wheel.modelName.value,
            maxSpeedKmh = WatchWire.gaugeMaxKmh(s, wheel.safetySpeedActive.value),
            settings = s,
            speedMultiplier = IosAppGraph.cheats.speedDisplayMultiplier.value,
            phoneBatteryPercent = IosPhoneDevice.batteryPercent(),
            accentArgb = ThemeAccent.primaryArgb(IosAppGraph.theme.activeColors.value),
            gps = GpsExtraSpeed.pick(
                s, IosAppGraph.externalGps.currentSample.value,
                IosLocation.fix.value?.takeIf { it.hasSpeed() }?.speed, now,
            ),
            nav = AmazfitSnapshot.Nav(
                show = nav.active && !nav.minimized && nav.cueVisible && s.watchShowNavigation,
                angleDeg = nav.arrowAngleDeg(),
                primary = nav.primaryText,
                distance = nav.distanceText,
                arrived = nav.arrived,
            ),
            events = emptyList(),
            nowMs = now,
            diag = DiagnosticsLogger.enabled.value,
        )
        // Every byte rides Bluetooth at 1 Hz: the poll pace and the event list are Amazfit's.
        return frame - AmazfitKeys.POLL_MS - AmazfitKeys.EVENTS
    }

    private const val KIND_WAKE = "wake"
}

/**
 * As Android's GarminBridge: while the watch has not answered for a while,
 * publish two, then four times slower, so Garmin Connect's queue drains
 * instead of growing. The first heartbeat back restores the rider's rate.
 * Nothing heard yet ([lastAliveMs] 0) is not quiet.
 */
internal fun garminQuietBackoff(lastAliveMs: Long, nowMs: Long): Long {
    val quietMs = if (lastAliveMs == 0L) 0L else nowMs - lastAliveMs
    return when {
        quietMs > 15_000L -> 4L
        quietMs > 6_000L -> 2L
        else -> 1L
    }
}

/** Garmin's own control words, as Android's GarminControl and GarminKeys. */
internal object GarminControlIds {
    const val PAYLOAD_KEY = "cmd"
    /** Heartbeat from the watch every 5 s, echoing the last frame number it got. */
    const val ALIVE = "alive"
    const val SEQ = "sq"
}

/**
 * Android GarminBridge's pacing, one watch at a time: one send in flight (freed
 * after [sendTimeoutMs] if its answer is lost), and, for a watch that echoes
 * frame numbers, never more than [maxInflight] frames ahead of its last echo,
 * so Garmin Connect's backlog (and the dial's lag) stays a few seconds at most.
 */
internal class GarminPacing(
    private val maxInflight: Int = 5,
    private val sendTimeoutMs: Long = 4000,
) {
    private val busySince = HashMap<String, Long>()
    private val lastSent = HashMap<String, Int>()
    private val lastAcked = HashMap<String, Int>()
    private val echoes = HashSet<String>()

    /** The next frame number to send to [id], or null to skip this tick. */
    fun nextSeq(id: String, now: Long): Int? {
        busySince[id]?.let { if (now - it < sendTimeoutMs) return null }
        val sent = lastSent[id] ?: 0
        if (id in echoes && sent - (lastAcked[id] ?: 0) >= maxInflight) return null
        busySince[id] = now
        lastSent[id] = sent + 1
        return sent + 1
    }

    /** The SDK answered for the last send. */
    fun sent(id: String) {
        busySince.remove(id)
    }

    /** The watch echoed [echoed]; a number far below the last echo is a watch that restarted. */
    fun ack(id: String, echoed: Any?) {
        val n = when (echoed) {
            is Number -> echoed.toInt()
            is String -> echoed.toIntOrNull()
            else -> null
        } ?: return
        echoes += id
        val sent = lastSent[id] ?: 0
        val prev = (lastAcked[id] ?: 0).coerceAtMost(sent)
        if (n < prev - maxInflight) reopen(id) else lastAcked[id] = maxOf(prev, n.coerceIn(0, sent))
    }

    /** Starts [id] clean: a new watch app run, or a new link. */
    fun reopen(id: String) {
        busySince.remove(id)
        lastSent.remove(id)
        lastAcked.remove(id)
    }
}
