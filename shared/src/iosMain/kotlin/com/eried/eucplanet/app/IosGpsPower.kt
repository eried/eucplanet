package com.eried.eucplanet.app

import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.model.GpsDemand
import com.eried.eucplanet.data.model.GpsPowerController
import com.eried.eucplanet.data.model.GpsPowerPolicy
import com.eried.eucplanet.data.model.GpsPowerRules
import com.eried.eucplanet.data.model.GpsSignalWatch
import com.eried.eucplanet.data.model.GpsTier
import com.eried.eucplanet.data.model.LocationEngine
import com.eried.eucplanet.platform.Log
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSProcessInfo
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillEnterForegroundNotification

/**
 * The GPS power tiers on the iPhone: the same [GpsPowerController] Android's
 * TripRepository runs ([GpsPowerPolicy] and its idle grace), mapped to
 * CoreLocation's accuracy and distance filter instead of a fused priority
 * and interval.
 *
 * - HIGH (recording, or a wheel connected with the app in the background):
 *   best accuracy, every fix, kept running in the background.
 * - BALANCED (app in front, nothing recording): about 100 m, a fix every 25 m.
 * - LOW (the idle grace before OFF): about 1 km, a fix every 250 m.
 * - PARKED (a connected wheel standing still or charging, app in the
 *   background, see the ParkedDetector): about 100 m, a fix every 25 m, still
 *   kept running in the background so the first movement brings HIGH back.
 * - OFF (background, no wheel, not recording): updates stopped.
 *
 * Android's HIGH also honours the Advanced phone GPS interval; CoreLocation has
 * no interval, so HIGH delivers every fix. Guidance and a live location share
 * hold HIGH, in the background too ([setNavigating], [setSharing]), and so
 * does a HUD drawing its map from this phone ([setHudMap]). No watch map on
 * iOS yet, so that input is always off here.
 */
internal object IosGpsPower {
    private const val TAG = "GpsPower"
    private val scope = MainScope()

    private var started = false
    private val visible = MutableStateFlow(true)
    private val navigatingOn = MutableStateFlow(false)
    private val sharingOn = MutableStateFlow(false)
    private val hudMapOn = MutableStateFlow(false)

    private val demand = object : GpsDemand {
        override val recording get() = IosTrips.recording.value
        override val navigating get() = navigatingOn.value
        override val connected get() =
            IosAppGraph.wheel.connectionState.value == ConnectionState.CONNECTED
        override val appVisible get() = visible.value
        override val sharing get() = sharingOn.value
        override val watchMapVisible get() = false
        override val hudMapLinked get() = hudMapOn.value
    }

    private val engine = object : LocationEngine {
        override fun apply(tier: GpsTier): Boolean {
            when (tier) {
                GpsTier.OFF -> IosLocation.stopUpdates()
                GpsTier.HIGH -> IosLocation.startUpdates(BEST, NO_FILTER)
                GpsTier.PARKED -> IosLocation.startUpdates(HUNDRED_METERS, 25.0)
                GpsTier.BALANCED -> IosLocation.startUpdates(HUNDRED_METERS, 25.0)
                GpsTier.LOW -> IosLocation.startUpdates(KILOMETER, 250.0)
            }
            Log.i(TAG, "GPS tier=$tier")
            return true
        }

        override fun stop() = IosLocation.stopUpdates()

        override fun keepInBackground(on: Boolean) = IosLocation.keepInBackground(on)

        override fun havePosition() = IosLocation.fix.value != null
    }

    private val power = GpsPowerController(
        engine = engine,
        demand = demand,
        rules = GpsPowerRules.IPHONE,
        clock = { (NSProcessInfo.processInfo.systemUptime * 1000).toLong() },
        scope = scope,
    )

    /**
     * The "GPS acquired / lost" state machine Android's TripRepository runs,
     * shared: tracking while a trip records or guidance runs with the GPS on,
     * fed every fix by [IosLocation]. IosRideSession speaks its events.
     */
    val signal: GpsSignalWatch get() = power.signal

    /** Guidance is on (Android's TripRepository.setNavigating). */
    fun setNavigating(on: Boolean) {
        navigatingOn.value = on
    }

    /** The rider is in a live location group. */
    fun setSharing(on: Boolean) {
        sharingOn.value = on
    }

    /** A linked HUD has its map screen on (Android's TripRepository.setHudMapLinked). */
    fun setHudMap(on: Boolean) {
        hudMapOn.value = on
    }

    /** Starts the stream on demand, as Android's startLocationUpdates. */
    fun request() {
        if (!started) start()
        power.request()
    }

    /** Full stop, as Android's stopLocationUpdates (Stop all). */
    fun release() = power.release()

    private fun start() {
        started = true
        visible.value = UIApplication.sharedApplication.applicationState !=
            UIApplicationState.UIApplicationStateBackground
        val center = NSNotificationCenter.defaultCenter
        center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ ->
            visible.value = false
        }
        center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) { _ ->
            visible.value = true
        }
        // Collected on the main queue, so CoreLocation is only ever driven from there.
        power.bind(
            scope = scope,
            triggers = listOf(visible, IosTrips.recording, navigatingOn, sharingOn, hudMapOn),
            connectionState = IosAppGraph.wheel.connectionState,
            wheelData = IosAppGraph.wheel.wheelData,
            chargeStatus = IosAppGraph.wheel.chargeStatus,
            settings = IosAppGraph.settings.settings,
        )
    }

    // CoreLocation's kCLLocationAccuracy* and kCLDistanceFilterNone values.
    private const val BEST = -1.0
    private const val HUNDRED_METERS = 100.0
    private const val KILOMETER = 1000.0
    private const val NO_FILTER = -1.0
}
