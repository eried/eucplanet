package com.eried.eucplanet.hud.update

import com.eried.eucplanet.hud.update.HudAutoStartGate.REMOTE
import com.eried.eucplanet.hud.update.HudAutoStartGate.Step
import com.eried.eucplanet.hud.update.HudAutoStartGate.WIFI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the HUD app may open after the HUD started. */
class HudAutoStartGateTest {

    private fun missing(at: Long, remoteExpected: Boolean = true, remoteThere: Boolean, wifiIn: Boolean) =
        HudAutoStartGate.missing(at, remoteExpected, remoteThere, wifiIn)

    @Test
    fun nothingIsMissingWithTheRemoteAndWifiIn() {
        assertEquals(0, missing(5, remoteThere = true, wifiIn = true))
    }

    @Test
    fun theRemoteIsWaitedFor() {
        assertEquals(REMOTE, missing(5, remoteThere = false, wifiIn = true))
        assertEquals(REMOTE, missing(119, remoteThere = false, wifiIn = true))
    }

    @Test
    fun wifiIsWaitedFor() {
        assertEquals(WIFI, missing(5, remoteThere = true, wifiIn = false))
        assertEquals(REMOTE or WIFI, missing(5, remoteThere = false, wifiIn = false))
    }

    @Test
    fun aRiderWithoutTheRemoteStillGetsTheApp() {
        assertEquals(0, missing(120, remoteThere = false, wifiIn = true))
        // Wi-Fi is never let go: without it there is no phone to show.
        assertEquals(WIFI, missing(120, remoteThere = false, wifiIn = false))
        assertEquals(WIFI, missing(5000, remoteThere = true, wifiIn = false))
    }

    @Test
    fun aRemoteNoLongerExpectedIsNotWaitedFor() {
        assertEquals(0, missing(5, remoteExpected = false, remoteThere = false, wifiIn = true))
        assertEquals(WIFI, missing(5, remoteExpected = false, remoteThere = false, wifiIn = false))
    }

    @Test
    fun aKnownRemoteCountsOnlyWhenItIsConnected() {
        assertTrue(HudAutoStartGate.remoteThere(known = true, knownIn = true, canSteer = false))
        // Keys built into the HUD do not stand in for the rider's remote.
        assertFalse(HudAutoStartGate.remoteThere(known = true, knownIn = false, canSteer = true))
    }

    @Test
    fun withNoRemoteKnownAnythingToSteerWithCounts() {
        // A HUD with keys or touch of its own has no remote to wait for.
        assertTrue(HudAutoStartGate.remoteThere(known = false, knownIn = false, canSteer = true))
        // A HUD nothing can steer yet is waiting for its remote.
        assertFalse(HudAutoStartGate.remoteThere(known = false, knownIn = false, canSteer = false))
    }

    @Test
    fun aRemoteAwayOnSeveralStartsInARowIsNoLongerExpected() {
        assertTrue(HudAutoStartGate.expectsRemote(0))
        assertTrue(HudAutoStartGate.expectsRemote(HudAutoStartGate.MAX_REMOTE_MISSES - 1))
        assertFalse(HudAutoStartGate.expectsRemote(HudAutoStartGate.MAX_REMOTE_MISSES))
    }

    @Test
    fun aRemoteIsADetachableDeviceWithArrowKeys() {
        assertTrue(HudAutoStartGate.looksLikeRemote(virtual = false, detachable = true, arrowKeys = true))
        assertFalse(HudAutoStartGate.looksLikeRemote(virtual = false, detachable = false, arrowKeys = true))
        assertFalse(HudAutoStartGate.looksLikeRemote(virtual = false, detachable = true, arrowKeys = false))
        assertFalse(HudAutoStartGate.looksLikeRemote(virtual = true, detachable = true, arrowKeys = true))
    }

    @Test
    fun arrowKeysOrTouchSteerAHud() {
        assertTrue(HudAutoStartGate.steers(virtual = false, arrowKeys = true, touch = false))
        assertTrue(HudAutoStartGate.steers(virtual = false, arrowKeys = false, touch = true))
        // A power button steers nothing.
        assertFalse(HudAutoStartGate.steers(virtual = false, arrowKeys = false, touch = false))
        assertFalse(HudAutoStartGate.steers(virtual = true, arrowKeys = true, touch = true))
    }

    @Test
    fun aHudWithAllInOpensAtTheFirstLook() {
        assertEquals(Step.OPEN, HudAutoStartGate.step(missing = 0, missingBefore = 0, waited = false))
    }

    @Test
    fun afterAWaitTheAppOpensOneLookLater() {
        // The remote just connected: the MotoEye jumps to its own screen now.
        assertEquals(Step.SETTLE, HudAutoStartGate.step(missing = 0, missingBefore = REMOTE, waited = true))
        assertEquals(Step.OPEN, HudAutoStartGate.step(missing = 0, missingBefore = 0, waited = true))
        assertEquals(Step.SETTLE, HudAutoStartGate.step(missing = 0, missingBefore = WIFI, waited = true))
    }

    @Test
    fun aRemoteThatDropsAgainStartsTheWaitOver() {
        assertEquals(Step.WAIT, HudAutoStartGate.step(missing = REMOTE, missingBefore = 0, waited = true))
    }

    @Test
    fun theLooksGoOnWhileSomethingIsMissing() {
        assertEquals(Step.WAIT, HudAutoStartGate.step(missing = REMOTE or WIFI, missingBefore = 0, waited = false))
        assertEquals(Step.WAIT, HudAutoStartGate.step(missing = WIFI, missingBefore = WIFI, waited = true))
    }

    @Test
    fun theLooksSlowDownWithoutWifiAndNeverEnd() {
        assertEquals(HudAutoStartGate.CHECK_SECONDS, HudAutoStartGate.lookSeconds(Step.WAIT, 599))
        assertEquals(HudAutoStartGate.SLOW_CHECK_SECONDS, HudAutoStartGate.lookSeconds(Step.WAIT, 600))
        assertEquals(HudAutoStartGate.SLOW_CHECK_SECONDS, HudAutoStartGate.lookSeconds(Step.WAIT, 86_400))
    }

    @Test
    fun onceAllIsInTheNextLookIsAQuickOne() {
        // A hotspot switched on an hour late: the app opens 5 s after it is seen.
        assertEquals(HudAutoStartGate.CHECK_SECONDS, HudAutoStartGate.lookSeconds(Step.SETTLE, 3600))
    }

    @Test
    fun theRemoteWaitEndsBeforeTheLooksSlowDown() {
        assert(HudAutoStartGate.REMOTE_WAIT_SECONDS < HudAutoStartGate.WIFI_WAIT_SECONDS)
    }

    private fun comesBack(
        openedItself: Boolean = true,
        riderActed: Boolean = false,
        returns: Int = 0,
        screenOn: Boolean = true,
    ) = HudAutoStartGate.comesBack(openedItself, riderActed, returns, screenOn)

    @Test
    fun anAppTheStartOpenedComesBackWhenAnotherScreenTookOver() {
        // The remote connected after the app opened and the MotoEye jumped
        // to its own screen.
        assertTrue(comesBack())
    }

    @Test
    fun anAppTheRiderOpenedStaysWhereTheRiderLeftIt() {
        assertFalse(comesBack(openedItself = false))
    }

    @Test
    fun afterTheRidersFirstKeyTheAppStaysAway() {
        assertFalse(comesBack(riderActed = true))
    }

    @Test
    fun theAppComesBackAFewTimesOnly() {
        assertTrue(comesBack(returns = HudAutoStartGate.MAX_RETURNS - 1))
        assertFalse(comesBack(returns = HudAutoStartGate.MAX_RETURNS))
    }

    @Test
    fun aDarkScreenBringsNothingBack() {
        assertFalse(comesBack(screenOn = false))
    }
}
