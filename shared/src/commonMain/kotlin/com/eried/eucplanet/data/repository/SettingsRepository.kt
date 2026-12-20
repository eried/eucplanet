package com.eried.eucplanet.data.repository

import com.eried.eucplanet.data.model.knownWheels
import com.eried.eucplanet.data.model.withAddedDates
import com.eried.eucplanet.data.model.ADVANCED_SPECS
import com.eried.eucplanet.data.model.BatteryPercentSettings
import com.eried.eucplanet.data.model.ProximityLockSettings
import com.eried.eucplanet.data.model.TpmsSettings
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.VoiceCommandSettings
import com.eried.eucplanet.data.model.HudDiscoveryMode
import com.eried.eucplanet.data.model.ShareSettings
import com.eried.eucplanet.data.store.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.eried.eucplanet.platform.Log

/**
 * Collects [source] once on [scope] and hands the latest value to every
 * collector of the result.
 *
 * Each watcher of the store's flow used to parse the whole settings JSON
 * itself, on its own thread: about 65 parses on the main thread per cold
 * start, and one per watcher (77) for a single toggle. Now the blob is parsed
 * once per change, off the main thread. A write that leaves the settings
 * equal no longer reaches the watchers. Nothing is emitted before the first
 * real load, as before.
 */
fun shareSettings(
    source: Flow<AppSettings>,
    scope: CoroutineScope,
    retryDelayMs: Long = 2_000,
): Flow<AppSettings> =
    source
        // One shared collector means one read error would stop every watcher
        // at once, silently. Keep the last good settings and read again.
        .retryWhen { cause, attempt ->
            if (cause is CancellationException) return@retryWhen false
            Log.w("SettingsRepository", "Settings read failed (attempt ${attempt + 1}), retrying", cause)
            delay(retryDelayMs)
            true
        }
        .stateIn<AppSettings?>(scope, SharingStarted.Eagerly, null).filterNotNull()

/** One per app: Android hands it to Koin from AppModule, iOS builds it at start. */
class SettingsRepository(
    private val store: SettingsStore
) {
    // App-scoped so a fire-and-forget write survives a short-lived caller (e.g.
    // the scan sheet being dismissed the instant the rider picks a wheel).
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** One parse per change, shared by every watcher. See [shareSettings]. */
    // The store hands out the same parsed object until a setting is saved, so
    // the clamp is worked out once per object too.
    private val sanitizedOf =
        com.eried.eucplanet.util.ByInstance<AppSettings, AppSettings> { it.sanitized() }

    val settings: Flow<AppSettings> = shareSettings(store.settings.map { sanitizedOf.get(it) }, scope)

    // Completed by the store's first emission. DataStore has no synchronous
    // read, so until then [current] can only hold the defaults.
    private val firstLoad = CompletableDeferred<Unit>()

    /**
     * The latest sanitized settings, kept warm.
     *
     * [get] re-parses the whole JSON blob on every call, which the telemetry,
     * alarm, watch, HUD and Garmin loops were doing several times a second
     * between them. Reads here cost a field load. A write that lands in the
     * same instant shows up one emission later, which those loops tolerate.
     *
     * Holds the defaults until the store has been read once; a loop that
     * starts at process birth should use [currentOrLoad] so its first tick
     * does not act on them.
     */
    private val _current = kotlinx.coroutines.flow.MutableStateFlow(AppSettings().sanitized())
    val current: StateFlow<AppSettings> = _current

    init {
        // The value first, then the signal. With the signal first (it used to
        // be raised from an onEach ahead of the value), a caller of
        // [currentOrLoad] woken by it could read [current] a moment before the
        // loaded settings were in it and act on the defaults.
        scope.launch {
            settings.collect {
                _current.value = it
                firstLoad.complete(Unit)
            }
        }
    }

    /** [current] once the store has been read at least once. Free after that. */
    suspend fun currentOrLoad(): AppSettings {
        if (!firstLoad.isCompleted) firstLoad.await()
        return current.value
    }

    suspend fun get(): AppSettings = sanitizedOf.get(store.get())

    suspend fun update(settings: AppSettings) {
        store.update(settings.withAddedDates(com.eried.eucplanet.platform.System.currentTimeMillis()))
    }

    /** [update] that says whether the settings were saved (false when the
     *  phone is full). For callers that must not report success otherwise. */
    suspend fun saveReporting(settings: AppSettings): Boolean = store.saveReporting(settings)

    /** Read-modify-write for callers that only want to change a field or two.
     *  The read happens inside the store's transaction, so two changes made in
     *  the same breath (a text field writing per keystroke, two toggles tapped
     *  quickly) cannot overwrite each other's fields. */
    suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.update { current ->
            transform(current.sanitized()).withAddedDates(com.eried.eucplanet.platform.System.currentTimeMillis())
        }
    }

    suspend fun updateLastDevice(address: String, name: String) {
        update { current ->
            current.copy(
                lastDeviceAddress = address,
                lastDeviceName = name,
                bluetooth = current.bluetooth.copy(
                    knownWheels = current.knownWheels.withConnected(address, name, com.eried.eucplanet.platform.System.currentTimeMillis()),
                ),
            )
        }
    }

    /** Sets a known wheel's protocol by hand; null puts it back on Auto. Adds the wheel if new. */
    suspend fun setWheelProtocol(address: String, name: String?, protocol: String?) {
        update { current ->
            val list = current.knownWheels
            val updated = if (list.any { it.address == address })
                list.map { if (it.address == address) it.copy(protocol = protocol, name = name ?: it.name) else it }
            else list + com.eried.eucplanet.data.model.KnownWheel(address, name, protocol)
            current.copy(bluetooth = current.bluetooth.copy(knownWheels = updated))
        }
    }

    /** Removes a known wheel. When it was the last one connected, auto-connect stops reaching for it. */
    suspend fun forgetWheel(address: String) {
        update { current ->
            val wasLast = current.lastDeviceAddress == address
            current.copy(
                bluetooth = current.bluetooth.copy(knownWheels = current.knownWheels.filterNot { it.address == address }),
                lastDeviceAddress = if (wasLast) null else current.lastDeviceAddress,
                lastDeviceName = if (wasLast) null else current.lastDeviceName,
            )
        }
    }

    /** Fire-and-forget [updateLastDevice] on the repository's own scope, so the
     *  persist can't be cancelled by a caller whose lifecycle just ended. */
    fun updateLastDeviceAsync(address: String, name: String) {
        scope.launch { updateLastDevice(address, name) }
    }
}

/**
 * Every settings read passes through here, so no consumer ever sees a value
 * outside what the UI would let a rider pick. Top level so
 * AdvancedSettingsSpecGuardTest can run it without a store.
 */
fun AppSettings.sanitized(): AppSettings = copy(
    // A layout saved while a since-removed metric was offered: its tile goes,
    // rather than staying as a raw key over a dash.
    dashboardMetricOrder = withoutRetiredMetrics(dashboardMetricOrder),
    dashboardCompositeMetrics = withoutRetiredCells(dashboardCompositeMetrics),
    voiceVolumePercent = voiceVolumePercent.coerceIn(10, 100),
    // The UI's range. An imported 0 or less made the voice loop's delay
    // return at once: a spinning thread repeating the report without end.
    voiceIntervalSeconds = voiceIntervalSeconds.coerceIn(10, 300),
    // The longest preset bounds the history the dashboard keeps.
    dashboardRollingWindowSeconds = dashboardRollingWindowSeconds.coerceIn(
        com.eried.eucplanet.ui.settings.ROLLING_WINDOW_PRESETS_SECONDS.min(),
        com.eried.eucplanet.ui.settings.ROLLING_WINDOW_PRESETS_SECONDS.max(),
    ),
    autoRecordStopIdleSeconds = autoRecordStopIdleSeconds.coerceAtLeast(30),
    // What the dialog lets a rider save: a synced file cannot ask for 300%, or 80.
    chargingNotifyCustomPct = com.eried.eucplanet.service.ChargeAlertPolicy
        .sanitizeCustom(chargingNotifyCustomPct),
    // Weather settings from a synced or hand-edited file: clamp the
    // window, reset unknown preferences.
    weather = weather.copy(
        // Window in hours, clamped. Two is the shortest that draws a
        // curve, a week is where every source runs out.
        windowHours = weather.windowHours.coerceIn(2, 168),
        prefHot = weather.prefHot.takeIf { it in PREF_VALUES } ?: "NEUTRAL",
        prefCold = weather.prefCold.takeIf { it in PREF_VALUES } ?: "NEUTRAL",
        prefRain = weather.prefRain.takeIf { it in PREF_VALUES } ?: "DISLIKE",
        prefSnow = weather.prefSnow.takeIf { it in PREF_VALUES } ?: "DISLIKE",
        prefWind = weather.prefWind.takeIf { it in PREF_VALUES } ?: "DISLIKE",
        prefNight = weather.prefNight.takeIf { it in PREF_VALUES } ?: "NEUTRAL",
        prefGolden = weather.prefGolden.takeIf { it in PREF_VALUES } ?: "NEUTRAL",
    ),
    // Clamp every Advanced knob to its spec range so a 0 / negative / absurd
    // value (from an imported or Dropbox-synced settings file, not just the
    // steppers) can never busy-loop a delay(), divide by zero, or starve the
    // BLE/IO loops. Every settings read, get() and the settings Flow,
    // passes through here, so consumers never see an unsafe value.
    advanced = ADVANCED_SPECS.fold(advanced) { a, s -> s.set(a, s.get(a).coerceIn(s.range)) },
    // A hand-edited or synced file could carry a floor above full charge, or
    // a cell count that makes every pack read 100%. Clamped here so the
    // estimate never sees a value the UI would not let a rider pick.
    batteryPercent = batteryPercent.copy(
        // Same rule as unlockWhen below: a mode this build does not know
        // falls back to the wheel's own number rather than to a guess.
        mode = batteryPercent.mode.takeIf { it in BatteryPercentSettings.MODE_VALUES }
            ?: BatteryPercentSettings.MODE_WHEEL,
        minimumCellVoltageMv = batteryPercent.minimumCellVoltageMv.coerceIn(
            BatteryPercentSettings.MIN_CELL_MV, BatteryPercentSettings.MAX_CELL_MV),
        maximumCellVoltageMv = batteryPercent.maximumCellVoltageMv.coerceIn(
            BatteryPercentSettings.MIN_FULL_MV, BatteryPercentSettings.MAX_FULL_MV),
        seriesCells = batteryPercent.seriesCells.coerceIn(
            BatteryPercentSettings.SERIES_RANGE.first,
            BatteryPercentSettings.SERIES_RANGE.last),
        capacityWh = batteryPercent.capacityWh.coerceIn(
            0, BatteryPercentSettings.MAX_CAPACITY_WH),
    ),
    // A cue or an unknown-reply this build does not know would fall
    // through every when() to silence, which is the one behaviour a rider
    // cannot tell apart from the feature being broken. Fall back to the
    // defaults instead, so an unrecognised value is merely ignored.
    voiceCommands = voiceCommands.copy(
        promptCue = voiceCommands.promptCue.takeIf { it in VoiceCommandSettings.CUES }
            ?: VoiceCommandSettings.CUE_BEEP,
        unknownCue = voiceCommands.unknownCue.takeIf { it in VoiceCommandSettings.UNKNOWNS }
            ?: VoiceCommandSettings.UNKNOWN_MESSAGE,
        headsetAction = voiceCommands.headsetAction.takeIf { it in VoiceCommandSettings.HEADSET_ACTIONS }
            ?: VoiceCommandSettings.HEADSET_LISTEN,
        musicWhileListening = voiceCommands.musicWhileListening.takeIf { it in VoiceCommandSettings.MUSIC_MODES }
            ?: VoiceCommandSettings.MUSIC_PAUSE,
    ),
    // A horn mode this build does not know (a newer backup) falls back to the
    // wheel's own horn, which every build understands.
    horn = (if (horn.mode in com.eried.eucplanet.data.model.HornSettings.MODES) horn
        else horn.copy(mode = com.eried.eucplanet.data.model.HornSettings.MODE_WHEEL)).let {
        // The wheel only knows 1..9; anything else would be refused or worse.
        it.copy(
            beepVolumeStopped = it.beepVolumeStopped.coerceIn(1, 9),
            beepVolumeRiding = it.beepVolumeRiding.coerceIn(1, 9),
        )
    },
    // An imported or Dropbox-synced file can carry an unlockWhen this build
    // does not know. Fall back to never rather than letting an unrecognised
    // value decide when a wheel unlocks itself.
    proximityLock = if (proximityLock.unlockWhen in ProximityLockSettings.UNLOCK_WHEN_VALUES) {
        proximityLock
    } else {
        proximityLock.copy(unlockWhen = ProximityLockSettings.UNLOCK_WHEN_NEVER)
    },
    // A pressure unit this build cannot convert would fall through the
    // formatter to kPa, changing every pressure in the app by a factor of
    // a hundred without saying so. Blank is the documented "follow the
    // unit system" value, so an unrecognised one lands there.
    tpms = tpms.copy(
        pressureUnit = tpms.pressureUnit.takeIf {
            it in TpmsSettings.PRESSURE_UNIT_VALUES
        } ?: "",
    ),
    // An unknown discovery mode (hand-edited or newer file) falls back to
    // AUTO, which never uses the saved IP.
    hudDiscoveryMode = hudDiscoveryMode.takeIf { it in HudDiscoveryMode.VALUES }
        ?: HudDiscoveryMode.AUTO,
    // The share relay is dialled as a WebSocket. A file carrying an http
    // URL, a hostname, or junk would fail at the OkHttp request builder,
    // inside the coroutine that opens a group, so it is reset here instead.
    share = share.copy(
        relayUrl = share.relayUrl.takeIf { ShareSettings.isValidRelayUrl(it) }
            ?: ShareSettings.DEFAULT_RELAY_URL
    ),
)

private val PREF_VALUES = setOf("DISLIKE", "NEUTRAL", "LIKE")

/**
 * Metric keys the app once offered as dashboard tiles and no longer has.
 * HEADROOM was listed but never computed, so its tile only ever showed "--".
 */
val RETIRED_METRIC_KEYS = setOf("HEADROOM")

/** [order] (the comma-separated tile list) without the [RETIRED_METRIC_KEYS]. */
fun withoutRetiredMetrics(order: String): String =
    if (RETIRED_METRIC_KEYS.none { it in order }) order
    else order.split(",").filterNot { it.trim() in RETIRED_METRIC_KEYS }.joinToString(",")

/**
 * [composites] (the stacked tiles, `{ "M:id": { "layout", "cells", "cellStats" } }`)
 * without cells showing one of the [RETIRED_METRIC_KEYS]. The cell goes with
 * its statistic, the tile and its other cells stay; a stack left with fewer
 * cells than its layout draws the ones it has, as one saved half-filled does.
 */
fun withoutRetiredCells(composites: String): String {
    if (RETIRED_METRIC_KEYS.none { it in composites }) return composites
    val root = runCatching { com.eried.eucplanet.platform.JSONObject(composites) }.getOrNull() ?: return composites
    val ids = root.keys().asSequence().toList()
    for (id in ids) {
        val node = root.optJSONObject(id) ?: continue
        val cells = node.optJSONArray("cells") ?: continue
        val stats = node.optJSONArray("cellStats")
        val keptCells = com.eried.eucplanet.platform.JSONArray()
        val keptStats = com.eried.eucplanet.platform.JSONArray()
        for (i in 0 until cells.length()) {
            val key = cells.optString(i)
            if (key in RETIRED_METRIC_KEYS) continue
            keptCells.put(key)
            if (stats != null && i < stats.length()) keptStats.put(stats.optString(i))
        }
        node.put("cells", keptCells)
        if (stats != null) node.put("cellStats", keptStats)
    }
    return root.toString()
}

/** Moves [address] to the front as just connected, keeping its protocol choice. */
fun List<com.eried.eucplanet.data.model.KnownWheel>.withConnected(
    address: String, name: String?, atMs: Long,
): List<com.eried.eucplanet.data.model.KnownWheel> {
    val old = firstOrNull { it.address == address }
    val entry = (old ?: com.eried.eucplanet.data.model.KnownWheel(address, name))
        .copy(name = name ?: old?.name, lastConnectedMs = atMs)
    return listOf(entry) + filterNot { it.address == address }
}
