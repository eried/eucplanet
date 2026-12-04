package com.eried.eucplanet.data.repository

import com.eried.eucplanet.resources.Res
import com.eried.eucplanet.resources.warnings_settings_reset_body
import com.eried.eucplanet.resources.warnings_settings_reset_title
import com.eried.eucplanet.resources.warnings_storage_full_body
import com.eried.eucplanet.resources.warnings_storage_full_title
import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.jetbrains.compose.resources.StringResource

/**
 * The "Needs attention" list both phones keep (Android's AppHealthRepository,
 * the iPhone's IosAppHealth): the warnings in the order they came, the full
 * phone card and its spoken notice, and the settings reset card. Each phone
 * adds its own permission checks on top and answers the few things only it
 * knows through the constructor.
 *
 * The list changes through [MutableStateFlow.update], which is atomic, so a
 * recording's thread, a settings write and the screen can all raise or clear
 * warnings at once without losing one.
 */
abstract class AppWarnings(
    /** A clock that only moves forward, in ms, for the notice throttle. */
    private val monotonicMs: () -> Long,
    /** Free space where the app keeps its files, in bytes. */
    private val freeBytes: () -> Long,
    /** Whether a failed write failed because the phone is out of room. */
    private val isOutOfStorage: (Throwable) -> Boolean,
    /** Says a line now, over any screen (AppNotifier.post). */
    private val say: (StringResource) -> Unit,
    /** Says a line once the first screen shows (AppNotifier.postForStart). */
    private val sayAtStart: (StringResource) -> Unit,
) {
    private val _warnings = MutableStateFlow<List<AppWarning>>(emptyList())
    val warnings: StateFlow<List<AppWarning>> = _warnings.asStateFlow()

    /** Adds [warning], or replaces the one with its id in place, so it keeps its slot across refreshes. */
    open fun upsert(warning: AppWarning) {
        _warnings.update { current ->
            val idx = current.indexOfFirst { it.id == warning.id }
            if (idx == -1) current + warning else current.toMutableList().also { it[idx] = warning }
        }
    }

    open fun dismiss(id: String) {
        _warnings.update { current -> if (current.any { it.id == id }) current.filterNot { it.id == id } else current }
    }

    fun has(id: String): Boolean = _warnings.value.any { it.id == id }

    /** Where the full phone card leads: the phone's storage page, or the app's own where there is none. */
    protected abstract fun openStorage()

    @Volatile private var lastStorageNoticeMs = Long.MIN_VALUE

    /**
     * The phone is out of storage: a trip recording stopped, or something
     * could not be saved. It stays until the phone has room again, see
     * [refreshStorageWarning]. Said out loud as well, wherever the rider is:
     * the card alone is a small triangle on the dashboard, and a recording
     * that stopped went by without a word. Not once per failed write though,
     * a full phone fails many in a row.
     */
    fun noteStorageFull() {
        upsert(
            AppWarning(
                id = STORAGE_FULL_ID,
                titleRes = Res.string.warnings_storage_full_title,
                bodyRes = Res.string.warnings_storage_full_body,
                fix = { openStorage() },
            )
        )
        val now = monotonicMs()
        val last = lastStorageNoticeMs
        if (last != Long.MIN_VALUE && now - last < STORAGE_NOTICE_GAP_MS) return
        lastStorageNoticeMs = now
        say(Res.string.warnings_storage_full_title)
    }

    /**
     * The settings file could not be read and the app started from the
     * defaults. Said once, and kept as a card that leads to Backups, where a
     * settings backup is restored. It goes when the rider has followed it, or
     * with the app: the next start reads a sound file.
     */
    fun noteSettingsReset() {
        upsert(
            AppWarning(
                id = SETTINGS_RESET_ID,
                titleRes = Res.string.warnings_settings_reset_title,
                bodyRes = Res.string.warnings_settings_reset_body,
                fix = { dismiss(SETTINGS_RESET_ID) },
                settingsTab = SETTINGS_TAB_BACKUPS,
            )
        )
        sayAtStart(Res.string.warnings_settings_reset_title)
    }

    /**
     * A write failed. Raises the storage warning when the cause is a phone out
     * of room, and says whether it was; any other failure is the caller's.
     */
    fun noteWriteFailed(e: Throwable): Boolean {
        if (!isOutOfStorage(e)) return false
        noteStorageFull()
        return true
    }

    /**
     * A setting could not be saved. The rider is usually on a settings screen
     * then, away from the dashboard card, so it is said there as well (through
     * the storage notice's own throttle), not once per keystroke.
     */
    fun noteSettingNotSaved(e: Throwable) {
        noteWriteFailed(e)
    }

    /**
     * Clears the storage warning once the phone has room again. Free space is
     * the test, not a write that happened to succeed: a full phone can still
     * take a few bytes, and the warning used to clear itself on the next
     * recording attempt while nothing could be saved.
     */
    fun refreshStorageWarning() {
        if (!has(STORAGE_FULL_ID)) return
        if (freeBytes() >= STORAGE_OK_BYTES) dismiss(STORAGE_FULL_ID)
    }

    companion object {
        const val STORAGE_FULL_ID = "storage.full"
        const val SETTINGS_RESET_ID = "settings.reset"
        /** Room enough to call the phone not full again. */
        const val STORAGE_OK_BYTES = 10L * 1024 * 1024
        /** The spoken full phone notice, at most this often. */
        const val STORAGE_NOTICE_GAP_MS = 5_000L
        /** SettingsScreen's "Backups & leaderboards" section. */
        const val SETTINGS_TAB_BACKUPS = 4
    }
}
