package com.eried.eucplanet.amazfit

import com.eried.eucplanet.platform.System
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile

/**
 * The bit of Amazfit bridge state that other parts of the app touch without
 * needing the bridge itself: the queue of one-shot events waiting for the
 * watch's next poll, and the record of when that watch last polled.
 *
 * Has no dependencies on purpose. The watch vibrator (which `AlarmEngine`
 * owns) queues vibrate hints here; routing it through the full bridge would
 * pull the action dispatch and friends into the alarm graph and risk a
 * dependency cycle.
 *
 * Thread-safe: the HTTP workers drain while app threads enqueue. The same on
 * both phones (the iPhone answers the Zepp app's polls too).
 */
class AmazfitInbox {
    private val lock = SynchronizedObject()
    private val events = ArrayDeque<Map<String, Any>>()
    private val pollCount = atomic(0)

    /** Epoch millis of the most recent `/state` poll, 0 before the first. */
    @Volatile var lastPollAtMs: Long = 0L
        private set

    /** Device name from the watch's `info:` message, empty until it arrives. */
    @Volatile var watchName: String = ""

    fun enqueue(event: Map<String, Any>) {
        synchronized(lock) { events.addLast(event) }
    }

    /**
     * Queues a vibrate hint only while a watch is polling, and never more than
     * [MAX_PENDING_VIBRATES] at once. Every alarm used to queue one whether a
     * watch was there or not: a rider without an Amazfit, or with the watch
     * app closed, built a backlog for the whole process, and the next time the
     * watch app opened it buzzed once per stale alarm.
     */
    fun offerVibrate(event: Map<String, Any>, nowMs: Long): Boolean {
        if (!hasPolledWithin(WATCH_PRESENT_MS, nowMs)) return false
        // Under the lock: the HTTP workers drain while an alarm offers.
        return synchronized(lock) {
            val waiting = events.count { it[AmazfitKeys.KIND] == AmazfitKeys.KIND_VIBRATE }
            if (waiting >= MAX_PENDING_VIBRATES) return@synchronized false
            events.addLast(event)
            true
        }
    }

    private companion object {
        /** A watch that polled this recently is there (it polls about every second). */
        const val WATCH_PRESENT_MS = 15_000L
        const val MAX_PENDING_VIBRATES = 2
    }

    /** Removes and returns every queued event, oldest first. */
    fun drainEvents(): List<Map<String, Any>> = synchronized(lock) {
        val out = events.toList()
        events.clear()
        out
    }

    fun notePoll(nowMs: Long) {
        lastPollAtMs = nowMs
        pollCount.incrementAndGet()
    }

    /** Polls since the previous call; the bridge samples this once a second
     *  to drive the delivery-rate badge. */
    fun takePollCount(): Int = pollCount.getAndSet(0)

    fun hasPolledWithin(windowMs: Long, nowMs: Long): Boolean =
        lastPollAtMs > 0L && nowMs - lastPollAtMs <= windowMs

    /**
     * Blocks until the queue is empty (a poll drained it) or [timeoutMs]
     * elapses. Used by the QUIT path, which runs right before the process is
     * torn down and wants the watch to have actually fetched the event.
     */
    fun awaitDrained(timeoutMs: Long): Boolean = runBlocking {
        withTimeoutOrNull(timeoutMs) {
            while (pendingCount > 0) delay(50)
            true
        } ?: false
    }

    val pendingCount: Int get() = synchronized(lock) { events.size }
}
