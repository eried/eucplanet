package com.eried.eucplanet.ble

import com.eried.eucplanet.ble.virtual.VirtualWheel
import com.eried.eucplanet.platform.System
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The parts of the wheel link both phones run the same way, free of the
 * Bluetooth stack: picking the adapter by the services a wheel shows, the
 * write drain over [BleWriteQueue], the virtual wheel session and the
 * "connected but no telemetry" watchdog. Android's BleConnectionManager and
 * the iPhone's IosWheelLink keep the radio itself: callbacks, threads, MTU,
 * the subscribe timeout, RSSI, the reconnect hunt and state restoration.
 */
object WheelLinkCore {
    /**
     * No frame at all this long after going CONNECTED: the wheel took the
     * link and acked the writes but never started streaming (a fast power
     * cycle, a cold boot before the wheel is ready). Generous so a
     * slow-to-stream wheel (KingSong nudge, V8S cold boot whose heartbeat
     * frames already count as data) never trips it; any frame keeps the link.
     */
    const val NO_DATA_TIMEOUT_MS = 15_000L

    /**
     * Backstop for a write-response that never arrives. Generous on purpose:
     * the callback is the pacing, this only catches a lost one.
     */
    const val WRITE_ACK_TIMEOUT_MS = 1_500L

    /** The same backstop on a no-response profile, where the callback is a courtesy. */
    const val WRITE_ACK_NO_RESPONSE_MS = 200L

    /** How long to wait for the notify subscribe to be confirmed before connecting anyway. */
    const val CCCD_CONFIRM_TIMEOUT_MS = 4_000L

    /** A virtual wheel's pause before INITIALIZING and again before CONNECTED, so the UI animates. */
    const val VIRTUAL_STEP_MS = 150L

    /** How often a virtual wheel is asked for pushed frames. */
    const val VIRTUAL_TICK_MS = 100L

    /**
     * The adapter's profile for a wheel showing [discovered] services. When
     * the name-picked adapter's service is missing, [onMissing] hears which
     * profile was missing (for the log, before anything changes) and the
     * adapter is asked to re-route by the services; [ServiceRoute.found]
     * says whether the final profile's service is really there.
     */
    fun routeByServices(
        adapter: WheelAdapter,
        discovered: Set<Uuid>,
        name: String?,
        onMissing: (BleProfile) -> Unit = {},
    ): ServiceRoute {
        val first = adapter.bleProfile()
        if (first.serviceUuid in discovered) return ServiceRoute(first, rerouted = false, found = true)
        onMissing(first)
        if (!adapter.pickAdapterByDiscoveredServices(discovered, name)) {
            return ServiceRoute(first, rerouted = false, found = false)
        }
        val profile = adapter.bleProfile()
        return ServiceRoute(profile, rerouted = true, found = profile.serviceUuid in discovered)
    }

    /**
     * Sends whatever [port] has queued, one write at a time, for as long as
     * the caller's coroutine runs: a virtual wheel takes the write directly,
     * a real link gets the frame's pieces in order, each one retried per
     * [BleWriteQueue] policy. A piece that never went drops the rest of its
     * frame. [pause] is the wait between retries.
     */
    suspend fun <L : Any> drainWrites(
        port: WheelWritePort<L>,
        pause: suspend (Long) -> Unit = { delay(it) },
    ) {
        while (true) {
            val entry = port.take()
            if (entry == null) {
                port.awaitOffer()
                continue
            }
            val virtual = port.virtualWheel
            if (virtual != null) {
                for (resp in virtual.onWrite(entry.data)) port.emitVirtual(resp)
                continue
            }
            val link = port.frameLink()
            if (link == null) {
                if (port.stopWithoutLink) return
                continue
            }
            // One frame can be several writes on a profile with a write size
            // limit (InMotion V1). All of them go out before the next entry,
            // so the pieces of two frames never interleave.
            for (piece in port.profile().writePieces(entry.data)) {
                // A piece that never went leaves the wheel holding half a
                // frame. Sending the rest would only add a broken tail, so
                // drop it; the wheel resyncs on the next frame's header.
                if (!sendPiece(port, link, piece, entry.kind, entry.data.size, pause)) break
            }
        }
    }

    /**
     * One piece, retried while the stack refuses it, up to
     * [BleWriteQueue.maxAttempts]. False when it never went out, so the
     * caller drops the rest of the frame. [frameSize] is for the log.
     */
    suspend fun <L : Any> sendPiece(
        port: WheelWritePort<L>,
        link: L,
        piece: ByteArray,
        kind: BleWriteQueue.Kind,
        frameSize: Int,
        pause: suspend (Long) -> Unit = { delay(it) },
    ): Boolean {
        val maxAttempts = BleWriteQueue.maxAttempts(kind)
        for (attempt in 1..maxAttempts) {
            when (port.attempt(link, piece)) {
                WheelWriteOutcome.ACCEPTED -> return true
                WheelWriteOutcome.CONNECTION_LOST -> return false
                WheelWriteOutcome.REJECTED -> {
                    if (attempt == maxAttempts) {
                        // A poll giving up is routine; only a lost command is worth a line.
                        if (kind == BleWriteQueue.Kind.COMMAND) port.gaveUp(maxAttempts, frameSize)
                    } else {
                        pause(BleWriteQueue.retryDelayMs(attempt))
                    }
                }
            }
        }
        return false
    }
}

/** Which profile a wheel's services lead to; see [WheelLinkCore.routeByServices]. */
class ServiceRoute(val profile: BleProfile, val rerouted: Boolean, val found: Boolean)

/** What one attempt to hand a write to the stack did. */
enum class WheelWriteOutcome { ACCEPTED, REJECTED, CONNECTION_LOST }

/**
 * What the write drain needs from the platform link. [L] is whatever the
 * platform writes a frame on (Android reads its GATT handles per write and
 * uses Unit; the iPhone holds the peripheral and characteristic for the frame).
 */
interface WheelWritePort<L : Any> {
    /** The next write, commands first; null when idle. */
    fun take(): BleWriteQueue.Entry?

    /** Suspends until something new is offered. */
    suspend fun awaitOffer()

    /** The simulator taking writes in place of the radio, or null. */
    val virtualWheel: VirtualWheel?

    /** A simulator's reply, delivered as a notification. */
    fun emitVirtual(bytes: ByteArray)

    /** The link to write the next frame on, or null when there is none now. */
    fun frameLink(): L?

    /** Without a link: true ends the drain, false drops just this frame. */
    val stopWithoutLink: Boolean

    /** The profile that splits a frame into pieces. */
    fun profile(): BleProfile

    /**
     * Hands [piece] to the stack once. When the stack takes it, also waits
     * until the write is done (its ack, or the platform's pacing) before
     * returning [WheelWriteOutcome.ACCEPTED].
     */
    suspend fun attempt(link: L, piece: ByteArray): WheelWriteOutcome

    /** A command was refused [attempts] times and is dropped. */
    fun gaveUp(attempts: Int, frameSize: Int)
}

/**
 * The "connected but no telemetry" detector. A healthy wheel streams within
 * a second or two of CONNECTED; if nothing arrives in
 * [WheelLinkCore.NO_DATA_TIMEOUT_MS] the link is mute, so the platform tells
 * the rider once and lets the link go. No repair storm: retries never bring
 * such a wheel back and churn the Bluetooth stack.
 *
 * [after] runs a block after a delay on the platform's own scope.
 */
class NoDataWatchdog(
    private val clock: () -> Long,
    private val after: (Long, suspend () -> Unit) -> Unit,
) {
    /** When the wheel last sent anything. */
    @Volatile var lastDataMs = 0L
        private set

    /** When the current connection went CONNECTED. */
    @Volatile var connectedAtMs = 0L
        private set

    /** A frame arrived: the link is live. */
    fun frameArrived() {
        lastDataMs = clock()
    }

    /** The link went CONNECTED now; returns that time. */
    fun connected(): Long {
        connectedAtMs = clock()
        return connectedAtMs
    }

    /**
     * Checks back after the timeout: [onMute] runs only when [stillThisLink]
     * holds and no frame arrived since the latest [connected].
     */
    fun arm(stillThisLink: () -> Boolean, onMute: suspend () -> Unit) {
        after(WheelLinkCore.NO_DATA_TIMEOUT_MS) {
            if (stillThisLink() && lastDataMs < connectedAtMs) onMute()
        }
    }
}

/**
 * A virtual wheel coming up and running without the radio: INITIALIZING
 * after a short pause, the wheel's connect frames, CONNECTED after another,
 * and a tick every [WheelLinkCore.VIRTUAL_TICK_MS] for the frames push-only
 * wheels stream unasked. Runs on the platform's [scope].
 */
class VirtualWheelSession(
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    @Volatile private var tickJob: Job? = null

    /**
     * Starts [wheel]. [current] is the platform's active virtual wheel, read
     * on each tick (the ticks end once it is null); [emit] delivers a frame
     * as a notification.
     */
    fun start(
        wheel: VirtualWheel,
        current: () -> VirtualWheel?,
        emit: (ByteArray) -> Unit,
        onInitializing: () -> Unit,
        onConnected: () -> Unit,
    ) {
        scope.launch {
            pause(WheelLinkCore.VIRTUAL_STEP_MS)
            onInitializing()
            for (resp in wheel.onConnect()) emit(resp)
            pause(WheelLinkCore.VIRTUAL_STEP_MS)
            // CONNECTED last, so writes open after the connect frames went
            // through the adapter, as on a real wheel.
            onConnected()
        }
        tickJob?.cancel()
        val tickStart = clock()
        tickJob = scope.launch {
            while (true) {
                pause(WheelLinkCore.VIRTUAL_TICK_MS)
                val w = current() ?: break
                for (resp in w.onTick(clock() - tickStart)) emit(resp)
            }
        }
    }

    /** Stops the ticks. */
    fun stop() {
        tickJob?.cancel()
        tickJob = null
    }
}
