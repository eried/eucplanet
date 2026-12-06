package com.eried.eucplanet.data.model

import com.eried.eucplanet.ble.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The GPS tier wiring both phones share. The expected tiers are the ones
 * Android's TripRepository and the iPhone's IosGpsPower picked before the
 * wiring moved here, read from that code, per phone where they differ.
 */
class GpsPowerControllerTest {

    private class FakeEngine : LocationEngine {
        val applied = mutableListOf<GpsTier>()
        val keepAlive = mutableListOf<Boolean>()
        var stops = 0
        var locate = true
        var position = false
        var failing = false

        override fun apply(tier: GpsTier): Boolean {
            if (failing) return false
            applied += tier
            return true
        }

        override fun stop() {
            stops++
        }

        override fun keepInBackground(on: Boolean) {
            keepAlive += on
        }

        override fun canLocate() = locate

        override fun havePosition() = position
    }

    private class FakeDemand : GpsDemand {
        override var recording = false
        override var navigating = false
        override var connected = false
        override var appVisible = false
        override var sharing = false
        override var watchMapVisible = false
        override var hudMapLinked = false
    }

    private class Rig(rules: GpsPowerRules) {
        val engine = FakeEngine()
        val demand = FakeDemand()
        var now = 0L
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        val signal = GpsSignalWatch(CoroutineScope(Job()))
        val power = GpsPowerController(
            engine = engine,
            demand = demand,
            rules = rules,
            clock = { now },
            after = { ms, block ->
                val t = ms to block
                timers += t
                ({ timers.remove(t) })
            },
            signal = signal,
        )

        fun fire() = timers.removeAt(0).second()

        fun frame(atMs: Long, speedKmh: Float = 0f, charge: ChargeStatus = ChargeStatus.Idle) {
            now = atMs
            power.onWheelFrame(speedKmh, charge)
        }

        /** The demand changed; the phone's collector recomputes. */
        fun change(block: FakeDemand.() -> Unit) {
            demand.block()
            power.recompute()
        }
    }

    private val android get() = Rig(GpsPowerRules.ANDROID)
    private val iphone get() = Rig(GpsPowerRules.IPHONE)

    private fun bothPhones(block: (Rig) -> Unit) {
        block(android)
        block(iphone)
    }

    // --- Before a consumer asks ---

    @Test fun nothingRunsBeforeARequest() = bothPhones { rig ->
        rig.demand.recording = true
        rig.power.recompute()
        rig.power.onSettings(30, 120)
        rig.power.onConnection(false)
        rig.frame(0L, charge = ChargeStatus.Charging)
        assertEquals(emptyList(), rig.engine.applied)
        assertEquals(emptyList(), rig.engine.keepAlive)
        assertNull(rig.power.tier)
    }

    @Test fun onlyTheFirstRequestSinceAStopAllCountsAsAStart() = bothPhones { rig ->
        assertTrue(rig.power.request())
        assertFalse(rig.power.request())
        rig.power.release()
        assertTrue(rig.power.request())
    }

    // --- The tiers ---

    @Test fun inFrontAndIdleIsBalancedWithOrWithoutAWheel() = bothPhones { rig ->
        rig.demand.appVisible = true
        rig.power.request()
        rig.change { connected = true }
        rig.change { connected = false }
        assertEquals(listOf(GpsTier.BALANCED), rig.engine.applied)
    }

    @Test fun recordingRaisesToHighAndBackDown() = bothPhones { rig ->
        rig.demand.appVisible = true
        rig.power.request()
        rig.change { recording = true }
        assertEquals(GpsTier.HIGH, rig.power.tier)
        assertTrue(rig.signal.isTracking)
        rig.change { recording = false }
        assertEquals(listOf(GpsTier.BALANCED, GpsTier.HIGH, GpsTier.BALANCED), rig.engine.applied)
        assertFalse(rig.signal.isTracking)
    }

    @Test fun inTheBackgroundAWheelKeepsHighWithoutTheSignalVoice() = bothPhones { rig ->
        rig.demand.connected = true
        rig.power.request()
        assertEquals(listOf(GpsTier.HIGH), rig.engine.applied)
        assertFalse(rig.signal.isTracking)
    }

    @Test fun guidanceTracksTheSignalAndLeavingItStopsTrackingAtTheSameTier() = bothPhones { rig ->
        rig.demand.connected = true
        rig.power.request()
        rig.change { navigating = true }
        assertTrue(rig.signal.isTracking)
        rig.change { navigating = false }
        assertFalse(rig.signal.isTracking)
        assertEquals(listOf(GpsTier.HIGH), rig.engine.applied)
    }

    @Test fun sharingGuidanceAndBothMapsKeepHighInTheBackgroundWithoutAWheel() {
        val demands: List<FakeDemand.() -> Unit> = listOf(
            { sharing = true },
            { navigating = true },
            { hudMapLinked = true },
            { watchMapVisible = true },
            { recording = true },
        )
        for (d in demands) bothPhones { rig ->
            rig.demand.d()
            rig.power.request()
            assertEquals(listOf(GpsTier.HIGH), rig.engine.applied)
            assertEquals(emptyList(), rig.timers)
        }
    }

    @Test fun goingToTheFrontDropsHighToBalanced() = bothPhones { rig ->
        rig.demand.connected = true
        rig.power.request()
        rig.change { appVisible = true }
        rig.change { appVisible = false }
        assertEquals(listOf(GpsTier.HIGH, GpsTier.BALANCED, GpsTier.HIGH), rig.engine.applied)
    }

    // --- Idle off ---

    @Test fun inTheBackgroundWithoutAWheelLowIsHeldThroughTheGraceThenOff() = bothPhones { rig ->
        rig.demand.appVisible = true
        rig.power.request()
        rig.change { appVisible = false }
        assertEquals(listOf(GpsTier.BALANCED, GpsTier.LOW), rig.engine.applied)
        assertEquals(30_000L, rig.timers.single().first)
        rig.fire()
        assertEquals(listOf(GpsTier.BALANCED, GpsTier.LOW, GpsTier.OFF), rig.engine.applied)
        assertEquals(GpsTier.OFF, rig.power.tier)
        assertFalse(rig.signal.isTracking)
    }

    @Test fun theGraceFollowsTheSetting() = bothPhones { rig ->
        rig.power.onSettings(idleOffDelaySec = 10, parkedDelaySec = 120)
        rig.power.request()
        assertEquals(listOf(GpsTier.LOW), rig.engine.applied)
        assertEquals(10_000L, rig.timers.single().first)
    }

    @Test fun noGraceReleasesAtOnceAndANegativeOneCountsAsNone() {
        for (grace in listOf(0, -5)) bothPhones { rig ->
            rig.power.onSettings(idleOffDelaySec = grace, parkedDelaySec = 120)
            rig.power.request()
            assertEquals(listOf(GpsTier.OFF), rig.engine.applied)
            assertEquals(emptyList(), rig.timers)
        }
    }

    @Test fun comingBackInsideTheGraceCancelsTheOff() = bothPhones { rig ->
        rig.power.request()
        rig.change { appVisible = true }
        assertEquals(listOf(GpsTier.LOW, GpsTier.BALANCED), rig.engine.applied)
        assertEquals(emptyList(), rig.timers)
    }

    @Test fun aWheelReconnectScanDoesNotRescheduleTheOff() = bothPhones { rig ->
        rig.power.request()
        rig.power.onConnection(false)
        rig.power.onConnection(false)
        assertEquals(1, rig.timers.size)
        rig.fire()
        rig.power.onConnection(false)
        assertEquals(listOf(GpsTier.LOW, GpsTier.OFF), rig.engine.applied)
        assertEquals(emptyList(), rig.timers)
    }

    @Test fun aWheelConnectingFromOffBringsHighBack() = bothPhones { rig ->
        rig.power.request()
        rig.fire()
        rig.demand.connected = true
        rig.power.onConnection(true)
        assertEquals(listOf(GpsTier.LOW, GpsTier.OFF, GpsTier.HIGH), rig.engine.applied)
    }

    // --- Parked ---

    @Test fun aStillWheelParksAfterTheDelayAndTheFirstMoveEndsIt() = bothPhones { rig ->
        rig.demand.connected = true
        rig.power.request()
        rig.frame(0L)
        rig.frame(119_999L)
        assertEquals(GpsTier.HIGH, rig.power.tier)
        rig.frame(120_000L)
        assertEquals(GpsTier.PARKED, rig.power.tier)
        rig.frame(120_100L, speedKmh = 12f)
        assertEquals(listOf(GpsTier.HIGH, GpsTier.PARKED, GpsTier.HIGH), rig.engine.applied)
    }

    @Test fun theParkedDelayFollowsTheSetting() = bothPhones { rig ->
        rig.power.onSettings(idleOffDelaySec = 30, parkedDelaySec = 60)
        rig.demand.connected = true
        rig.power.request()
        rig.frame(0L)
        rig.frame(59_999L)
        assertEquals(GpsTier.HIGH, rig.power.tier)
        rig.frame(60_000L)
        assertEquals(GpsTier.PARKED, rig.power.tier)
    }

    @Test fun aChargingOrFullWheelParksAtOnceAndUnpluggingEndsIt() {
        for (charge in listOf(ChargeStatus.Charging, ChargeStatus.Full)) bothPhones { rig ->
            rig.demand.connected = true
            rig.power.request()
            rig.frame(0L, charge = charge)
            assertEquals(GpsTier.PARKED, rig.power.tier)
            rig.frame(1_000L, charge = ChargeStatus.Idle)
            assertEquals(listOf(GpsTier.HIGH, GpsTier.PARKED, GpsTier.HIGH), rig.engine.applied)
        }
    }

    @Test fun aZeroParkedDelayNeverParks() = bothPhones { rig ->
        rig.power.onSettings(idleOffDelaySec = 30, parkedDelaySec = 0)
        rig.demand.connected = true
        rig.power.request()
        rig.frame(0L, charge = ChargeStatus.Charging)
        rig.frame(10_000_000L)
        assertEquals(listOf(GpsTier.HIGH), rig.engine.applied)
    }

    @Test fun parkedOnlyCountsInTheBackgroundAndYieldsToAnyDemand() = bothPhones { rig ->
        rig.demand.connected = true
        rig.power.request()
        rig.frame(0L, charge = ChargeStatus.Charging)
        assertEquals(GpsTier.PARKED, rig.power.tier)
        rig.change { appVisible = true }
        assertEquals(GpsTier.BALANCED, rig.power.tier)
        rig.change { appVisible = false; sharing = true }
        assertEquals(GpsTier.HIGH, rig.power.tier)
        rig.change { sharing = false }
        assertEquals(GpsTier.PARKED, rig.power.tier)
    }

    @Test fun aDisconnectEndsParkedAndANewConnectionWaitsTheFullDelay() = bothPhones { rig ->
        rig.demand.connected = true
        rig.power.request()
        rig.frame(0L, charge = ChargeStatus.Charging)
        rig.demand.connected = false
        rig.power.onConnection(false)
        assertEquals(listOf(GpsTier.HIGH, GpsTier.PARKED, GpsTier.LOW), rig.engine.applied)
        rig.demand.connected = true
        rig.power.onConnection(true)
        assertEquals(GpsTier.HIGH, rig.power.tier)
        rig.frame(1_000L)
        rig.frame(120_999L)
        assertEquals(GpsTier.HIGH, rig.power.tier)
        rig.frame(121_000L)
        assertEquals(GpsTier.PARKED, rig.power.tier)
    }

    @Test fun aReadingThatDoesNotFlipLeavesParkedAsItWas() = bothPhones { rig ->
        // As both phones did with distinctUntilChanged on the detector: a
        // charging frame while disconnected reads parked, but only a flip of
        // the reading is looked at, so the same reading after the wheel
        // connects keeps HIGH until the reading changes.
        rig.power.request()
        rig.frame(0L, charge = ChargeStatus.Charging)
        assertEquals(listOf(GpsTier.LOW), rig.engine.applied)
        rig.demand.connected = true
        rig.power.onConnection(true)
        rig.frame(1_000L, charge = ChargeStatus.Charging)
        assertEquals(GpsTier.HIGH, rig.power.tier)
        rig.frame(2_000L, speedKmh = 5f)
        rig.frame(3_000L, charge = ChargeStatus.Charging)
        assertEquals(listOf(GpsTier.LOW, GpsTier.HIGH, GpsTier.PARKED), rig.engine.applied)
    }

    @Test fun aClockStepBackDoesNotReadAsALongStand() = bothPhones { rig ->
        rig.demand.connected = true
        rig.power.request()
        rig.frame(500_000L)
        rig.frame(100L)
        rig.frame(100_000L)
        assertEquals(GpsTier.HIGH, rig.power.tier)
        rig.frame(120_100L)
        assertEquals(GpsTier.PARKED, rig.power.tier)
    }

    // --- Keeping updates in the background ---

    @Test fun theIphoneKeepsUpdatesInTheBackgroundForWhatTheHiddenAppWouldNeed() {
        val rig = iphone
        rig.demand.appVisible = true
        rig.power.request()
        assertEquals(listOf(false), rig.engine.keepAlive)
        // In front the tier is BALANCED, but hidden a wheel means HIGH.
        rig.change { connected = true }
        assertEquals(GpsTier.BALANCED, rig.power.tier)
        assertEquals(true, rig.engine.keepAlive.last())
        rig.change { connected = false; recording = true }
        assertEquals(true, rig.engine.keepAlive.last())
        rig.change { recording = false; hudMapLinked = true }
        assertEquals(true, rig.engine.keepAlive.last())
        rig.change { hudMapLinked = false }
        assertEquals(false, rig.engine.keepAlive.last())
        // Parked is kept going too, so the first move brings HIGH back.
        rig.change { connected = true; appVisible = false }
        rig.frame(0L, charge = ChargeStatus.Charging)
        assertEquals(GpsTier.PARKED, rig.power.tier)
        assertEquals(true, rig.engine.keepAlive.last())
        rig.power.release()
        assertEquals(false, rig.engine.keepAlive.last())
    }

    @Test fun androidIsNeverAskedToKeepUpdatesInTheBackground() {
        val rig = android
        rig.power.request()
        rig.change { connected = true }
        rig.frame(0L, charge = ChargeStatus.Charging)
        rig.change { recording = true }
        rig.power.release()
        assertEquals(emptyList(), rig.engine.keepAlive)
    }

    // --- Where the phones differ ---

    @Test fun androidReissuesTheTierOnASettingsChangeAndTheIphoneDoesNot() {
        val a = android
        a.demand.connected = true
        a.power.request()
        a.power.onSettings(30, 120)
        assertEquals(listOf(GpsTier.HIGH, GpsTier.HIGH), a.engine.applied)

        val i = iphone
        i.demand.connected = true
        i.power.request()
        i.power.onSettings(30, 120)
        assertEquals(listOf(GpsTier.HIGH), i.engine.applied)
    }

    @Test fun onAndroidASettingsChangeWhileOffRunsTheGraceAgain() {
        val a = android
        a.power.request()
        a.fire()
        a.power.onSettings(30, 120)
        assertEquals(listOf(GpsTier.LOW, GpsTier.OFF, GpsTier.LOW), a.engine.applied)
        assertEquals(1, a.timers.size)
        a.fire()
        assertEquals(GpsTier.OFF, a.power.tier)

        val i = iphone
        i.power.request()
        i.fire()
        i.power.onSettings(30, 120)
        assertEquals(listOf(GpsTier.LOW, GpsTier.OFF), i.engine.applied)
        assertEquals(emptyList(), i.timers)
    }

    @Test fun androidRetriesARequestThatFailedAndStillTracksTheSignal() {
        val rig = android
        rig.engine.failing = true
        rig.demand.recording = true
        rig.power.request()
        assertNull(rig.power.tier)
        assertTrue(rig.signal.isTracking)
        rig.engine.failing = false
        rig.power.recompute()
        assertEquals(listOf(GpsTier.HIGH), rig.engine.applied)
        assertEquals(GpsTier.HIGH, rig.power.tier)
    }

    @Test fun androidWithoutALocationPermissionAppliesNothing() {
        val rig = android
        rig.engine.locate = false
        rig.demand.appVisible = true
        rig.power.request()
        assertEquals(emptyList(), rig.engine.applied)
        rig.engine.locate = true
        rig.power.recompute()
        assertEquals(listOf(GpsTier.BALANCED), rig.engine.applied)
    }

    @Test fun stopAllStopsTheEngineAndOnlyTheIphoneStopsTheSignalWatch() {
        val a = android
        a.demand.recording = true
        a.power.request()
        a.power.release()
        assertEquals(1, a.engine.stops)
        assertNull(a.power.tier)
        assertTrue(a.signal.isTracking)

        val i = iphone
        i.demand.recording = true
        i.power.request()
        i.power.release()
        assertEquals(1, i.engine.stops)
        assertNull(i.power.tier)
        assertFalse(i.signal.isTracking)
    }

    @Test fun afterStopAllNothingIsAppliedUntilTheNextRequest() = bothPhones { rig ->
        rig.demand.appVisible = true
        rig.power.request()
        rig.power.release()
        rig.change { recording = true }
        rig.power.onConnection(true)
        assertEquals(listOf(GpsTier.BALANCED), rig.engine.applied)
        rig.power.request()
        assertEquals(listOf(GpsTier.BALANCED, GpsTier.HIGH), rig.engine.applied)
    }

    @Test fun aPendingOffStillLandsAfterStopAll() = bothPhones { rig ->
        rig.power.request()
        rig.power.release()
        // A new request inside the grace finds the off pending and waits.
        rig.power.request()
        assertEquals(listOf(GpsTier.LOW), rig.engine.applied)
        rig.fire()
        assertEquals(listOf(GpsTier.LOW, GpsTier.OFF), rig.engine.applied)
        assertEquals(GpsTier.OFF, rig.power.tier)
    }

    @Test fun aRepeatedRecomputeDoesNotReissueTheRequest() = bothPhones { rig ->
        rig.demand.connected = true
        rig.power.request()
        repeat(5) { rig.power.recompute() }
        rig.frame(0L)
        rig.frame(10L)
        assertEquals(listOf(GpsTier.HIGH), rig.engine.applied)
    }

    // --- The shared collectors ---

    @Test fun bindFeedsEveryInputIntoTheTier() = runBlocking {
        val recording = MutableStateFlow(false)
        val visible = MutableStateFlow(false)
        val connection = MutableStateFlow(ConnectionState.DISCONNECTED)
        val wheelData = MutableStateFlow(WheelData())
        val charge = MutableStateFlow(ChargeStatus.Disconnected)
        val settings = MutableStateFlow(AppSettings())
        val engine = FakeEngine()
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        val demand = object : GpsDemand {
            override val recording get() = recording.value
            override val navigating = false
            override val connected get() = connection.value == ConnectionState.CONNECTED
            override val appVisible get() = visible.value
            override val sharing = false
            override val watchMapVisible = false
            override val hudMapLinked = false
        }
        val power = GpsPowerController(
            engine, demand, GpsPowerRules.ANDROID, clock = { 0L },
            after = { ms, block ->
                val t = ms to block
                timers += t
                ({ timers.remove(t) })
            },
            signal = GpsSignalWatch(CoroutineScope(Job())),
        )
        val seenSettings = mutableListOf<AppSettings>()
        val scope = CoroutineScope(coroutineContext + Job())
        suspend fun settle() = repeat(10) { yield() }
        try {
            power.bind(
                scope = scope,
                triggers = listOf(recording, visible),
                connectionState = connection,
                wheelData = wheelData,
                chargeStatus = charge,
                settings = settings,
                beforeSettings = { seenSettings += it },
            )
            settle()
            assertEquals(listOf(AppSettings()), seenSettings)
            assertEquals(emptyList(), engine.applied)

            power.request()
            assertEquals(GpsTier.LOW, power.tier)

            recording.value = true
            settle()
            assertEquals(GpsTier.HIGH, power.tier)
            recording.value = false
            visible.value = true
            settle()
            assertEquals(GpsTier.BALANCED, power.tier)

            visible.value = false
            connection.value = ConnectionState.CONNECTED
            settle()
            assertEquals(GpsTier.HIGH, power.tier)

            // Below the motion threshold, on the charger.
            charge.value = ChargeStatus.Charging
            wheelData.value = WheelData(speed = 0.05f)
            settle()
            assertEquals(GpsTier.PARKED, power.tier)

            // Android re-issues the tier in force on a settings change.
            settings.value = AppSettings(advanced = AdvancedSettings(gpsParkedDelaySec = 60))
            settle()
            assertEquals(2, seenSettings.size)
            assertEquals(listOf(GpsTier.PARKED, GpsTier.PARKED), engine.applied.takeLast(2))

            connection.value = ConnectionState.DISCONNECTED
            settle()
            assertEquals(GpsTier.LOW, power.tier)
            assertEquals(30_000L, timers.single().first)
        } finally {
            scope.cancel()
        }
    }
}
