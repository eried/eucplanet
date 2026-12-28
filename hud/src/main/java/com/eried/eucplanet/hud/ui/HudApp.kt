package com.eried.eucplanet.hud.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhonelinkOff
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eried.eucplanet.hud.R
import com.eried.eucplanet.hud.net.HudServer
import com.eried.eucplanet.hud.protocol.HudDiscovery
import com.eried.eucplanet.hud.protocol.HudState
import com.eried.eucplanet.hud.ui.screens.CameraScreen
import com.eried.eucplanet.hud.ui.screens.CustomOverlayScreen
import com.eried.eucplanet.hud.ui.screens.DashboardScreen
import com.eried.eucplanet.hud.ui.screens.MapNavScreen
import com.eried.eucplanet.hud.ui.screens.MapScreen
import com.eried.eucplanet.hud.ui.screens.BigClockScreen
import com.eried.eucplanet.hud.ui.screens.CompassScreen
import com.eried.eucplanet.hud.ui.screens.NavScreen
import com.eried.eucplanet.hud.ui.screens.PowerScreen
import com.eried.eucplanet.hud.ui.screens.SafetyScreen
import com.eried.eucplanet.hud.ui.screens.TripStatsScreen
import com.eried.eucplanet.hud.ui.screens.TelemetryScreen
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.min

/**
 * Root composable: shows the current HUD screen driven by the
 * [HudUiController] and overlays a center modal when the phone isn't
 * connected. The disconnected modal carries the HUD's own IP so the rider
 * can type it into the phone app without leaving the helmet.
 *
 * Always-dark theme. The HUD display is a transflective module behind a
 * windscreen, bright UI is unusable in daylight glare, so we don't even
 * give the rider a light-mode option.
 */
@Composable
fun HudApp(
    state: StateFlow<HudState>,
    status: StateFlow<HudServer.Status>,
    localIp: StateFlow<String?>,
    versionCompat: StateFlow<com.eried.eucplanet.hud.protocol.VersionCompat>,
    controller: HudUiController,
    tileCache: com.eried.eucplanet.hud.net.HudTileCache,
    sessionState: HudSessionState
) {
    val hud by state.collectAsStateWithLifecycle()
    val st by status.collectAsStateWithLifecycle()
    val ip by localIp.collectAsStateWithLifecycle()
    val compat by versionCompat.collectAsStateWithLifecycle()

    val accent = remember(hud.accentArgb) { parseHexColor(hud.accentArgb) }

    val colors = darkColorScheme(
        primary = accent,
        background = Color.Black,
        surface = Color.Black,
        onBackground = Color.White,
        onSurface = Color.White
    )

    MaterialTheme(colorScheme = colors) {
        // The MotoEye recorder records sound, so the count of audio
        // recordings tells a clip from an idle MotoEye (Josh: 3 during a
        // clip, 2 after the stop). Counted on every screen, so a clip that
        // runs while the rider is on the map still sets the clip level.
        val micCtx = LocalContext.current
        LaunchedEffect(Unit) {
            val audio = micCtx.getSystemService(android.media.AudioManager::class.java) ?: return@LaunchedEffect
            while (true) {
                controller.onMicCount(runCatching { audio.activeRecordingConfigurations.size }.getOrDefault(-1))
                kotlinx.coroutines.delay(1_000)
            }
        }
        // Disconnect-state machine, computed at the top of the screen so
        // the wall clock (rendered later) can know to skip when the
        // disconnect badge is about to take its corner.
        //
        // Two graces, both gated on the same showDisconnect bit:
        //   - boot grace: at first launch, wait DISCONNECT_BOOT_GRACE_MS
        //     before alarming, covers HUD boot + phone hotspot DHCP +
        //     first WS dial.
        //   - reconnect grace: AFTER we've been connected at least once,
        //     a mid-session drop waits DISCONNECT_RECONNECT_GRACE_MS
        //     before showing the dialog so a transient blip (rider
        //     walks behind a wall, phone OS suspends the WS for a
        //     second) doesn't flash the panel red.
        //
        // The grace runs inside a LaunchedEffect keyed on the status:
        // when status flips back to CONNECTED, the effect is cancelled
        // and showDisconnect stays false. If the grace elapses without
        // a reconnect, we flip it true and the chrome appears.
        var everConnected by remember { mutableStateOf(false) }
        if (st == HudServer.Status.CONNECTED) everConnected = true
        var showDisconnect by remember { mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(st) {
            if (st == HudServer.Status.CONNECTED) {
                showDisconnect = false
            } else {
                val grace = if (everConnected)
                    DISCONNECT_RECONNECT_GRACE_MS
                    else DISCONNECT_BOOT_GRACE_MS
                kotlinx.coroutines.delay(grace)
                showDisconnect = true
            }
        }
        // True precisely when the DisconnectedBadge will be rendered
        // at TopEnd (the dialog covers the full screen, so it doesn't
        // collide with the clock the same way; we still hide the clock
        // then because nothing under the dialog matters).
        val disconnectChromeShowing = showDisconnect

        Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
            Box(Modifier.fillMaxSize()) {
                // Immediate screen swap, no slide/fade animation. The
                // AnimatedContent slide we previously had pre-composed
                // BOTH the outgoing and incoming screens at 60Hz for the
                // duration of the transition -- for the Custom and
                // Telemetry screens that's two heavyweight Compose trees
                // running simultaneously during their COLDEST first-
                // composition window, which was tripping the 5-second
                // input-dispatch ANR threshold instantly on every
                // navigation. A direct swap keeps cold-compose cost on
                // the single incoming screen, which fits within budget.
                if (!controller.hasReceivedCarousel) {
                    // Cold-boot / pre-first-frame splash. We don't render
                    // any carousel screen until the phone has shipped a
                    // real enabledHudScreens list, so the rider never
                    // briefly sees screens they may have disabled on the
                    // phone. Disconnect chrome below still renders on top
                    // so the rider can read the HUD's local IP if they
                    // need to configure the phone manually.
                    WaitingForPhoneSplash(modifier = Modifier.fillMaxSize())
                } else {
                    when (controller.current) {
                        HudUiController.Screen.Dashboard ->
                            DashboardScreen(hud = hud, gpsView = controller.dashboardGpsView)
                        HudUiController.Screen.Camera ->
                            CameraScreen(
                                hud = hud,
                                cameraIndex = controller.cameraIndex,
                                rotation = controller.cameraRotation,
                                zoom = controller.cameraZoom,
                                setup = controller.cameraSetup,
                                onCamerasFound = controller::onCamerasFound,
                                cameraHandedOff = controller.cameraHandedOff,
                                cameraTakeBack = controller.cameraTakeBack,
                                cameraRecording = controller.cameraRecording,
                                cameraDiag = controller.cameraDiag,
                                onCameraTaken = { controller.handOffCamera() },
                                onOtherAppCamera = controller::onOtherAppCamera
                            )
                        HudUiController.Screen.Telemetry ->
                            TelemetryScreen(hud = hud)
                        HudUiController.Screen.Custom ->
                            CustomOverlayScreen(hud = hud, withCamera = false)
                        HudUiController.Screen.CustomCam ->
                            CustomOverlayScreen(
                                hud = hud,
                                withCamera = true,
                                cameraIndex = controller.cameraIndex,
                                cameraRotation = controller.cameraRotation,
                                cameraZoom = controller.cameraZoom,
                                cameraSetup = controller.cameraSetup,
                                onCamerasFound = controller::onCamerasFound,
                                cameraHandedOff = controller.cameraHandedOff,
                                cameraTakeBack = controller.cameraTakeBack,
                                cameraRecording = controller.cameraRecording,
                                cameraDiag = controller.cameraDiag,
                                onCameraTaken = { controller.handOffCamera() },
                                onOtherAppCamera = controller::onOtherAppCamera
                            )
                        HudUiController.Screen.CustomMap ->
                            // The rider's preset over the map, as CustomCam
                            // puts it over the camera. The overlay paints no
                            // background of its own, so the map shows through.
                            // Turn cues come up while a route runs; the zoom
                            // and speed boxes stay off, the preset has its own.
                            Box(Modifier.fillMaxSize()) {
                                MapNavScreen(
                                    hud = hud, zoom = controller.mapZoom,
                                    cache = tileCache, chrome = false
                                )
                                CustomOverlayScreen(hud = hud, withCamera = false)
                            }
                        HudUiController.Screen.MapNav ->
                            MapNavScreen(hud = hud, zoom = controller.mapZoom, cache = tileCache)
                        HudUiController.Screen.Map ->
                            MapScreen(hud = hud, zoom = controller.mapZoom, cache = tileCache)
                        HudUiController.Screen.Nav ->
                            NavScreen(hud = hud)
                        HudUiController.Screen.Power ->
                            PowerScreen(hud = hud, session = sessionState)
                        HudUiController.Screen.TripStats ->
                            TripStatsScreen(hud = hud, session = sessionState)
                        HudUiController.Screen.Compass ->
                            CompassScreen(hud = hud)
                        HudUiController.Screen.Safety ->
                            SafetyScreen(hud = hud, session = sessionState)
                        HudUiController.Screen.BigClock ->
                            BigClockScreen(hud = hud)
                    }

                    // Top-left stack: the screen-change toast (title + blurb)
                    // with the button-action guide sitting directly UNDER it,
                    // matching the disconnected badge's chrome. Both show only on
                    // screen change, so the guide rides with the screen message.
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ScreenChangeToast(
                            screen = controller.current,
                            index1Based = controller.currentIndex1Based(),
                            total = controller.totalScreens()
                        )
                        ButtonActionGuideOverlay(
                            screen = controller.current,
                            shortActions = controller.shortActions(),
                            setup = controller.cameraSetup,
                            up = hud.joystickUp,
                            down = hud.joystickDown,
                            left = hud.joystickLeft,
                            right = hud.joystickRight,
                            accent = accent
                        )
                    }

                    // Ambient wall clock, TOP-right. Moved here from
                    // bottom-left after a tester reported it covering
                    // the Safety screen's voltage-sag readout. Borderless
                    // at the top so it reads as ambient status rather
                    // than a competing UI tile (the disconnect badge
                    // already has the bordered chrome treatment).
                    //
                    // Skipped on:
                    //   * Custom / CustomCam / CustomMap -- the rider's canvas
                    //   * BigClock -- showing the clock twice is silly
                    //   * Whenever disconnect chrome is up at TopEnd --
                    //     the disconnect signal wins that corner.
                    val showClock = controller.current != HudUiController.Screen.Custom &&
                        controller.current != HudUiController.Screen.CustomCam &&
                        controller.current != HudUiController.Screen.CustomMap &&
                        controller.current != HudUiController.Screen.BigClock &&
                        !disconnectChromeShowing
                    if (showClock) {
                        WallClockBadge(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(12.dp)
                        )
                    }
                }

                // Disconnect chrome renders LAST so it sits in front of
                // the screen content -- the rider's "your phone isn't
                // talking to me" signal needs to win over the ambient
                // overlays.
                if (showDisconnect) {
                    if (controller.disconnectedModalDismissed) {
                        DisconnectedBadge(
                            localIp = ip,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(12.dp)
                        )
                    } else {
                        DisconnectedDialog(localIp = ip)
                    }
                }

                // Protocol-version surface: a small "update available"
                // pill for minor mismatches, shown for a short while
                // after each connect, and a lasting red one for major.
                // Drawn AFTER the disconnect block
                // so the major banner wins even if the link is also
                // down (a rider who sees both should see "update HUD"
                // first because that's the actionable problem).
                VersionMismatchSurface(
                    compat = compat,
                    connected = st == HudServer.Status.CONNECTED
                )

                // The line shown when an app sent by the phone did not
                // install. Over everything; any key closes it.
                AppUpdatePrompt()

                // Phone-Wi-Fi interference advisory. BOTTOM-START -- the one
                // corner the other persistent overlays leave free (disconnect /
                // clock = TopEnd, version = BottomEnd, screen toast = TopStart).
                PhoneWifiAdvisorySurface(show = hud.phoneWifiInterfering)
            }
        }
    }
}

/**
 * Protocol-mismatch corner badge, BOTTOM-END only. Same chrome family
 * as [DisconnectedBadge] (square corners, 0xE6111111
 * fill, colored stroke). The stroke + icon switches between a yellow
 * "info" tone for minor mismatches and a red "warning" tone for major
 * mismatches; copy always names WHICH side needs the update so the
 * rider doesn't need to interpret an abstract "update available."
 *
 *   minor → yellow stroke, [Icons.Outlined.Info] icon, dashboard live.
 *           Up for [VERSION_HINT_SHOW_MS] after each connect, then gone
 *           until the next one: a tester riding a phone build one step
 *           off the HUD's had it sitting on the map for the whole ride.
 *   major → red stroke,    [Icons.Filled.PhonelinkOff] icon, HUD-side
 *                          server is dropping wire frames so the
 *                          dashboard visibly freezes on the last good
 *                          frame, NOT a silent "stale data we trust."
 *
 * EXACT renders nothing.
 */
@Composable
private fun BoxScope.VersionMismatchSurface(
    compat: com.eried.eucplanet.hud.protocol.VersionCompat,
    connected: Boolean
) {
    val ctx = LocalContext.current
    val url = ctx.getString(R.string.hud_version_update_url)
    val isMajor = compat.isBlocking
    val isMinor = compat.isHint
    var hintUp by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(compat, connected) {
        hintUp = connected && isMinor
        if (hintUp) {
            kotlinx.coroutines.delay(VERSION_HINT_SHOW_MS)
            hintUp = false
        }
    }
    if (!isMajor && !(isMinor && hintUp)) return

    // Pick the title from BOTH the side-direction (BEHIND vs AHEAD) and
    // the severity (minor vs major). All four variants name which side
    // the rider needs to update on, no ambiguous "Update available."
    val titleRes = when (compat) {
        com.eried.eucplanet.hud.protocol.VersionCompat.REMOTE_AHEAD_MAJOR ->
            R.string.hud_version_block_hud_behind_title
        com.eried.eucplanet.hud.protocol.VersionCompat.REMOTE_BEHIND_MAJOR ->
            R.string.hud_version_block_phone_behind_title
        com.eried.eucplanet.hud.protocol.VersionCompat.REMOTE_AHEAD_MINOR ->
            R.string.hud_version_minor_hud_behind
        com.eried.eucplanet.hud.protocol.VersionCompat.REMOTE_BEHIND_MINOR ->
            R.string.hud_version_minor_phone_behind
        else -> return
    }
    val strokeColor = if (isMajor) Color(0xFFE53935) else Color(0xFFD0A23A)
    val icon = if (isMajor) Icons.Filled.PhonelinkOff
        else Icons.Outlined.Info

    // The HUD has no touchscreen, so the badge stays display-only --
    // the URL text is shown for the rider to type into a phone /
    // computer. No click handler: on the real MotoEye E6 there's no
    // browser to launch, and a link look would suggest the HUD is
    // tap-aware.
    Row(
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(12.dp)
            .clip(RectangleShape)
            .background(Color(0xE6111111))
            .border(1.dp, strokeColor, RectangleShape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = strokeColor,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = ctx.getString(titleRes),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            Text(
                text = url,
                color = strokeColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

/**
 * Advisory badge shown when the phone reports its OWN Wi-Fi keeps interrupting
 * the HUD link (single-radio channel-follow: the phone's home/other Wi-Fi
 * re-tunes the shared radio and drops the hotspot link). BOTTOM-START -- the
 * one corner the other persistent overlays leave free. Same chrome family as
 * [VersionMismatchSurface] / [DisconnectedBadge] (0xE6111111 fill, 1.dp colored
 * stroke, icon + stacked title/detail), in the info-yellow tone because it is
 * actionable advice, not an error.
 */
@Composable
private fun BoxScope.PhoneWifiAdvisorySurface(show: Boolean) {
    if (!show) return
    val ctx = LocalContext.current
    val tone = Color(0xFFD0A23A)
    Row(
        modifier = Modifier
            .align(Alignment.BottomStart)
            .padding(12.dp)
            .clip(RectangleShape)
            .background(Color(0xE6111111))
            .border(1.dp, tone, RectangleShape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Outlined.Info,
            contentDescription = null,
            tint = tone,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = ctx.getString(R.string.hud_wifi_advisory_title),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            Text(
                text = ctx.getString(R.string.hud_wifi_advisory_detail),
                color = tone,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ScreenChangeToast(
    screen: HudUiController.Screen,
    index1Based: Int,
    total: Int,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    var visible by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(screen) {
        visible = true
        kotlinx.coroutines.delay(SCREEN_TOAST_DURATION_MS)
        visible = false
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        enter = androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.fadeOut(),
        modifier = modifier
    ) {
        val (titleRes, descRes) = when (screen) {
            HudUiController.Screen.Dashboard ->
                R.string.hud_screen_dashboard to R.string.hud_screen_dashboard_desc
            HudUiController.Screen.Camera ->
                R.string.hud_screen_camera to R.string.hud_screen_camera_desc
            HudUiController.Screen.Telemetry ->
                R.string.hud_screen_telemetry to R.string.hud_screen_telemetry_desc
            HudUiController.Screen.Custom ->
                R.string.hud_screen_custom to R.string.hud_screen_custom_desc
            HudUiController.Screen.CustomCam ->
                R.string.hud_screen_custom_cam to R.string.hud_screen_custom_cam_desc
            HudUiController.Screen.CustomMap ->
                R.string.hud_screen_custom_map to R.string.hud_screen_custom_map_desc
            HudUiController.Screen.MapNav ->
                R.string.hud_screen_map_nav to R.string.hud_screen_map_nav_desc
            HudUiController.Screen.Map ->
                R.string.hud_screen_map to R.string.hud_screen_map_desc
            HudUiController.Screen.Nav ->
                R.string.hud_screen_nav to R.string.hud_screen_nav_desc
            HudUiController.Screen.Power ->
                R.string.hud_screen_power to R.string.hud_screen_power_desc
            HudUiController.Screen.TripStats ->
                R.string.hud_screen_trip_stats to R.string.hud_screen_trip_stats_desc
            HudUiController.Screen.Compass ->
                R.string.hud_screen_compass to R.string.hud_screen_compass_desc
            HudUiController.Screen.Safety ->
                R.string.hud_screen_safety to R.string.hud_screen_safety_desc
            HudUiController.Screen.BigClock ->
                R.string.hud_screen_big_clock to R.string.hud_screen_big_clock_desc
        }
        // Same chrome as DisconnectedBadge: square corners, 0xE6111111
        // fill, 0xFF6B6B6B 1.dp border, same horizontal/vertical padding.
        // Stacked title + description because the screen name and the
        // contents blurb don't fit comfortably on one line, but the typography
        // (13.sp title / 11.sp description) matches the badge exactly.
        androidx.compose.foundation.layout.Column(
            modifier = Modifier
                .clip(RectangleShape)
                .background(Color(0xE6111111))
                .border(1.dp, Color(0xFF6B6B6B), RectangleShape)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            // Title row: "<screen name>  <index>/<total>"
            androidx.compose.foundation.layout.Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = ctx.getString(titleRes),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                if (total > 1) {
                    Text(
                        text = "  $index1Based/$total",
                        color = Color(0xFF808080),
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }
            Text(
                text = ctx.getString(descRes),
                color = Color(0xFFB0B0B0),
                fontSize = 11.sp,
                maxLines = 1
            )
        }
    }
}

/**
 * Compact button-action guide, shown UNDER the screen-change toast (title +
 * blurb). Each of the four d-pad directions gets one row laid out as a small
 * cross of glyphs (▲▼◀▶), with up to two lines per direction:
 *
 *   line A = the SHORT-press behaviour on the CURRENT screen, supplied by
 *            [HudUiController.shortActions] (e.g. "Next screen", "Zoom in",
 *            "GPS view"). Null when the direction has no screen-specific short
 *            action here.
 *   line B = the double-tap action label the phone resolved and shipped in
 *            [HudState] ([up]/[down]/[left]/[right]), rendered "<label> (2x)".
 *            Omitted when the label is empty (slot unbound).
 *
 * A direction with NEITHER a short line nor a long label is skipped --
 * there's nothing to teach for that arm. The whole overlay is skipped when no
 * direction has anything to show.
 *
 * OK gets a fifth row where it changes what UP and DOWN do (the camera
 * screens), and pressing it there ([setup] flips) shows the guide again with
 * the new lines.
 *
 * Trigger + auto-hide mirror [ScreenChangeToast] -- shown only on screen change,
 * so the guide always rides with the screen message.
 */
@Composable
private fun ButtonActionGuideOverlay(
    screen: HudUiController.Screen,
    shortActions: HudUiController.ShortActions,
    setup: Boolean,
    up: String,
    down: String,
    left: String,
    right: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    // Per-direction rows. Each carries the short line (may be null) and the long
    // label (may be blank). A row with neither is left out.
    data class Arm(val glyph: String, val shortLine: String?, val longLabel: String)
    val arms = listOf(
        Arm("▲", shortActions.up, up),
        Arm("▼", shortActions.down, down),
        Arm("◀", shortActions.left, left),
        Arm("▶", shortActions.right, right),
        Arm("●", shortActions.center, "")
    ).filter { it.shortLine != null || it.longLabel.isNotBlank() }
    // Nothing to teach in any direction: don't draw the card.
    if (arms.isEmpty()) return

    var visible by remember { mutableStateOf(false) }
    // Re-show only on screen change (rides with the screen toast); a d-pad press
    // does not flash it on its own.
    androidx.compose.runtime.LaunchedEffect(screen, setup) {
        visible = true
        kotlinx.coroutines.delay(JOYSTICK_GUIDE_DURATION_MS)
        visible = false
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        enter = androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.fadeOut(),
        modifier = modifier
    ) {
        // Same chrome as the screen-change toast (clipped square corners,
        // 0xE6111111 fill, 0xFF6B6B6B stroke) so it reads as part of the same
        // top-left hint stack rather than a competing card.
        Column(
            modifier = Modifier
                .clip(RectangleShape)
                .background(Color(0xE6111111))
                .border(1.dp, Color(0xFF6B6B6B), RectangleShape)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            arms.forEach { arm ->
                ButtonActionArm(
                    glyph = arm.glyph,
                    shortLine = arm.shortLine,
                    longLabel = arm.longLabel,
                    accent = accent
                )
            }
        }
    }
}

/** One direction row of [ButtonActionGuideOverlay]: an accent-tinted glyph
 *  followed by its short line (top) and "<label> (2x)" line (bottom). */
@Composable
private fun ButtonActionArm(
    glyph: String,
    shortLine: String?,
    longLabel: String,
    accent: Color
) {
    val hasShort = !shortLine.isNullOrBlank()
    val hasLong = longLabel.isNotBlank()
    Row(verticalAlignment = Alignment.CenterVertically) {
        // One glyph column: the OK dot is narrower than the arrows, and its
        // line would start left of theirs.
        val glyphWidth = with(androidx.compose.ui.platform.LocalDensity.current) { 12.sp.toDp() }
        Text(
            text = glyph,
            color = accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.widthIn(min = glyphWidth)
        )
        Spacer(Modifier.width(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
            if (hasShort) {
                Text(
                    text = shortLine!!,
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            if (hasLong) {
                Text(
                    text = "$longLabel (2x)",
                    color = if (hasShort) Color(0xFFB0B0B0) else Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }
    }
}

private const val SCREEN_TOAST_DURATION_MS: Long = 3_000L
/** How long the button-action guide stays up after a screen change. Matches the screen-change toast so both transient hints fade
 *  together. */
private const val JOYSTICK_GUIDE_DURATION_MS: Long = 3_000L
/** Boot-time grace before the disconnect chrome can appear. Covers the
 *  worst case of HUD boot + phone hotspot DHCP + phone-app cold start +
 *  WS handshake + at least one reconnect backoff (1 s) without ever
 *  flashing the dialog at the rider. Used only until the first
 *  connection; later drops use DISCONNECT_RECONNECT_GRACE_MS. Resets
 *  only on process restart. */
private const val DISCONNECT_BOOT_GRACE_MS: Long = 15_000L

/** How long the yellow "update available" pill stays up after a connect. */
private const val VERSION_HINT_SHOW_MS: Long = 20_000L
/** Grace before the disconnect chrome appears AFTER we've been connected
 *  at least once. The phone-side dial loop backs off 1s -> 2s -> 4s ->
 *  5s on a transient WS drop, so 10s comfortably covers a normal
 *  reconnect without alarming the rider over momentary blips. */
private const val DISCONNECT_RECONNECT_GRACE_MS: Long = 10_000L

/**
 * Center modal shown while no phone is connected. Carries the HUD's local
 * IP so the rider can type it into the phone app, plus the menu breadcrumb
 * to find the input field. Replaces the earlier alternating top banner --
 * that needed to cycle phases to fit two pieces of info, this single dialog
 * shows everything at once and pulses a red icon so a rider glancing up
 * always reads the link as DOWN at a distance.
 *
 * Sizing is derived from screen constraints (see [BoxWithConstraints]) so the
 * dialog reads cleanly on the Motoeye E6's compact panel and the 800×480 dev
 * emulator without per-device tuning.
 */
@Composable
private fun DisconnectedDialog(localIp: String?) {
    val ctx = LocalContext.current
    val ipText = localIp ?: ctx.getString(R.string.hud_status_ip_unknown)
    val port = HudDiscovery.DEFAULT_PORT

    // Sharp slow blink between two reds. A fade was too soft -- the rider
    // wanted a clear on/off signal, not a smooth pulse. Toggle every
    // BLINK_INTERVAL_MS via a delay loop so the swap is instantaneous; using
    // animateColor with a tween would interpolate even at minimal duration.
    var bright by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(BLINK_INTERVAL_MS)
            bright = !bright
        }
    }
    val animatedTint = if (bright) Color(0xFFEF5350) else Color(0xFF7F0000)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            // Dim the underlying screen so the dialog reads as modal even
            // when the dashboard behind it is busy. Not fully opaque -- the
            // rider should still see the dial sweep if telemetry comes back.
            .background(Color(0xCC000000)),
        contentAlignment = Alignment.Center
    ) {
        val side = min(maxWidth.value, maxHeight.value)
        val iconSize = (side * 0.18f).dp
        val titleSize = (side * 0.07f).sp
        val captionSize = (side * 0.038f).sp

        // Dialog frame: static neutral border (Material outline gray)
        // so only the icon draws the eye. Cells use the same gray. One
        // source of motion is enough; the rider's gaze lands on the icon
        // first, then walks down to the IP/PORT.
        val frameColor = Color(0xFF6B6B6B)
        val pad = (side * 0.04f).dp

        Column(
            modifier = Modifier
                // wrapContentSize sizes to the inner content (icon, title,
                // instruction, IP/PORT block). Capped at 88% of the panel
                // so the now-billboard-sized IP cell has room to wrap to
                // its natural width without being squeezed back. The cells
                // are themselves wrapContentSize, so on a wide emulator the
                // dialog still shrinks to its content rather than sprawling.
                .widthIn(max = (maxWidth.value * 0.88f).dp)
                .wrapContentSize()
                .clip(RectangleShape)
                .background(Color(0xE6111111))
                .border(
                    width = (side * 0.004f).coerceAtLeast(1f).dp,
                    color = frameColor.copy(alpha = 0.7f),
                    shape = RectangleShape
                )
                .padding(PaddingValues(horizontal = pad, vertical = pad)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy((side * 0.018f).dp)
        ) {
            Icon(
                imageVector = Icons.Filled.PhonelinkOff,
                contentDescription = null,
                tint = animatedTint,
                modifier = Modifier.size(iconSize)
            )
            Text(
                text = ctx.getString(R.string.hud_disconnected_title),
                color = Color.White,
                fontSize = titleSize,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            // Instruction goes ABOVE the values so the rider reads the
            // sentence first, then the things to type appear right below
            // it -- natural top-down flow. Hidden on low-resolution panels
            // (small [side], e.g. a tiny Motoeye unit) where the space is
            // better spent on the billboard IP/PORT; the title already says
            // "Phone disconnected", so the hint is the most droppable line.
            if (side >= LOW_RES_HINT_CUTOFF) {
                Text(
                    text = ctx.getString(R.string.hud_disconnected_instructions),
                    color = Color(0xFFB0B0B0),
                    fontSize = captionSize,
                    textAlign = TextAlign.Center
                )
            }
            // 2×2 grid: column 1 = labels, column 2 = cells. Both columns
            // share fixed widths so corners line up cleanly. The inner pad
            // (side * 0.03f) gives the block visual margin against the
            // dialog edge so it doesn't feel crammed against the border.
            Box(modifier = Modifier.padding(horizontal = (side * 0.03f).dp)) {
                IpPortMatrix(
                    ipText = ipText,
                    port = port,
                    accent = frameColor,
                    side = side
                )
            }
        }
    }
}

/**
 * IP and PORT each laid out as one row: a left-side label ("IP" / "PORT")
 * followed by a bounded cell containing the value. Stacked vertically so
 * the rider reads top-to-bottom -- IP first, port underneath -- matching
 * the order of the fields on the phone form.
 *
 * Cells use wrapContentSize so any digit string fits at any panel size.
 * Labels share a single fixed-width column so both cells line up on the
 * same x coordinate.
 */
@Composable
private fun IpPortMatrix(
    ipText: String,
    port: Int,
    accent: Color,
    side: Float
) {
    val cellHMin = (side * 0.22f).dp
    // Big, billboard-style IP so the rider can read it from the saddle
    // without leaning into the panel. Sized to fit the widest IPv4
    // ("255.255.255.255", 15 monospace chars) inside [cellW] on ONE line --
    // the value Text below sets softWrap=false so it can never wrap the last
    // octet onto a second line (the bug this replaced).
    val cellFont = (side * 0.095f).sp
    val labelFont = (side * 0.095f).sp
    // Visible gap between IP and PORT so they read as two distinct fields
    // instead of one stacked block. Earlier 0.006×side made them visually
    // touch on the real HUD panel; ~0.03 gives a clean breathing space.
    val rowGap = (side * 0.03f).dp
    val labelGap = (side * 0.025f).dp
    val cornerR = (side * 0.014f).dp
    val borderW = (side * 0.0045f).coerceAtLeast(1f).dp
    val innerHPad = (side * 0.03f).dp
    // Fixed label column shared by both rows so the value cells line up. It
    // MUST fit the WIDEST label ("PORT", 4 chars) at [labelFont] -- the old
    // 0.18×side fit "IP" but clipped the "T" off "PORT". 0.26×side (~2.7
    // label-font-widths) fits "PORT" with headroom; "IP" just gets more
    // trailing space, which is fine since the cells still align.
    val labelColW = (side * 0.26f).dp
    // One shared style for BOTH measuring and rendering the value, so the cell
    // can't end up narrower than the glyph run. letterSpacing is pinned to 0 so
    // an inherited theme value can't widen the rendered text past the measured
    // cell and clip the last digit.
    val valueStyle = androidx.compose.ui.text.TextStyle(
        fontSize = cellFont,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp
    )
    // Cell sized to EXACTLY the widest IPv4 ("888.888.888.888" -- the fattest
    // 15-char string at this monospace font) plus the inner padding: no more,
    // no less. A guessed side-multiplier was wrong both ways (too narrow ->
    // ".155" wrapped; too wide -> a sea of empty space). Measuring the glyph run
    // is exact and font-metric-proof; +2dp guards px->dp rounding so the last
    // digit never clips. Both IP and PORT cells share this width so they align.
    val widestIpPx = androidx.compose.ui.text.rememberTextMeasurer()
        .measure(text = "888.888.888.888", style = valueStyle).size.width
    val cellW = with(androidx.compose.ui.platform.LocalDensity.current) {
        widestIpPx.toDp()
    } + innerHPad * 2 + 2.dp

    // wrapContentWidth so the column sizes to its widest row instead of
    // stretching to fill the parent. The parent dialog Column is itself
    // wrapContentSize, so reducing this layer reduces the whole dialog.
    Column(
        modifier = Modifier.wrapContentWidth(),
        verticalArrangement = Arrangement.spacedBy(rowGap)
    ) {
        AddressRow(
            label = "IP",
            value = ipText,
            labelColW = labelColW,
            labelGap = labelGap,
            cellW = cellW,
            cellHMin = cellHMin,
            innerHPad = innerHPad,
            valueStyle = valueStyle,
            labelFont = labelFont,
            cornerR = cornerR,
            borderW = borderW,
            border = accent
        )
        AddressRow(
            label = "PORT",
            value = port.toString(),
            labelColW = labelColW,
            labelGap = labelGap,
            cellW = cellW,
            cellHMin = cellHMin,
            innerHPad = innerHPad,
            valueStyle = valueStyle,
            labelFont = labelFont,
            cornerR = cornerR,
            borderW = borderW,
            border = accent
        )
    }
}

/** A single label-on-left, value-cell-on-right row. Both labels share
 *  [labelColW] and both cells share [cellW] so the two rows form a clean
 *  aligned grid. */
@Composable
private fun AddressRow(
    label: String,
    value: String,
    labelColW: androidx.compose.ui.unit.Dp,
    labelGap: androidx.compose.ui.unit.Dp,
    cellW: androidx.compose.ui.unit.Dp,
    cellHMin: androidx.compose.ui.unit.Dp,
    innerHPad: androidx.compose.ui.unit.Dp,
    valueStyle: androidx.compose.ui.text.TextStyle,
    labelFont: androidx.compose.ui.unit.TextUnit,
    cornerR: androidx.compose.ui.unit.Dp,
    borderW: androidx.compose.ui.unit.Dp,
    border: Color
) {
    Row(
        // wrapContentWidth so the row sizes to (label + gap + cell) only.
        // Previously fillMaxWidth + weight(1f) on the cell padded the
        // dialog with ~150 dp of empty space either side.
        modifier = Modifier.wrapContentWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = Color(0xFFB0B0B0),
            fontSize = labelFont,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.width(labelColW)
        )
        Spacer(Modifier.width(labelGap))
        Box(
            modifier = Modifier
                // Fixed cell width sized for a typical IPv4 address. Both
                // IP and PORT cells share this width so they line up on
                // both edges; the PORT cell has empty space inside, which
                // is the same alignment the original weight(1f) layout
                // had -- just inside a much tighter dialog.
                .width(cellW)
                .heightIn(min = cellHMin)
                .clip(RectangleShape)
                .background(Color(0xFF2F2F2F))
                .border(borderW, border.copy(alpha = 0.55f), RectangleShape)
                .padding(horizontal = innerHPad),
            contentAlignment = Alignment.CenterStart
        ) {
            Text(
                text = value,
                color = Color.White,
                style = valueStyle,
                maxLines = 1,
                // Hard single-line: never break the last octet onto a second
                // line. The cell is sized to fit the widest IPv4, so this never
                // needs to clip in practice.
                softWrap = false
            )
        }
    }
}

/**
 * Compact corner badge shown after the rider dismisses the full
 * disconnected modal with a button press. Keeps the icon + IP + port
 * visible so the rider can still copy them onto the phone, but takes only
 * a corner of the screen so the underlying dashboard / camera / map are
 * usable.
 */
@Composable
private fun DisconnectedBadge(localIp: String?, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val ipText = localIp ?: ctx.getString(R.string.hud_status_ip_unknown)
    val port = HudDiscovery.DEFAULT_PORT

    var bright by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(BLINK_INTERVAL_MS)
            bright = !bright
        }
    }
    val tint = if (bright) Color(0xFFEF5350) else Color(0xFF7F0000)

    Row(
        modifier = modifier
            .clip(RectangleShape)
            .background(Color(0xE6111111))
            .border(1.dp, Color(0xFF6B6B6B), RectangleShape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Filled.PhonelinkOff,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "$ipText:$port",
            color = Color.White,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

/** Ambient wall clock shown across screens: a borderless translucent
 *  black box. Updates every
 *  15 s -- the rider doesn't need second-precision out of the corner of
 *  their eye. Uses the system's 24h / 12h preference. */
@Composable
private fun WallClockBadge(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val use24h = android.text.format.DateFormat.is24HourFormat(ctx)
    val pattern = if (use24h) "HH:mm" else "h:mm a"
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(15_000L)
        }
    }
    val formatter = remember(pattern) {
        java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault())
    }
    // Semi-transparent black square fill, no rounded corners, no border.
    // Sharp edges read as system chrome (status bar) rather than the
    // UI-tile pill the bottom-left badge used to be. Keeps the clock
    // legible over busy backgrounds (map, camera preview) without
    // competing visually with the disconnect badge that shares this
    // corner during a drop.
    Box(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.45f))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = formatter.format(java.util.Date(nowMs)),
            color = Color.White,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

/**
 * Cold-boot splash shown until the first wire frame from the phone
 * arrives. Rendering a compiled default carousel first would flash
 * screens the rider disabled on the phone, so the HUD waits.
 *
 * Deliberately minimal: one static line. No app chrome
 * (no clock badge, no screen toast) -- that all comes back once
 * controller.hasReceivedCarousel flips true.
 */
@Composable
private fun WaitingForPhoneSplash(modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Text(
            text = "Waiting for phone",
            color = Color.White,
            fontSize = 28.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

/** Blink half-period: a sharp on/off swap every this many millis. 900 ms
 *  reads as "slow, deliberate" rather than urgent. */
private const val BLINK_INTERVAL_MS: Long = 900L

/** Below this min-side (dp), the disconnected dialog drops the "type the IP
 *  into EUC Planet..." hint so a small Motoeye panel keeps the IP/PORT
 *  billboard legible. Phone-sized panels (~390 dp short side) keep the hint. */
private const val LOW_RES_HINT_CUTOFF: Float = 320f

/** Parse `#AARRGGBB` (or `#RRGGBB`) into a Compose [Color], falling back to
 *  the accent default if the wire payload is malformed. */
internal fun parseHexColor(hex: String): Color {
    val v = hex.removePrefix("#")
    return try {
        when (v.length) {
            6 -> Color(0xFF000000 or v.toLong(16))
            8 -> Color(v.toLong(16))
            else -> Color(0xFF00C853)
        }
    } catch (_: Throwable) {
        Color(0xFF00C853)
    }
}
