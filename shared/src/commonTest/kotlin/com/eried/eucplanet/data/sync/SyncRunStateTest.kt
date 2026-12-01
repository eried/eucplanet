package com.eried.eucplanet.data.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One rider-started Sync all, as both iPhone syncs keep it. */
class SyncRunStateTest {

    @Test
    fun onlyOneRunsAtATimeAndItClearsWhenDone() = runBlocking {
        val run = SyncRunState(this, "test")
        val gate = CompletableDeferred<Unit>()
        assertTrue(run.start { ui -> ui.progress(1, 2); gate.await() })
        assertFalse(run.start { })
        yield()
        assertTrue(run.running.value)
        assertEquals(1 to 2, run.progress.value)
        gate.complete(Unit)
        run.running.first { !it }
        assertNull(run.progress.value)
    }

    @Test
    fun theConflictQuestionWaitsForTheRiderAndGoesAfter() = runBlocking {
        val run = SyncRunState(this, "test")
        var picked: SyncChoice? = null
        run.start { ui -> picked = ui.askConflict(3, firstSettings = true) }
        run.conflict.first { it }
        assertEquals(3, run.conflictCount.value)
        assertTrue(run.firstSettings.value)
        run.resolve(SyncChoice.APP)
        run.running.first { !it }
        assertEquals(SyncChoice.APP, picked)
        assertFalse(run.conflict.value)
        assertNull(run.conflictCount.value)
    }

    @Test
    fun cancelAnswersAnOpenQuestionAndStops() = runBlocking {
        val run = SyncRunState(this, "test")
        run.start { ui -> ui.askConflict(1, firstSettings = false) }
        run.conflict.first { it }
        assertTrue(run.cancel())
        run.running.first { !it }
        assertFalse(run.cancelling.value)
        assertFalse(run.cancel())
    }
}
