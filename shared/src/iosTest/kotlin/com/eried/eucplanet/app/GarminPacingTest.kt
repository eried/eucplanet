package com.eried.eucplanet.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The iPhone's Garmin pacing, as Android's GarminBridge paces: one send in
 * flight per watch, and never more than five frames ahead of the watch's
 * last echo, so Garmin Connect's backlog cannot grow into a minute of lag.
 */
class GarminPacingTest {

    @Test fun oneSendInFlightUntilTheSdkAnswers() {
        val p = GarminPacing(maxInflight = 5, sendTimeoutMs = 4000)
        assertEquals(1, p.nextSeq("w", 0))
        assertNull(p.nextSeq("w", 1000))
        p.sent("w")
        assertEquals(2, p.nextSeq("w", 1000))
    }

    @Test fun aLostAnswerFreesTheWatchAfterTheTimeout() {
        val p = GarminPacing(maxInflight = 5, sendTimeoutMs = 4000)
        assertEquals(1, p.nextSeq("w", 0))
        assertNull(p.nextSeq("w", 3999))
        assertEquals(2, p.nextSeq("w", 4000))
    }

    @Test fun aWatchThatEchoesIsNeverMoreThanFiveAhead() {
        val p = GarminPacing(maxInflight = 5, sendTimeoutMs = 4000)
        repeat(5) { p.nextSeq("w", it * 1000L); p.sent("w") }
        p.ack("w", 0)
        assertNull(p.nextSeq("w", 6000))
        p.ack("w", 3)
        assertEquals(6, p.nextSeq("w", 7000))
    }

    @Test fun aWatchThatNeverEchoesIsOnlyPacedBySends() {
        val p = GarminPacing(maxInflight = 5, sendTimeoutMs = 4000)
        repeat(20) { assertEquals(it + 1, p.nextSeq("w", it * 1000L)); p.sent("w") }
    }

    @Test fun aRestartedWatchStartsClean() {
        val p = GarminPacing(maxInflight = 5, sendTimeoutMs = 4000)
        repeat(20) { p.nextSeq("w", it * 1000L); p.sent("w") }
        p.ack("w", 18)
        // The watch app restarted and counts from zero again: far below the last echo.
        p.ack("w", 2)
        assertEquals(1, p.nextSeq("w", 30_000))
    }

    @Test fun watchesArePacedApart() {
        val p = GarminPacing(maxInflight = 5, sendTimeoutMs = 4000)
        assertEquals(1, p.nextSeq("a", 0))
        assertEquals(1, p.nextSeq("b", 0))
        assertNull(p.nextSeq("a", 10))
    }

    @Test fun aQuietWatchIsSentToMoreSlowly() {
        assertEquals(1L, garminQuietBackoff(0, 60_000))
        assertEquals(1L, garminQuietBackoff(10_000, 16_000))
        assertEquals(2L, garminQuietBackoff(10_000, 16_001))
        assertEquals(2L, garminQuietBackoff(10_000, 25_000))
        assertEquals(4L, garminQuietBackoff(10_000, 25_001))
    }
}
