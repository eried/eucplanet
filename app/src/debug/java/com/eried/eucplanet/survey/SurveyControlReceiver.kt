package com.eried.eucplanet.survey

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.eried.eucplanet.data.model.GeoPoint
import com.eried.eucplanet.data.model.NavMode
import com.eried.eucplanet.data.model.NavRoute
import com.eried.eucplanet.data.model.TravelMode
import com.eried.eucplanet.data.model.Waypoint
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.nav.NavigationEngine
import com.eried.eucplanet.service.WheelService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

/**
 * Debug-only receiver that lets a host script (Python + adb shell am broadcast)
 * drive the app. Actions:
 *
 *   - SURVEY_APPLY: overwrite the dashboard layout JSON blobs in AppSettings
 *     so the next screenshot shows a freshly randomised configuration.
 *   - SURVEY_CONNECT_VIRTUAL: start WheelService with VIRTUAL:<id> so there
 *     is live telemetry on the dashboard when the screenshots are captured.
 *   - SURVEY_SOUND: play one beep (kind=beep) or speak one line (kind=voice),
 *     so the warm-route timing can be checked on a machine with no alarm firing;
 *     kind=engine_decel plays the Settings preview of a throttle chop with the
 *     engine picked (revs up, lets off, pops), which no virtual wheel rides.
 *   - SURVEY_SET: notif_actions (CSV) and warm_route_ms, the two settings the
 *     battery checks need to change without walking the settings screens;
 *     adv="id=value,id=value" sets any Advanced setting by its registry id
 *     (gpsParkedDelaySec=10, graphSampleIntervalMs=250...);
 *     engine=<key> switches engine sound on with that engine ("V8_MUSCLE"...)
 *     and engine=off switches it off;
 *     engo_fake_pair=true remembers made-up ENGO glasses (switched off, so
 *     nothing dials them) and false forgets them, so the glasses' page
 *     settings can be seen and screenshotted with no glasses.
 *     tpms_cap="AA:BB:CC:DD:EE:FF,kpa,volts" pairs a made-up tyre cap and
 *     gives it one reading (volts, or "75%" for a cap that sends a percent),
 *     so the tyre rows, tiles and alarms can be seen with no cap.
 *   - SURVEY_IMPORT_SQUARE: copy /data/local/tmp/<file> (a .rd5 or .pmtiles
 *     square, made readable with chmod 644) into the offline folder, which
 *     adb cannot write as the app.
 *   - SURVEY_STATS: log what the runtime has allocated and collected since
 *     the process started (bytes, collections, milliseconds spent in them).
 *     Two readings a known time apart give the allocation rate, which is the
 *     only way to see a change that saves garbage and nothing else.
 *   - SURVEY_DISCONNECT: drop the wheel link, like the Disconnect button.
 *   - SURVEY_START_NAV: put NavigationEngine into an active route without a
 *     geocoder, a network round trip or a single tap. It exists because the
 *     car screen used to die the moment a route went active, and proving that
 *     needs navState.active true on a machine with no GPS and no destination
 *     to search for.
 *
 * Only in debug builds. See the matching manifest at app/src/debug.
 */
class SurveyControlReceiver : BroadcastReceiver(), KoinComponent {

    val settingsRepository: SettingsRepository = get()
    val navigationEngine: NavigationEngine = get()
    val tonePlayer: com.eried.eucplanet.service.TonePlayer = get()
    val voiceService: com.eried.eucplanet.service.VoiceService = get()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_SURVEY_APPLY -> applyConfig(intent)
            ACTION_SURVEY_CONNECT_VIRTUAL -> connectVirtual(context, intent)
            ACTION_SURVEY_START_NAV -> startNav(intent.getStringExtra(EXTRA_GEOMETRY))
            ACTION_SURVEY_SOUND -> sound(intent.getStringExtra(EXTRA_KIND) ?: "beep")
            ACTION_SURVEY_SET -> set(context, intent)
            ACTION_SURVEY_IMPORT_SQUARE -> importSquare(intent.getStringExtra(EXTRA_FILE).orEmpty())
            ACTION_SURVEY_STATS -> stats(intent.getStringExtra(EXTRA_KIND).orEmpty())
            ACTION_SURVEY_FOLDER -> scope.launch {
                val sync = get<com.eried.eucplanet.data.sync.SyncManager>()
                // The folder is listed in one query by SafBackupFolder; this times it.
                val t0 = System.nanoTime()
                val sizes = sync.listFolderTripSizes(settingsRepository.get())
                val ms = (System.nanoTime() - t0) / 1_000_000
                Log.i(TAG, "SURVEY_FOLDER entries=${sizes?.size ?: -1} one_query_ms=$ms")
            }
            ACTION_SURVEY_DISCONNECT -> {
                Log.i(TAG, "SURVEY_DISCONNECT")
                get<com.eried.eucplanet.data.repository.WheelRepository>().disconnect()
            }
        }
    }

    private fun stats(mark: String) {
        fun stat(name: String) = android.os.Debug.getRuntimeStat(name)
        Log.i(
            TAG,
            "SURVEY_STATS mark=$mark allocated=${stat("art.gc.bytes-allocated")} " +
                "gc_count=${stat("art.gc.gc-count")} gc_time_ms=${stat("art.gc.gc-time")} " +
                "threads=${Thread.activeCount()}"
        )
    }

    private fun sound(kind: String) {
        Log.i(TAG, "SURVEY_SOUND $kind")
        scope.launch {
            when (kind) {
                "voice" -> voiceService.speak("Test")
                "engine_decel" -> get<com.eried.eucplanet.audio.EngineSoundEngine>()
                    .previewProfile(settingsRepository.get().engineType, scenario = "DECEL")
                else -> tonePlayer.playBeep(1000, 200, 1, 0, 80, -1, 0, 0)
            }
            Log.i(TAG, "SURVEY_SOUND $kind done")
        }
    }

    private fun set(context: Context, intent: Intent) {
        intent.getStringExtra(EXTRA_TPMS_CAP)?.split(",")?.takeIf { it.size == 3 }?.let { (address, kpa, battery) ->
            val tpms = get<com.eried.eucplanet.tpms.TpmsRepository>()
            tpms.submitPaired(kpa.toFloat(), address)
            if (battery.endsWith("%")) tpms.submitPairedPercent(address, battery.dropLast(1).toInt())
            else tpms.submitPairedVolts(address, battery.toFloat())
            Log.i(TAG, "SURVEY_SET tpms cap $address $kpa kPa $battery")
        }
        // A built-in overlay preset by name ("Default", "Race"...) for the HUD
        // Custom overlay screens, read from the app's own assets.
        val overlayName = intent.getStringExtra(EXTRA_HUD_OVERLAY)
        val overlayJson = overlayName?.let { name ->
            runCatching {
                context.assets.open("overlay_presets/$name.json").bufferedReader().use { it.readText() }
            }.getOrNull()
        }
        val actions = intent.getStringExtra(EXTRA_NOTIF_ACTIONS)
        val warm = intent.getIntExtra(EXTRA_WARM_ROUTE_MS, -1)
        val engo = if (intent.hasExtra(EXTRA_ENGO_FAKE_PAIR)) intent.getBooleanExtra(EXTRA_ENGO_FAKE_PAIR, false) else null
        Log.i(TAG, "SURVEY_SET notifActions=$actions warmRouteMs=$warm engoFakePair=$engo")
        scope.launch {
            settingsRepository.update { s ->
                var n = s
                if (actions != null) n = n.copy(notificationActions = actions)
                if (warm > 0) n = n.copy(advanced = n.advanced.copy(alarmWarmRouteMs = warm))
                // HUD on one device: link the phone app to a HUD app on the
                // same emulator, "127.0.0.1" with discovery FIXED.
                if (intent.hasExtra(EXTRA_HUD_IP)) n = n.copy(
                    hudServerEnabled = true,
                    hudIp = intent.getStringExtra(EXTRA_HUD_IP).orEmpty(),
                    hudDiscoveryMode = com.eried.eucplanet.data.model.HudDiscoveryMode.FIXED
                )
                intent.getStringExtra(EXTRA_HUD_SCREENS)?.let { n = n.copy(hudScreensEnabled = it) }
                // How the HUD is found (AUTO, FIXED, BOTH), to exercise the
                // beacon listener: the rows for it fold away while a HUD is linked.
                intent.getStringExtra(EXTRA_HUD_MODE)
                    ?.takeIf { it in com.eried.eucplanet.data.model.HudDiscoveryMode.VALUES }
                    ?.let { n = n.copy(hudDiscoveryMode = it) }
                // Bluetooth devices: remembered wheels as "address|name|PROTOCOL;..."
                // (PROTOCOL blank for Auto), since an emulator has none to scan.
                intent.getStringExtra(EXTRA_KNOWN_WHEELS)?.let { list ->
                    n = n.copy(bluetooth = n.bluetooth.copy(knownWheels = list.split(';').filter { it.isNotBlank() }.map { e ->
                        val f = e.split('|')
                        com.eried.eucplanet.data.model.KnownWheel(
                            address = f[0], name = f.getOrNull(1)?.ifBlank { null },
                            protocol = f.getOrNull(2)?.ifBlank { null },
                        )
                    }))
                    Log.i(TAG, "SURVEY_SET knownWheels=$list")
                }
                intent.getStringExtra(EXTRA_ADV)?.split(',')?.forEach { pair ->
                    val id = pair.substringBefore('=').trim()
                    val value = pair.substringAfter('=', "").trim().toIntOrNull()
                    val spec = com.eried.eucplanet.data.model.ADVANCED_SPECS.firstOrNull { it.id == id }
                    if (spec != null && value != null) {
                        n = n.copy(advanced = spec.set(n.advanced, value))
                        Log.i(TAG, "SURVEY_SET adv $id=$value")
                    } else {
                        Log.w(TAG, "SURVEY_SET adv: cannot apply '$pair'")
                    }
                }
                if (overlayJson != null) n = n.copy(hudCustomOverlayName = overlayName, hudCustomOverlayJson = overlayJson)
                // The floating overlay over other apps, with a built-in preset
                // ("Race", "Minimal"...); "off" switches it off. It also needs
                // the draw-over-apps permission: appops set <pkg> SYSTEM_ALERT_WINDOW allow.
                intent.getStringExtra(EXTRA_PHONE_HUD)?.let { name ->
                    val json = runCatching {
                        context.assets.open("overlay_presets/$name.json").bufferedReader().use { it.readText() }
                    }.getOrNull()
                    n = if (json == null) n.copy(phoneHudEnabled = false)
                    else n.copy(phoneHudEnabled = true, phoneHudOverlayName = name, phoneHudOverlayJson = json)
                }
                // Engine sound with one engine by key, through the speaker and
                // with the most pops on a throttle chop; "off" switches it off.
                intent.getStringExtra(EXTRA_ENGINE)?.let { key ->
                    n = if (key == "off") n.copy(engineSound = n.engineSound.copy(enabled = false))
                    else n.copy(engineSound = n.engineSound.copy(enabled = true, type = key, decelChar = "BACKFIRE", headphonesOnly = false))
                }
                if (engo != null) n = n.copy(engoHud = n.engoHud.copy(
                    enabled = false,
                    pairedAddress = if (engo) "00:00:00:00:E3:60" else null,
                    pairedName = if (engo) "ENGO 3 (survey)" else null,
                ))
                n
            }
        }
    }

    private fun applyConfig(intent: Intent) {
        // Optional fields, each one only overwrites if non-null. Lets a
        // caller change just the metric order, or just the action layout,
        // without resetting the rest. Values are base64-encoded by the
        // host script to dodge Windows shell quoting eating JSON braces
        // when am broadcast --es passes them through cmd.exe.
        fun decode(extra: String): String? = intent.getStringExtra(extra)?.let { encoded ->
            runCatching {
                String(android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP), Charsets.UTF_8)
            }.getOrElse { encoded }  // fallback: assume already decoded
        }
        val metricOrder = decode(EXTRA_METRIC_ORDER)
        val metricStats = decode(EXTRA_METRIC_STATS)
        val actionOrder = decode(EXTRA_ACTION_ORDER)
        val composites = decode(EXTRA_COMPOSITES)
        val customTiles = decode(EXTRA_CUSTOM_TILES)
        val actionGroups = decode(EXTRA_ACTION_GROUPS)
        Log.i(TAG, "SURVEY_APPLY metricOrder=${metricOrder?.length} stats=${metricStats?.length} " +
                "actionOrder=${actionOrder?.length} composites=${composites?.length} " +
                "customTiles=${customTiles?.length} actionGroups=${actionGroups?.length}")
        scope.launch {
            val current = settingsRepository.get()
            settingsRepository.update(
                current.copy(
                    dashboardMetricOrder = metricOrder ?: current.dashboardMetricOrder,
                    dashboardMetricStats = metricStats ?: current.dashboardMetricStats,
                    dashboardActionOrder = actionOrder ?: current.dashboardActionOrder,
                    dashboardCompositeMetrics = composites ?: current.dashboardCompositeMetrics,
                    dashboardCustomTiles = customTiles ?: current.dashboardCustomTiles,
                    dashboardActionGroups = actionGroups ?: current.dashboardActionGroups
                )
            )
        }
    }

    /** A two-point straight line through Oslo, enough for navState.active,
     *  or the line in [geometry] ("lat,lng;lat,lng;...") when one is given,
     *  for screens that draw the route itself. */
    private fun startNav(geometry: String?) {
        val line = geometry.orEmpty().split(';').mapNotNull { pair ->
            val c = pair.split(',')
            val lat = c.getOrNull(0)?.trim()?.toDoubleOrNull()
            val lng = c.getOrNull(1)?.trim()?.toDoubleOrNull()
            if (lat != null && lng != null) GeoPoint(lat, lng) else null
        }.takeIf { it.size >= 2 }
        val a = line?.first() ?: GeoPoint(59.9139, 10.7522)
        val b = line?.last() ?: GeoPoint(59.9239, 10.7622)
        val route = NavRoute(
            name = "Survey route",
            waypoints = listOf(
                Waypoint(a.lat, a.lng, "Start"),
                Waypoint(b.lat, b.lng, "End"),
            ),
            travelMode = TravelMode.entries.first(),
            geometry = line ?: listOf(a, b),
            // A turn at each inner point of a given line, so the HUD and the
            // navigator show a turn badge, not only the arrival line.
            maneuvers = (line ?: emptyList()).drop(1).dropLast(1).mapIndexed { i, p ->
                com.eried.eucplanet.data.model.Maneuver(
                    point = p,
                    type = if (i % 2 == 0) com.eried.eucplanet.data.model.TurnType.RIGHT
                        else com.eried.eucplanet.data.model.TurnType.LEFT,
                    instruction = if (i % 2 == 0) "Turn right" else "Turn left",
                    streetName = "Karl Johans gate",
                    distanceFromStartM = 250.0 * (i + 1),
                )
            },
            totalDistanceM = 1400.0,
        )
        Log.i(TAG, "SURVEY_START_NAV")
        navigationEngine.start(route, NavMode.TURN_BY_TURN)
    }

    private fun connectVirtual(context: Context, intent: Intent) {
        val wheelId = intent.getStringExtra(EXTRA_WHEEL_ID) ?: "V14"
        val pseudoAddress = "VIRTUAL:$wheelId"
        Log.i(TAG, "SURVEY_CONNECT_VIRTUAL $pseudoAddress")
        val svcIntent = Intent(context, WheelService::class.java).apply {
            action = WheelService.ACTION_CONNECT
            putExtra(WheelService.EXTRA_ADDRESS, pseudoAddress)
            putExtra(WheelService.EXTRA_NAME, "Virtual $wheelId")
        }
        context.startForegroundService(svcIntent)
    }

    private fun importSquare(file: String) {
        if (!Regex("""[EW]\d{1,3}_[NS]\d{1,2}\.(rd5|pmtiles)""").matches(file)) return
        scope.launch {
            val store: com.eried.eucplanet.nav.offline.OfflineTileStore = get()
            val out = java.io.File(store.dir, file)
            runCatching { java.io.File("/data/local/tmp", file).copyTo(out, overwrite = true) }
                .onSuccess { Log.i("SurveyControl", "imported $out (${out.length()} bytes)") }
                .onFailure { Log.w("SurveyControl", "import $file: $it") }
        }
    }

    companion object {
        const val ACTION_SURVEY_IMPORT_SQUARE = "com.eried.eucplanet.SURVEY_IMPORT_SQUARE"
        const val ACTION_SURVEY_STATS = "com.eried.eucplanet.SURVEY_STATS"
        /** Times the backup folder listing both ways and logs the two. */
        const val ACTION_SURVEY_FOLDER = "com.eried.eucplanet.SURVEY_FOLDER"
        const val ACTION_SURVEY_DISCONNECT = "com.eried.eucplanet.SURVEY_DISCONNECT"
        const val EXTRA_FILE = "file"
        private const val TAG = "SurveyReceiver"

        const val ACTION_SURVEY_APPLY = "com.eried.eucplanet.SURVEY_APPLY"
        const val ACTION_SURVEY_CONNECT_VIRTUAL = "com.eried.eucplanet.SURVEY_CONNECT_VIRTUAL"
        const val ACTION_SURVEY_START_NAV = "com.eried.eucplanet.SURVEY_START_NAV"
        const val ACTION_SURVEY_SOUND = "com.eried.eucplanet.SURVEY_SOUND"
        const val ACTION_SURVEY_SET = "com.eried.eucplanet.SURVEY_SET"
        const val EXTRA_KIND = "kind"
        const val EXTRA_GEOMETRY = "geometry"
        const val EXTRA_NOTIF_ACTIONS = "notif_actions"
        const val EXTRA_WARM_ROUTE_MS = "warm_route_ms"
        const val EXTRA_HUD_IP = "hud_ip"
        const val EXTRA_ADV = "adv"
        const val EXTRA_KNOWN_WHEELS = "known_wheels"
        const val EXTRA_HUD_SCREENS = "hud_screens"
        const val EXTRA_HUD_MODE = "hud_mode"
        const val EXTRA_PHONE_HUD = "phone_hud"
        const val EXTRA_ENGINE = "engine"
        const val EXTRA_HUD_OVERLAY = "hud_overlay"
        const val EXTRA_ENGO_FAKE_PAIR = "engo_fake_pair"
        const val EXTRA_TPMS_CAP = "tpms_cap"

        const val EXTRA_METRIC_ORDER = "metric_order"
        const val EXTRA_METRIC_STATS = "metric_stats"
        const val EXTRA_ACTION_ORDER = "action_order"
        const val EXTRA_COMPOSITES = "composites"
        const val EXTRA_CUSTOM_TILES = "custom_tiles"
        const val EXTRA_ACTION_GROUPS = "action_groups"
        const val EXTRA_WHEEL_ID = "wheel_id"
    }
}
