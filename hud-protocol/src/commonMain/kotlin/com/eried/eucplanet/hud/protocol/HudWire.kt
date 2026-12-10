package com.eried.eucplanet.hud.protocol

import kotlinx.serialization.Serializable

/**
 * Wire format between the phone app (`:app`) and the HUD companion (`:hud`).
 *
 * Lives in its own module so both Gradle projects compile against the same
 * Kotlin types and the JSON encoding can't drift between sides. The HUD is a
 * passive renderer: every field here is something the HUD knows how to draw
 * on one of its screens. Anything the HUD cannot use stays on the phone.
 *
 * Versioning: see [PROTOCOL_MAJOR] / [PROTOCOL_MINOR] below. Additions are
 * always backwards-compatible because the JSON decoder runs with
 * `ignoreUnknownKeys = true`; the major version only bumps when a field is
 * REMOVED, RENAMED, or its semantics change (units, sentinel values).
 *
 * The legacy [protocolVersion] is kept as an alias for the major version so
 * old HUD APKs that only know that field still get a sensible value.
 *
 * Units: all telemetry numbers are kept in the canonical metric form the phone
 * already uses internally (speed km/h, temperature °C, distance km). The HUD
 * does the imperial/etc. conversion locally using [unitSpeed]/[unitDistance]/
 * [unitTemp] so we don't have to teach the wire encoder about user prefs.
 */
@Serializable
data class HudState(
    /** Legacy single-int version, equal to [PROTOCOL_MAJOR]. Kept on the
     *  wire so HUD APKs built before MAJOR/MINOR was split still see a
     *  recognisable version field. New code should read
     *  [protocolMajor] / [protocolMinor] instead. */
    val protocolVersion: Int = PROTOCOL_MAJOR,
    /** Breaking-change version. The HUD rejects frames whose major
     *  exceeds the one it speaks; the phone shows an "update HUD" hint
     *  when the HUD pair-back reports a lower major. */
    val protocolMajor: Int = PROTOCOL_MAJOR,
    /** Additive-change version. New fields bump this; old HUDs ignore
     *  the fields silently (they still read the frame). Phone shows a
     *  soft "update available" hint when HUD reports a lower minor. */
    val protocolMinor: Int = PROTOCOL_MINOR,

    /** True when the phone has a live BLE link to the wheel. */
    val connected: Boolean = false,
    /** BLE-advertised wheel name, empty when no wheel paired. */
    val wheelName: String = "",

    // --- Live telemetry (canonical metric) ---
    val speedKmh: Float = 0f,
    val batteryPercent: Int = 0,
    /** Battery percent with the load taken out of it, NaN before the first
     *  half minute of a ride. The raw percentage on an 84 V pack swings
     *  several points under acceleration, so this is the one worth reading
     *  while moving. Added at PROTOCOL_MINOR 19; an older HUD ignores it. */
    val batteryEnvelope: Float = Float.NaN,
    val voltage: Float = 0f,
    val current: Float = 0f,
    val pwm: Float = 0f,
    val temperatureC: Float = 0f,
    val tripKm: Float = 0f,
    /** Lifetime odometer in km. Wired in protocol minor 6 -- prior HUD
     *  builds default this to 0f and show the ODO custom-overlay element
     *  as 0.0, which is what older HUDs already did anyway. */
    val totalKm: Float = 0f,
    val torque: Float = 0f,
    /** Motor phase current in A (signed). Wired in protocol minor 14; older HUDs
     *  default it to 0 and render a PHASE_CURRENT overlay element as SPEED (the
     *  fromKey fallback), so the minor bump surfaces the "update your HUD" hint. */
    val phaseCurrent: Float = 0f,
    /** Mechanical motor power in W (signed). Wired in minor 15; a POWER overlay
     *  element read 0 before because motorPower was never sent. */
    val motorPower: Int = 0,
    /** Total acceleration magnitude in g. Wired in minor 15; a G-FORCE overlay
     *  element read 0 before because gForce was never sent. */
    val gForce: Float = 0f,
    val lightOn: Boolean = false,

    /** Gauge max in km/h, mirrors the phone dashboard's gauge ceiling. */
    val gaugeMaxKmh: Float = 30f,
    /** PWM % at which the gauge goes orange (warning band). */
    val gaugeOrangeThresholdPct: Int = 80,
    /** PWM % at which the gauge goes red (critical band). */
    val gaugeRedThresholdPct: Int = 90,
    /** Whether the colour band should be drawn. */
    val showGaugeColorBand: Boolean = true,

    /** Resolved per-unit codes from the phone's settings. See `Units.kt`. */
    val unitSpeed: String = "kmh",
    val unitDistance: String = "km",
    val unitTemp: String = "C",
    /** psi | bar | kpa | kgf | mpa. Its own setting, not derived from
     *  [unitDistance]: a rider on kilometres can still run psi in the tyre.
     *  Defaulted so an older phone leaves the HUD reading bar as before. */
    val unitPressure: String = "bar",
    /** m | ft, for heights. Its own setting on the phone (see
     *  [AltitudeUnit]). Blank from an older phone: the HUD then goes by
     *  [unitDistance] as it used to. Added at PROTOCOL_MINOR 25. */
    val unitAltitude: String = "",

    /** Accent colour as an `#AARRGGBB` hex string from phone settings. */
    val accentArgb: String = "#FF00C853",

    // --- GPS (phone-side or external receiver) ---
    /** Latitude in WGS84 degrees, 0.0 when there is no fix. */
    val latitude: Double = 0.0,
    /** Longitude in WGS84 degrees, 0.0 when there is no fix. */
    val longitude: Double = 0.0,
    /** GPS speed in km/h when available, else NaN. This is the PRIMARY source
     *  (per gpsPrioritizeExternal) used by the main HUD readout. */
    val gpsSpeedKmh: Float = Float.NaN,
    /** Source of [gpsSpeedKmh]: "PHONE" / "EXTERNAL" / "" (none). */
    val gpsSource: String = "",
    /** Phone and external GPS speeds carried INDEPENDENTLY (km/h, NaN if absent),
     *  wired in minor 15. The custom GPS_SPEED / EXT_GPS_SPEED overlay metrics
     *  need both at once; the single [gpsSpeedKmh] above only carries the active
     *  source, so the non-active one used to read 0 on the HUD. */
    val phoneGpsSpeedKmh: Float = Float.NaN,
    val externalGpsSpeedKmh: Float = Float.NaN,
    /** True when the phone has any fresh GPS fix at all (any source). */
    val gpsHasFix: Boolean = false,
    /** Current heading in degrees, 0 = north, +clockwise. NaN when the GPS
     *  hasn't reported a bearing yet. The HUD uses this to rotate the map
     *  so the rider's direction of travel always points up. */
    val gpsHeadingDeg: Float = Float.NaN,
    /** GPS altitude in metres. NaN when the fix doesn't include altitude
     *  (some devices report 0 instead -- we still pass it through). The
     *  HUD keeps its own short rolling buffer to draw a sparkline; the
     *  phone only sends the current value. */
    val gpsAltitudeM: Float = Float.NaN,
    /** Battery percent of the paired external GPS box (RaceBox / Dragy), or
     *  -1 when none is paired / it doesn't report it. Lets a HUD custom
     *  overlay show the box draining. Wired in protocol minor 11; older HUDs
     *  default it to -1 and just don't show the element. */
    val externalGpsBatteryPercent: Int = -1,
    /** Tire pressure in kPa from a bound TPMS sensor the wheel relays (InMotion
     *  P6). 0 when no sensor / not reported. Wired in protocol minor 12; older
     *  HUDs default it to 0 and just don't draw the element. (Ext-GPS speed rides
     *  the existing [gpsSpeedKmh] + [gpsSource]=="EXTERNAL"; no new field needed
     *  for that, but the TIRE_PRESSURE / EXTERNAL_GPS_SPEED custom-overlay metric
     *  keys also arrived in minor 12 - an older HUD that doesn't know those keys
     *  renders such an element as SPEED, so the minor bump is what lets the phone
     *  flag "update your HUD" instead of silently showing the wrong metric.) */
    val tirePressureKpa: Float = 0f,
    /** Battery 0..100 of the tyre cap speaking for the tyre, -1 when none says.
     *  Wired in protocol minor 29 with the TPMS_BATTERY overlay metric key. */
    val tpmsBatteryPercent: Int = -1,
    /** Running trip-meter distance in km: the connect-scoped car odometer that
     *  counts while a wheel is connected and persists across restarts. -1 when the
     *  phone isn't sending it. Wired in protocol minor 13; older HUDs default it
     *  to -1 and render a TRIP_METER overlay element as SPEED (the fromKey
     *  fallback), so the minor bump is what lets the phone flag "update your HUD"
     *  instead of the skew being silent. */
    val tripMeterKm: Float = -1f,

    /** Energy drawn from the pack since connect, in Wh. A running total, so it
     *  only climbs within a session. 0 before the first integration tick.
     *  Wired in protocol minor 16. */
    val whConsumed: Float = 0f,
    /** Net consumption over the phone's rolling window, in Wh per km. A rate,
     *  not a total: it answers what the ride is costing right now, and it moves
     *  when the road tilts. NaN until the window holds enough distance to
     *  divide by, which the HUD must render as "no reading" rather than 0.
     *  Always per km on the wire; the HUD converts for its own unit setting.
     *  Wired in protocol minor 16. */
    val whPerKm: Float = Float.NaN,
    /** Remaining range in km at that rate, or NaN while the phone cannot say.
     *  Derived from energy-per-percent learned during the ride, so it is only
     *  ever as good as the wheel's own battery percentage.
     *  Wired in protocol minor 16. */
    val rangeKm: Float = Float.NaN,

    /** Wheel roll (lean) in degrees, +right. From wheel BLE telemetry
     *  (InMotion / Begode / KingSong all report it). 0 when the wheel
     *  isn't reporting it -- the HUD treats 0-degenerate as "no data" by
     *  not drawing the horizon. */
    val wheelRollDeg: Float = 0f,
    /** Wheel pitch (lean forward/back) in degrees, +forward. Same caveat
     *  as roll re availability. */
    val wheelPitchDeg: Float = 0f,

    /** JSON of the Overlay Studio preset the rider picked to render as
     *  the HUD's "Custom" screen. Empty = no custom overlay. The HUD
     *  parses this lazily and only draws element types it supports;
     *  unknown types are silently dropped. */
    val customOverlayJson: String = "",

    /** True in a frame that leaves [customOverlayJson] out because the HUD
     *  already has it: the overlay is the one of the last frame that carried
     *  it. See [OverlaySender] and [OverlayKeeper]. Only ever sent to a HUD
     *  that reported PROTOCOL_MINOR 28 or newer. Added at PROTOCOL_MINOR 28. */
    val customOverlaySame: Boolean = false,

    /** Ordered list of HUD screens the rider has enabled, by stable id
     *  ("Dashboard", "Camera", "Telemetry", "Custom", "CustomCam", "CustomMap",
     *  "Map", "Nav", ...). Empty = no list yet, the HUD keeps its
     *  waiting splash. Non-empty = use EXACTLY this list in this order; any
     *  screen not in the list is hidden from the carousel.
     *
     *  Lets the rider trim and reorder screens on the phone side
     *  without having to power-cycle the HUD. HUD-side controller
     *  applies the new list on every accepted frame; if the rider is
     *  currently viewing a screen that just got removed, the HUD
     *  snaps to the first enabled screen so they're never stuck on
     *  a "no such screen" state. */
    val enabledHudScreens: List<String> = emptyList(),

    /** Map layer id for the HUD's Map screen, resolved by
     *  [MapLayers.byId]. Empty = the HUD's default (LIGHT). Old Carto
     *  slugs ("voyager", "dark_matter", ...) still resolve; an unknown
     *  id falls back to OSM. */
    val hudMapStyle: String = "",
    /** Per-axis tile post-processing applied as a ColorMatrix on the
     *  drawn tile bitmaps. Both default to neutral; the HUD skips the
     *  filter entirely when both are at the neutral values.
     *  contrast: 50..200 percent, 100 = neutral.
     *  brightness: -100..100, 0 = neutral.
     *  Older HUDs (PROTOCOL_MINOR < 5) ignore these fields silently. */
    val hudMapContrastPct: Int = 100,
    val hudMapBrightnessPct: Int = 0,

    // --- Navigation popup mirror ---
    /** Whether a route runs, so the turn badge and the Nav screen show the
     *  next turn. True for the whole route, not only while the phone's own
     *  turn popup is on screen. */
    val navActive: Boolean = false,
    /** Arrow angle in degrees, 0=straight up, +clockwise. */
    val navArrowAngleDeg: Float = 0f,
    /** Primary instruction line, e.g. "Turn left onto Storgata". */
    val navPrimary: String = "",
    /** Distance line, e.g. "120 m". */
    val navDistance: String = "",
    /** True when the rider is at the final destination. */
    val navArrived: Boolean = false,
    /** Arrival time and distance left, as the phone's navigator words
     *  them ("14:32 · 3.2 km"); empty while the phone cannot say. Sent
     *  for the whole route, also while [navActive] is off between turns. The
     *  phone formats it so the clock and the unit are the rider's own.
     *  Wired in minor 23. */
    val navEta: String = "",
    /** The route line around the rider for the HUD map, as an encoded
     *  string (see [RouteWindow]); empty when there is no route. Wired in
     *  minor 20. */
    val navRoute: String = "",

    // --- Joystick long-press action labels ---
    /** Human-readable label of the action bound to the HUD joystick
     *  LONG-PRESS in each direction, resolved from the phone's settings via
     *  the ActionCatalog. Empty = None/unset for that direction. The HUD
     *  briefly shows a "+"-shaped joystick guide on screen change so the
     *  rider can recall what each long-press does. Config lives on the phone,
     *  so the labels have to ride along in the state frame. Older HUDs
     *  (PROTOCOL_MINOR < 7) ignore these fields and never draw the guide. */
    val joystickUp: String = "",
    val joystickDown: String = "",
    val joystickLeft: String = "",
    val joystickRight: String = "",

    // --- Rear-view radar (Garmin Varia) ---
    /** True when a rear-view radar is paired AND has a live BLE link.
     *  Lets the HUD distinguish "no radar configured" (idle) from
     *  "radar connected, lane clear" (empty [radarTargets]). Older HUDs
     *  (PROTOCOL_MINOR < 8) ignore this and never draw a radar widget. */
    val radarConnected: Boolean = false,
    /** Radar device battery percentage, or -1 when the radar does not
     *  publish it / no radar is paired. */
    val radarBatteryPercent: Int = -1,
    /** Vehicles the radar currently tracks, nearest-first is NOT guaranteed
     *  -- the renderer sorts. Empty = the radar reports a clear lane (only
     *  meaningful when [radarConnected]). Capped phone-side at 8 to bound
     *  the frame size; the Varia rarely reports more. */
    val radarTargets: List<RadarTargetWire> = emptyList(),

    /**
     * Server clock at the moment of capture in epoch millis. Lets the HUD
     * compute a "frame freshness" signal independent of its own wall clock,
     * and lets the dedup-by-content snapshot pipeline force a re-emit by
     * just bumping the timestamp when no other field changed.
     */
    val timestampMs: Long = 0L,

    /**
     * True when the phone has detected that its OWN home/other Wi-Fi keeps
     * interrupting the HUD link (single-radio STA+AP channel-follow): repeated
     * HUD drops each landing right after one of the phone's Wi-Fi transitions.
     * The HUD shows a rider-facing advisory ("turn phone Wi-Fi off for a stable
     * link") when set. Added at PROTOCOL_MINOR 10; older HUDs ignore it.
     */
    val phoneWifiInterfering: Boolean = false,
    /**
     * Whether the HUD app opens by itself when the HUD starts. The HUD keeps
     * the last value it got, because at start-up no phone is linked yet.
     * Added at PROTOCOL_MINOR 26; older HUDs ignore it and never start alone.
     */
    val autoStart: Boolean = true
) {
    companion object {
        /**
         * Breaking-change version. Bump WHEN:
         *  - a field is removed or renamed
         *  - a field changes units (km/h -> m/s) or sentinels (0 -> NaN)
         *  - a HudCommand variant changes meaning
         * Old HUDs receiving a higher [protocolMajor] than they speak MUST
         * stop rendering live data and tell the rider to update.
         */
        const val PROTOCOL_MAJOR: Int = 1

        /**
         * Additive-change version. Bump WHEN:
         *  - a new field is added to [HudState] or to a [HudCommand] variant
         *  - a new [HudCommand] variant is added
         *  - a new field is added to the embedded [customOverlayJson] payload
         * Old HUDs ignore the new field but the link keeps working. Phone
         * surfaces a soft "update available" hint when the HUD's reported
         * minor is below ours.
         *
         * 8: added rear-view radar fields ([radarConnected],
         *    [radarBatteryPercent], [radarTargets]) and the RADAR overlay
         *    element type. Older HUDs ignore them and skip the radar widget.
         * 9: added [HudCommand.Pair.recoveryNote] so the HUD can report its
         *    WiFi self-heal story back into the phone's shareable diagnostics.
         *    Older phones ignore the field; nothing else on the wire changed.
         * 10: added [HudState.phoneWifiInterfering] so the phone can tell the
         *    HUD to advise the rider that the phone's own Wi-Fi is interrupting
         *    the link. Older HUDs ignore it.
         * 11: added [HudState.externalGpsBatteryPercent] so a HUD custom
         *    overlay can show the paired GPS box's battery. Older HUDs ignore it.
         * 12: added [HudState.tirePressureKpa] (wheel-relayed TPMS) AND the
         *    TIRE_PRESSURE + EXTERNAL_GPS_SPEED custom-overlay metric keys. An
         *    older HUD ignores the field, and - because it doesn't know those
         *    metric keys - renders a TIRE_PRESSURE / EXTERNAL_GPS_SPEED element
         *    as SPEED (the fromKey fallback). Bumping the minor is what makes the
         *    phone show the "update your HUD" hint instead of the skew being
         *    silent (both were shipped in one commit without this bump).
         * 13: added [HudState.tripMeterKm] (the connect-scoped trip meter) AND the
         *    TRIP_METER custom-overlay metric key. An older HUD ignores the field
         *    and renders a TRIP_METER element as SPEED, so the minor bump is what
         *    surfaces the "update your HUD" hint.
         * 14: added [HudState.phaseCurrent] (P6 phase current, derived from torque)
         *    AND the PHASE_CURRENT custom-overlay metric key. An older HUD ignores
         *    the field and renders a PHASE_CURRENT element as SPEED, so the minor
         *    bump surfaces the "update your HUD" hint.
         * 15: added [HudState.motorPower] and [HudState.gForce] (the POWER and
         *    G-FORCE overlay metrics read 0 before, never sent), plus independent
         *    [HudState.phoneGpsSpeedKmh] / [HudState.externalGpsSpeedKmh] so a HUD
         *    can show phone AND external GPS speed at once. Older HUDs default
         *    these and fall back to the prior single-source behaviour.
         * 16: added [HudState.whConsumed], [HudState.whPerKm] and
         *    [HudState.rangeKm] AND the WH_CONSUMED / WH_PER_KM /
         *    RANGE_ESTIMATE custom-overlay metric keys. An older HUD ignores the
         *    fields and renders such an element as SPEED, so the minor bump is
         *    what surfaces the "update your HUD" hint. Note whPerKm and rangeKm
         *    use NaN, not 0, for "nothing to say yet".
         * 17: [HudState.hudMapStyle] may now carry non-Carto codes - "osm",
         *    "cyclosm", "topo", "hot", "satellite" - alongside the Carto raster
         *    slugs it has always carried. A HUD older than this treats every
         *    code as a Carto slug and would request a URL that does not exist,
         *    leaving the map blank, so the minor bump is what tells the rider to
         *    update rather than leaving them staring at an empty map.
         * 18: [HudState.unitPressure] carries the rider's own tyre-pressure
         *    unit. Older HUDs ignore it and keep deriving one from the
         *    distance unit, which is what every HUD did until now, so a stale
         *    HUD reads bar rather than something wrong.
         * 19: [HudState.batteryEnvelope], the load-free battery line, so the
         *    overlay can show the number that only moves when the charge
         *    moved. An older HUD never draws the element.
         * 20: [HudState.navRoute], the route line for the HUD map. An older
         *    HUD ignores it and keeps showing the turn badge alone, so the
         *    bump is what tells the rider there is a line to gain.
         * 21: the HUD takes its own app from the phone and a request to
         *    remove it (see [HudAppPush]), and reports its version code in
         *    [HudCommand.Pair]. The phone offers neither to an older HUD.
         * 22: no new field. The HUD now draws the TORQUE, WH_CONSUMED,
         *    WH_PER_KM, RANGE_ESTIMATE and GPS_ALTITUDE custom-overlay metric
         *    keys from fields the phone already sent. A HUD older than this
         *    renders such an element as SPEED, so the minor bump is what
         *    surfaces the "update your HUD" hint.
         * 23: [HudState.navEta], the arrival time and distance left under
         *    the turn badge. An older HUD ignores it. The Custom + map
         *    screen came with it: an older HUD drops that screen id.
         * 24: no new field. The phone's tile server answers for a layer
         *    (see [HudTiles]), so the HUD takes every map picture from the
         *    phone: online, the phone's cache, or its offline map, as the
         *    rider set it there. Against an older phone the HUD still
         *    fetches online tiles itself.
         * 25: [HudState.unitAltitude], the rider's own unit for heights.
         *    An older HUD ignores it and goes by the distance unit.
         * 26: [HudState.autoStart]. The HUD app opens when the HUD starts,
         *    unless the rider turned it off. An older HUD never does.
         * 27: [HudCommand.Note], the HUD's auto-open steps in the phone's log.
         * 28: [HudState.customOverlaySame]. The custom overlay used to ride in
         *    every frame, several kilobytes five times a second. A HUD that
         *    reports this minor gets it when it changes (and every ten seconds
         *    as a safeguard) and is told "same as before" in between. An older
         *    HUD still gets it in every frame; an older phone never sets the
         *    flag, so a new HUD reads its frames as before.
         * 29: [HudState.tpmsBatteryPercent] AND the TPMS_BATTERY custom-overlay
         *    metric key. An older HUD ignores the field and renders such an
         *    element as SPEED, so the bump surfaces the "update your HUD" hint.
         */
        const val PROTOCOL_MINOR: Int = 29

        /** Legacy alias. New code should read [PROTOCOL_MAJOR] / [PROTOCOL_MINOR]. */
        @Deprecated(
            "Split into PROTOCOL_MAJOR / PROTOCOL_MINOR",
            ReplaceWith("PROTOCOL_MAJOR")
        )
        const val PROTOCOL_VERSION: Int = PROTOCOL_MAJOR
    }
}

/**
 * One vehicle tracked by the rear-view radar, in the compact form sent over
 * the wire. Mirrors the phone-side `RadarThreat` minus the fields the HUD
 * doesn't need (vendor track bookkeeping, first-seen timestamp).
 *
 * The Varia is rear-facing and reports range + closing speed only -- there
 * is NO bearing, so the HUD cannot place a car left/right; the "mirror" view
 * mode lights both sides together by [level].
 */
@Serializable
data class RadarTargetWire(
    /** Stable per-car track id while the vehicle is in view. */
    val id: Int = 0,
    /** Range from the rider's rear, in metres (Varia saturates ~140 m). */
    val distanceM: Int = 0,
    /** Closing speed in km/h; positive = approaching. */
    val approachSpeedKmh: Int = 0,
    /** Severity, as the `ThreatLevel` ordinal: 0 = NONE, 1 = APPROACHING,
     *  2 = FAST_APPROACH. An int (not the phone enum) so the protocol module
     *  stays free of app types and tolerates future levels. */
    val level: Int = 0
)

/**
 * Outcome of comparing the protocol version on the OTHER side of the link
 * against ours. Both the phone and the HUD compute this independently from
 * the version fields each side carries in its messages.
 */
enum class VersionCompat {
    /** Both sides on the same major + minor. No UI surface needed. */
    EXACT,

    /** Same major, our minor is HIGHER than the remote: we ship features
     *  the remote doesn't render, but the wire decoder is fine. Surface
     *  a soft "update available" hint. */
    REMOTE_BEHIND_MINOR,

    /** Same major, our minor is LOWER than the remote: the remote ships
     *  features we don't render. Frames still decode (extra fields are
     *  ignored). Soft hint pointing at OUR update channel. */
    REMOTE_AHEAD_MINOR,

    /** Remote major is LOWER than ours. Wire frames probably still parse
     *  but key fields may be missing or semantically wrong. Surface a
     *  blocking banner: rider must update the REMOTE side. */
    REMOTE_BEHIND_MAJOR,

    /** Remote major is HIGHER than ours. We may not understand fields
     *  the remote is sending; safer to stop showing live data. Surface
     *  a blocking banner: rider must update OUR side. */
    REMOTE_AHEAD_MAJOR;

    /** True for the two cases where the rider should be hard-blocked
     *  from trusting the readout. */
    val isBlocking: Boolean
        get() = this == REMOTE_BEHIND_MAJOR || this == REMOTE_AHEAD_MAJOR

    /** True when the rider should see a hint but the link still works. */
    val isHint: Boolean
        get() = this == REMOTE_BEHIND_MINOR || this == REMOTE_AHEAD_MINOR

    companion object {
        /** Compare a [remote] (major, minor) against the local
         *  [PROTOCOL_MAJOR] / [PROTOCOL_MINOR] from this side's POV. */
        fun classify(remoteMajor: Int, remoteMinor: Int): VersionCompat = when {
            remoteMajor < HudState.PROTOCOL_MAJOR -> REMOTE_BEHIND_MAJOR
            remoteMajor > HudState.PROTOCOL_MAJOR -> REMOTE_AHEAD_MAJOR
            remoteMinor < HudState.PROTOCOL_MINOR -> REMOTE_BEHIND_MINOR
            remoteMinor > HudState.PROTOCOL_MINOR -> REMOTE_AHEAD_MINOR
            else -> EXACT
        }
    }
}

/**
 * One-shot commands the HUD sends back to the phone on the state WebSocket,
 * as `{"type": "...", ...}`. Each remote-button binding on the HUD maps to one.
 */
@Serializable
sealed class HudCommand {
    /** Sent on initial pairing. Phone uses [hudId] to remember "this HUD" in
     *  diagnostics; it does NOT gate anything (the HUD has read-only state).
     *
     *  [hudProtocolMajor] / [hudProtocolMinor] are the HUD's own protocol
     *  version. The phone classifies them via [VersionCompat.classify] and
     *  decides whether to show an "update HUD" hint, a blocking banner, or
     *  nothing. Defaults of 0 / 0 cover older HUD APKs that pair without
     *  these fields -- the phone treats absence as "major 1, minor 0"
     *  (pre-split baseline). */
    @Serializable
    data class Pair(
        val hudId: String,
        val hudVersion: String,
        val hudProtocolMajor: Int = 0,
        val hudProtocolMinor: Int = 0,
        /** The HUD app's own version code, so the phone can tell an older
         *  HUD from the one it carries (see [HudAppPush]). 0 from a HUD
         *  that does not say. Added at PROTOCOL_MINOR 21. */
        val hudVersionCode: Int = 0,
        /** Which build of that version the HUD runs (the commit it was
         *  built from), so the phone can tell its own build of the same
         *  version from another one. Empty when unknown. Added with
         *  [hudVersionCode]. */
        val hudBuild: String = "",
        /** Compact human-readable summary of the HUD's most recent WiFi
         *  self-heal, threaded back so it lands in the rider's shareable
         *  diagnostics .txt (the phone logs the Pair greeting as a NOTE).
         *  Empty when nothing notable happened since the last pair. Added at
         *  PROTOCOL_MINOR 9; older phones ignore it (ignoreUnknownKeys). */
        val recoveryNote: String = ""
    ) : HudCommand()

    /** Toggle the wheel's headlight if it has one. */
    @Serializable
    data object ToggleLight : HudCommand()

    /** Sound the wheel's horn if it has one. */
    @Serializable
    data object Horn : HudCommand()

    /** Stop the current navigation route. */
    @Serializable
    data object StopNavigation : HudCommand()

    /** Fire a configurable phone-side action bound to a HUD joystick long-press.
     *  [slot] is the direction: "UP" / "DOWN" / "LEFT" / "RIGHT". The phone maps
     *  the slot to a configured ActionCatalog key (config lives on the phone,
     *  like Flic / Wear) and dispatches it. Older phones that predate this
     *  command will reject the frame; the HUD only sends it once paired, so a
     *  protocol-version mismatch surfaces as the usual "update phone" hint. */
    @Serializable
    data class Action(val slot: String) : HudCommand()

    /** One line for the rider's Service Mode log, for now the steps of the
     *  HUD opening its app at start-up. Sent only to a phone at
     *  PROTOCOL_MINOR 27 or later. */
    @Serializable
    data class Note(val text: String) : HudCommand()
}

/**
 * Service-discovery constants. Kept here so the phone advertises and the HUD
 * resolves the same name without typos.
 */
object HudDiscovery {
    /** Bonjour/Zeroconf service type. The trailing `.` is added by JmDNS. */
    const val SERVICE_TYPE: String = "_eucplanet._tcp.local."
    /** Default port; overridable per phone if 28080 collides on the LAN. */
    const val DEFAULT_PORT: Int = 28080
    /** Port the phone serves map pictures on, `GET /tiles/z/x/y.png`. See
     *  [HudTiles] for what the HUD asks there. */
    const val TILE_PORT: Int = 28081
    /**
     * True when [text] is a complete dotted-quad IPv4 address.
     *
     * The manual-IP field is saved on every keystroke, so a rider who typed
     * half an address and stopped left a half address behind: a real capture
     * carried `10.240.` for months. Nothing checked it, so discovery dialled
     * it every cycle, failed to resolve it as a hostname, and backed off five
     * seconds - beating a HUD that had already announced itself on the LAN.
     */
    fun isValidIpv4(text: String): Boolean {
        val parts = text.trim().split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all(Char::isDigit) &&
                (part.toIntOrNull() ?: -1) in 0..255
        }
    }

    /** TXT-record key for the wire protocol major version the HUD speaks. */
    const val TXT_VERSION: String = "v"
    /** TXT-record key for the state WebSocket path. */
    const val TXT_STATE_PATH: String = "state"

    /** Path of the state WebSocket on the HUD's server. */
    const val PATH_STATE: String = "/state"

    /**
     * UDP beacon port. The HUD broadcasts a small text packet here every
     * [BEACON_INTERVAL_MS] so the phone can locate it without typing an IP,
     * even on networks where mDNS is blocked (phone hotspots, carrier
     * mobile hotspots). The phone listens on the same port and updates its
     * "discovered HUD" address whenever a fresher beacon arrives.
     *
     * 28079 was chosen one below [DEFAULT_PORT] so it's easy to remember
     * and far from any well-known port.
     */
    const val BEACON_UDP_PORT: Int = 28079
    const val BEACON_INTERVAL_MS: Long = 2_000L

    /**
     * Beacon payload format. ASCII, newline-terminated, fixed prefix +
     * key=value fields. Future fields just append; the parser ignores
     * anything it doesn't recognise.
     *
     *   `EUCPLANET-HUD v1 ip=10.80.67.125 port=28080 name=motoeye-e6`
     *
     * The prefix is the gate against accidentally matching unrelated UDP
     * traffic on the same port; the version (`v1`) lets us evolve the
     * payload without breaking older listeners.
     */
    const val BEACON_PREFIX: String = "EUCPLANET-HUD v1"
}
