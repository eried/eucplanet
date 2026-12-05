package com.eried.eucplanet.amazfit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

class AmazfitInboxTest {

    @Test
    fun `drain returns events oldest first and empties the queue`() {
        val inbox = AmazfitInbox()
        inbox.enqueue(mapOf("k" to "vibe", "ms" to 200))
        inbox.enqueue(mapOf("k" to "quit"))
        val drained = inbox.drainEvents()
        assertEquals(listOf("vibe", "quit"), drained.map { it["k"] })
        assertTrue(inbox.drainEvents().isEmpty())
        assertEquals(0, inbox.pendingCount)
    }

    @Test
    fun `presence window follows the last poll`() {
        val inbox = AmazfitInbox()
        assertFalse("never polled", inbox.hasPolledWithin(15_000, 100_000))
        inbox.notePoll(100_000)
        assertTrue(inbox.hasPolledWithin(15_000, 110_000))
        assertFalse(inbox.hasPolledWithin(15_000, 120_001))
        assertEquals(100_000L, inbox.lastPollAtMs)
    }

    @Test
    fun `poll counter resets on take`() {
        val inbox = AmazfitInbox()
        repeat(3) { inbox.notePoll(1_000L * it) }
        assertEquals(3, inbox.takePollCount())
        assertEquals(0, inbox.takePollCount())
    }

    @Test
    fun `awaitDrained returns once another thread drains the queue`() {
        val inbox = AmazfitInbox()
        inbox.enqueue(mapOf("k" to "quit"))
        thread {
            Thread.sleep(150)
            inbox.drainEvents()
        }
        assertTrue(inbox.awaitDrained(2_000))
    }

    @Test
    fun `awaitDrained gives up at the timeout when nobody polls`() {
        val inbox = AmazfitInbox()
        inbox.enqueue(mapOf("k" to "quit"))
        val started = System.currentTimeMillis()
        assertFalse(inbox.awaitDrained(200))
        assertTrue(System.currentTimeMillis() - started >= 150)
    }
}

/** Vibrate hints only build up while a watch is there, and only a couple. */
class AmazfitInboxVibrateTest {
    private val vibe = mapOf<String, Any>(AmazfitKeys.KIND to AmazfitKeys.KIND_VIBRATE, AmazfitKeys.VIBRATE_MS to 300)

    @org.junit.Test fun `no watch polling, nothing queued`() {
        val inbox = AmazfitInbox()
        repeat(50) { org.junit.Assert.assertFalse(inbox.offerVibrate(vibe, 1_000_000L)) }
        org.junit.Assert.assertEquals(0, inbox.pendingCount)
    }

    @org.junit.Test fun `a polling watch gets at most two waiting`() {
        val inbox = AmazfitInbox()
        inbox.notePoll(1_000_000L)
        repeat(50) { inbox.offerVibrate(vibe, 1_000_500L) }
        org.junit.Assert.assertEquals(2, inbox.pendingCount)
        inbox.drainEvents()
        org.junit.Assert.assertTrue(inbox.offerVibrate(vibe, 1_001_000L))
    }

    @org.junit.Test fun `a watch gone quiet stops collecting`() {
        val inbox = AmazfitInbox()
        inbox.notePoll(1_000_000L)
        org.junit.Assert.assertFalse(inbox.offerVibrate(vibe, 1_000_000L + 60_000L))
    }
}
