package com.eried.eucplanet.data.sync

import com.eried.eucplanet.platform.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * One upload pass and its retries, run in-process: the iPhone's stand-in for
 * the unique WorkManager chains Android runs (the backup folder, Dropbox, the
 * leaderboard). Shared so the three follow one set of rules:
 *
 * - One pass queued at a time: a new [schedule] replaces the queued one, as
 *   WorkManager's REPLACE.
 * - A failed pass retries on Android's curve ([DropboxTripSync.delayForAttempt]),
 *   up the attempts, down to twice an hour in a long outage.
 * - A retry never replaces a newer request: when something asked for a pass
 *   while this one ran, that pass goes ahead and carries its own retries.
 *
 * [pass] runs one attempt and says how it went. [sleep] is the wait, a
 * parameter so tests can count the delays instead of sitting through them.
 */
class UploadChain(
    private val scope: CoroutineScope,
    private val tag: String,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val pass: suspend (attempt: Int) -> Outcome,
) {
    enum class Outcome {
        /** Nothing left to send. */
        DONE,
        /** Something failed: come back later, one step further up the curve. */
        RETRY,
        /** Another pass already holds the work: no retry, it carries on. */
        BUSY,
    }

    private var queued: Job? = null
    private var running: Job? = null

    /** No pass queued or running: what the start and periodic kicks check first. */
    val idle: Boolean get() = queued == null && running == null

    /** A pass after [delaySeconds], replacing one already queued. */
    fun schedule(attempt: Int = 0, delaySeconds: Long = 0) {
        queued?.cancel()
        queued = scope.launch {
            if (delaySeconds > 0) sleep(delaySeconds * 1000)
            queued = null
            run(attempt)
        }
    }

    /** A pass now, unless one is queued or running already (a kept chain, as KEEP). */
    fun kick() {
        if (idle) schedule()
    }

    /** Drop the queued pass; one already running finishes. */
    fun cancelQueued() {
        queued?.cancel()
        queued = null
    }

    /** Drop the queued pass and stop the running one, as cancelUniqueWork. */
    fun cancelAll() {
        cancelQueued()
        running?.cancel()
    }

    /** True while the pass running now has not been cancelled: a long pass checks it between files. */
    val stopped: Boolean get() = running?.isActive != true

    /**
     * One pass, awaited, in the caller's coroutine: what a background task
     * runs. A failure still queues its retry. True when it finished.
     */
    suspend fun runNow(attempt: Int = 0): Boolean = run(attempt) == Outcome.DONE

    private suspend fun run(attempt: Int): Outcome {
        running = currentCoroutineContext().job
        val outcome = try {
            pass(attempt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(tag, "pass failed: ${e.message}")
            Outcome.RETRY
        } finally {
            running = null
        }
        if (outcome == Outcome.RETRY && queued == null) {
            val next = attempt + 1
            val secs = DropboxTripSync.delayForAttempt(next)
            Log.i(tag, "Scheduling retry attempt $next in ${secs}s")
            schedule(next, secs)
        }
        return outcome
    }

    /**
     * A pass every [minutes] (at least 15, Android's floor for periodic
     * work) while [wanted] says so and nothing is queued or running.
     */
    fun every(minutes: Flow<Int>, wanted: suspend () -> Boolean): Job = scope.launch {
        minutes.distinctUntilChanged().collectLatest { m ->
            val periodMs = m.coerceAtLeast(15) * 60_000L
            while (currentCoroutineContext().isActive) {
                sleep(periodMs)
                if (idle && wanted()) schedule()
            }
        }
    }
}
