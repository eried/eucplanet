package com.eried.eucplanet.data.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shared upload chain the iPhone runs for the backup folder, Dropbox and
 * the leaderboard. The waits are recorded, not slept through.
 */
class UploadChainTest {

    /** Runs [body] on runBlocking's single thread, with a scope that is cancelled at the end. */
    private fun chainTest(body: suspend CoroutineScope.(scope: CoroutineScope) -> Unit) = runBlocking {
        val job = SupervisorJob(coroutineContext.job)
        try {
            withTimeout(10_000) { body(CoroutineScope(coroutineContext + job)) }
        } finally {
            job.cancel()
        }
    }

    @Test fun failedPassesRetryOnAndroidsCurveDownToTwiceAnHour() = chainTest { scope ->
        val waits = mutableListOf<Long>()
        val done = CompletableDeferred<Int>()
        val chain = UploadChain(scope, "t", sleep = { waits += it }) { attempt ->
            if (attempt < 30) UploadChain.Outcome.RETRY
            else UploadChain.Outcome.DONE.also { done.complete(attempt) }
        }
        chain.schedule()
        assertEquals(30, done.await())
        assertEquals((1..30).map { DropboxTripSync.delayForAttempt(it) * 1000 }, waits)
        assertEquals(15_000L, waits.first())
        assertEquals(300_000L, waits[10])
        // From the 25th attempt on, a long outage: every 30 minutes, not every 5.
        assertEquals(1_800_000L, waits.last())
        yield()
        assertTrue(chain.idle)
    }

    @Test fun aRetryNeverReplacesANewerRequest() = chainTest { scope ->
        val waits = mutableListOf<Long>()
        val firstRunning = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val firstDone = CompletableDeferred<Unit>()
        val chain = UploadChain(scope, "t", sleep = { waits += it; awaitCancellation() }) { attempt ->
            firstRunning.complete(Unit)
            releaseFirst.await()
            firstDone.complete(Unit)
            UploadChain.Outcome.RETRY
        }
        chain.schedule()
        firstRunning.await()
        // A trip finished while the pass ran: a pass is asked for in 5 s.
        chain.schedule(attempt = 0, delaySeconds = 5)
        yield()
        releaseFirst.complete(Unit)
        firstDone.await()
        yield()
        // The newer request stays queued; the failed pass added no 15 s retry over it.
        assertEquals(listOf(5_000L), waits)
        assertFalse(chain.idle)
    }

    @Test fun aBusyPassQueuesNoRetry() = chainTest { scope ->
        val waits = mutableListOf<Long>()
        var runs = 0
        val chain = UploadChain(scope, "t", sleep = { waits += it }) { runs++; UploadChain.Outcome.BUSY }
        assertFalse(chain.runNow())
        yield()
        assertEquals(1, runs)
        assertEquals(emptyList(), waits)
        assertTrue(chain.idle)
    }

    @Test fun aThrowingPassIsRetried() = chainTest { scope ->
        val done = CompletableDeferred<Int>()
        val chain = UploadChain(scope, "t", sleep = { }) { attempt ->
            if (attempt == 0) error("network gone")
            UploadChain.Outcome.DONE.also { done.complete(attempt) }
        }
        chain.schedule()
        assertEquals(1, done.await())
    }

    @Test fun anAwaitedPassReportsAndStillQueuesItsRetry() = chainTest { scope ->
        val waits = mutableListOf<Long>()
        val chain = UploadChain(scope, "t", sleep = { waits += it; awaitCancellation() }) { attempt ->
            if (attempt == 0) UploadChain.Outcome.RETRY else UploadChain.Outcome.DONE
        }
        assertFalse(chain.runNow())
        yield()
        assertEquals(listOf(15_000L), waits)
        assertFalse(chain.idle)
    }

    @Test fun cancelAllDropsTheQueuedRetry() = chainTest { scope ->
        var runs = 0
        val chain = UploadChain(scope, "t", sleep = { awaitCancellation() }) { runs++; UploadChain.Outcome.RETRY }
        chain.runNow()
        yield()
        assertFalse(chain.idle)
        chain.cancelAll()
        yield()
        assertTrue(chain.idle)
        assertEquals(1, runs)
    }

    @Test fun kickKeepsAChainAlreadyQueued() = chainTest { scope ->
        val waits = mutableListOf<Long>()
        val chain = UploadChain(scope, "t", sleep = { waits += it; awaitCancellation() }) { UploadChain.Outcome.DONE }
        chain.schedule(attempt = 3, delaySeconds = 60)
        yield()
        chain.kick()
        yield()
        assertEquals(listOf(60_000L), waits)
    }
}
