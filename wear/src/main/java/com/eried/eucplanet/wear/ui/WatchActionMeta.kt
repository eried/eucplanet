package com.eried.eucplanet.wear.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeMute
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.ui.graphics.vector.ImageVector
import com.eried.eucplanet.wear.R

/**
 * Watch-side icon + label registry, keyed by phone action key (the string
 * the Data Layer carries from the phone).
 *
 * KEEP IN SYNC with `com.eried.eucplanet.data.model.ActionCatalog` in the
 * `app` module. The catalog is the single source of truth for which keys
 * are eyes-free-safe (i.e. WATCH-bindable). The watch lives in its own
 * Gradle module without an `app/` dependency, so this file maintains its
 * own mapping, but the mapping is now consolidated into one table so the
 * icon and label entries can never drift out of sync key-wise (adding an
 * entry covers both). Labels stay watch-specific (`watch_action_*`) because
 * the watch screen needs shorter strings than the phone's `action_chip_*`.
 */
private data class WatchActionEntry(
    val icon: ImageVector,
    @StringRes val labelRes: Int
)

private val WATCH_ACTION_TABLE: Map<String, WatchActionEntry> = mapOf(
    "HORN" to WatchActionEntry(Icons.Filled.Campaign, R.string.watch_action_horn),
    "LIGHT_TOGGLE" to WatchActionEntry(Icons.Filled.FlashlightOn, R.string.watch_action_light),
    "LOCK_TOGGLE" to WatchActionEntry(Icons.Filled.Lock, R.string.watch_action_lock),
    "SAFETY_TOGGLE" to WatchActionEntry(Icons.Filled.Shield, R.string.watch_action_safety),
    "SAFETY_ON" to WatchActionEntry(Icons.Filled.Shield, R.string.watch_action_safety_on),
    "SAFETY_OFF" to WatchActionEntry(Icons.Filled.Shield, R.string.watch_action_safety_off),
    "VOICE_ANNOUNCE" to WatchActionEntry(Icons.Filled.RecordVoiceOver, R.string.watch_action_voice),
    // Without it a Listen binding hid the button: no icon, no button.
    "VOICE_LISTEN" to WatchActionEntry(Icons.Filled.Mic, R.string.watch_action_listen),
    "RECORD_TOGGLE" to WatchActionEntry(Icons.Filled.FiberManualRecord, R.string.watch_action_record),
    "RECORD_START" to WatchActionEntry(Icons.Filled.FiberManualRecord, R.string.watch_action_record_start),
    "RECORD_STOP" to WatchActionEntry(Icons.Filled.FiberManualRecord, R.string.watch_action_record_stop),
    "MUSIC_START" to WatchActionEntry(Icons.Filled.LibraryMusic, R.string.watch_action_music_start),
    "MEDIA_PLAY_PAUSE" to WatchActionEntry(Icons.Filled.PlayArrow, R.string.watch_action_media_play),
    "MEDIA_PAUSE" to WatchActionEntry(Icons.Filled.Pause, R.string.watch_action_media_pause),
    "MEDIA_NEXT" to WatchActionEntry(Icons.Filled.SkipNext, R.string.watch_action_media_next),
    "MEDIA_PREVIOUS" to WatchActionEntry(Icons.Filled.SkipPrevious, R.string.watch_action_media_prev),
    "PHONE_VOLUME_UP" to WatchActionEntry(Icons.AutoMirrored.Filled.VolumeUp, R.string.watch_action_phone_volume_up),
    "PHONE_VOLUME_DOWN" to WatchActionEntry(Icons.AutoMirrored.Filled.VolumeDown, R.string.watch_action_phone_volume_down),
    "PHONE_MUTE_TOGGLE" to WatchActionEntry(Icons.AutoMirrored.Filled.VolumeMute, R.string.watch_action_phone_mute),
    "PHONE_TORCH_TOGGLE" to WatchActionEntry(Icons.Filled.FlashlightOff, R.string.watch_action_phone_torch),
    "ENGINE_SOUND_TOGGLE" to WatchActionEntry(Icons.Filled.GraphicEq, R.string.watch_action_engine_sound)
)

internal fun iconForAction(action: String): ImageVector? =
    WATCH_ACTION_TABLE[action]?.icon

/** Short user-facing label for the action, in the watch's locale. */
internal fun labelForAction(context: Context, action: String): String? =
    WATCH_ACTION_TABLE[action]?.labelRes?.let { context.getString(it) }
