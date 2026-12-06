package com.eried.eucplanet.wear

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import com.eried.eucplanet.ble.ConnectionState
import kotlinx.coroutines.flow.first
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.arrowAngleDeg
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.repository.WheelRepository
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Phone-side companion to the watch app.
 *
 * Subscribes to [WheelRepository] state and publishes a compact snapshot to the
 * Wearable Data Layer at `/euc/state`, at the rider's watchUpdateRate tier
 * (see [publishIntervalMsFor]). The watch reads the same
 * [WatchKeys] this writer uses; keep them in sync if you add a field.
 *
 * Started from [com.eried.eucplanet.EucPlanetApp] so it lives for the
 * whole app process. No Activity lifecycle required, since the watch app
 * deserves data even when the user is on the lock screen looking at their
 * Watch Ultra.
 *
 * Control messages flow the other direction through [PhoneWearListenerService]
 * which routes them back to the repository.
 */
class WearBridge(
    private val context: Context,
    private val wheelRepository: WheelRepository,
    private val settingsRepository: SettingsRepository,
    private val cheatState: com.eried.eucplanet.cheats.CheatState,
    private val externalGpsRepository: com.eried.eucplanet.data.repository.ExternalGpsRepository,
    private val tripRepository: com.eried.eucplanet.data.repository.TripRepository,
    private val navigationEngine: com.eried.eucplanet.nav.NavigationEngine,
    private val themeController: com.eried.eucplanet.ui.theme.ThemeController,
    private val wearMapBridge: WearMapBridge,
) {
    companion object {
        private const val TAG = "WearBridge"
        /** How old the phone's battery reading on the watch may be. */
        private const val PHONE_BATTERY_MAX_AGE_MS = 30_000L
        // The watch feed follows the rider's watchUpdateRate tier and is now fully
        // independent of the wheel BLE poll rate (AppSettings.wheelPollIntervalMs).
        // The watch can't show data fresher than the poll delivers; when the
        // publish rate is faster than the poll, the loop just re-sends the latest
        // frame, keeps the gauge animating and the freshness signal alive.
        private const val DEFAULT_PUBLISH_INTERVAL_MS = 250L
        fun publishIntervalMsFor(rate: String): Long = when (rate) {
            "CONSERVATIVE" -> 750L
            "FAST" -> 150L
            "NORMAL" -> 250L
            else -> DEFAULT_PUBLISH_INTERVAL_MS
        }

        /** With no wheel and no route the state barely changes, so the watch
         *  gets it this often: inside its 3 s "phone still here" window. */
        private const val IDLE_PUBLISH_INTERVAL_MS = 2_000L
        /** With no watch connected nothing is sent; the node poll finds one. */
        private const val NO_WATCH_INTERVAL_MS = 5_000L
        /** How often a backgrounded phone with no watch asks for one. */
        private const val NO_WATCH_POLL_MS = 15_000L

        private const val PATH_STATE = "/euc/state"
        private const val PATH_WAKE = "/euc/wake"
        private const val PATH_QUIT = "/euc/quit"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    /**
     * Names of currently-paired Wear OS nodes, empty when no watch is
     * paired, otherwise one entry per Wear OS device the phone has
     * connected to (typically one, occasionally more if the rider has both
     * a Galaxy Watch and a Pixel Watch). Polled every 5 s on a background
     * coroutine so the Settings UI's collapsible "Paired devices" card has
     * something fresh to render. Empty list means "show no Wear OS row".
     */
    private val _pairedNodes = kotlinx.coroutines.flow.MutableStateFlow<List<String>>(emptyList())
    val pairedNodes: kotlinx.coroutines.flow.StateFlow<List<String>> = _pairedNodes

    /**
     * Synchronous best-effort: tells the paired watch's bridge service to
     * close MainActivity. Sent right before WheelService tears its session
     * down, so the watch dial flips to "phone gone" instantly instead of
     * holding on a stale frame. Runs blocking on the caller because we
     * usually call this from a service onDestroy where the process is about
     * to exit; a fire-and-forget launch would be cancelled mid-flight.
     * Returns quickly if no phone-paired watch is connected.
     */
    fun sendCloseToWatchBlocking() {
        try {
            val nodes = Tasks.await(Wearable.getNodeClient(context).connectedNodes)
            if (nodes.isEmpty()) return
            val messageClient = Wearable.getMessageClient(context)
            nodes.forEach { node: Node ->
                try {
                    Tasks.await(messageClient.sendMessage(node.id, PATH_QUIT, ByteArray(0)))
                } catch (e: Exception) {
                    Log.d(TAG, "watch close to ${node.id} failed: ${e.message}")
                }
            }
            Log.i(TAG, "watch close sent to ${nodes.size} node(s)")
        } catch (e: Exception) {
            Log.d(TAG, "watch close skipped: ${e.message}")
        }
    }

    /**
     * Sends a one-shot `/euc/wake` Message to every paired Wear OS node so
     * the watch's [com.eried.eucplanet.wear.bridge.WatchBridgeService] can
     * launch MainActivity. Gated by the user's `watchAutoStart` setting.
     * Best-effort: failures are logged at DEBUG and don't propagate. Called
     * from MainActivity.onResume() and the manual Settings action, never
     * from [start].
     */
    fun pingWatchToWake() {
        scope.launch {
            try {
                val settings = settingsRepository.get()
                if (!settings.watchAutoStart) return@launch
                val nodes = Tasks.await(Wearable.getNodeClient(context).connectedNodes)
                if (nodes.isEmpty()) {
                    Log.d(TAG, "watch wake: no paired nodes")
                    return@launch
                }
                nodes.forEach { node: Node ->
                    Wearable.getMessageClient(context)
                        .sendMessage(node.id, PATH_WAKE, ByteArray(0))
                }
                Log.i(TAG, "watch wake sent to ${nodes.size} node(s)")
            } catch (e: Exception) {
                Log.d(TAG, "watch wake skipped: ${e.message}")
            }
        }
    }

    /**
     * Last-gasp publish when the phone-side service is being destroyed
     * gracefully (user kills the app, system stops the foreground service,
     * etc.). Sends one frame marked disconnected with zeroed telemetry so the
     * watch can flip to "--" instantly instead of waiting out its 3-second
     * stale timer. If the process is hard-killed and onDestroy never runs,
     * the watch's stale-detection takes over as a fallback.
     */
    fun publishFarewell() {
        if (!started) return
        try {
            val s = runBlocking { settingsRepository.get() }
            publish(
                data = com.eried.eucplanet.data.model.WheelData(),
                state = ConnectionState.DISCONNECTED,
                name = wheelRepository.modelName.value,
                maxSpeed = 30f,
                settings = s
            )
        } catch (e: Exception) {
            Log.d(TAG, "farewell publish skipped: ${e.message}")
        }
    }

    /**
     * Idempotent. Begins streaming snapshots to any paired Wear OS device.
     * Safe to call from Application.onCreate even if no watch is paired; the
     * Data Layer just keeps a local cache that future watches sync from.
     */
    fun start() {
        if (started) return
        started = true
        Log.i(TAG, "Wear bridge starting (publish follows watchUpdateRate tier)")
        wearMapBridge.start()

        // NO wake here on purpose. start() runs from EucPlanetApp.onCreate,
        // which fires on EVERY phone process start -- including background wakes
        // the rider never initiated (a watch message starting the
        // PhoneWearListenerService, a WorkManager upload job,
        // etc.). Pinging here made the paired watch relaunch its MainActivity
        // "for no reason" whenever the phone process woke in the background. The
        // wake now fires only on a genuine app open, from MainActivity.onResume()
        // (and the manual Settings action) -- the only moments the rider is
        // actually looking at the phone and wants the watch dial to follow.

        // Background paired-node poller. Refreshes [pairedNodes] every 5 s
        // so the Settings UI can show which Wear OS watches are connected.
        // 5 s is rare enough not to drain battery and frequent enough to
        // catch a watch coming online while the user is on Settings.
        scope.launch {
            while (true) {
                try {
                    val nodes = Tasks.await(Wearable.getNodeClient(context).connectedNodes)
                    val names = nodes.map { it.displayName }
                    if (names != _pairedNodes.value) {
                        _pairedNodes.value = names
                    }
                } catch (e: Exception) {
                    if (_pairedNodes.value.isNotEmpty()) _pairedNodes.value = emptyList()
                }
                // A connected watch, a ride or the app open (Settings shows
                // the list) keeps the 5 s pace. An idle phone with no watch
                // looks less often, and opening the app cuts that wait short.
                val foreground = com.eried.eucplanet.util.AppForeground.isForeground
                val looking = _pairedNodes.value.isNotEmpty() || foreground.value ||
                    wheelRepository.connectionState.value == ConnectionState.CONNECTED
                if (looking) delay(5_000L)
                else kotlinx.coroutines.withTimeoutOrNull(NO_WATCH_POLL_MS) { foreground.first { it } }
            }
        }

        // Periodic publisher rather than a Flow combine. Reasoning: when the
        // wheel is disconnected the upstream flows don't emit, so a sample +
        // distinctUntilChanged pipeline goes silent, and the watch ends up
        // in the "phone not here" placeholder even though the phone app is
        // running and paired. Re-publishing on the watchUpdateRate cadence keeps
        // the watch's freshness signal alive without per-emission complexity.
        //
        // It used to send an urgent DataItem four times a second around the
        // clock, with no watch and no wheel, which kept the phone warm
        // overnight. Now it sends nothing without a watch, and only every
        // [IDLE_PUBLISH_INTERVAL_MS] while there is no wheel and no route,
        // except at once when the connection changes. The tick itself keeps
        // its pace for the watch map.
        scope.launch {
            var lastPublishMs = 0L
            var lastState: ConnectionState? = null
            while (true) {
                if (_pairedNodes.value.isEmpty()) {
                    lastState = null
                    delay(NO_WATCH_INTERVAL_MS)
                    continue
                }
                wearMapBridge.onPublisherTick()
                val state = wheelRepository.connectionState.value
                val nowMs = android.os.SystemClock.elapsedRealtime()
                val idle = state != ConnectionState.CONNECTED &&
                    !navigationEngine.navState.value.active
                if (idle && state == lastState && nowMs - lastPublishMs < IDLE_PUBLISH_INTERVAL_MS) {
                    delay(publishIntervalMsFor(settingsRepository.currentOrLoad().watchUpdateRate))
                    continue
                }
                lastPublishMs = nowMs
                lastState = state
                try {
                    // Watch gauge max must match the phone dashboard gauge max so the
                    // two dials show the same range. Dashboard computes:
                    //   gaugeMax = ((effectiveTiltback / 10) + 1) * 10
                    // where effectiveTiltback is the safety-tiltback when legal mode is
                    // on, normal tiltback otherwise. Mirroring that here.
                    val s = settingsRepository.currentOrLoad()
                    val gaugeMax = com.eried.eucplanet.watch.WatchWire.gaugeMaxKmh(s, wheelRepository.safetySpeedActive.value)
                    publish(
                        data = wheelRepository.wheelData.value,
                        state = state,
                        name = wheelRepository.modelName.value,
                        maxSpeed = gaugeMax,
                        settings = s
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "publish loop error", e)
                }
                delay(publishIntervalMsFor(settingsRepository.currentOrLoad().watchUpdateRate))
            }
        }
    }

    private fun publish(
        data: com.eried.eucplanet.data.model.WheelData,
        state: ConnectionState,
        name: String?,
        maxSpeed: Float,
        settings: AppSettings
    ) {
        try {
            // The snapshot both phones send their watch (WatchWire, shared with the iPhone).
            val payload = com.eried.eucplanet.watch.WatchWire.statePayload(
                data = data,
                connected = state == ConnectionState.CONNECTED,
                wheelName = name,
                maxSpeedKmh = maxSpeed,
                settings = settings,
                phoneBatteryPct = phoneBattery.get(android.os.SystemClock.elapsedRealtime()),
                accentArgb = com.eried.eucplanet.ui.theme.ThemeAccent.primaryArgb(themeController.activeColors.value),
                packedTheme = packedTheme.get(themeController.activeColors.value),
                nav = navigationEngine.navState.value,
                gps = computeGpsExtraSpeed(settings),
                diagnostics = com.eried.eucplanet.diagnostics.DiagnosticsLogger.enabled.value,
                nowMs = System.currentTimeMillis(),
                // The console's daredevilNN multiplier (1 with no cheat).
                speedMultiplier = cheatState.speedDisplayMultiplier.value,
            )
            val request = PutDataMapRequest.create(PATH_STATE).apply {
                for ((key, value) in payload) {
                    when (value) {
                        is Boolean -> dataMap.putBoolean(key, value)
                        is Int -> dataMap.putInt(key, value)
                        is Long -> dataMap.putLong(key, value)
                        is Float -> dataMap.putFloat(key, value)
                        is String -> dataMap.putString(key, value)
                    }
                }
            }.asPutDataRequest().setUrgent()

            Wearable.getDataClient(context).putDataItem(request)
        } catch (e: Exception) {
            Log.w(TAG, "publish failed", e)
        }
    }

    /**
     * The dashboard's GPS extra-speed indicator for the watch: the same
     * pick (GpsExtraSpeed) the dashboard and the iPhone's watch bridge make.
     */
    private fun computeGpsExtraSpeed(settings: AppSettings): Pair<Float, String>? =
        com.eried.eucplanet.util.GpsExtraSpeed.pick(
            settings,
            externalGpsRepository.currentSample.value,
            tripRepository.currentLocation.value?.takeIf { it.hasSpeed() }?.speed,
            System.currentTimeMillis(),
        )

    // Both go out with every state push, four or more times a second, and
    // neither changes at anything like that rate. The battery is a call into
    // the system, so it is asked for twice a minute. The theme is seventeen
    // colours turned to text and joined, so it is packed once per palette.
    private val phoneBattery = com.eried.eucplanet.util.AgedValue(PHONE_BATTERY_MAX_AGE_MS) {
        readPhoneBatteryPercent()
    }
    private val packedTheme =
        com.eried.eucplanet.util.ByInstance<com.eried.eucplanet.ui.theme.AppThemeColors, String> {
            com.eried.eucplanet.ui.theme.ThemeAccent.packForWatch(it)
        }

    private fun readPhoneBatteryPercent(): Int {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.let { lvl ->
            if (lvl in 0..100) return lvl
        }
        // Fallback to the sticky ACTION_BATTERY_CHANGED broadcast on devices where
        // BATTERY_PROPERTY_CAPACITY isn't reliable.
        val intent: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else 0
    }

}
