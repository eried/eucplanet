package com.eried.eucplanet.data.sync

/**
 * Trip files no upload may take yet: the one still being recorded and the one
 * in its discard grace. Every sync pass (backup folder, Dropbox, leaderboard)
 * skips them, so a trip the rider discards in the grace never reaches a backup
 * or the leaderboard, and a half-written recording is never mirrored. The
 * trip recorder keeps it current.
 */
object TripSyncHold {
    @kotlin.concurrent.Volatile
    private var held: Set<String> = emptySet()

    fun set(fileNames: Collection<String>) {
        held = fileNames.mapTo(HashSet()) { it.lowercase() }
    }

    fun isHeld(fileName: String): Boolean = fileName.lowercase() in held
}
