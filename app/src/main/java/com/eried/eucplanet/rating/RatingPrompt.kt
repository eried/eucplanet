package com.eried.eucplanet.rating

import android.content.Context
import android.os.Build
import android.util.Log
import com.eried.eucplanet.data.db.TripDao
import com.eried.eucplanet.data.repository.TripRepository
import com.eried.eucplanet.util.CrashHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Asks once for a Play rating, as quietly as possible: after a ride ends, only
 * on a Play install, after ten real rides, with no recent crash. Google's own
 * card shows it, and Google may still decide not to. The rider is marked as
 * asked the moment the card is requested, so it never comes back.
 */
class RatingPrompt(
    private val context: Context,
    private val tripRepository: TripRepository,
    private val tripDao: TripDao,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var asked: Boolean
        get() = prefs.getBoolean(KEY_ASKED, false)
        set(value) { prefs.edit().putBoolean(KEY_ASKED, value).apply() }

    private val _rideEnded = MutableStateFlow(false)
    /** A ride ended since the last look; the screen decides when to look. */
    val rideEnded: StateFlow<Boolean> = _rideEnded.asStateFlow()

    /** Watches for the end of a ride. Nothing else runs until one ends. */
    fun start() {
        if (asked) return
        scope.launch {
            var wasRecording = tripRepository.recording.value
            tripRepository.recording.collect { now ->
                if (wasRecording && !now) _rideEnded.value = true
                wasRecording = now
            }
        }
    }

    /**
     * True once, when the card may be shown now. Clears the ride-ended mark
     * either way, so the rules are checked once per ride.
     */
    suspend fun takeIfDue(): Boolean = withContext(Dispatchers.IO) {
        _rideEnded.value = false
        if (asked) return@withContext false
        val crashes = CrashHandler.listCrashes(context)
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()
        val crashedOnThisVersion = version != null && crashes.any { f ->
            runCatching { RatingRules.crashVersion(f.readText().take(HEADER_CHARS)) }.getOrNull() == version
        }
        val ok = RatingRules.mayAsk(
            fromPlay = installedFromPlay(),
            alreadyAsked = false,
            longRides = tripDao.countFinishedRides(RatingRules.MIN_RIDE_KM),
            lastCrashAtMs = crashes.maxOfOrNull { it.lastModified() },
            crashedOnThisVersion = crashedOnThisVersion,
            nowMs = System.currentTimeMillis(),
        )
        if (ok) {
            asked = true
            Log.i(TAG, "Asking for a Play rating")
        }
        ok
    }

    private fun installedFromPlay(): Boolean = runCatching {
        val pm = context.packageManager
        val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pm.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION") pm.getInstallerPackageName(context.packageName)
        }
        installer == "com.android.vending"
    }.getOrDefault(false)

    private companion object {
        const val TAG = "RatingPrompt"
        const val PREFS = "rating_prompt"
        const val KEY_ASKED = "asked"
        const val HEADER_CHARS = 400
    }
}
