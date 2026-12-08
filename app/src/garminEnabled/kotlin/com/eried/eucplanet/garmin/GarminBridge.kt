package com.eried.eucplanet.garmin

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.arrowAngleDeg
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.repository.WheelRepository
import com.eried.eucplanet.flic.FlicManager
import com.eried.eucplanet.nav.NavigationEngine
import com.garmin.android.connectiq.ConnectIQ
import com.garmin.android.connectiq.IQApp
import com.garmin.android.connectiq.IQDevice
import com.garmin.android.connectiq.exception.InvalidStateException
import com.garmin.android.connectiq.exception.ServiceUnavailableException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/**
 * Phone-side companion to the Connect IQ watch app in `garmin-watch-app/`.
 *
 * Mirrors `wear/.../WearBridge.kt` line-for-line where it makes sense (the
 * publish cadence is the exception: 1 Hz here, see PUBLISH_INTERVAL_MS), same key vocabulary (see [GarminKeys]), same
 * watch-side concerns (auto-wake on phone open, farewell on session tear-down,
 * remote vibrate hint, snapshot fields). The transport is different: Connect
 * IQ messages route through the Garmin Connect Mobile app rather than a
 * direct Bluetooth channel, so init can fail when Connect Mobile isn't
 * installed; we degrade quietly to a no-op rather than crashing the host app.
 *
 * Inject-and-forget: `EucPlanetApp.onCreate()` calls [start] once. The bridge
 * lives for the whole process so any Garmin device that comes online mid-ride
 * starts receiving telemetry without further wiring.
 */
class GarminBridge(
    private val context: Context,
    private val wheelRepository: WheelRepository,
    private val settingsRepository: SettingsRepository,
    private val cheatState: com.eried.eucplanet.cheats.CheatState,
    private val externalGpsRepository: com.eried.eucplanet.data.repository.ExternalGpsRepository,
    private val tripRepository: com.eried.eucplanet.data.repository.TripRepository,
    private val navigationEngine: NavigationEngine,
    private val flicManager: FlicManager,
    private val themeController: com.eried.eucplanet.ui.theme.ThemeController
) {
    companion object {
        private const val TAG = "GarminBridge"
        // The CIQ phone->watch channel is rate-capped near 1 Hz. Publishing at
        // 5 Hz (200 ms) just floods the SDK's outbound queue with frames it
        // can't drain, which backs up delivery into ever-growing latency
        // (issue #14) and can crash the dial. We floor the publish interval here
        // AND apply per-device backpressure in sendToAll, so we never outrun the
        // channel. (Wear OS publishes faster; its Data Layer isn't rate-capped.)
        private const val PUBLISH_INTERVAL_MS = 1000L
        /** Loop pace while no Garmin is registered. */
        private const val NO_DEVICE_TICK_MS = 5_000L
        // A device is "busy" from a sendMessage until its callback lands; if that
        // callback is lost we free it after this timeout so a device never stalls.
        private const val SEND_TIMEOUT_MS = 4000L
        // End-to-end backlog cap. sendMessage's success callback only proves the
        // frame reached Connect Mobile, not the watch, so on its own it lets us
        // outrun the real BLE rate and Connect Mobile buffers a growing backlog
        // (the "up to a minute" stale dial, issue #14). The watch echoes the last
        // STATE seq it received on its ALIVE; we stop publishing once we're this
        // many frames ahead of that ack, so the backlog - and the lag - stays
        // bounded to a few seconds instead of growing without limit.
        private const val MAX_INFLIGHT = 5
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val app = IQApp(GARMIN_APP_UUID)

    /**
     * WIRELESS in release and on real phones: pairs through Garmin Connect
     * Mobile, which is how actual rider phones reach actual watches over
     * Bluetooth.
     *
     * TETHERED only on Android emulator + debug build: routes through
     * `adb forward tcp:7381 tcp:7381` to the Connect IQ simulator running
     * on the host. Lets us validate the full bridge flow without needing
     * a Garmin developer account on Connect Mobile or a physical watch.
     *
     * If we used TETHERED on a real phone, the SDK lists a phantom
     * "Simulator" device as if it were paired (because TETHERED mode
     * assumes one exists), which then shows up in the rider's Settings
     * → Device list as "Live" even when nothing's actually connected.
     */
    private val connectType: ConnectIQ.IQConnectType =
        if (com.eried.eucplanet.BuildConfig.DEBUG && isAndroidEmulator())
            ConnectIQ.IQConnectType.TETHERED
        else
            ConnectIQ.IQConnectType.WIRELESS

    private fun isAndroidEmulator(): Boolean {
        // Detection mirrors the well-known emulator fingerprint heuristics
        // used by Firebase / Crashlytics. Cheap, no SDK calls, no permission
        // needed; runs once at GarminBridge construction.
        val p = android.os.Build.PRODUCT.orEmpty()
        val fp = android.os.Build.FINGERPRINT.orEmpty()
        val model = android.os.Build.MODEL.orEmpty()
        val hw = android.os.Build.HARDWARE.orEmpty()
        return p.startsWith("sdk_") || p.contains("emulator") ||
            fp.startsWith("generic") || fp.contains("vbox") ||
            model.contains("Emulator", ignoreCase = true) ||
            hw.contains("ranchu") || hw.contains("goldfish")
    }

    private val connectIQ: ConnectIQ = ConnectIQ.getInstance(context, connectType)

    /** Devices we've bound message + status listeners to. Avoids duplicate
     *  registration when a status callback re-fires for a device we already
     *  saw. */
    private val registeredDevices = ConcurrentHashMap<Long, IQDevice>()
    /** Rung when a device registers, so an idle publish loop sends at once. */
    private val deviceAdded = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    /** Per-device send backpressure: a device stays "busy until" this ms
     *  timestamp while a sendMessage is in flight. While busy we SKIP it and let
     *  the next publish tick deliver a fresher frame, so the CIQ outbound queue
     *  never backs up into unbounded latency (issue #14). */
    private val sendBusyUntilMs = ConcurrentHashMap<Long, Long>()

    /** Per-device STATE sequence tracking for the end-to-end backlog cap.
     *  [lastSentSeq] is the seq we stamped on the most recent STATE frame sent
     *  to a device; [lastAckedSeq] is the highest seq that device has echoed
     *  back on its ALIVE. When their difference reaches [MAX_INFLIGHT] we stop
     *  publishing to that device until it catches up, so Connect Mobile can't
     *  buffer an unbounded backlog. Sync-free: the watch just echoes our own
     *  number, so a seq reset on reconnect self-corrects (see [handleIncoming]). */
    private val lastSentSeq = ConcurrentHashMap<Long, Int>()
    private val lastAckedSeq = ConcurrentHashMap<Long, Int>()

    /** True once a device has echoed a seq on its ALIVE, proving its watch
     *  build understands pacing. Until then the backlog cap stays off so an
     *  older watch (which never echoes) can't stall behind an uncleared cap. */
    private val watchSupportsSeq = ConcurrentHashMap<Long, Boolean>()

    @Volatile private var sdkReady = false
    @Volatile private var started = false

    /**
     * Names of currently-paired Garmin devices that have the EUC Planet
     * Connect IQ app installed. Surfaces in the Settings UI's "Paired
     * devices" card alongside the Wear OS list, so the rider sees the full
     * picture of what watches are receiving the dial right now.
     */
    private val _pairedDevices = kotlinx.coroutines.flow.MutableStateFlow<List<String>>(emptyList())
    val pairedDevices: kotlinx.coroutines.flow.StateFlow<List<String>> = _pairedDevices

    /**
     * Names of paired watches whose dial can't draw the clock (the Instinct's
     * lens window covers its spot). Each watch app says so in the info line it
     * sends at launch; Settings shows "Not available on <name>" under Clock.
     */
    private val _clockUnsupported = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())
    val clockUnsupported: kotlinx.coroutines.flow.StateFlow<Set<String>> = _clockUnsupported

    /**
     * Send-side delivery rate in Hz per device, sampled once a second and
     * exponentially smoothed (alpha 0.25), so the Settings UI shows ~1 Hz
     * on the CIQ transport (which the SDK rate-caps near 1 Hz regardless
     * of how often we call sendMessage). The Live/Idle indicator does NOT
     * read from this, it reads from [lastSuccessAtMs] below.
     */
    private val deliveredCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val _deliveryRateHz = kotlinx.coroutines.flow.MutableStateFlow(0.0)
    val deliveryRateHz: kotlinx.coroutines.flow.StateFlow<Double> = _deliveryRateHz

    /**
     * Timestamp of the last ALIVE heartbeat received from the watch (ms
     * since epoch). Drives the Settings UI's Live/Idle badge through
     * [com.eried.eucplanet.data.model.PairedSurface.GARMIN_LIVE_WINDOW_MS]:
     * the watch heartbeats every 1.5 s but skips beats while a transmit is
     * outstanding, so the window is sized for that gap, not for one beat.
     *
     * Intentionally NOT updated from sendMessage success callbacks: in
     * TETHERED mode (and occasionally in WIRELESS too) the SDK returns
     * SUCCESS for writes into a half-dead local socket, producing a
     * permanently-green Live badge even when the watch has stopped
     * receiving. Watch-side ALIVE acks are the only end-to-end proof.
     */
    private val _lastSuccessAtMs = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val lastSuccessAtMs: kotlinx.coroutines.flow.StateFlow<Long> = _lastSuccessAtMs

    fun start() {
        if (started) return
        started = true
        Log.i(TAG, "Garmin bridge starting (publish follows garminReportIntervalMs)")

        // Async init. autoUI=false: we never want the SDK to pop its own
        // dialogs (install Connect, switch app, etc.) at host-app launch; if
        // a Garmin device isn't reachable the bridge stays dormant.
        try {
            connectIQ.initialize(context, /* autoUi = */ false, object : ConnectIQ.ConnectIQListener {
                override fun onSdkReady() {
                    sdkReady = true
                    Log.i(TAG, "Connect IQ SDK ready")
                    bindKnownDevices()
                    // Only with the app on screen. Android also starts the
                    // process with no screen (an upload job, a reboot), and the
                    // ping opens the app on the rider's watch: it did that out
                    // of nowhere. Opening the phone app pings from onResume.
                    if (com.eried.eucplanet.util.AppForeground.isForeground.value) pingWatchToWake()
                }

                override fun onInitializeError(status: ConnectIQ.IQSdkErrorStatus) {
                    Log.w(TAG, "Connect IQ init failed: $status")
                    // SERVICE_UNAVAILABLE typically means Garmin Connect Mobile
                    // isn't installed. The user can install it later and we'll
                    // pick up devices on the next host-app launch.
                }

                override fun onSdkShutDown() {
                    sdkReady = false
                    Log.i(TAG, "Connect IQ SDK shut down")
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "Connect IQ init threw: ${t.message}")
            return
        }

        // Delivery-rate poller. Samples the per-second tally once a
        // second, then exponentially smooths it (alpha=0.25, ~4-sec
        // effective window) so the displayed Hz doesn't flicker 0/1/0/1
        // against the SDK's exactly-1-Hz wire rate. Divides by paired-
        // device count so the value reads as "Hz per device", not total
        // across paired Garmins.
        scope.launch {
            val alpha = 0.25
            while (true) {
                delay(1_000L)
                if (registeredDevices.isEmpty()) {
                    deliveredCount.set(0)
                    _deliveryRateHz.value = 0.0
                    delay(NO_DEVICE_TICK_MS - 1_000L)
                    continue
                }
                val count = deliveredCount.getAndSet(0)
                val devices = registeredDevices.size.coerceAtLeast(1)
                val instant = count.toDouble() / devices
                val prev = _deliveryRateHz.value
                _deliveryRateHz.value = alpha * instant + (1 - alpha) * prev
            }
        }

        // Publishing loop runs independent of sdkReady so the moment a device
        // connects it gets fresh state (sendToAll is a no-op until then).
        scope.launch {
            while (true) {
                // Nothing to send to; publish() would return at once anyway.
                if (registeredDevices.isEmpty()) {
                    kotlinx.coroutines.withTimeoutOrNull(NO_DEVICE_TICK_MS) { deviceAdded.receive() }
                    continue
                }
                try {
                    val s = settingsRepository.currentOrLoad()
                    val effTilt = if (wheelRepository.safetySpeedActive.value)
                        s.safetyTiltbackKmh else s.tiltbackSpeedKmh
                    val gaugeMax = (((effTilt / 10f).toInt() + 1) * 10f).coerceAtLeast(30f)
                    publish(
                        data = wheelRepository.wheelData.value,
                        state = wheelRepository.connectionState.value,
                        name = wheelRepository.modelName.value,
                        maxSpeed = gaugeMax,
                        settings = s
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "publish loop error", e)
                }
                // Rider-configured Garmin report interval, floored at the CIQ
                // channel's ~1 Hz ceiling (PUBLISH_INTERVAL_MS): faster only
                // floods the outbound queue (issue #14). The rider can still
                // publish slower to save battery.
                // Congestion backoff. The watch suppresses its ALIVE heartbeat
                // while a transmit is outstanding, so a link that has gone
                // quiet is one that is STRUGGLING, not one that wants more
                // traffic. Publishing at full rate into it just deepens the
                // outbound queue and the dial falls further behind. Slow down
                // while it is quiet so the queue drains; the first ALIVE back
                // restores the rider's configured rate immediately. The cap in
                // sendToAll bounds how far ahead we get, this bounds how
                // hard we push while the watch is not answering.
                val baseIntervalMs = settingsRepository.currentOrLoad().garminReportIntervalMs.toLong()
                    .coerceAtLeast(PUBLISH_INTERVAL_MS)
                val lastAckMs = _lastSuccessAtMs.value
                val quietMs = if (lastAckMs == 0L) 0L
                    else System.currentTimeMillis() - lastAckMs
                val backoff = when {
                    quietMs > 15_000L -> 4L
                    quietMs > 6_000L -> 2L
                    else -> 1L
                }
                delay(baseIntervalMs * backoff)
            }
        }

        // Ack watchdog. The CIQ TETHERED transport, and occasionally the
        // WIRELESS one when Connect Mobile is sluggish, keeps reporting
        // sendMessage SUCCESS into a half-dead socket. If we've heard at
        // least one ALIVE before but nothing for 30 s while we're still
        // pushing frames, the chain has gone silent and the transport
        // needs to be rebuilt so a fresh socket can land.
        scope.launch {
            while (true) {
                delay(5_000L)
                val lastAck = _lastSuccessAtMs.value
                if (lastAck == 0L) continue // never connected yet
                val sinceAck = System.currentTimeMillis() - lastAck
                // NOTE: there is deliberately NO timer-based pacing-window
                // reopen here. A blind "silent for 30 s, so release the cap"
                // rule cannot tell a watch that is GONE from a watch that is
                // merely SLOW, and the watch stops sending ALIVE while a
                // transmit is outstanding (Bridge.mc: the heartbeat skips its
                // tick while _txBusy), so congestion looks exactly like death.
                // Releasing the cap then pushes more frames into an already
                // backed-up link: the queue deepens, updates arrive later, the
                // watch shows Disconnected, and the cycle repeats with a
                // growing delay (field report 2026-09-02). A genuinely
                // restarted watch is already handled precisely, and without
                // guessing, by the WATCH_INFO and seq-regression reopens.
                // Only rebuild the transport on the TETHERED dev path, where a
                // half-dead local socket genuinely needs a fresh one. On real
                // devices (WIRELESS) the watch's ALIVE ack is unreliable by
                // nature, and shutting down + re-initializing the whole CIQ SDK
                // every 30 s tears down a perfectly good phone->watch link,
                // which is itself a cause of the frozen/stale dial. Connect
                // Mobile manages WIRELESS reconnection on its own.
                if (sinceAck > 30_000L && sdkReady && registeredDevices.isNotEmpty() &&
                    connectType == ConnectIQ.IQConnectType.TETHERED
                ) {
                    Log.w(TAG, "no watch ack for ${sinceAck}ms, resetting CIQ transport (tethered)")
                    resetTransport()
                }
            }
        }
    }

    /** Forget one device's pacing state so the next publish tick sends
     *  again from seq 1. The MAX_INFLIGHT cap can only be released by acks,
     *  and a watch that restarted (or lost the link) has nothing to ack, so
     *  without this the cap is a one-way door. Cheap and safe: the cap
     *  re-arms after five frames if the watch really is gone. */
    private fun reopenPacingWindow(id: Long) {
        lastSentSeq[id] = 0
        lastAckedSeq[id] = 0
        sendBusyUntilMs[id] = 0L
    }

    /** Tear down all device registrations + the CIQ SDK instance, then
     *  re-initialize. Called from the ack watchdog when the watch has
     *  gone silent for too long while we were still sending. */
    private fun resetTransport() {
        try {
            for (device in registeredDevices.values) {
                runCatching { connectIQ.unregisterForDeviceEvents(device) }
                runCatching { connectIQ.unregisterForApplicationEvents(device, app) }
            }
            registeredDevices.clear()
            sendBusyUntilMs.clear()
            lastSentSeq.clear()
            lastAckedSeq.clear()
            watchSupportsSeq.clear()
            _pairedDevices.value = emptyList()
            _clockUnsupported.value = emptySet()
            runCatching { connectIQ.shutdown(context) }
        } catch (e: Exception) {
            Log.w(TAG, "transport reset (shutdown) failed", e)
        }
        sdkReady = false
        try {
            connectIQ.initialize(context, /* autoUi = */ false, object : ConnectIQ.ConnectIQListener {
                override fun onSdkReady() {
                    sdkReady = true
                    Log.i(TAG, "Connect IQ SDK re-ready after reset")
                    bindKnownDevices()
                }
                override fun onInitializeError(status: ConnectIQ.IQSdkErrorStatus) {
                    Log.w(TAG, "CIQ re-init failed: $status")
                }
                override fun onSdkShutDown() {
                    sdkReady = false
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "transport reset (init) threw: ${t.message}")
        }
    }

    /** Walks `knownDevices`, binds status + message listeners. CIQ requires
     *  the device to be registered before either side can exchange events. */
    private fun bindKnownDevices() {
        val devices = try { connectIQ.knownDevices ?: emptyList() } catch (e: Exception) {
            Log.w(TAG, "knownDevices failed: ${e.message}")
            return
        }
        Log.i(TAG, "known Garmin devices: ${devices.size}")
        devices.forEach(::bindDevice)
    }

    private fun bindDevice(device: IQDevice) {
        if (registeredDevices.putIfAbsent(device.deviceIdentifier, device) != null) return
        deviceAdded.trySend(Unit)
        try {
            connectIQ.registerForDeviceEvents(device) { _, status ->
                Log.d(TAG, "device ${device.friendlyName} status=$status")
                refreshPairedDevices()
            }
            connectIQ.registerForAppEvents(device, app) { _, _, message, _ ->
                handleIncoming(device, message)
            }
            refreshPairedDevices()
        } catch (e: InvalidStateException) {
            Log.w(TAG, "register failed on ${device.friendlyName}: SDK not ready")
        } catch (e: Exception) {
            Log.w(TAG, "register failed on ${device.friendlyName}", e)
        }
    }

    /** Recompute the public [pairedDevices] list. Cheap; called from device
     *  status callbacks and on initial bind so the Settings UI's card
     *  reflects connect/disconnect events without polling. */
    private fun refreshPairedDevices() {
        val names = registeredDevices.values.map { it.friendlyName ?: "Garmin device" }
        if (names != _pairedDevices.value) {
            _pairedDevices.value = names
        }
    }

    /** Routes one inbound message from a watch into the same code paths the
     *  Wear OS bridge uses. The watch sends a `Dictionary{"cmd": <intent>}`. */
    private fun handleIncoming(device: IQDevice, message: List<Any>) {
        // CIQ delivers the payload as a single-element list when the watch
        // calls `Communications.transmit(payload)`. Defensive: tolerate both
        // shapes (dict-wrapped, or a raw string for an older watch build).
        val raw = message.firstOrNull() ?: return
        val cmd = when (raw) {
            is Map<*, *> -> raw[GarminControl.PAYLOAD_KEY]?.toString()
            is String -> raw
            else -> null
        } ?: return

        // ALIVE heartbeats are noisy; don't pollute logs every 5 s with them.
        if (cmd != GarminControl.ALIVE) {
            Log.i(TAG, "control from Garmin ${device.friendlyName}: $cmd")
        }
        when {
            cmd == GarminControl.ALIVE -> {
                // End-to-end proof the watch app received our last frames.
                // Drives the Live badge + the transport-reset watchdog.
                _lastSuccessAtMs.value = System.currentTimeMillis()
                // The watch echoes the last STATE seq it received in a "sq"
                // field. Its presence also proves this watch build supports
                // pacing; an older watch omits it, so we leave the backlog cap
                // disabled for it and fall back to plain send pacing. Clamp to
                // what we've actually sent (a seq reset on reconnect can leave
                // the watch echoing an old, higher number), then keep it
                // monotonic within the session.
                val echoed = (raw as? Map<*, *>)?.get(GarminKeys.SEQ)
                val echoedInt = when (echoed) {
                    is Number -> echoed.toInt()
                    is String -> echoed.toIntOrNull()
                    else -> null
                }
                if (echoedInt != null) {
                    val id = device.deviceIdentifier
                    watchSupportsSeq[id] = true
                    val sent = lastSentSeq[id] ?: 0
                    val prev = (lastAckedSeq[id] ?: 0).coerceAtMost(sent)
                    if (echoedInt < prev - MAX_INFLIGHT) {
                        // A seq far BELOW the last ack is not a late ack, it is
                        // a watch that restarted with a fresh counter. The old
                        // monotonic max kept the stale high ack, the window
                        // stayed "full", the phone never sent again, and the
                        // watch could never ack its way out: the "watch shows
                        // Disconnected until the PHONE app restarts" deadlock
                        // (2026-08-29 field log, three watch restarts ignored).
                        Log.i(TAG, "watch seq reset ($prev -> $echoedInt); reopening pacing window")
                        reopenPacingWindow(id)
                    } else {
                        val clamped = echoedInt.coerceIn(0, sent)
                        lastAckedSeq[id] = maxOf(prev, clamped)
                    }
                }
            }
            cmd == GarminControl.HORN -> wheelRepository.sendHorn()
            cmd == GarminControl.LIGHT_ON || cmd == GarminControl.LIGHT_OFF -> {
                // The same path as the dashboard and Flic light buttons: auto-lights
                // steps aside for the session instead of switching it straight back.
                flicManager.dispatchActionByName("LIGHT_TOGGLE")
            }
            cmd.startsWith(GarminControl.ACTION_PREFIX) ->
                flicManager.dispatchActionByName(cmd.removePrefix(GarminControl.ACTION_PREFIX))
            cmd.startsWith(GarminControl.DEBUG_PREFIX) -> {
                // Input-event report (only sent while Service Mode records).
                // The Service Mode Filter tab surfaces these via this note.
                val ev = cmd.removePrefix(GarminControl.DEBUG_PREFIX)
                com.eried.eucplanet.diagnostics.DiagnosticsLogger.note("garmin input: $ev")
            }
            cmd.startsWith(GarminControl.WATCH_INFO_PREFIX) -> {
                val info = cmd.removePrefix(GarminControl.WATCH_INFO_PREFIX)
                Log.i(TAG, "Garmin watch info: $info")
                com.eried.eucplanet.diagnostics.DiagnosticsLogger.info("garmin: $info")
                val name = device.friendlyName ?: "Garmin device"
                // Missing field (an older watch app) counts as able to show it.
                _clockUnsupported.value =
                    if (com.eried.eucplanet.watch.WatchInfo.clockSupported(info) == false) {
                        _clockUnsupported.value + name
                    } else {
                        _clockUnsupported.value - name
                    }
                // The watch sends its info immediately on start, so treat
                // this as the first "Live" signal too, saves the user
                // staring at "Idle" for the first 5 s while the heartbeat
                // timer warms up.
                _lastSuccessAtMs.value = System.currentTimeMillis()
                // It is also the one unambiguous "the watch app just
                // (re)started" signal: its seq counter is at zero now, so any
                // pacing window carried over from the previous run is a lie
                // that would hold every frame back forever. Start clean.
                reopenPacingWindow(device.deviceIdentifier)
            }
            else -> Log.w(TAG, "unknown Garmin control: $cmd")
        }
    }

    fun pingWatchToWake() {
        scope.launch {
            try {
                if (!sdkReady) return@launch
                val settings = settingsRepository.get()
                if (!settings.watchAutoStart) return@launch
                // Actually LAUNCH a closed watch app, then nudge it. The old
                // "Garmin doesn't allow phone apps to auto-launch the companion"
                // copy was wrong: openApplication() does exactly this.
                // sendKindToAll only reaches an ALREADY-open app, which is why
                // riders previously had to open it by hand at the start of a ride.
                openWatchApp()
                sendKindToAll(GarminKeys.KIND_WAKE)
            } catch (e: Exception) {
                Log.d(TAG, "Garmin wake skipped: ${e.message}")
            }
        }
    }

    /**
     * Bring the EUC Planet watch app to the foreground on every paired Garmin
     * so telemetry flows without the rider opening it by hand.
     *
     * The FIRST call surfaces a one-time "Launch EUC Planet?" prompt on the
     * watch (Just This Once / Always / No); once the rider taps "Always",
     * later calls open it silently, the same behaviour as other apps that
     * "auto-launch" their Connect IQ companion. Gated identically to
     * [pingWatchToWake] (sdkReady + watchAutoStart), and safe to call on every
     * resume: an already-open app simply reports APP_IS_ALREADY_RUNNING with no
     * further prompt, so there is no repeated-dialog storm.
     */
    private fun openWatchApp() {
        for (device in registeredDevices.values) {
            try {
                connectIQ.openApplication(device, app, object : ConnectIQ.IQOpenApplicationListener {
                    override fun onOpenApplicationResponse(
                        d: IQDevice,
                        a: IQApp,
                        status: ConnectIQ.IQOpenApplicationStatus
                    ) {
                        when (status) {
                            ConnectIQ.IQOpenApplicationStatus.APP_IS_ALREADY_RUNNING ->
                                Log.d(TAG, "watch app already running on ${d.friendlyName}")
                            ConnectIQ.IQOpenApplicationStatus.PROMPT_SHOWN_ON_DEVICE ->
                                Log.i(TAG, "launch prompt shown on ${d.friendlyName}")
                            ConnectIQ.IQOpenApplicationStatus.PROMPT_NOT_SHOWN_ON_DEVICE ->
                                Log.d(TAG, "launch reached ${d.friendlyName} but no prompt (busy)")
                            ConnectIQ.IQOpenApplicationStatus.APP_IS_NOT_INSTALLED ->
                                Log.w(TAG, "watch app not installed on ${d.friendlyName}")
                            else ->
                                Log.w(TAG, "openApplication failed on ${d.friendlyName}: $status")
                        }
                    }
                })
            } catch (e: InvalidStateException) {
                sdkReady = false
                return
            } catch (e: ServiceUnavailableException) {
                Log.d(TAG, "openApplication on ${device.friendlyName}: Connect Mobile gone")
            } catch (e: Exception) {
                Log.w(TAG, "openApplication on ${device.friendlyName} failed", e)
            }
        }
    }

    fun sendCloseToWatchBlocking() {
        try {
            if (!sdkReady) return
            val devices = registeredDevices.values.toList()
            if (devices.isEmpty()) return
            val payload = HashMap<String, Any>(1).apply { put(GarminKeys.KIND, GarminKeys.KIND_QUIT) }
            // Actually BLOCK until the SDK confirms the QUIT left the phone (or a
            // short cap elapses). stopEverything() kills our process right after
            // calling this, so the old fire-and-forget sendMessage was torn down
            // before Connect Mobile transmitted it, the watch app never received
            // the quit and stayed open. Mirrors WearBridge.sendCloseToWatchBlocking's
            // Tasks.await(); runs on a background dispatcher so it never blocks UI.
            val latch = java.util.concurrent.CountDownLatch(devices.size)
            for (device in devices) {
                try {
                    connectIQ.sendMessage(device, app, payload) { _, _, status ->
                        Log.d(TAG, "Garmin close to ${device.friendlyName}: $status")
                        latch.countDown()
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "Garmin close to ${device.friendlyName} failed: ${e.message}")
                    latch.countDown()
                }
            }
            latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
            Log.i(TAG, "Garmin close sent to ${devices.size} device(s)")
        } catch (e: Exception) {
            Log.d(TAG, "Garmin close skipped: ${e.message}")
        }
    }

    fun publishFarewell() {
        if (!started || !sdkReady) return
        try {
            val s = runBlocking { settingsRepository.get() }
            // Run the actual send OFF the caller's thread. WheelService.onDestroy
            // calls this on the main thread, and in TETHERED mode
            // connectIQ.sendMessage does a synchronous socket write -- which
            // throws NetworkOnMainThreadException there, so the farewell never
            // went out. (WIRELESS sends are async, so this only bit the
            // emulator/simulator path.) A bounded join keeps the farewell
            // ordered before onDestroy's process kill.
            val t = Thread {
                try {
                    publish(
                        data = com.eried.eucplanet.data.model.WheelData(),
                        state = ConnectionState.DISCONNECTED,
                        name = wheelRepository.modelName.value,
                        maxSpeed = 30f,
                        settings = s,
                        // One-shot goodbye: bypass the backlog cap so it lands
                        // even if we were paused waiting on the watch's ack.
                        paced = false
                    )
                } catch (e: Exception) {
                    Log.d(TAG, "farewell publish skipped: ${e.message}")
                }
            }
            t.start()
            t.join(800)
        } catch (e: Exception) {
            Log.d(TAG, "farewell publish skipped: ${e.message}")
        }
    }

    /**
     * An alarm's watch buzz. The dial has handled [GarminKeys.KIND_VIBRATE]
     * all along, but nothing on the phone sent it, so a Garmin-only rider's
     * "vibrate the watch" alarms never buzzed.
     */
    fun vibrate(durationMs: Int) {
        if (!sdkReady || registeredDevices.isEmpty()) return
        sendToAll(
            hashMapOf<String, Any>(
                GarminKeys.KIND to GarminKeys.KIND_VIBRATE,
                GarminKeys.VIBRATE_MS to durationMs,
            )
        )
    }

    private fun sendKindToAll(kind: String) {
        val payload = HashMap<String, Any>(1).apply { put(GarminKeys.KIND, kind) }
        sendToAll(payload)
    }

    private fun publish(
        data: com.eried.eucplanet.data.model.WheelData,
        state: ConnectionState,
        name: String?,
        maxSpeed: Float,
        settings: AppSettings,
        // Telemetry stream: paced + backlog-capped. The disconnect farewell
        // passes false so it can't be dropped by the cap.
        paced: Boolean = true
    ) {
        if (!sdkReady || registeredDevices.isEmpty()) return
        val payload = encodeSnapshot(data, state, name, maxSpeed, settings)
        sendToAll(payload, paced)
    }

    /**
     * @param paced true for the STATE telemetry stream: each frame is stamped
     * with a per-device seq, skipped while a prior send hasn't returned, and
     * held back once we're [MAX_INFLIGHT] frames ahead of the watch's echoed
     * ack. false for one-off control frames (wake/quit/vibrate/farewell), which
     * always go so the cap can never swallow them.
     */
    private fun sendToAll(payload: Map<String, Any>, paced: Boolean = false) {
        val now = System.currentTimeMillis()
        for (device in registeredDevices.values) {
            val id = device.deviceIdentifier
            val outgoing: Map<String, Any>
            var stampedSeq = -1
            if (paced) {
                // Don't stack a second sendMessage on one whose callback hasn't
                // landed (its timeout frees a lost callback).
                if (now < (sendBusyUntilMs[id] ?: 0L)) continue
                // End-to-end cap: stop once we're MAX_INFLIGHT ahead of the
                // watch's last echoed seq, so Connect Mobile can't build an
                // unbounded backlog (the stale-by-a-minute dial, #14). Only once
                // the watch has proven it echoes seqs - otherwise an older watch
                // would stall behind a cap it can never advance.
                val sent = lastSentSeq[id] ?: 0
                val acked = lastAckedSeq[id] ?: 0
                if (watchSupportsSeq[id] == true && sent - acked >= MAX_INFLIGHT) continue
                stampedSeq = sent + 1
                lastSentSeq[id] = stampedSeq
                sendBusyUntilMs[id] = now + SEND_TIMEOUT_MS
                outgoing = HashMap(payload).apply { put(GarminKeys.SEQ, stampedSeq) }
            } else {
                outgoing = payload
            }
            try {
                connectIQ.sendMessage(device, app, outgoing) { _, _, status ->
                    if (paced) sendBusyUntilMs[id] = 0L // free for the freshest frame
                    if (status == ConnectIQ.IQMessageStatus.SUCCESS) {
                        // Counts send-side attempts only; the Hz badge uses this
                        // to show "what we're pushing". End-to-end delivery is
                        // reflected by [_lastSuccessAtMs], updated only on ALIVE.
                        deliveredCount.incrementAndGet()
                    } else {
                        Log.d(TAG, "send to ${device.friendlyName}: $status")
                    }
                }
            } catch (e: InvalidStateException) {
                if (paced) { sendBusyUntilMs[id] = 0L; lastSentSeq[id] = stampedSeq - 1 }
                sdkReady = false
                return
            } catch (e: ServiceUnavailableException) {
                if (paced) { sendBusyUntilMs[id] = 0L; lastSentSeq[id] = stampedSeq - 1 }
                Log.d(TAG, "send to ${device.friendlyName}: Connect Mobile gone")
            } catch (e: Exception) {
                if (paced) { sendBusyUntilMs[id] = 0L; lastSentSeq[id] = stampedSeq - 1 }
                Log.w(TAG, "send to ${device.friendlyName} failed", e)
            }
        }
    }

    private fun encodeSnapshot(
        data: com.eried.eucplanet.data.model.WheelData,
        state: ConnectionState,
        name: String?,
        maxSpeed: Float,
        settings: AppSettings
    ): Map<String, Any> {
        val nav = navigationEngine.navState.value
        val navShow = nav.active && !nav.minimized && nav.cueVisible && settings.watchShowNavigation
        val gps = computeGpsExtraSpeed(settings)
        val speedUnit = com.eried.eucplanet.util.Units.effectiveSpeedUnit(settings)
        val distanceUnit = com.eried.eucplanet.util.Units.effectiveDistanceUnit(settings)
        val tempUnit = com.eried.eucplanet.util.Units.effectiveTempUnit(settings)

        return buildMap {
            put(GarminKeys.KIND, GarminKeys.KIND_STATE)
            put(GarminKeys.CONNECTED, state == ConnectionState.CONNECTED)
            put(GarminKeys.WHEEL_NAME, name ?: "")
            put(GarminKeys.SPEED, data.speed * cheatState.speedDisplayMultiplier.value)
            put(GarminKeys.BATTERY, data.batteryPercent)
            put(GarminKeys.PHONE_BATT, readPhoneBatteryPercent())
            put(GarminKeys.VOLTAGE, data.voltage)
            put(GarminKeys.CURRENT, data.current)
            put(GarminKeys.PWM, data.pwm)
            put(GarminKeys.TEMP, data.maxTemperature)
            put(GarminKeys.TRIP_KM, data.tripDistance)
            put(GarminKeys.TORQUE, data.torque)
            put(GarminKeys.LIGHT_ON, data.lightOn)
            put(GarminKeys.MAX_SPEED, maxSpeed)
            put(GarminKeys.HAS_HORN, true)
            put(GarminKeys.HAS_LIGHT, true)
            put(GarminKeys.UNIT_SPEED, speedUnit)
            put(GarminKeys.UNIT_DISTANCE, distanceUnit)
            put(GarminKeys.UNIT_TEMP, tempUnit)
            put(GarminKeys.IMPERIAL, speedUnit == "mph")
            // Active theme primary as "#AARRGGBB" (forward-compat; the Garmin
            // watch app does not paint with the accent yet).
            put(
                GarminKeys.ACCENT,
                com.eried.eucplanet.ui.theme.ThemeAccent.primaryArgb(
                    themeController.activeColors.value
                )
            )
            put(GarminKeys.OPT_KEEP_ON, settings.watchKeepScreenOn)
            put(GarminKeys.OPT_SHOW_WHEEL_BATT, settings.watchShowWheelBattery)
            put(GarminKeys.OPT_SHOW_PHONE_BATT, settings.watchShowPhoneBattery)
            put(GarminKeys.OPT_SHOW_WATCH_BATT, settings.watchShowWatchBattery)
            put(GarminKeys.OPT_PWM_DISPLAY, settings.watchPwmDisplay)
            put(GarminKeys.OPT_SHOW_SPEED_UNIT, settings.watchShowSpeedUnit)
            put(GarminKeys.OPT_SHOW_CLOCK, settings.watchShowClock)
            put(GarminKeys.OPT_PRIORITIZE_PWM, settings.watchPrioritizePwm)
            put(GarminKeys.OPT_DIAL_ROTATION, settings.watchDialRotationDeg)
            put(GarminKeys.OPT_GAUGE_BAND, settings.showGaugeColorBand)
            put(GarminKeys.OPT_GAUGE_ORANGE, settings.gaugeOrangeThresholdPct)
            put(GarminKeys.OPT_GAUGE_RED, settings.gaugeRedThresholdPct)
            put(GarminKeys.OPT_CLOSE_ON_EXIT, settings.watchCloseOnExit)
            put(GarminKeys.STEM1_CLICK, settings.watchStem1Click)
            put(GarminKeys.STEM1_HOLD, settings.watchStem1Hold)
            put(GarminKeys.STEM2_CLICK, settings.watchStem2Click)
            put(GarminKeys.STEM3_CLICK, settings.watchStem3Click)
            put(GarminKeys.STEM2_HOLD, settings.watchStem2Hold)
            put(GarminKeys.SCREEN1_CLICK, settings.watchScreen1Click)
            put(GarminKeys.SCREEN1_HOLD, settings.watchScreen1Hold)
            put(GarminKeys.SCREEN2_CLICK, settings.watchScreen2Click)
            put(GarminKeys.SCREEN2_HOLD, settings.watchScreen2Hold)
            put(GarminKeys.HAPTIC_ON_ACTION, settings.watchHapticOnAction)
            // Watch reports its input events back only while Service Mode is
            // recording. One boolean per frame; older watch builds ignore it.
            put(GarminKeys.DIAG, com.eried.eucplanet.diagnostics.DiagnosticsLogger.enabled.value)
            // CIQ Dictionary doesn't accept NaN; use a sentinel and a boolean flag.
            put(GarminKeys.GPS_SPEED, gps?.first ?: -1f)
            put(GarminKeys.GPS_SOURCE, gps?.second ?: "")
            put(GarminKeys.NAV_ACTIVE, navShow)
            put(GarminKeys.NAV_ANGLE, nav.arrowAngleDeg())
            put(GarminKeys.NAV_PRIMARY, nav.primaryText)
            put(GarminKeys.NAV_DISTANCE, nav.distanceText)
            put(GarminKeys.NAV_ARRIVED, nav.arrived)
            put(GarminKeys.TIMESTAMP, System.currentTimeMillis())
        }
    }

    /** Mirror of [com.eried.eucplanet.wear.WearBridge.computeGpsExtraSpeed].
     *  Keep in sync if either changes, the watch dial mirrors the phone
     *  dashboard's gpsExtraSpeed indicator for parity with the Wear OS dial. */
    private fun computeGpsExtraSpeed(settings: AppSettings): Pair<Float, String>? {
        if (!settings.gpsShowOnDashboard) return null
        val externalSample = externalGpsRepository.currentSample.value
        val location = tripRepository.currentLocation.value
        val externalFresh = externalSample != null &&
            System.currentTimeMillis() - externalSample.timestamp < 5_000L
        return when {
            settings.gpsPrioritizeExternal && externalFresh ->
                externalSample!!.speedKmh to "EXTERNAL"
            location != null && location.hasSpeed() ->
                (location.speed * 3.6f) to "PHONE"
            !settings.gpsPrioritizeExternal && externalFresh ->
                externalSample!!.speedKmh to "EXTERNAL"
            else -> null
        }
    }

    private fun readPhoneBatteryPercent(): Int {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.let { lvl ->
            if (lvl in 0..100) return lvl
        }
        val intent: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else 0
    }
}
