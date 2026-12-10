package com.eried.eucplanet.app

import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.diagnostics.DiagnosticsLogger
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.ui.theme.ThemeAccent
import com.eried.eucplanet.util.GpsExtraSpeed
import com.eried.eucplanet.watch.WatchCommands
import com.eried.eucplanet.watch.WatchWire
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import platform.Foundation.NSError
import platform.WatchConnectivity.WCSession
import platform.WatchConnectivity.WCSessionActivationState
import platform.WatchConnectivity.WCSessionDelegateProtocol
import platform.darwin.NSObject

/**
 * The Apple Watch app's link, as Android's WearBridge is the Wear OS app's:
 * the same state snapshot (WatchWire) at the rider's watch update rate, the
 * watch's buttons (WatchCommands) and the alarms' wrist vibration.
 *
 * Over WatchConnectivity: while the watch app is open and reachable each
 * snapshot is a live message; otherwise the latest one is the application
 * context, which the watch reads when it opens. Nothing is sent without a
 * paired watch that has the app.
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosWatchBridge {
    private const val TAG = "IosWatch"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started = false

    private val _watches = MutableStateFlow<List<String>>(emptyList())

    /**
     * The Apple Watch while it has the watch app (or the app is open), for
     * the Watch settings' device card. WatchConnectivity gives no watch name,
     * so the card reads "Apple Watch" over "watchOS".
     */
    val watches: StateFlow<List<String>> = _watches.asStateFlow()

    private fun refresh(s: WCSession) {
        val here = s.paired && (s.watchAppInstalled || s.reachable)
        _watches.value = if (here) listOf("Apple Watch") else emptyList()
    }
    private val session: WCSession? by lazy { if (WCSession.isSupported()) WCSession.defaultSession else null }

    /** Held here: the session keeps its delegate weakly. */
    private val delegate = Delegate()

    fun start() {
        if (started) return
        started = true
        val s = session ?: run {
            Log.i(TAG, "WatchConnectivity not supported")
            return
        }
        s.delegate = delegate
        s.activateSession()
        scope.launch { publishLoop(s) }
    }

    /** An alarm's buzz on the wrist, as Android's WatchVibrator. */
    fun vibrate(durationMs: Int) {
        val s = session ?: return
        if (!s.reachable) return
        s.sendMessage(mapOf<Any?, Any?>(WatchCommands.VIBRATE_KEY to durationMs), replyHandler = null, errorHandler = null)
    }

    private suspend fun publishLoop(s: WCSession) {
        var lastSent = 0L
        var lastContext = 0L
        var lastConnected: Boolean? = null
        while (true) {
            val settings = IosAppGraph.settings.currentOrLoad()
            val every = WatchWire.publishIntervalMsFor(settings.watchUpdateRate)
            // Reachable means the watch app is open: the simulator can say
            // "not installed" for a watch app it runs.
            if (!s.paired || (!s.watchAppInstalled && !s.reachable)) {
                lastConnected = null
                delay(5_000)
                continue
            }
            val wheel = IosAppGraph.wheel
            val connected = wheel.connectionState.value == ConnectionState.CONNECTED
            val now = System.currentTimeMillis()
            // With no wheel and no route, the state barely changes: the
            // heartbeat pace, except at once when the connection changes.
            val idle = !connected && !IosAppGraph.navigation.navState.value.active
            if (idle && connected == lastConnected && now - lastSent < WatchWire.IDLE_PUBLISH_INTERVAL_MS) {
                delay(every)
                continue
            }
            lastConnected = connected
            lastSent = now
            runCatching {
                val colors = IosAppGraph.theme.activeColors.value
                val payload = WatchWire.statePayload(
                    data = wheel.wheelData.value,
                    connected = connected,
                    wheelName = wheel.modelName.value,
                    maxSpeedKmh = WatchWire.gaugeMaxKmh(settings, wheel.safetySpeedActive.value),
                    settings = settings,
                    phoneBatteryPct = IosPhoneDevice.batteryPercent(),
                    accentArgb = ThemeAccent.primaryArgb(colors),
                    packedTheme = ThemeAccent.packForWatch(colors),
                    nav = IosAppGraph.navigation.navState.value,
                    gps = GpsExtraSpeed.pick(
                        settings,
                        IosAppGraph.externalGps.currentSample.value,
                        IosLocation.fix.value?.takeIf { it.hasSpeed() }?.speed,
                        now,
                    ),
                    diagnostics = DiagnosticsLogger.enabled.value,
                    nowMs = now,
                    speedMultiplier = IosAppGraph.cheats.speedDisplayMultiplier.value,
                )
                // Property lists carry no NaN: "no GPS speed" is the key left out.
                val message: Map<Any?, Any?> = payload.filterValues { !(it is Float && it.isNaN()) }
                if (s.reachable) {
                    s.sendMessage(message, replyHandler = null, errorHandler = null)
                }
                // The context is what the watch finds when it opens; iOS paces it, so not every tick.
                if (s.watchAppInstalled && (!s.reachable || now - lastContext >= WatchWire.IDLE_PUBLISH_INTERVAL_MS)) {
                    lastContext = now
                    s.updateApplicationContext(message, error = null)
                }
            }.onFailure { Log.w(TAG, "publish failed: ${it.message}") }
            delay(every)
        }
    }

    private fun handle(message: Map<Any?, *>) {
        val command = message[WatchCommands.KEY] as? String ?: return
        Log.i(TAG, "control from watch: $command")
        scope.launch(Dispatchers.Main) {
            val known = WatchCommands.handle(
                command,
                horn = { IosAppGraph.wheel.sendHorn() },
                // The dashboard's light button path: auto-lights steps aside
                // for the session instead of switching it straight back.
                toggleLight = { IosAppGraph.actions.dispatchActionByName("LIGHT_TOGGLE") },
                runAction = { IosAppGraph.actions.dispatchActionByName(it) },
                note = { DiagnosticsLogger.note("watch input: $it") },
            )
            if (!known) Log.w(TAG, "unknown control: $command")
        }
    }

    private class Delegate : NSObject(), WCSessionDelegateProtocol {
        override fun session(session: WCSession, activationDidCompleteWithState: WCSessionActivationState, error: NSError?) {
            Log.i(TAG, "session active=$activationDidCompleteWithState paired=${session.paired} installed=${session.watchAppInstalled}" +
                (error?.let { " error=${it.localizedDescription}" } ?: ""))
            refresh(session)
        }

        override fun sessionDidBecomeInactive(session: WCSession) = Unit

        override fun sessionWatchStateDidChange(session: WCSession) {
            Log.i(TAG, "watch state paired=${session.paired} installed=${session.watchAppInstalled}")
            refresh(session)
        }

        override fun sessionReachabilityDidChange(session: WCSession) {
            Log.i(TAG, "reachable=${session.reachable}")
            refresh(session)
        }

        // A watch switch: activate again for the new one.
        override fun sessionDidDeactivate(session: WCSession) = session.activateSession()

        @ObjCSignatureOverride
        override fun session(session: WCSession, didReceiveMessage: Map<Any?, *>) = handle(didReceiveMessage)

        @ObjCSignatureOverride
        override fun session(session: WCSession, didReceiveUserInfo: Map<Any?, *>) = handle(didReceiveUserInfo)
    }
}
