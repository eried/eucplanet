package com.eried.eucplanet.nav

import com.eried.eucplanet.service.addToWindow
import android.content.Context
import android.content.Intent
import android.location.Location
import android.util.Log
import com.eried.eucplanet.R
import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.model.ArrowDir
import com.eried.eucplanet.data.model.GeoPoint
import com.eried.eucplanet.data.model.Maneuver
import com.eried.eucplanet.data.model.NavMode
import com.eried.eucplanet.data.model.NavRoute
import com.eried.eucplanet.data.model.NavState
import com.eried.eucplanet.data.model.Proximity
import com.eried.eucplanet.data.model.TravelMode
import com.eried.eucplanet.data.model.TurnType
import com.eried.eucplanet.data.model.Waypoint
import com.eried.eucplanet.data.model.arrow
import com.eried.eucplanet.data.model.toArrow
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.repository.TripRepository
import com.eried.eucplanet.data.repository.WheelRepository
import com.eried.eucplanet.service.VoiceService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * The live-guidance brain. Holds the active [NavRoute], consumes the 1 Hz GPS
 * fixes published by [TripRepository.currentLocation] and turns them into a
 * [NavState] the popup (phone + watch) renders, plus spoken cues.
 *
 * Heading is derived from the rider's *moving* trace, the displacement over
 * the last few seconds of fixes where they were actually riding, rather than
 * the phone compass, which is unreliable on a wheel. Until enough movement has
 * accumulated the popup just says "start riding".
 *
 * Two modes:
 *  - [NavMode.TURN_BY_TURN], follows the routed polyline, announcing each
 *    maneuver and flagging off-route / re-routing when the rider drifts off.
 *  - [NavMode.TREASURE_HUNT], no street-by-street steps; just the direction
 *    and distance to the next goal, with warmer/colder proximity cues.
 */
class NavigationEngine(
    private val context: Context,
    private val tripRepository: TripRepository,
    private val wheelRepository: WheelRepository,
    private val settingsRepository: SettingsRepository,
    private val routingService: RoutingService,
    private val voiceService: VoiceService,
    private val currentRouteStore: CurrentRouteStore,
    private val legalLockdown: com.eried.eucplanet.data.repository.LegalLockdownController
) {
    companion object {
        private const val TAG = "NavigationEngine"

        // Heading from trace.
        private const val HEADING_WINDOW_MS = 8_000L
        private const val FIX_BUFFER_MS = 14_000L
        private const val MIN_HEADING_DISP_M = 8.0

        // "Moving" thresholds: wheel speed (km/h) with a wheel connected,
        // GPS speed (m/s) without one.
        private const val MOVING_MS = 1.2
        /** How far back the fix is that gives speed when the provider sends none. */
        private const val NO_SPEED_SPAN_MS = 4_000L
        private const val MOVING_KMH = 4.0

        // Turn-by-turn announce distances.
        private const val PREPARE_DIST_M = 200.0
        private const val EXECUTE_DIST_M = 30.0

        // Off-route handling: a brief GPS wobble or a cut corner clears
        // itself within the grace, a real wrong turn gets a new route in
        // about 8 s (Organic Maps rebuilds in 5 to 10 s).
        private const val OFF_ROUTE_GRACE_MS = 4_000L
        private const val OFF_ROUTE_VOICE_AFTER_MS = 14_000L
        private const val OFF_ROUTE_VOICE_COOLDOWN_MS = 35_000L
        private const val REROUTE_AFTER_MS = 8_000L

        // How long the final "Arrived" banner lingers before the popup
        // self-clears via stop().
        private const val ARRIVAL_DISMISS_MS = 9_000L
        // How long an intermediate "Goal reached" flag flash stays up
        // before the engine swaps to the next leg's "Start riding" state.
        // Long enough to be readable, short enough to feel snappy.
        private const val INTERMEDIATE_FLASH_MS = 1_500L

        // Treasure Hunt voice cadence + proximity hysteresis.
        private const val HUNT_VOICE_INTERVAL_MS = 45_000L
        private const val PROX_BAND_M = 4.0

        // How far the rider must move from the previous arrival point before
        // the heading-null shortcut is allowed to fire arrival on the next
        // leg. Below this threshold the rider is still effectively standing
        // on the just-passed stop and any "in radius" reading for the next
        // stop is a same-fix cascade, not real progress.
        private const val MIN_INTER_STOP_MOVE_M = 30.0
    }

    // Every mutation of the engine's runtime state happens inside a coroutine
    // launched on [scope]; pinning that scope to a single thread serialises the
    // GPS-fix handler, re-routing and the start/stop paths so none of them race.
    private val engineDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "nav-engine").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + engineDispatcher)

    private val _navState = MutableStateFlow(NavState())
    val navState: StateFlow<NavState> = _navState.asStateFlow()

    // The single-leg route the engine is currently navigating. Mirrored to
    // the Builder VM so the map's green polyline always matches the engine's
    // authoritative leg -- without this, after reaching a goal the map
    // wouldn't redraw to the next leg until the rider physically moved
    // enough to trigger the VM's distance-gated scheduleRecompute.
    private val _activeLeg = MutableStateFlow<NavRoute?>(null)
    val activeLeg: StateFlow<NavRoute?> = _activeLeg.asStateFlow()

    val isActive: Boolean get() = _navState.value.active

    init {
        // Push the current navigation cue (or null) to VoiceService whenever
        // it changes. The Report-status announcement reads it for the
        // "Navigation" row, so a Periodic / Trigger report includes the live
        // turn instruction without any caller having to thread it through.
        scope.launch {
            _navState.collect { s ->
                voiceService.currentNavCue =
                    if (s.active && !s.waiting && !s.arrived && s.primaryText.isNotBlank())
                        listOf(s.primaryText, s.distanceText)
                            .filter { it.isNotBlank() }
                            .joinToString(", ")
                    else null
            }
        }
        // Live navigation parameters: arrival radius, off-route tolerance,
        // voice toggle and imperial units. They follow the settings flow, so
        // an edit mid-trip takes effect on the next GPS fix. Per-waypoint
        // radii (Waypoint.radiusM) still override the global.
        scope.launch {
            settingsRepository.settings.collect { s ->
                imperial = com.eried.eucplanet.util.Units.effectiveDistanceUnit(s) == "mi"
                voiceEnabled = s.navVoiceEnabled
                arrivalRadiusM = s.navArrivalRadiusM.toDouble()
                offRouteToleranceM = s.navOffRouteToleranceM.toDouble()
                // Advanced timing (sanitized() guarantees safe, non-zero values).
                offRouteGraceMs = s.navOffRouteGraceMs.toLong()
                offRouteVoiceAfterMs = s.navOffRouteVoiceAfterMs.toLong()
                offRouteVoiceCooldownMs = s.navOffRouteVoiceCooldownMs.toLong()
                rerouteAfterMs = s.navRerouteAfterMs.toLong()
                arrivalDismissMs = s.navArrivalDismissMs.toLong()
                huntVoiceIntervalMs = s.navHuntVoiceIntervalMs.toLong()
                headingWindowMs = s.navHeadingWindowMs.toLong()
                fixBufferMs = s.navFixBufferMs.toLong()
                intermediateFlashMs = s.navIntermediateFlashMs.toLong()
                movingKmh = s.navMovingKmh.toDouble()
                prepareDistM = s.navPrepareDistM.toDouble()
                executeDistM = s.navExecuteDistM.toDouble()
                proxBandM = s.navProxBandM.toDouble()
                minInterStopMoveM = s.navMinInterStopMoveM.toDouble()
                cruiseKmh = s.navCruiseKmh.toDouble()
                normalTiltbackKmh = s.tiltbackSpeedKmh.toDouble()
                safetyTiltbackKmh = s.safetyTiltbackKmh.toDouble()
            }
        }
    }

    // Advanced nav thresholds (distances m / speed km/h), mirrored from settings.
    @Volatile private var movingKmh: Double = MOVING_KMH
    @Volatile private var prepareDistM: Double = PREPARE_DIST_M
    @Volatile private var executeDistM: Double = EXECUTE_DIST_M
    @Volatile private var proxBandM: Double = PROX_BAND_M
    @Volatile private var minInterStopMoveM: Double = MIN_INTER_STOP_MOVE_M

    // Advanced nav timing, mirrored from settings so the per-fix evaluation reads
    // cached values without re-collecting the flow. Defaults are the constants.
    @Volatile private var offRouteGraceMs: Long = OFF_ROUTE_GRACE_MS
    @Volatile private var offRouteVoiceAfterMs: Long = OFF_ROUTE_VOICE_AFTER_MS
    @Volatile private var offRouteVoiceCooldownMs: Long = OFF_ROUTE_VOICE_COOLDOWN_MS
    @Volatile private var rerouteAfterMs: Long = REROUTE_AFTER_MS
    @Volatile private var arrivalDismissMs: Long = ARRIVAL_DISMISS_MS
    @Volatile private var huntVoiceIntervalMs: Long = HUNT_VOICE_INTERVAL_MS
    @Volatile private var headingWindowMs: Long = HEADING_WINDOW_MS
    @Volatile private var fixBufferMs: Long = FIX_BUFFER_MS
    @Volatile private var intermediateFlashMs: Long = INTERMEDIATE_FLASH_MS

    @Volatile private var initJob: Job? = null
    @Volatile private var collectJob: Job? = null
    @Volatile private var rerouteJob: Job? = null
    @Volatile private var arrivalJob: Job? = null
    // The step after reaching a stop that builds the next leg. Routing it can
    // take half a minute on a weak signal; untracked, it outlived a stopped
    // route and took over the next one ("Reached goal N", or a stop()).
    @Volatile private var legAdvanceJob: Job? = null
    @Volatile private var activeRoute: NavRoute? = null
    private var navMode: NavMode = NavMode.TURN_BY_TURN

    // Mirrored from settings: the first four update live, router URLs and
    // avoidances are read at start().
    private var imperial = false
    private var voiceEnabled = true
    private var arrivalRadiusM = 25.0
    private var offRouteToleranceM = 40.0
    private var routerUrl = RoutingService.DEFAULT_ROUTER
    private var valhallaUrl = RoutingService.effectiveValhallaUrl("")
    /** Route avoidances for mid-trip reroutes; all-off keeps reroutes on OSRM. */
    private var avoidances = RouteAvoidances.NONE

    // --- trace / heading state ---
    /** [accuracyM] is NaN when the fix has none. */
    private data class Fix(val point: GeoPoint, val timeMs: Long, val moving: Boolean, val accuracyM: Float)
    private val recentFixes = ArrayDeque<Fix>()
    private var heading: Double? = null

    // --- turn-by-turn announce tracking ---
    private var preparedManeuver = -1
    private var executedManeuver = -1
    // Highest intermediate-stop count we have already announced on a full
    // multi-stop route (Full path mode). Lets us speak "stop reached" exactly
    // once as the rider crosses each intermediate waypoint while continuing on
    // the same solved polyline. Stays 0 for single-leg (Next segment) routes,
    // which can never satisfy reached < waypoints.size-1, so the leg-by-leg
    // path is unaffected.
    private var lastIntermediateAnnounced = 0
    private var offRouteSinceMs = 0L
    private var backOnRouteSinceMs = 0L
    private var lastOffRouteVoiceMs = 0L
    // Tracks whether we already spoke the distance-only "pre-move" cue for
    // the current navigation session (or current goal). Cleared on stop()
    // and whenever the active goal advances. Without this gate the rider
    // would hear "Goal 1 is 300 metres away" every time onFix() ran while
    // standing still.
    private var preMoveCueSpoken = false
    private var rerouteInFlight = false
    /** Guidance writes and Stop take turns through this. See [GuidanceGate]. */
    private val gate = GuidanceGate()
    private val rerouteGate = RerouteGate()
    private var waypointAlongM: List<Double> = emptyList()

    // Navigator-view arrival time. The moving average spans the whole session
    // (reset in start(), not per leg); closing speed is per goal.
    private val movingAverage = MovingAverage()
    private val closingSpeed = ClosingSpeed()
    @Volatile private var cruiseKmh: Double = 25.0
    @Volatile private var normalTiltbackKmh: Double = 0.0
    @Volatile private var safetyTiltbackKmh: Double = 0.0

    // --- treasure-hunt state ---
    private var currentGoal = 0
    private var lastGoalDistM = Double.NaN
    private var lastProximity: Proximity? = null
    private var lastHuntVoiceMs = 0L
    // Distance to goal the last time we spoke a warmer/colder/hotter cue.
    // Lets us suppress the next cue when the rider has barely moved -- GPS
    // noise alone would otherwise cycle warm/cold while they stand still.
    private var lastVoicedGoalDistM = Double.NaN
    // Unbroken run of "getting colder" voice cues, escalates to a wrong-way
    // shout; any "warmer" / "hot" cue resets it back to zero.
    private var coldStreak = 0

    private var arrivalHandled = false
    /** Position of the last stop the rider arrived at, used to gate the
     *  heading-null 'rider is already inside the goal's radius' shortcut on
     *  follow-on legs. Without a gate, two stops that fall within 2x the
     *  arrival radius of each other would cascade in a single fix -- the
     *  rider stands on stop 1, advanceLeg fires for stop 2, and the very
     *  next heading-null fix sees the rider also inside stop 2's radius
     *  before they have physically moved. The gate is position-based, not
     *  arrival-count-based: as soon as the rider has moved
     *  [MIN_INTER_STOP_MOVE_M] from the last arrival point, the shortcut
     *  is re-armed so they can arrive at the next stop even before heading
     *  re-establishes (GPS teleport during testing, or a slow walk where
     *  the heading window hasn't filled). */
    private var lastArrivalPoint: GeoPoint? = null
    // Destinations already visited and mirrored to the in-memory current route.
    private var lastSyncedReached = 0

    /** Begins guidance. Must be called while the app is in the foreground. */
    fun start(route: NavRoute, mode: NavMode) {
        // Legal Mode Lockdown stops navigation and will not let a route start.
        if (legalLockdown.isEngaged()) {
            Log.i(TAG, "start() ignored, legal mode lockdown armed")
            return
        }
        if (route.waypoints.size < 2 && route.geometry.size < 2) {
            Log.w(TAG, "start() ignored, route has nothing to navigate")
            return
        }
        // Start GPS + the foreground service synchronously, while the caller is
        // still in the foreground. Deferring this into the coroutine below risks
        // ForegroundServiceStartNotAllowedException on Android 12+ if the
        // builder screen closes before the coroutine gets scheduled.
        tripRepository.startLocationUpdates()
        runCatching {
            context.startForegroundService(
                Intent(context, com.eried.eucplanet.service.WheelService::class.java)
                    .setAction(com.eried.eucplanet.service.WheelService.ACTION_START_NAVIGATION)
            )
        }
        stop()
        val session = gate.begin()
        // Guidance is starting: hold GPS at 1 Hz even with no wheel connected.
        tripRepository.setNavigating(true)
        initJob = scope.launch {
            val s = settingsRepository.get()
            imperial = com.eried.eucplanet.util.Units.effectiveDistanceUnit(s) == "mi"
            voiceEnabled = s.navVoiceEnabled
            arrivalRadiusM = s.navArrivalRadiusM.toDouble()
            offRouteToleranceM = s.navOffRouteToleranceM.toDouble()
            routerUrl = RoutingService.effectiveRouterUrl(s.navRouterUrl)
            valhallaUrl = RoutingService.effectiveValhallaUrl(s.navValhallaUrl)
            avoidances = RouteAvoidances.from(s)

            // Stop, or a newer start, while the settings loaded: this start
            // is over and must not publish a route nobody is following.
            val started = gate.ifSession(session) {
            activeRoute = route
            _activeLeg.value = route
            navMode = mode
            resetRuntimeState()
            // Reset the position-based arrival gate here, NOT in
            // resetRuntimeState (which advanceLeg also calls -- the gate
            // is intentionally preserved across legs).
            lastArrivalPoint = null
            movingAverage.reset()
            closingSpeed.reset()
            waypointAlongM = alongOf(route)
            trackProgress = progressFor(route)

            _navState.value = NavState(
                active = true,
                sessionId = UUID.randomUUID().toString(),
                mode = mode,
                waiting = true,
                primaryText = context.getString(R.string.nav_start_riding),
                goalIndex = 1,
                goalCount = (route.waypoints.size - 1).coerceAtLeast(1),
                nextStop = route.waypoints.getOrNull(1)?.point()
            )
            }
            if (!started) return@launch

            if (voiceEnabled) {
                voiceService.announceEvent(context.getString(R.string.voice_nav_start_riding))
            }

            collectJob = scope.launch {
                tripRepository.currentLocation.collect { loc -> if (loc != null) onFix(loc) }
            }
            Log.i(TAG, "Navigation started, mode=$mode, ${route.waypoints.size} stops")
        }
    }

    /**
     * Mid-trip leg swap. Replaces the active route with [newRoute] without
     * stopping GPS / the foreground service or announcing arrival -- used by
     * the multi-stop nav flow where each leg is solved independently and the
     * engine moves on to the next leg the moment the rider reaches a stop.
     * The route's goal is whatever destination is at index 1; same as the
     * leg used by [start].
     */
    fun advanceLeg(newRoute: NavRoute) {
        if (!isActive) return
        scope.launch {
            Log.i(
                TAG,
                "ADVANCE-LEG newRoute wpCount=${newRoute.waypoints.size} " +
                    "first=${newRoute.waypoints.firstOrNull()?.point()} " +
                    "last=${newRoute.waypoints.lastOrNull()?.point()}"
            )
            gate.ifGuiding {
            activeRoute = newRoute
            _activeLeg.value = newRoute
            resetRuntimeState()
            waypointAlongM = alongOf(newRoute)
            trackProgress = progressFor(newRoute)
            // Compute the initial distance to the new goal from the rider's
            // current position so the popup pops with the real distance
            // already filled in, not an empty placeholder that updates one
            // second later when the next GPS fix arrives.
            val loc = tripRepository.currentLocation.value
            val goal = newRoute.waypoints.getOrNull(1)?.point()
            val distanceText = if (loc != null && goal != null) {
                NavFormat.distance(
                    context,
                    GeoMath.distanceM(GeoPoint(loc.latitude, loc.longitude), goal),
                    imperial
                )
            } else ""
            // Keep active = true so the rider's UI doesn't blink between
            // "navigating" and "done". popupTick bumps so the overlay
            // re-shows the cue card for the new leg even if primaryText
            // is unchanged ("Start riding" -> "Start riding") -- without
            // the bump the popup would have already faded out from the
            // previous leg and the rider would miss the transition.
            _navState.value = _navState.value.copy(
                waiting = true,
                arrived = false,
                offRoute = false,
                arrow = ArrowDir.STRAIGHT,
                primaryText = context.getString(R.string.nav_start_riding),
                distanceText = distanceText,
                nextStreet = "",
                proximity = null,
                goalIndex = 1,
                goalCount = (newRoute.waypoints.size - 1).coerceAtLeast(1),
                nextStop = goal,
                popupTick = _navState.value.popupTick + 1
            )
            }
        }
    }

    /** Ends guidance and clears the popup. Safe to call from any thread. */
    fun stop() {
        initJob?.cancel(); initJob = null
        collectJob?.cancel(); collectJob = null
        rerouteJob?.cancel(); rerouteJob = null
        arrivalJob?.cancel(); arrivalJob = null
        legAdvanceJob?.cancel(); legAdvanceJob = null
        // One step with the gate closed, so a fix that is being worked on
        // right now cannot write the old turn back after it. (A second,
        // delayed "active = false" used to sit here to paper over that.)
        gate.end {
            activeRoute = null
            _activeLeg.value = null
            // Preserve the arrival frame's visible content while flipping `active`
            // off -- the popup's fade-out reads navState during the animation,
            // and nuking to NavState(active=false) would visibly swap the Flag
            // icon back to a Navigation arrow mid-fade as `arrived` and
            // `primaryText` cleared underneath. Only `active` matters for
            // gating; the rest naturally resets on the next start().
            _navState.value = _navState.value.copy(active = false)
        }
        // Guidance ended: drop the navigation GPS hold (tier falls back to idle
        // unless recording / connected still need it).
        tripRepository.setNavigating(false)
        Log.i(TAG, "Navigation stopped")
    }

    fun setMinimized(minimized: Boolean) {
        gate.always { _navState.value = _navState.value.copy(minimized = minimized) }
    }

    /** Mirrors whether the centred popup is on screen, for the watch bridge. */
    fun setCueVisible(visible: Boolean) {
        gate.always { _navState.value = _navState.value.copy(cueVisible = visible) }
    }

    /**
     * Re-opens the centred popup, used by the dashboard navigator button while
     * guidance is running so the rider can act on it (e.g. end navigation).
     * Un-minimizes and bumps [NavState.popupTick] to restart the show/timeout.
     */
    fun requestPopup() = gate.always {
        _navState.value = _navState.value.copy(
            minimized = false,
            popupTick = _navState.value.popupTick + 1
        )
    }

    /** Where the rider is along a locked track's line, so a loop or a
     *  crossing does not jump them to the other pass. Null for other legs. */
    private var trackProgress: TrackRoute.Progress? = null

    private fun isTrackLeg(route: NavRoute) = route.isLockedTrack && route.travelMode == TravelMode.STRAIGHT

    // Routed legs follow the rider in order too, like locked tracks. On the
    // nearest point of the whole line, a route out and back along one road
    // matched the wrong pass, and a round trip (Home, Cafe, Home) placed its
    // last stop at the start.
    private fun progressFor(route: NavRoute): TrackRoute.Progress? =
        if (route.geometry.size >= 2) TrackRoute.Progress(route.geometry) else null

    private var lineLengthOf: NavRoute? = null
    private var lineLength = 0.0

    /** The length of [route]'s drawn line, worked out once per route. */
    private fun lineLengthM(route: NavRoute): Double {
        if (lineLengthOf !== route) {
            lineLength = GeoMath.polylineLengthM(route.geometry)
            lineLengthOf = route
        }
        return lineLength
    }

    /** How far along the leg's line each of its stops is, measured in order. */
    private fun alongOf(route: NavRoute): List<Double> = when {
        route.geometry.size < 2 -> emptyList()
        else -> TrackRoute.alongM(route.waypoints.map { it.point() }, route.geometry)
    }

    private fun resetRuntimeState() {
        recentFixes.clear()
        heading = null
        preparedManeuver = -1
        executedManeuver = -1
        lastIntermediateAnnounced = 0
        offRouteSinceMs = 0L
        backOnRouteSinceMs = 0L
        lastOffRouteVoiceMs = 0L
        rerouteInFlight = false
        rerouteGate.reset()
        // 1, not 0, waypoint 0 is the rider's start point, never a goal.
        currentGoal = 1
        lastGoalDistM = Double.NaN
        lastProximity = null
        closingSpeed.reset()
        lastVoicedGoalDistM = Double.NaN
        lastHuntVoiceMs = 0L
        coldStreak = 0
        arrivalHandled = false
        lastSyncedReached = 0
        preMoveCueSpoken = false
    }

    // --- per-fix processing ------------------------------------------------------

    private fun onFix(loc: Location) {
        val route = activeRoute ?: return
        // After arrival has fired, navState holds either the final 'Arrived'
        // frame (waiting on stop()) or the intermediate 'Goal N reached'
        // frame (waiting on advanceLeg). A new GPS fix must not overwrite
        // it -- otherwise the heading-null branch below would re-emit
        // primaryText='Start riding' and the rider would see Arrived /
        // Goal reached flash back to riding for one frame.
        if (arrivalHandled) return
        val now = System.currentTimeMillis()
        val point = GeoPoint(loc.latitude, loc.longitude)

        val accuracy = if (loc.hasAccuracy()) loc.accuracy else Float.NaN
        // Some providers send no speed; then the fixes a few seconds apart
        // give it, or "Start riding" never ended without a wheel.
        val gpsSpeed = if (loc.hasSpeed()) loc.speed.toDouble() else
            recentFixes.lastOrNull { now - it.timeMs >= NO_SPEED_SPAN_MS }?.let {
                NavMotion.speedFromFixes(GeoMath.distanceM(it.point, point), now - it.timeMs, it.accuracyM, accuracy)
            } ?: 0.0
        val wheelKmh = abs(wheelRepository.wheelData.value.speed).toDouble()
        val wheelConnected = wheelRepository.connectionState.value == ConnectionState.CONNECTED
        val moving = NavMotion.isMoving(
            wheelConnected, wheelKmh, movingKmh, gpsSpeed, MOVING_MS,
            accuracy.takeUnless { it.isNaN() })
        // Wheel speed when a wheel reports one, GPS otherwise.
        val rideKmh = if (wheelKmh > 0.0) wheelKmh else gpsSpeed * 3.6
        movingAverage.add(now, rideKmh, movingKmh)

        // addToWindow starts over if the clock steps back, and caps the count.
        recentFixes.addToWindow(Fix(point, now, moving, accuracy), now, { it.timeMs }, fixBufferMs, maxCount = 4_000)
        updateHeading(now)
        Log.i(
            TAG,
            "fix ${"%.5f".format(point.lat)},${"%.5f".format(point.lng)} " +
                "moving=$moving heading=${heading?.toInt()} mode=$navMode"
        )

        val h = heading
        if (h == null) {
            // No travel direction yet, we cannot say "ahead / left / right"
            // because we don't know which way the rider is FACING. But we DO
            // know where the next goal is and how far away, so the popup
            // shows the distance, and a one-shot cue speaks it once on the
            // first fix.
            //
            // If the rider is INSIDE the current goal's arrival radius
            // before any heading materialises, advance past it. On a
            // single-leg route (origin + one stop) that is the only
            // stop, so handleArrival runs. The check is not limited to
            // the first fix: a delayed / cached first fix would
            // otherwise leave the rider stuck on 'Start riding' next to
            // a stop they were on top of.
            // Heading-null shortcut: armed on the first leg
            // (lastArrivalPoint == null) and re-armed on follow-on legs
            // once the rider has moved MIN_INTER_STOP_MOVE_M from the
            // stop they last arrived at. The gate prevents two stops
            // that fall within 2x the arrival radius of each other from
            // cascading in one fix (rider standing on stop 1 + stop 2
            // also in radius), while still letting the rider arrive at
            // the next stop via the heading-null path when they have
            // actually reached it.
            val armed = lastArrivalPoint?.let { last ->
                GeoMath.distanceM(point, last) > minInterStopMoveM
            } ?: true
            if (armed && currentGoal == 1 && route.waypoints.size > 1) {
                val g = route.waypoints[1]
                val d = GeoMath.distanceM(point, g.point())
                val r = (g.radiusM ?: arrivalRadiusM)
                Log.i(
                    TAG,
                    "WAIT-CHECK currentGoal=1 d=${"%.1f".format(d)}m radius=${r.toInt()}m " +
                        "wpSize=${route.waypoints.size} arrivalHandled=$arrivalHandled"
                )
                if (d <= r) {
                    currentGoal = 2
                    closingSpeed.reset()
                    lastGoalDistM = Double.NaN
                    lastProximity = null
                    lastVoicedGoalDistM = Double.NaN
                    preMoveCueSpoken = false
                    if (currentGoal >= route.waypoints.size) {
                        if (!arrivalHandled) handleArrival()
                        return
                    }
                }
            }
            val goal = route.waypoints.getOrNull(currentGoal)
            val distToGoal = if (goal != null) {
                GeoMath.distanceM(point, goal.point())
            } else Double.NaN
            val distanceText = if (!distToGoal.isNaN()) {
                NavFormat.distance(context, distToGoal, imperial)
            } else ""
            // Mirror currentGoal into navState so the builder drops a stop
            // already advanced past.
            val goalCount = (route.waypoints.size - 1).coerceAtLeast(1)
            gate.ifGuiding { _navState.value = _navState.value.copy(
                waiting = true,
                arrow = ArrowDir.STRAIGHT,
                primaryText = context.getString(R.string.nav_start_riding),
                distanceText = distanceText,
                cueDistanceM = distToGoal,
                remainingM = distToGoal,
                nextStopRemainingM = distToGoal,
                straightLine = navMode == NavMode.TREASURE_HUNT,
                etaEpochMs = 0L,
                goalIndex = currentGoal.coerceIn(1, goalCount),
                goalCount = goalCount,
                nextStop = goal?.point()
            ) }
            syncBuilderRoute((currentGoal - 1).coerceAtLeast(0))
            if (voiceEnabled && !preMoveCueSpoken && !distToGoal.isNaN()) {
                preMoveCueSpoken = true
                voiceService.announceEvent(
                    context.getString(
                        R.string.voice_nav_hunt_distance,
                        goalLabel(currentGoal),
                        NavFormat.spokenDistance(context, distToGoal, imperial)
                    )
                )
            }
            return
        }

        when (navMode) {
            NavMode.TURN_BY_TURN -> computeTurnByTurn(route, point, h, now)
            NavMode.TREASURE_HUNT -> computeTreasureHunt(route, point, h, now)
        }
    }

    /** Travel heading = bearing of the net displacement over the recent moving trace. */
    private fun updateHeading(now: Long) {
        val window = recentFixes.filter { now - it.timeMs <= headingWindowMs && it.moving }
        if (window.size >= 2) {
            val first = window.first().point
            val last = window.last().point
            val disp = GeoMath.distanceM(first, last)
            if (NavMotion.headingDispOk(disp, MIN_HEADING_DISP_M,
                    window.first().accuracyM, window.last().accuracyM)) {
                heading = GeoMath.bearingDeg(first, last)
            }
        }
    }

    // --- turn-by-turn ------------------------------------------------------------

    private fun computeTurnByTurn(route: NavRoute, point: GeoPoint, heading: Double, now: Long) {
        // A route with no maneuvers (STRAIGHT mode, or a routing fallback) is
        // guided like a homing line toward the final waypoint.
        if (route.maneuvers.isEmpty() || route.geometry.size < 2) {
            guideHoming(route, point, heading, now)
            return
        }

        val hit = trackProgress?.locate(point)
            ?: GeoMath.nearestOnPolyline(point, route.geometry) ?: return
        val distToEnd = (route.totalDistanceM - hit.alongM).coerceAtLeast(0.0)
        val finalRadiusFromWp = route.waypoints.lastOrNull()?.radiusM
        val finalRadius = finalRadiusFromWp ?: arrivalRadiusM
        Log.i(
            TAG,
            "ARRIVE-CHECK distToEnd=${"%.1f".format(distToEnd)}m " +
                "directToEnd=${
                    "%.1f".format(
                        route.waypoints.lastOrNull()
                            ?.let { GeoMath.distanceM(point, it.point()) } ?: -1.0
                    )
                }m radius=${finalRadius.toInt()}m " +
                "(wpRadius=${finalRadiusFromWp?.toInt() ?: "null"} default=${arrivalRadiusM.toInt()}) " +
                "arrivalHandled=$arrivalHandled wpCount=${route.waypoints.size}"
        )
        Log.i(
            TAG,
            "TBT offBy=${"%.0f".format(hit.distanceM)}m along=${"%.0f".format(hit.alongM)}" +
                " toEnd=${"%.0f".format(distToEnd)}m tol=${offRouteToleranceM.toInt()}" +
                " offRoute=${_navState.value.offRoute}"
        )

        // Arrival fires when EITHER:
        //   - the along-route remaining distance is inside the radius, OR
        //   - the rider's straight-line distance to the final waypoint
        //     point is inside the radius
        // The straight-line check catches the case where the rider cut a
        // corner / left the road right next to the stop -- their projection
        // on the route polyline can still be far from the end, so distToEnd
        // alone misses arrivals the rider can physically see they made.
        val lastWp = route.waypoints.lastOrNull()
        // A loop ends where it starts: the straight-line check waits for the
        // second half, or the start would be the end. Routed round trips had
        // no such wait and arrived on the spot.
        // Half of the line itself: a reported total that disagrees with the
        // drawn line must not keep the rider from ever arriving.
        val directDistToEnd = lastWp?.takeIf { hit.alongM > lineLengthM(route) / 2 }
            ?.let { GeoMath.distanceM(point, it.point()) }
            ?: Double.MAX_VALUE
        if (!arrivalHandled && (distToEnd <= finalRadius || directDistToEnd <= finalRadius)) {
            handleArrival()
            return
        }

        handleOffRoute(route, point, hit.distanceM > offRouteToleranceM, now)

        // The next maneuver is the first one still ahead on the line that asks
        // the rider to do something. A plain "continue" (a street that changes
        // its name, a roundabout's exit step) was spoken like a turn and stood
        // in front of the real next turn.
        val nextIndex = route.maneuvers.indexOfFirst {
            it.distanceFromStartM > hit.alongM + 5.0 && it.type != TurnType.CONTINUE
        }
        val next: Maneuver? = route.maneuvers.getOrNull(nextIndex)
        val distToTurn = ((next?.distanceFromStartM ?: route.totalDistanceM) - hit.alongM)
            .coerceAtLeast(0.0)

        if (next != null) announceManeuver(nextIndex, next, distToTurn)

        // Count only the destination-side waypoints already passed, the origin
        // pin (index 0, alongM ≈ 0) must not inflate the goal index.
        val reached = waypointAlongM.drop(1).count { it <= hit.alongM + arrivalRadiusM }
        syncBuilderRoute(reached)

        // Full path: the engine is following one solved polyline through every
        // stop, so intermediate stops never trigger handleArrival (only the
        // final waypoint does). Announce each intermediate stop once as the
        // rider crosses it. Gated to multi-stop routes: a single-leg (Next
        // segment) route has waypoints.size == 2, so reached < 1 is never true
        // and this stays silent -- the leg-by-leg arrival flow is untouched.
        if (reached > lastIntermediateAnnounced && reached < route.waypoints.size - 1) {
            lastIntermediateAnnounced = reached
            // A track's places are named stops: say which one.
            val name = route.waypoints.getOrNull(reached)?.name?.takeIf { route.isLockedTrack && it.isNotBlank() }
            Log.i(TAG, "INTERMEDIATE-STOP reached=$reached of ${route.waypoints.size - 1} place=$name")
            if (voiceEnabled) {
                voiceService.announceEvent(
                    if (name != null) context.getString(R.string.voice_nav_place_reached, name)
                    else context.getString(R.string.voice_nav_goal_reached)
                )
            }
        }

        gate.ifGuiding { _navState.value = _navState.value.copy(
            waiting = false,
            arrived = false,
            mode = NavMode.TURN_BY_TURN,
            arrow = next?.arrow() ?: ArrowDir.STRAIGHT,
            primaryText = next?.let { turnText(it) }
                ?: context.getString(R.string.nav_continue),
            distanceText = NavFormat.distance(context, distToTurn, imperial),
            cueDistanceM = distToTurn,
            remainingM = distToEnd,
            nextStopRemainingM = waypointAlongM.getOrNull(reached + 1)
                ?.let { (it - hit.alongM).coerceAtLeast(0.0) } ?: distToEnd,
            straightLine = false,
            etaEpochMs = routedEta(now, distToEnd),
            nextStreet = next?.streetName ?: "",
            offRoute = _navState.value.offRoute,
            goalIndex = (reached + 1).coerceIn(1, (route.waypoints.size - 1).coerceAtLeast(1)),
            goalCount = (route.waypoints.size - 1).coerceAtLeast(1),
            // The stop the countdown runs to; the builder ticks off the ones
            // before it, since Full path raises no arrival for them.
            nextStop = route.waypoints.getOrNull(reached + 1)?.point()
        ) }
    }

    /** Speaks the prepare ("in X, turn left") then execute ("turn left now") cues. */
    private fun announceManeuver(index: Int, maneuver: Maneuver, distToTurn: Double) {
        // DEPART has no cue; ARRIVE is left to handleArrival(), announcing the
        // final maneuver here too made arrival speak two or three times over.
        if (maneuver.type == TurnType.DEPART || maneuver.type == TurnType.ARRIVE) return
        if (!voiceEnabled) return
        if (distToTurn <= prepareDistM && preparedManeuver != index) {
            preparedManeuver = index
            voiceService.announceEvent(
                context.getString(
                    R.string.voice_nav_prepare,
                    NavFormat.spokenDistance(context, distToTurn, imperial),
                    turnText(maneuver)
                )
            )
        }
        if (distToTurn <= executeDistM && executedManeuver != index) {
            executedManeuver = index
            voiceService.announceEvent(
                context.getString(R.string.voice_nav_now, turnText(maneuver))
            )
        }
    }

    private fun handleOffRoute(route: NavRoute, point: GeoPoint, off: Boolean, now: Long) {
        if (!off) {
            // Hysteresis: a single in-tolerance fix on a noisy signal must not
            // reset the re-route timer. Require a sustained on-route window
            // before declaring the rider back on track.
            if (offRouteSinceMs == 0L) return
            if (backOnRouteSinceMs == 0L) backOnRouteSinceMs = now
            if (now - backOnRouteSinceMs >= offRouteGraceMs) {
                offRouteSinceMs = 0L
                backOnRouteSinceMs = 0L
                rerouteGate.reset()
                if (_navState.value.offRoute) {
                    gate.ifGuiding { _navState.value = _navState.value.copy(offRoute = false) }
                }
            }
            return
        }
        backOnRouteSinceMs = 0L
        if (offRouteSinceMs == 0L) offRouteSinceMs = now
        val offFor = now - offRouteSinceMs
        if (offFor < offRouteGraceMs) return

        if (!_navState.value.offRoute) {
            gate.ifGuiding { _navState.value = _navState.value.copy(offRoute = true) }
            Log.i(TAG, "off-route declared (offFor=${offFor}ms)")
        }
        // The spoken off-route cue waits well past the visual flag, so a
        // short detour clears itself before the rider is ever told off.
        if (voiceEnabled && offFor > offRouteVoiceAfterMs &&
            now - lastOffRouteVoiceMs > offRouteVoiceCooldownMs
        ) {
            lastOffRouteVoiceMs = now
            voiceService.announceEvent(context.getString(R.string.nav_off_route))
        }
        if (offFor > rerouteAfterMs && !rerouteInFlight && rerouteGate.mayTry(now) &&
            route.travelMode != TravelMode.STRAIGHT
        ) {
            Log.i(TAG, "triggering reroute (offFor=${offFor}ms)")
            reroute(route, point)
        }
    }

    /** Re-routes from the current position through the not-yet-reached waypoints. */
    private fun reroute(route: NavRoute, from: GeoPoint) {
        rerouteInFlight = true
        if (voiceEnabled && rerouteGate.speak()) {
            voiceService.announceEvent(context.getString(R.string.nav_recalculating))
        }
        // The direction the rider is going now, so the new route carries on
        // ahead instead of turning them back onto the road they left.
        val headingNow = heading
        rerouteJob = scope.launch {
            try {
                // Where the rider is along the route, in order: the nearest
                // point of the whole line could be a later pass, and the stops
                // before it were dropped as reached.
                val reached = trackProgress?.takeIf { activeRoute === route }?.locate(from)?.alongM
                    ?: GeoMath.nearestOnPolyline(from, route.geometry)?.alongM ?: 0.0
                val remaining = route.waypoints.filterIndexed { i, _ ->
                    (waypointAlongM.getOrNull(i) ?: Double.MAX_VALUE) > reached
                }
                val stops = listOf(Waypoint(from.lat, from.lng)) + remaining
                if (stops.size >= 2) {
                    val fresh = routingService.route(route.name, stops, route.travelMode, routerUrl, avoidances, headingNow, valhallaUrl)
                        ?.let { if (route.isLockedTrack) it.copy(track = route.track) else it }
                    // The session may have been stopped or restarted while the
                    // network request was in flight, only adopt the result if
                    // we are still navigating the very same route.
                    if (fresh != null && activeRoute === route) {
                        activeRoute = fresh
                        gate.ifGuiding { _activeLeg.value = fresh }
                        waypointAlongM = alongOf(fresh)
                        // The new line starts at the rider; a locked track keeps
                        // following its own line as before.
                        if (!isTrackLeg(fresh)) trackProgress = progressFor(fresh)
                        preparedManeuver = -1
                        executedManeuver = -1
                        // The fresh route restarts at the rider's position and
                        // only carries the stops still ahead, so its reached
                        // count begins at 0 again -- re-arm intermediate-stop
                        // announcements against the new, shorter waypoint list.
                        lastIntermediateAnnounced = 0
                        offRouteSinceMs = 0L
                        backOnRouteSinceMs = 0L
                        rerouteGate.reset()
                        Log.i(TAG, "Re-routed from current position")
                    } else if (fresh == null) {
                        rerouteGate.failed(System.currentTimeMillis(), rerouteAfterMs)
                        Log.w(TAG, "reroute found no route; next try waits")
                    }
                }
            } catch (e: Exception) {
                rerouteGate.failed(System.currentTimeMillis(), rerouteAfterMs)
                Log.w(TAG, "reroute failed: ${e.message}")
            } finally {
                rerouteInFlight = false
            }
        }
    }

    private fun routedEta(now: Long, remainingM: Double): Long {
        // Read at ETA time so a safety-tiltback toggle takes effect at once.
        val tiltback = if (wheelRepository.safetySpeedActive.value) safetyTiltbackKmh
            else normalTiltbackKmh
        return NavEta.etaEpochMs(now, remainingM,
            NavEta.speedKmh(cruiseKmh, movingAverage.avgKmh, movingAverage.movingSeconds, tiltback))
    }

    private fun straightEta(now: Long, distM: Double): Long {
        closingSpeed.add(now, distM)
        return closingSpeed.kmh()?.let { NavEta.etaEpochMs(now, distM, it) } ?: 0L
    }

    /** Degraded guidance for routes without maneuvers: home toward the last waypoint. */
    private fun guideHoming(route: NavRoute, point: GeoPoint, heading: Double, now: Long) {
        val lastWp = route.waypoints.lastOrNull() ?: return
        val target = lastWp.point()
        val dist = GeoMath.distanceM(point, target)
        if (!arrivalHandled && dist <= (lastWp.radiusM ?: arrivalRadiusM)) {
            handleArrival()
            return
        }
        val rel = GeoMath.relativeBearing(heading, GeoMath.bearingDeg(point, target))
        gate.ifGuiding { _navState.value = _navState.value.copy(
            waiting = false,
            arrived = false,
            mode = NavMode.TURN_BY_TURN,
            arrow = GeoMath.arrowFor(rel),
            relativeBearingDeg = rel.toFloat(),
            primaryText = context.getString(R.string.nav_continue),
            distanceText = NavFormat.distance(context, dist, imperial),
            cueDistanceM = dist,
            remainingM = dist,
            nextStopRemainingM = dist,
            straightLine = true,
            etaEpochMs = straightEta(now, dist),
            nextStreet = "",
            goalIndex = (route.waypoints.size - 1).coerceAtLeast(1),
            goalCount = (route.waypoints.size - 1).coerceAtLeast(1),
            // Homing aims at the last stop and skips any in between, so only a
            // single leg names its stop; a multi-stop fallback ticks them all
            // off at arrival instead.
            nextStop = if (route.waypoints.size == 2) target else null
        ) }
    }

    // --- treasure hunt -----------------------------------------------------------

    private fun computeTreasureHunt(route: NavRoute, point: GeoPoint, heading: Double, now: Long) {
        val goals = route.waypoints
        if (currentGoal >= goals.size) {
            if (!arrivalHandled) handleArrival()
            return
        }
        var target = goals[currentGoal]
        var dist = GeoMath.distanceM(point, target.point())
        Log.i(
            TAG,
            "HUNT goal=$currentGoal/${goals.size - 1} dist=${"%.0f".format(dist)}m" +
                " radius=${(target.radiusM ?: arrivalRadiusM).toInt()}"
        )

        if (dist <= (target.radiusM ?: arrivalRadiusM)) {
            // Reached this goal, advance.
            currentGoal++
            closingSpeed.reset()
            lastGoalDistM = Double.NaN
            lastProximity = null
            lastVoicedGoalDistM = Double.NaN
            // Re-arm the pre-move distance cue for the new goal, if the
            // rider stops between goals (e.g. checkpoint break) and motion
            // resumes pointing toward goal N+1, they hear how far that one
            // is even before a heading is re-established.
            preMoveCueSpoken = false
            if (currentGoal >= goals.size) {
                handleArrival()
                return
            }
            if (voiceEnabled) {
                voiceService.announceEvent(context.getString(R.string.voice_nav_goal_reached))
            }
            target = goals[currentGoal]
            dist = GeoMath.distanceM(point, target.point())
            lastHuntVoiceMs = 0L // force a fresh announcement for the new goal
        }

        val rel = GeoMath.relativeBearing(heading, GeoMath.bearingDeg(point, target.point()))
        val proximity = when {
            dist < arrivalRadiusM * 2.5 -> Proximity.HOT
            !lastGoalDistM.isNaN() && dist < lastGoalDistM - proxBandM -> Proximity.WARM
            !lastGoalDistM.isNaN() && dist > lastGoalDistM + proxBandM -> Proximity.COLD
            else -> lastProximity ?: Proximity.WARM
        }

        gate.ifGuiding { _navState.value = _navState.value.copy(
            waiting = false,
            arrived = false,
            mode = NavMode.TREASURE_HUNT,
            arrow = GeoMath.arrowFor(rel),
            relativeBearingDeg = rel.toFloat(),
            // Just the direction phrase ("behind you on your right", "ahead",
            // …) -- the popup renders it next to distanceText as a single
            // brief line ("300 m behind you on your right"). The stop label
            // appears in the top bar of the popup, not here, so we don't
            // double it up and force a 2-line wrap.
            primaryText = directionText(rel),
            distanceText = NavFormat.distance(context, dist, imperial),
            cueDistanceM = dist,
            remainingM = dist,
            nextStopRemainingM = dist,
            straightLine = true,
            etaEpochMs = straightEta(now, dist),
            nextStreet = "",
            proximity = proximity,
            goalIndex = currentGoal,
            goalCount = (goals.size - 1).coerceAtLeast(1),
            nextStop = target.point()
        ) }

        // Voice cadence: speak on a fresh goal or every HUNT_VOICE_INTERVAL
        // while moving -- BUT suppress when the rider has barely moved since
        // the last cue. Without this, a stationary rider hears "colder" /
        // "warmer" every 45 s purely from GPS jitter (~5 m amplitude is
        // routine even with a clear sky). The bar is "substantial movement",
        // defined relative to the goal's arrival radius: half the radius,
        // never less than 20 m so a generous goal doesn't drown out genuinely
        // small but meaningful progress. Once-per-fresh-goal cues bypass the
        // filter (lastVoicedGoalDistM = NaN after the goal advance).
        if (voiceEnabled && now - lastHuntVoiceMs > huntVoiceIntervalMs) {
            val effectiveRadius = (target.radiusM ?: arrivalRadiusM)
            val noiseThresholdM = maxOf(20.0, effectiveRadius / 2.0)
            val moved = if (lastVoicedGoalDistM.isNaN()) Double.POSITIVE_INFINITY
                else kotlin.math.abs(dist - lastVoicedGoalDistM)
            if (moved >= noiseThresholdM) {
                lastHuntVoiceMs = now
                lastVoicedGoalDistM = dist
                // Count an unbroken run of "colder" cues; warmer / hot resets it.
                coldStreak = if (proximity == Proximity.COLD) coldStreak + 1 else 0
                speakHunt(currentGoal, dist, rel, proximity, coldStreak)
            }
        }

        syncBuilderRoute(currentGoal - 1)
        lastGoalDistM = dist
        lastProximity = proximity
    }

    /**
     * Mirrors navigation progress back to the in-memory current route
     * ([CurrentRouteStore]): drops the
     * stops already visited and clears the geometry, so re-opening the builder
     * mid-trip shows only the stops still ahead and recomputes from where the
     * rider is now. When the last stop is done the route is left empty.
     */
    private fun syncBuilderRoute(reachedDests: Int) {
        if (reachedDests == lastSyncedReached) return
        lastSyncedReached = reachedDests
        val route = activeRoute ?: return
        // route.waypoints is [rider, dest1, dest2, ...], keep the unvisited.
        val remaining = route.waypoints.drop(1 + reachedDests)
        // In-memory only (no persistence): drop the visited stops so re-opening
        // the Builder mid-trip shows only what's ahead; clear once all are done.
        currentRouteStore.set(
            if (remaining.isEmpty()) null
            else route.copy(
                waypoints = remaining,
                geometry = emptyList(),
                maneuvers = emptyList(),
                totalDistanceM = 0.0
            )
        )
    }

    private fun speakHunt(
        waypointIndex: Int,
        dist: Double,
        rel: Double,
        proximity: Proximity,
        coldStreak: Int
    ) {
        val base = context.getString(
            R.string.voice_nav_hunt,
            goalLabel(waypointIndex),
            NavFormat.spokenDistance(context, dist, imperial),
            directionText(rel)
        )
        val proxPhrase = when (proximity) {
            Proximity.HOT -> context.getString(R.string.voice_prox_hot)
            Proximity.WARM -> context.getString(R.string.voice_prox_warmer)
            Proximity.COLD -> {
                // Escalating cold ladder: each step in an unbroken cold streak
                // names the drift in slightly stronger language; once the
                // rider has been "freezing cold" for two more cues without
                // warming up, switch to a deadpan "Are we there yet?" that
                // sticks for every cold cue after.
                //   1-2 → "getting colder"
                //     3 → "even colder"
                //     4 → "getting colder"
                //     5 → "freezing cold"
                //     6 → "getting colder"
                //   7+ → "Are we there yet?" (sticks)
                when (coldStreak) {
                    3 -> context.getString(R.string.voice_prox_even_colder)
                    5 -> context.getString(R.string.voice_prox_freezing)
                    in 7..Int.MAX_VALUE -> context.getString(R.string.voice_prox_lost)
                    else -> context.getString(R.string.voice_prox_colder)
                }
            }
        }
        voiceService.announceEvent(context.getString(R.string.voice_nav_hunt_prox, base, proxPhrase))
    }

    // --- arrival -----------------------------------------------------------------

    private fun handleArrival() {
        if (arrivalHandled) return
        arrivalHandled = true
        val justArrivedGoal = activeRoute?.waypoints?.lastOrNull()?.point()
        lastArrivalPoint = justArrivedGoal
        Log.i(TAG, "HANDLE-ARRIVAL goal=$justArrivedGoal")
        // Engine is the sole orchestrator of multi-stop progress: the
        // Navigator VM may not be alive at arrival (tapping Start pops the
        // Navigator off the backstack), so the engine itself decides
        // whether the trip ends here or continues to the next stop.
        //
        // The intermediate path shows a brief "Goal N reached" flag flash
        // BEFORE advancing to the next leg, so the popup pops with the
        // correct content from frame zero -- without this, the flag would
        // briefly carry the previous leg's primaryText ("Start riding"),
        // then change. onFix is gated on arrivalHandled so a fresh GPS
        // fix landing during the flash window cannot overwrite the
        // navState.
        legAdvanceJob = scope.launch {
            val info = markPassedAndFindNext(justArrivedGoal)
            if (info != null && info.nextStop != null) {
                // Build the next leg BEFORE the flash window so the map's
                // green polyline redraws to it while the popup still says
                // "Reached goal N". Publishing _activeLeg here lets the
                // Builder VM mirror the new geometry immediately, without
                // depending on the rider physically moving to trigger
                // scheduleRecompute or on a fragile local VM rebuild that
                // bails when currentLocation briefly reports null.
                val nextLeg = buildNextLeg(info.nextStop, info.routeForLeg)
                // A blocking route request does not notice a stop() while it
                // runs: check before touching the (maybe new) session.
                ensureActive()
                if (nextLeg != null) gate.ifGuiding { _activeLeg.value = nextLeg }
                gate.ifGuiding { _navState.value = _navState.value.copy(
                    waiting = false,
                    arrived = true,
                    offRoute = false,
                    // Arrival is the highest-priority cue: if the rider
                    // had previously minimized the popup (tapping the
                    // map button also minimizes as a side effect), an
                    // intermediate or final arrival forcibly un-minimizes
                    // so the "Reached goal N" / "You have arrived" banner
                    // surfaces over every screen, including the map.
                    minimized = false,
                    arrow = ArrowDir.STRAIGHT,
                    primaryText = context.getString(
                        R.string.nav_arrived_goal,
                        info.justArrivedIndex
                    ),
                    distanceText = "",
                    nextStreet = "",
                    proximity = null,
                    goalIndex = info.justArrivedIndex,
                    goalCount = info.totalGoals,
                    nextStop = justArrivedGoal,
                    popupTick = _navState.value.popupTick + 1
                ) }
                if (voiceEnabled) {
                    voiceService.announceEvent(
                        context.getString(R.string.voice_nav_goal_reached)
                    )
                }
                delay(intermediateFlashMs)
                if (nextLeg != null) {
                    advanceLeg(nextLeg)
                } else {
                    // Couldn't build a leg (no current location yet) -- fall
                    // back to ending nav gracefully instead of hanging on
                    // the arrived frame forever.
                    Log.i(TAG, "ENGINE-ADVANCE no leg built -- stopping")
                    stop()
                }
                return@launch
            }
            gate.ifGuiding { _navState.value = _navState.value.copy(
                waiting = false,
                arrived = true,
                offRoute = false,
                // Final arrival forcibly un-minimizes -- see the same
                // reasoning on the intermediate emit above.
                minimized = false,
                arrow = ArrowDir.STRAIGHT,
                primaryText = context.getString(R.string.nav_arrived),
                distanceText = "",
                nextStreet = "",
                proximity = null,
                nextStop = justArrivedGoal,
                popupTick = _navState.value.popupTick + 1
            ) }
            if (voiceEnabled) {
                voiceService.announceEvent(context.getString(R.string.voice_nav_arrived))
            }
            arrivalJob = scope.launch {
                delay(arrivalDismissMs)
                if (!arrivalHandled) return@launch
                stop()
            }
        }
    }

    private data class ArrivalInfo(
        val nextStop: Waypoint?,
        val routeForLeg: NavRoute,
        val justArrivedIndex: Int,
        val totalGoals: Int
    )

    /** Marks the just-arrived stop passed in the in-memory current
     *  multi-stop route
     *  and returns enough context to drive the next handleArrival step:
     *  the next non-passed stop (or null if this was the final), plus the
     *  1-based goal-number of the stop we just reached so the popup can
     *  show "Reached goal N". Returns null when the current route is gone
     *  or has no matching waypoint -- the caller falls back to the
     *  final-arrival flow. */
    private suspend fun markPassedAndFindNext(justArrivedGoal: GeoPoint?): ArrivalInfo? {
        if (justArrivedGoal == null) return null
        return runCatching {
            val existing = currentRouteStore.get()
                ?: return@runCatching null
            var justArrivedIndex = -1
            val updatedWps = existing.waypoints.mapIndexed { idx, w ->
                val match = !w.passed &&
                    kotlin.math.abs(w.lat - justArrivedGoal.lat) < 1e-6 &&
                    kotlin.math.abs(w.lng - justArrivedGoal.lng) < 1e-6
                if (match) {
                    justArrivedIndex = idx + 1
                    w.copy(passed = true)
                } else w
            }
            Log.i(
                TAG,
                "MARK justArrivedIndex=$justArrivedIndex " +
                    "waypoints=${updatedWps.map { it.passed }}"
            )
            if (justArrivedIndex > 0) {
                currentRouteStore.set(
                    existing.copy(
                        waypoints = updatedWps,
                        geometry = emptyList(),
                        maneuvers = emptyList(),
                        totalDistanceM = 0.0
                    )
                )
            }
            val updatedRoute = existing.copy(waypoints = updatedWps)
            val nextNonPassed = updatedWps.firstOrNull { !it.passed }
            ArrivalInfo(
                nextStop = nextNonPassed,
                routeForLeg = updatedRoute,
                justArrivedIndex = justArrivedIndex.coerceAtLeast(1),
                totalGoals = updatedWps.size
            )
        }.getOrNull()
    }

    /** Builds an [origin -> nextStop] leg from the rider's current location.
     *  Returns null when no location fix is available -- the caller bails
     *  out of the multi-stop flow instead of advancing to a placeholder
     *  leg the rider can't possibly follow. */
    private suspend fun buildNextLeg(nextStop: Waypoint, route: NavRoute): NavRoute? {
        if (route.isLockedTrack) {
            // Past the ride to the start (or a stop): the rest of the line,
            // from the stop just reached through every stop still ahead.
            val idx = route.waypoints.indexOf(nextStop)
            val from = route.waypoints.getOrNull(idx - 1) ?: route.waypoints.first()
            val ahead = route.waypoints.drop(idx.coerceAtLeast(0)).filter { !it.passed }
            return TrackRoute.leg(route.name, route.track, listOf(from.copy(passed = false)) + ahead)
        }
        val loc = tripRepository.currentLocation.value ?: return null
        val mode = route.travelMode
        val legWps = listOf(Waypoint(loc.latitude, loc.longitude), nextStop)
        val newLeg = if (mode == TravelMode.STRAIGHT) {
            RoutingService.straightLineRoute(route.name, legWps)
        } else {
            routingService.route(route.name, legWps, mode, routerUrl, avoidances, valhalla = valhallaUrl)
                ?: RoutingService.straightLineRoute(route.name, legWps)
        }
        Log.i(
            TAG,
            "ENGINE-ADVANCE next=$nextStop legGeomPts=${newLeg.geometry.size} " +
                "legDistM=${"%.1f".format(newLeg.totalDistanceM)}"
        )
        return newLeg
    }

    // --- text helpers ------------------------------------------------------------

    /** A roundabout says which exit; everything else is its turn. */
    private fun turnText(m: Maneuver): String = when {
        m.type == TurnType.ROUNDABOUT && m.roundaboutExit > 0 ->
            context.getString(R.string.nav_roundabout_exit, m.roundaboutExit)
        m.type == TurnType.ROUNDABOUT -> context.getString(R.string.nav_roundabout)
        else -> turnText(m.type)
    }

    private fun turnText(type: TurnType): String = context.getString(
        when (type) {
            TurnType.LEFT -> R.string.nav_turn_left
            TurnType.RIGHT -> R.string.nav_turn_right
            TurnType.SLIGHT_LEFT -> R.string.nav_turn_slight_left
            TurnType.SLIGHT_RIGHT -> R.string.nav_turn_slight_right
            TurnType.SHARP_LEFT -> R.string.nav_turn_sharp_left
            TurnType.SHARP_RIGHT -> R.string.nav_turn_sharp_right
            TurnType.UTURN -> R.string.nav_uturn
            TurnType.DEPART -> R.string.nav_depart
            TurnType.ARRIVE -> R.string.nav_arrived
            TurnType.CONTINUE, TurnType.ROUNDABOUT -> R.string.nav_continue
        }
    )

    /** "Next stop" for an intermediate waypoint, "Destination" for the last. */
    private fun goalLabel(waypointIndex: Int): String {
        val last = (activeRoute?.waypoints?.size ?: 0) - 1
        return context.getString(
            if (waypointIndex >= last) R.string.nav_label_destination
            else R.string.nav_label_next_stop
        )
    }

    /**
     * Heading-relative direction word for Treasure Hunt. Buckets the relative
     * bearing into ahead, behind and three bands per side, so the back-diagonals ("behind you, on
     * your right") read distinct from sideways or straight behind:
     *
     *     |rel|  0..25   25..65   65..110   110..155   >=155
     *      word  ahead   slight   side      back-diag  behind
     *
     * Sign of rel picks left vs right.
     */
    private fun directionText(relBearing: Double): String {
        val a = abs(relBearing)
        return context.getString(
            when {
                a <= 25 -> R.string.nav_dir_ahead
                a >= 155 -> R.string.nav_dir_behind
                relBearing > 0 -> when {
                    a <= 65 -> R.string.nav_dir_slight_right
                    a <= 110 -> R.string.nav_dir_right
                    else -> R.string.nav_dir_behind_right
                }
                else -> when {
                    a <= 65 -> R.string.nav_dir_slight_left
                    a <= 110 -> R.string.nav_dir_left
                    else -> R.string.nav_dir_behind_left
                }
            }
        )
    }
}
