package com.eried.eucplanet.app

import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.rating.RatingRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.Foundation.NSBundle
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDefaults
import platform.Foundation.stringWithContentsOfFile
import platform.StoreKit.SKStoreReviewController
import platform.UIKit.UIApplication
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UIWindowScene

/**
 * Android's RatingPrompt on the iPhone: asks once for an App Store rating,
 * as quietly as there: after a ride ends with the app in front, only on an
 * App Store install, after ten real rides, with no recent crash (the shared
 * [RatingRules]). Apple's own card shows it, and Apple may still decide not
 * to. The rider is marked as asked the moment it is requested.
 */
internal object IosRatingPrompt {
    private val defaults = NSUserDefaults(suiteName = "rating_prompt")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false

    private var asked: Boolean
        get() = defaults.boolForKey(KEY_ASKED)
        set(value) = defaults.setBool(value, KEY_ASKED)

    /** A ride ended since the last look; checked once the app is in front. */
    private var rideEnded = false

    fun start() {
        if (started || asked) return
        started = true
        scope.launch {
            var wasRecording = IosTrips.recording.value
            IosTrips.recording.collect { now ->
                if (wasRecording && !now) {
                    rideEnded = true
                    lookIfDue()
                }
                wasRecording = now
            }
        }
        // A ride that ended with the phone locked is looked at on the next return.
        scope.launch { IosForeground.visible.collect { front -> if (front) lookIfDue() } }
    }

    /** The rules, once per ride, with the app in front and not recording, as Android's takeIfDue. */
    @OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
    private suspend fun lookIfDue() {
        if (!rideEnded || !IosForeground.visible.value || IosTrips.recording.value) return
        rideEnded = false
        if (asked) return
        val crashes = IosCrashLog.list()
        val version = NSBundle.mainBundle.infoDictionary?.get("CFBundleShortVersionString") as? String
        val crashedOnThisVersion = version != null && crashes.any { c ->
            val head = runCatching { NSString.stringWithContentsOfFile(c.path, NSUTF8StringEncoding, null)?.take(HEADER_CHARS) }.getOrNull()
            head != null && RatingRules.crashVersion(head) == version
        }
        val ok = RatingRules.mayAsk(
            fromPlay = fromAppStore(),
            alreadyAsked = false,
            longRides = runCatching { IosAppGraph.database.tripDao().countFinishedRides(RatingRules.MIN_RIDE_KM) }.getOrDefault(0),
            lastCrashAtMs = crashes.maxOfOrNull { it.modifiedMs },
            crashedOnThisVersion = crashedOnThisVersion,
            nowMs = System.currentTimeMillis(),
        )
        if (!ok) return
        asked = true
        Log.i(TAG, "Asking for an App Store rating")
        val scene = UIApplication.sharedApplication.connectedScenes
            .filterIsInstance<UIWindowScene>()
            .firstOrNull { it.activationState == UISceneActivationStateForegroundActive }
        if (scene != null) SKStoreReviewController.requestReviewInScene(scene)
    }

    /**
     * An App Store install, as Android checks for Play: its receipt is named
     * "receipt". TestFlight's is "sandboxReceipt", and Xcode builds have none.
     */
    private fun fromAppStore(): Boolean =
        NSBundle.mainBundle.appStoreReceiptURL?.lastPathComponent == "receipt"

    private const val TAG = "RatingPrompt"
    private const val KEY_ASKED = "asked"
    private const val HEADER_CHARS = 400
}
