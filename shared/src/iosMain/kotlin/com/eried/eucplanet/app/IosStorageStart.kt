package com.eried.eucplanet.app

import androidx.room.useWriterConnection
import com.eried.eucplanet.platform.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import platform.Foundation.NSProcessInfo

/**
 * The iPhone's half of Android's StorageStart: the database would not open at
 * launch for lack of storage. MainViewController then shows the shared
 * StorageFullStartScreen and nothing else, as MainActivity does: every list
 * would come up empty and read as lost, when it is all still there.
 *
 * Android looks again by restarting itself once there is room. An iPhone app
 * does not end itself, so here the database is opened again, and the start's
 * database steps, which wait for it (IosAppStart), run then.
 *
 * SIMCTL_CHILD_EUC_STORAGE_FULL=N fails the first N opens as a full phone
 * would, to see the screen on the simulator, which cannot fill its storage.
 */
internal object IosStorageStart {
    private const val TAG = "StorageStart"

    private val _dataUnavailable = MutableStateFlow(false)
    val dataUnavailable: StateFlow<Boolean> = _dataUnavailable.asStateFlow()

    /** A retry the rider asked for found no room yet. */
    private val _stillFull = MutableStateFlow(false)
    val stillFull: StateFlow<Boolean> = _stillFull.asStateFlow()

    private var hookFailuresLeft =
        (NSProcessInfo.processInfo.environment["EUC_STORAGE_FULL"] as? String)?.toIntOrNull() ?: 0

    /** At launch, before anything reads the database. */
    fun check() {
        if (!runBlocking { opensOrIsNotFull() }) {
            Log.e(TAG, "The database would not open for lack of storage; waiting for room")
            _dataUnavailable.value = true
        }
    }

    /** Looks again: [sayIfNot] when the rider asked, so the screen can say there is still no room. */
    fun retry(sayIfNot: Boolean) {
        if (!_dataUnavailable.value) return
        MainScope().launch {
            if (opensOrIsNotFull()) {
                Log.i(TAG, "The database opens again")
                _stillFull.value = false
                _dataUnavailable.value = false
            } else if (sayIfNot) {
                _stillFull.value = true
            }
        }
    }

    /**
     * False only when the database fails to open for lack of room. Any other
     * failure is the database's own and the app carries on as before. SQLite
     * on a phone with no room says so, or only that it cannot open its side
     * files, so a failed open with under 10 MB free counts as full too.
     */
    private suspend fun opensOrIsNotFull(): Boolean {
        val error = withContext(Dispatchers.IO) {
            runCatching {
                if (hookFailuresLeft > 0) {
                    hookFailuresLeft--
                    error("database or disk is full (EUC_STORAGE_FULL)")
                }
                IosAppGraph.database.useWriterConnection { it.usePrepared("SELECT 1") { s -> s.step() } }
            }.exceptionOrNull()
        } ?: return true
        Log.w(TAG, "The database did not open: $error")
        return !(error.isOutOfStorage() || documentsFreeBytes() < STORAGE_FULL_BELOW_BYTES)
    }

    private const val STORAGE_FULL_BELOW_BYTES = 10L * 1024 * 1024
}
