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

    private fun missing(at: Long, remoteKnown: Boolean = true, remoteIn: Boolean, wifiIn: Boolean) =
        HudAutoStartGate.missing(at, remoteKnown, remoteIn, wifiIn)

    @Test
    fun nothingIsMissingWithTheRemoteAndWifiIn() {
        assertEquals(0, missing(5, remoteIn = true, wifiIn = true))
    }

    @Test
    fun theRemoteIsWaitedFor() {
        assertEquals(REMOTE, missing(5, remoteIn = false, wifiIn = true))
        assertEquals(REMOTE, missing(119, remoteIn = false, wifiIn = true))
    }

    @Test
    fun wifiIsWaitedFor() {
        assertEquals(WIFI, missing(5, remoteIn = true, wifiIn = false))
        assertEquals(REMOTE or WIFI, missing(5, remoteIn = false, wifiIn = false))
    }

    @Test
    fun aRiderWithoutTheRemoteStillGetsTheApp() {
        assertEquals(0, missing(120, remoteIn = false, wifiIn = true))
        // Wi-Fi is never let go: without it there is no phone to show.
        assertEquals(WIFI, missing(120, remoteIn = false, wifiIn = false))
        assertEquals(WIFI, missing(599, remoteIn = true, wifiIn = false))
    }

    @Test
    fun aRemoteNeverUsedInTheAppIsNotWaitedFor() {
        assertEquals(0, missing(5, remoteKnown = false, remoteIn = false, wifiIn = true))
        assertEquals(WIFI, missing(5, remoteKnown = false, remoteIn = false, wifiIn = false))
    }

    @Test
    fun aHudWithAllInOpensAtTheFirstLook() {
        assertEquals(Step.OPEN, HudAutoStartGate.step(5, missing = 0, missingBefore = 0, waited = false))
    }

    @Test
    fun afterAWaitTheAppOpensOneLookLater() {
        // The remote just connected: the MotoEye jumps to its own screen now.
        assertEquals(Step.SETTLE, HudAutoStartGate.step(40, missing = 0, missingBefore = REMOTE, waited = true))
        assertEquals(Step.OPEN, HudAutoStartGate.step(45, missing = 0, missingBefore = 0, waited = true))
        assertEquals(Step.SETTLE, HudAutoStartGate.step(40, missing = 0, missingBefore = WIFI, waited = true))
    }

    @Test
    fun aRemoteThatDropsAgainStartsTheWaitOver() {
        assertEquals(Step.WAIT, HudAutoStartGate.step(45, missing = REMOTE, missingBefore = 0, waited = true))
    }

    @Test
    fun theLooksGoOnWhileSomethingIsMissing() {
        assertEquals(Step.WAIT, HudAutoStartGate.step(5, missing = REMOTE or WIFI, missingBefore = 0, waited = false))
        assertEquals(Step.WAIT, HudAutoStartGate.step(599, missing = WIFI, missingBefore = WIFI, waited = true))
    }

    @Test
    fun theLooksEndWithoutWifi() {
        assertEquals(Step.STOP, HudAutoStartGate.step(600, missing = WIFI, missingBefore = WIFI, waited = true))
        // Wi-Fi coming in at the last look still opens the app.
        assertEquals(Step.SETTLE, HudAutoStartGate.step(600, missing = 0, missingBefore = WIFI, waited = true))
    }

    @Test
    fun theRemoteWaitEndsBeforeTheWifiWait() {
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
