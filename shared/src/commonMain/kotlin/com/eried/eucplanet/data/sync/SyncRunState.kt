package com.eried.eucplanet.data.sync

import com.eried.eucplanet.platform.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * One rider-started "Sync all" and what its screen shows: whether it runs,
 * whether a cancel is on its way, the progress, the result, and the conflict
 * question while the rider decides. The backup folder's and Dropbox's Sync
 * all both keep one (IosFolderSync, IosDropboxSync); only one of them runs
 * at a time, which the callers check. Android's SyncManager keeps one for
 * both, so its folder and Dropbox passes never run together.
 *
 * [swallowErrors]: a pass that fails is logged and ends (the iPhone, where an
 * uncaught failure ends the app). Android passes false: the failure goes on to
 * the app's handler, which turns a full phone into the storage warning.
 */
class SyncRunState(
    private val scope: CoroutineScope,
    private val tag: String,
    private val swallowErrors: Boolean = true,
) {
    private var job: Job? = null
    private var choice: CompletableDeferred<SyncChoice>? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _cancelling = MutableStateFlow(false)
    val cancelling: StateFlow<Boolean> = _cancelling.asStateFlow()

    private val _progress = MutableStateFlow<Pair<Int, Int>?>(null)
    val progress: StateFlow<Pair<Int, Int>?> = _progress.asStateFlow()

    private val _result = MutableStateFlow<SyncResult?>(null)
    val result: StateFlow<SyncResult?> = _result.asStateFlow()
    fun consumeResult() { _result.value = null }

    /** How many conflicts the question is about, while the rider decides. */
    private val _conflictCount = MutableStateFlow<Int?>(null)
    val conflictCount: StateFlow<Int?> = _conflictCount.asStateFlow()

    /** The question is up. */
    private val _conflict = MutableStateFlow(false)
    val conflict: StateFlow<Boolean> = _conflict.asStateFlow()

    /** The first conflict is the settings file, which the question words differently. */
    private val _firstSettings = MutableStateFlow(false)
    val firstSettings: StateFlow<Boolean> = _firstSettings.asStateFlow()

    /** What the sync asks and tells while it runs. */
    val ui: DropboxSyncUi = object : DropboxSyncUi {
        override suspend fun askConflict(count: Int, firstSettings: Boolean): SyncChoice {
            val d = CompletableDeferred<SyncChoice>()
            choice = d
            _firstSettings.value = firstSettings
            _conflictCount.value = count
            _conflict.value = true
            val picked = d.await()
            _conflict.value = false
            _conflictCount.value = null
            choice = null
            return picked
        }
        override fun progress(done: Int, total: Int) { _progress.value = done to total }
        override fun result(result: SyncResult) { _result.value = result }
    }

    /**
     * Runs [block] as the Sync all; false, doing nothing, when one already runs.
     * [onStart] runs at once when it does start, before the pass; [onEnd] after
     * it, however it ended, once the state is reset.
     */
    fun start(
        onStart: () -> Unit = {},
        onEnd: () -> Unit = {},
        block: suspend (DropboxSyncUi) -> Unit,
    ): Boolean {
        if (!_running.compareAndSet(expect = false, update = true)) return false
        onStart()
        job = scope.launch {
            try {
                block(ui)
            } catch (e: Exception) {
                if (e is CancellationException || !swallowErrors) throw e
                Log.w(tag, "sync failed: ${e.message}")
            } finally {
                _progress.value = null
                _conflict.value = false
                _conflictCount.value = null
                choice = null
                _cancelling.value = false
                onEnd()
                _running.value = false
            }
        }
        return true
    }

    /** The rider's answer to the conflict question. */
    fun resolve(picked: SyncChoice) {
        choice?.complete(picked)
    }

    /** The file in flight finishes, then the pass stops; false when nothing ran. */
    fun cancel(): Boolean {
        if (!_running.value) return false
        _cancelling.value = true
        choice?.complete(SyncChoice.CANCEL)
        job?.cancel()
        return true
    }
}
