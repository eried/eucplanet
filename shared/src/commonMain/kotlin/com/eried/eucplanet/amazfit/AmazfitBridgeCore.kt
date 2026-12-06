package com.eried.eucplanet.amazfit

import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.cheats.CheatState
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.data.model.arrowAngleDeg
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.repository.WheelRepository
import com.eried.eucplanet.diagnostics.DiagnosticsLogger
import com.eried.eucplanet.nav.NavigationEngine
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.ui.theme.ThemeAccent
import com.eried.eucplanet.ui.theme.ThemeController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.Volatile

/** One HTTP request from the Zepp app's Side Service, and the answer. */
data class AmazfitRequest(val method: String, val path: String, val body: String)
data class AmazfitResponse(val status: Int, val body: String)

/** What the Amazfit bridge needs from the phone. */
interface AmazfitPorts {
    /** Binds the loopback server on [port]; the bound port, or null when it is taken. */
    fun startServer(port: Int, handler: (AmazfitRequest) -> AmazfitResponse, log: (String) -> Unit): Int?
    fun phoneBatteryPercent(): Int
    /** The dashboard's GPS extra speed (GpsExtraSpeed.pick), or null. */
    fun gpsExtraSpeed(settings: AppSettings): Pair<Float, String>?
    /** An ActionCatalog key, as a physical button runs it. */
    fun dispatchActionByName(name: String)
}

/**
 * Phone-side companion to the Zepp OS watch app in `amazfit-watch-app/`, the
 * same on both phones (the Zepp app runs on Android and on the iPhone).
 *
 * The transport is inverted: Zepp OS gives a third-party phone app no way to
 * push to the watch, so the watch's Side Service (JavaScript inside the Zepp
 * phone app) polls `http://127.0.0.1:AMAZFIT_PORT/state` and this answers.
 * Everything that is a push on the other watches is a queued event here,
 * delivered with the next poll ([AmazfitInbox]).
 *
 * Start once; it lives for the whole process. With no watch polling it costs
 * a listening loopback socket and a bookkeeping tick every five seconds.
 */
open class AmazfitBridgeCore(
    private val wheelRepository: WheelRepository,
    private val settingsRepository: SettingsRepository,
    private val cheatState: CheatState,
    private val navigationEngine: NavigationEngine,
    private val themeController: ThemeController,
    private val inbox: AmazfitInbox,
    private val ports: AmazfitPorts,
) {
    private companion object {
        const val TAG = "AmazfitBridge"
        /** A watch stays in the paired list this long after its last poll:
         *  long enough to ride out the Zepp app being backgrounded for a bit,
         *  short enough that a closed watch app drops off the Settings card. */
        const val PRESENCE_WINDOW_MS = 15_000L
        /** Bookkeeping pace while no watch polls. */
        const val NO_WATCH_TICK_MS = 5_000L
        /** How long the QUIT path waits for the watch to fetch the event before
         *  giving up; the process is usually about to die right after. */
        const val QUIT_WAIT_MS = 1_500L
        const val BIND_RETRY_MS = 30_000L
        const val DEFAULT_NAME = "Amazfit watch"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var started = false
    /** Set by [publishFarewell]: `/state` serves a disconnected frame until the
     *  wheel is connected again, so a watch that polls during tear-down sees
     *  the dial zero out instead of the last live frame. */
    @Volatile private var farewell = false

    /** Name of the watch currently polling, or empty when none has polled in
     *  the last [PRESENCE_WINDOW_MS]. Feeds the Settings "Devices" card. */
    private val _pairedDevices = MutableStateFlow<List<String>>(emptyList())
    val pairedDevices: StateFlow<List<String>> = _pairedDevices

    /** Polls per second, exponentially smoothed (alpha 0.25) like the Garmin
     *  badge, so a 1 Hz poll reads as a steady 1.0 rather than 0/1/0/1. */
    private val _deliveryRateHz = MutableStateFlow(0.0)
    val deliveryRateHz: StateFlow<Double> = _deliveryRateHz

    /** Epoch millis of the last `/state` poll. The Settings card reads this
     *  through PairedSurface.AMAZFIT_LIVE_WINDOW_MS for the Live badge. */
    private val _lastSuccessAtMs = MutableStateFlow(0L)
    val lastSuccessAtMs: StateFlow<Long> = _lastSuccessAtMs

    fun start() {
        if (started) return
        started = true
        Log.i(TAG, "Amazfit bridge starting (loopback port $AMAZFIT_PORT)")

        // Bind with retry: another app squatting the port must not crash us,
        // and the rider may free it later.
        scope.launch {
            while (true) {
                val bound = ports.startServer(AMAZFIT_PORT, ::handle) { msg -> Log.w(TAG, msg) }
                if (bound != null) {
                    Log.i(TAG, "listening on 127.0.0.1:$bound")
                    return@launch
                }
                Log.w(TAG, "port $AMAZFIT_PORT busy, retrying in ${BIND_RETRY_MS / 1000} s")
                delay(BIND_RETRY_MS)
            }
        }

        // Presence + rate bookkeeping, once a second.
        scope.launch {
            val alpha = 0.25
            var lastTickMs = System.currentTimeMillis()
            while (true) {
                delay(1_000L)
                val now = System.currentTimeMillis()
                // Polls per second over however long this tick really was: the
                // idle wait below makes some ticks five seconds long.
                val instant = inbox.takePollCount() * 1000.0 / (now - lastTickMs).coerceAtLeast(1L)
                lastTickMs = now
                _deliveryRateHz.value = alpha * instant + (1 - alpha) * _deliveryRateHz.value
                val names = if (inbox.hasPolledWithin(PRESENCE_WINDOW_MS, now)) {
                    listOf(inbox.watchName.ifBlank { DEFAULT_NAME })
                } else {
                    emptyList()
                }
                if (names != _pairedDevices.value) _pairedDevices.value = names
                if (farewell && wheelRepository.connectionState.value == ConnectionState.CONNECTED) {
                    farewell = false
                }
                // No watch polling: nothing to count, look again later.
                if (names.isEmpty() && instant == 0.0) {
                    _deliveryRateHz.value = 0.0
                    delay(NO_WATCH_TICK_MS - 1_000L)
                }
            }
        }
    }

    /** Zepp OS has no remote launch for third-party mini programs, so there is
     *  nothing to wake. Kept so callers can treat the bridges alike. */
    fun pingWatchToWake() = Unit

    /**
     * Mirrors the other bridges' farewell: from now until the wheel is back,
     * `/state` answers with a disconnected, zeroed frame. The watch's own 10 s
     * stale timer still covers a phone that dies before it can answer.
     */
    fun publishFarewell() {
        if (!started) return
        farewell = true
    }

    /**
     * Queues a QUIT and waits up to [QUIT_WAIT_MS] for the watch to fetch it.
     * Returns immediately when no watch has polled recently, so the callers'
     * shutdown paths never stall on an absent watch. Blocking on purpose:
     * the shutdown that follows ends the process.
     */
    fun sendCloseToWatchBlocking() {
        try {
            val now = System.currentTimeMillis()
            if (!inbox.hasPolledWithin(PRESENCE_WINDOW_MS, now)) return
            inbox.enqueue(mapOf(AmazfitKeys.KIND to AmazfitKeys.KIND_QUIT))
            val fetched = inbox.awaitDrained(QUIT_WAIT_MS)
            Log.i(TAG, "Amazfit close ${if (fetched) "fetched by" else "left for"} the watch")
        } catch (e: Exception) {
            Log.d(TAG, "Amazfit close skipped: ${e.message}")
        }
    }

    // --- HTTP ---------------------------------------------------------------

    fun handle(req: AmazfitRequest): AmazfitResponse = when {
        req.method == "GET" && req.path == AMAZFIT_PATH_STATE -> {
            val now = System.currentTimeMillis()
            inbox.notePoll(now)
            _lastSuccessAtMs.value = now
            AmazfitResponse(200, AmazfitJson.encode(buildSnapshot(now)))
        }
        req.method == "POST" && req.path == AMAZFIT_PATH_CONTROL -> {
            val cmd = AmazfitJson.cmdOf(req.body)
            if (cmd == null) {
                AmazfitResponse(400, "{\"ok\":false}")
            } else {
                handleControl(cmd)
                AmazfitResponse(200, "{\"ok\":true}")
            }
        }
        else -> AmazfitResponse(404, "{\"error\":\"not found\"}")
    }

    private fun buildSnapshot(nowMs: Long): Map<String, Any> {
        // The warm copy: the watch polls this several times a second.
        val s: AppSettings = runBlocking { settingsRepository.currentOrLoad() }
        // Same gauge-max rule as the dashboard and the other watches.
        val gaugeMax = com.eried.eucplanet.watch.WatchWire.gaugeMaxKmh(s, wheelRepository.safetySpeedActive.value)
        val connected = wheelRepository.connectionState.value == ConnectionState.CONNECTED
        val goodbye = farewell && !connected
        val data = if (goodbye) WheelData() else wheelRepository.wheelData.value
        val nav = navigationEngine.navState.value
        val navMirror = AmazfitSnapshot.Nav(
            show = nav.active && !nav.minimized && nav.cueVisible && s.watchShowNavigation,
            angleDeg = nav.arrowAngleDeg(),
            primary = nav.primaryText,
            distance = nav.distanceText,
            arrived = nav.arrived,
        )
        return AmazfitSnapshot.encode(
            data = data,
            connected = connected && !goodbye,
            wheelName = wheelRepository.modelName.value,
            maxSpeedKmh = gaugeMax,
            settings = s,
            speedMultiplier = cheatState.speedDisplayMultiplier.value,
            phoneBatteryPercent = ports.phoneBatteryPercent(),
            accentArgb = ThemeAccent.primaryArgb(themeController.activeColors.value),
            gps = ports.gpsExtraSpeed(s),
            nav = navMirror,
            events = inbox.drainEvents(),
            nowMs = nowMs,
            // Service Mode recording: the watch reports its inputs only then.
            diag = DiagnosticsLogger.enabled.value,
        )
    }

    /** Routes one control intent from the watch into the same paths the other watches use. */
    /** The four actions the rider assigned to the watch's screen buttons. */
    private fun watchButtonActions(): Set<String> {
        val s = runBlocking { settingsRepository.currentOrLoad() }
        return setOf(s.watchScreen1Click, s.watchScreen1Hold, s.watchScreen2Click, s.watchScreen2Hold)
    }

    private fun handleControl(cmd: String) {
        // Input reports are chatty while Service Mode records; keep the log quiet.
        if (!cmd.startsWith(AmazfitControl.DEBUG_PREFIX)) Log.i(TAG, "control from Amazfit: $cmd")
        // The server is on loopback without a key, so any app on the phone
        // can post here. Wheel commands are only taken when they are what the
        // rider put on one of the watch's buttons: another app can no longer
        // switch the safety limit off, lock the wheel or send custom frames
        // the rider never gave the watch. Reports (input, info) stay open.
        val wheelCommand = cmd == AmazfitControl.HORN ||
            cmd == AmazfitControl.LIGHT_ON || cmd == AmazfitControl.LIGHT_OFF ||
            cmd.startsWith(AmazfitControl.ACTION_PREFIX)
        if (wheelCommand && !AmazfitControl.allowed(cmd, watchButtonActions())) {
            Log.w(TAG, "Amazfit control refused, not on a watch button: $cmd")
            return
        }
        when {
            cmd == AmazfitControl.HORN -> wheelRepository.sendHorn()
            cmd == AmazfitControl.LIGHT_ON || cmd == AmazfitControl.LIGHT_OFF ->
                // The same path as the dashboard and Flic light buttons: auto-lights
                // steps aside for the session instead of switching it straight back.
                ports.dispatchActionByName("LIGHT_TOGGLE")
            cmd.startsWith(AmazfitControl.ACTION_PREFIX) ->
                ports.dispatchActionByName(cmd.removePrefix(AmazfitControl.ACTION_PREFIX))
            cmd.startsWith(AmazfitControl.DEBUG_PREFIX) -> {
                // Input-event report, only while Service Mode records.
                DiagnosticsLogger.note("amazfit input: ${cmd.removePrefix(AmazfitControl.DEBUG_PREFIX)}")
            }
            cmd.startsWith(AmazfitControl.WATCH_INFO_PREFIX) -> {
                val info = cmd.removePrefix(AmazfitControl.WATCH_INFO_PREFIX)
                Log.i(TAG, "Amazfit watch info: $info")
                DiagnosticsLogger.info("amazfit: $info")
                info.split('|')
                    .firstOrNull { it.startsWith("model=") }
                    ?.removePrefix("model=")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { inbox.watchName = it }
            }
            else -> Log.w(TAG, "unknown Amazfit control: $cmd")
        }
    }
}
