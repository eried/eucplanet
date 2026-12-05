package com.eried.eucplanet.amazfit

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * The bit of Amazfit bridge state that other parts of the app touch without
 * needing the bridge itself: the queue of one-shot events waiting for the
 * watch's next poll, and the record of when that watch last polled.
 *
 * Has no dependencies on purpose. [com.eried.eucplanet.wear.WatchVibrator]
 * (which `AlarmEngine` owns) queues vibrate hints here; routing it through the
 * full [AmazfitBridge] would pull `FlicManager` and friends into the alarm
 * graph and risk a dependency cycle.
 *
 * Thread-safe: the HTTP worker threads drain while app threads enqueue.
 */
class AmazfitInbox {
    private val events = ConcurrentLinkedQueue<Map<String, Any>>()
    private val pollCount = AtomicInteger(0)

    /** Epoch millis of the most recent `/state` poll, 0 before the first. */
    @Volatile var lastPollAtMs: Long = 0L
        private set

    /** Device name from the watch's `info:` message, empty until it arrives. */
    @Volatile var watchName: String = ""

    fun enqueue(event: Map<String, Any>) {
        events.add(event)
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
        val waiting = events.count { it[AmazfitKeys.KIND] == AmazfitKeys.KIND_VIBRATE }
        if (waiting >= MAX_PENDING_VIBRATES) return false
        events.add(event)
        return true
    }

    private companion object {
        /** A watch that polled this recently is there (it polls about every second). */
        const val WATCH_PRESENT_MS = 15_000L
        const val MAX_PENDING_VIBRATES = 2
    }

    /** Removes and returns every queued event, oldest first. */
    fun drainEvents(): List<Map<String, Any>> {
        val out = ArrayList<Map<String, Any>>()
        while (true) {
            val e = events.poll() ?: break
            out.add(e)
        }
        return out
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
    fun awaitDrained(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (events.isNotEmpty()) {
            if (System.currentTimeMillis() >= deadline) return false
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return true
    }

    val pendingCount: Int get() = events.size
}
