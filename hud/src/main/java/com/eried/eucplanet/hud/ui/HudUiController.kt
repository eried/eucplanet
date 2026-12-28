package com.eried.eucplanet.hud.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.eried.eucplanet.hud.net.HudServer
import com.eried.eucplanet.hud.protocol.HudCommand

/**
 * UI navigation state for the HUD's screen carousel.
 *
 * Held by the Activity (not a ViewModel) because the HUD app never undergoes
 * configuration change, screen is locked landscape, there's no rotation, no
 * dark/light mode toggle, no font-scale toggle from the OS. Keeping it here
 * keeps the screen carousel deterministic between key events.
 */
class HudUiController {

    /** Stable identity of the screens. Which ones are enabled, and in
     *  what order, comes from the phone. */
    enum class Screen {
        Dashboard, Camera, Telemetry, Custom, CustomCam, CustomMap, MapNav,
        Map, Nav, Power, TripStats, Compass, Safety, BigClock
    }

    /** Active carousel, kept observable so when [applyEnabledScreens] swaps
     *  it from a wire frame the N/M counter on the toast updates too.
     *  Starts EMPTY: until the phone ships a real list, the HUD renders a
     *  "waiting for phone data" splash rather than a compiled default.
     *  This keeps the rider from briefly seeing screens they may have
     *  disabled on the phone every time the HUD reboots. */
    var screens: List<Screen> by mutableStateOf(emptyList())
        private set

    /** True once we've applied at least one wire frame's enabled list.
     *  Drives the "waiting for phone data" splash in HudApp. */
    var hasReceivedCarousel: Boolean by mutableStateOf(false)
        private set

    /** Update the visible screen carousel from a list of stable string
     *  ids (matching enum names). The phone always ships a non-empty list
     *  (its default set if the rider hasn't customised), so an empty list
     *  here means "no wire frame yet" -- we keep [screens] empty and
     *  [hasReceivedCarousel] false so the splash stays up.
     *
     *  Called by [HudActivity] from the state-flow collector so the
     *  carousel updates within ~200 ms of the rider toggling a checkbox
     *  on the phone -- no power cycle needed. */
    fun applyEnabledScreens(ids: List<String>) {
        val parsed = ids.mapNotNull { id ->
            runCatching { Screen.valueOf(id) }.getOrNull()
        }
        if (parsed.isEmpty()) return
        hasReceivedCarousel = true
        if (parsed == screens) return
        screens = parsed
        if (current !in parsed) current = parsed.first()
    }

    private var currentState: Screen by mutableStateOf(Screen.Dashboard)

    var current: Screen
        get() = currentState
        private set(value) {
            // Leaving the screen ends the hand-off; the next camera screen
            // opens its camera as usual.
            if (value != currentState) {
                // Every camera screen opens with UP and DOWN on zoom.
                cameraSetup = false
                // After a stop hold the idle MotoEye still holds a camera:
                // open past it, as UP does (see [recorderStopped]).
                cameraTakeBack = clipEnded()
                // The recorder may still be running, and the HUD cannot see
                // it: a camera screen opened now would take its camera.
                val waitForUp = cameraRecording && (value == Screen.Camera || value == Screen.CustomCam)
                cameraHandedOff = waitForUp
                if (waitForUp) {
                    takenSinceHandOff = false
                    freeAgain = false
                    handOffReason = "recording"
                }
            }
            currentState = value
        }

    /** Sub-mode of the dashboard: false = EUC view, true = GPS view. Mirrors
     *  the up/down toggle the competitor's main screen uses. */
    var dashboardGpsView: Boolean by mutableStateOf(false)
        private set

    /** Map zoom level, clamped to [MAP_ZOOM_MIN]..[MAP_ZOOM_MAX]. Default
     *  17 reads as "neighborhood block" detail -- the rider can see the
     *  next two or three intersections at a glance, which is what a HUD
     *  map is for. UP/DOWN on the remote steps in/out from there. */
    var mapZoom: Float by mutableStateOf(17f)
        private set

    /** Which camera the camera screens show, as a position in the HUD's
     *  camera list (back cameras first, see RearCameraPreview). It wraps at
     *  the number of cameras the device has. A MotoEye can report its rear
     *  camera as the front one, so the rider picks it with UP in camera
     *  setup (see [cameraSetup]). */
    var cameraIndex: Int by mutableStateOf(0)
        private set

    /** How many cameras the preview found; UP wraps here so every camera
     *  keeps one index, and with it one rotation. Unknown until the first
     *  preview binds. */
    private var cameraCount: Int = MAX_CAMERAS

    /** Each camera's clockwise turn, a multiple of 90. A front and a rear
     *  sensor sit differently, so each keeps its own. */
    private var cameraRotations: Map<Int, Int> by mutableStateOf(emptyMap())

    /** Clockwise turn of the camera on screen. 270 is what a MotoEye E6
     *  needs; other models mount the sensor another way round, so the rider
     *  turns it with DOWN in camera setup. */
    val cameraRotation: Int
        get() = cameraRotations[cameraIndex] ?: DEFAULT_CAMERA_ROTATION

    /** Called after UP or DOWN changes the camera so the Activity can keep
     *  the choice for the next start: the camera now shown and its turn. */
    var onCameraChanged: ((index: Int, rotation: Int) -> Unit)? = null

    /** UP and DOWN on a camera screen pick the camera and turn the picture
     *  instead of zooming. The rider sets those once, and zooms on every
     *  ride, so zoom is what the keys do until OK switches them. Leaving
     *  the screen ends it. */
    var cameraSetup: Boolean by mutableStateOf(false)
        private set

    /** Each camera's zoom, 1 for the whole picture. A front and a rear lens
     *  see different widths, so each keeps its own. */
    private var cameraZooms: Map<Int, Float> by mutableStateOf(emptyMap())

    /** Zoom of the camera on screen, one of [CAMERA_ZOOM_STOPS]. */
    val cameraZoom: Float
        get() = cameraZooms[cameraIndex] ?: 1f

    /** Called after UP or DOWN changes the zoom, to keep it for the next
     *  start. */
    var onCameraZoomChanged: ((index: Int, zoom: Float) -> Unit)? = null

    /** One stop in ([dir] > 0) or out; nothing past either end. */
    private fun stepCameraZoom(dir: Int) {
        val now = cameraZoom
        val next = if (dir > 0) CAMERA_ZOOM_STOPS.firstOrNull { it > now + 0.01f }
        else CAMERA_ZOOM_STOPS.lastOrNull { it < now - 0.01f }
        next ?: return
        cameraZooms = cameraZooms + (cameraIndex to next)
        onCameraZoomChanged?.invoke(cameraIndex, next)
    }

    /** The camera screens let go of the camera for the MotoEye. Only one app
     *  can open a camera at a time, and the MotoEye recorder opens every
     *  camera: while a camera screen was up it failed on each. It comes
     *  back with UP or DOWN, by itself once the MotoEye lets go (see
     *  [onOtherAppCamera]), or with another screen, but never while the
     *  recorder runs (see [cameraRecording]). */
    var cameraHandedOff: Boolean by mutableStateOf(false)
        private set

    /** The rider asked for the picture with UP or DOWN, so the preview
     *  opens the camera even while another app holds it. */
    var cameraTakeBack: Boolean by mutableStateOf(false)
        private set

    /** The MotoEye camera button has reached the HUD, so its next press
     *  frees the camera again and the preview may take it back meanwhile.
     *  Without it the preview stays off: taking the camera back would block
     *  the recorder's next start. */
    private var cameraKeyHeard by mutableStateOf(false)

    /** Milliseconds on a steady clock; tests set their own. */
    internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    /** The camera button is held, and when it was last let go (-1: never).
     *  The recorder opens its cameras only after a hold (Josh: 3.7 s), so
     *  a free camera counts once the button has been up a while. */
    private var cameraKeyDown = false
    private var cameraKeyUpAt = -1L

    /** The MotoEye recorder is taken to be running. The HUD cannot see the
     *  recorder's cameras, so it counts holds of the camera button: one
     *  starts a clip, the next stops it. While it runs no camera screen
     *  opens the camera, not even on UP or DOWN: the live picture and the
     *  recorder cannot run together, and taking the camera cut the clip
     *  (Josh, Dec 2026). The picture comes back after the stop hold. */
    var cameraRecording: Boolean by mutableStateOf(false)
        private set

    /** The HUD counted the last hold as a stop. The idle MotoEye keeps its
     *  cameras open (Josh: "open cameras [0, 1]" after the stop on
     *  10fed186a), so they never read free and only UP brought the picture
     *  back. Alone the count is not enough: a hold made while the HUD was
     *  behind never reaches it, and a start then reads as a stop. */
    private var recorderStopped = false

    /** Audio recordings on the device now, the lowest count seen since the
     *  HUD started, and the highest seen while the HUD counted a clip. -1
     *  is unknown. The recorder records sound: Josh read 3 during a clip
     *  and 2 after the stop. */
    private var micNow by mutableStateOf(-1)
    private var micLow = Int.MAX_VALUE
    private var micClip by mutableStateOf(-1)

    /** The device sound recordings, polled each second (see HudApp). */
    fun onMicCount(count: Int) {
        micNow = count
        if (count < 0) return
        if (count < micLow) micLow = count
        if (cameraRecording && count > micClip) micClip = count
    }

    /** The clip is over on both counts: the HUD saw the stop hold, and the
     *  sound recordings fell from the clip's level back to the idle one.
     *  Only then may the picture open past the cameras the idle MotoEye
     *  keeps. A missed hold, or a recorder without sound, leaves it to UP. */
    private fun clipEnded(): Boolean =
        recorderStopped && !cameraRecording &&
            micNow >= 0 && micNow <= micLow && micClip > micNow

    /** Another app opened a camera since this hand-off. */
    private var takenSinceHandOff by mutableStateOf(false)

    /** ...and has closed it again, so the preview may come back. */
    private var freeAgain by mutableStateOf(false)

    /** The HUD is in front. The MotoEye rear view, or a camera app, may let
     *  go of the camera for a moment while it is still on screen. */
    private var hudFocused by mutableStateOf(true)

    /** What freed the camera last, and the last remote key the HUD saw. */
    private var handOffReason by mutableStateOf("")
    private var lastKey by mutableStateOf(-1)

    /** The camera button presses since the HUD started, each short (rear
     *  view) or long (recorder start or stop). Josh: both reach the HUD as
     *  the same key, so only how long it was held tells them apart. */
    private val cameraPresses = CameraPressLog()
    private var cameraPressText by mutableStateOf("none")

    /** The Activity saw a key press, ours or not. [down] false is its
     *  release; [atMs] is the event's uptime. */
    fun noteKey(keyCode: Int, down: Boolean = true, atMs: Long = 0L) {
        if (down) lastKey = keyCode
        if (HudKeys.handsOffCamera(keyCode)) {
            cameraKeyDown = down
            if (!down) cameraKeyUpAt = clock()
            cameraPresses.note(down, atMs)
            cameraPressText = cameraPresses.summary()
            if (!down && cameraPresses.lastHeldMs >= RECORDER_HOLD_MS) {
                cameraRecording = !cameraRecording
                recorderStopped = !cameraRecording
                // A new clip sets its own sound level.
                if (cameraRecording) micClip = -1
            }
        }
    }

    /** One line on the handed-off screen saying what keeps the picture off,
     *  so a tester's photo shows which step the MotoEye skips. */
    val cameraDiag: String
        get() = "freed by $handOffReason, last key $lastKey, presses $cameraPressText, " +
            "button ${if (cameraKeyHeard) "seen" else "not seen"}, " +
            "other app ${if (freeAgain) "done" else if (takenSinceHandOff) "has camera" else "not seen"}, " +
            "HUD ${if (hudFocused) "in front" else "behind"}, " +
            "recorder ${if (cameraRecording) "on" else "off"}, " +
            "mic $micNow (clip $micClip, idle ${if (micLow == Int.MAX_VALUE) -1 else micLow}), " +
            "clip ended ${if (clipEnded()) "yes" else "no"}"

    /** Something else wants the camera: the MotoEye camera button (rear
     *  view or recorder), its overlay covering the HUD, or another app that
     *  already has the camera open. A camera screen lets go and stays off,
     *  so the preview does not grab the camera back when the recorder
     *  stops and block its next start. [byKey] is the camera button. */
    fun handOffCamera(byKey: Boolean = false, reason: String = if (byKey) "button" else "camera in use") {
        if (byKey) cameraKeyHeard = true
        if (current != Screen.Camera && current != Screen.CustomCam) return
        cameraTakeBack = false
        // A new press: wait for this one to settle before coming back.
        if (byKey) freeAgain = false
        if (!cameraHandedOff) {
            takenSinceHandOff = false
            freeAgain = false
            handOffReason = reason
        }
        cameraHandedOff = true
    }

    /** The HUD window gained or lost focus. */
    fun onHudFocus(focused: Boolean) {
        hudFocused = focused
        resumeIfFree()
    }

    /** While handed off: whether another app holds the preview's camera,
     *  reported once it has settled and again each second while free. The
     *  preview comes back when the MotoEye recorder or rear view lets go,
     *  or when the camera stays free after the button press (Josh, c7f8dbe7b:
     *  after the stop press no camera was open, but the HUD never saw the
     *  recorder take one, so it waited for good). */
    fun onOtherAppCamera(inUse: Boolean) {
        if (!cameraHandedOff) return
        if (inUse) takenSinceHandOff = true
        freeAgain = (!inUse && (takenSinceHandOff || buttonSettled())) ||
            (clipEnded() && buttonSettled())
        resumeIfFree()
    }

    /** The camera button was let go a while ago: a rear view press, or the
     *  hold that stopped the recorder. */
    private fun buttonSettled(): Boolean =
        !cameraKeyDown && cameraKeyUpAt >= 0 &&
            clock() - cameraKeyUpAt >= BUTTON_SETTLE_MS

    private fun resumeIfFree() {
        if (cameraHandedOff && freeAgain && cameraKeyHeard && hudFocused && !cameraRecording) {
            cameraHandedOff = false
            cameraTakeBack = clipEnded()
        }
    }

    /** Put back the camera choice saved on an earlier start. */
    fun restoreCamera(index: Int, rotations: Map<Int, Int>, zooms: Map<Int, Float> = emptyMap()) {
        cameraIndex = index.coerceAtLeast(0)
        cameraRotations = rotations
            .filterKeys { it >= 0 }
            .mapValues { normalizeRotation(it.value) }
        cameraZooms = zooms
            .filterKeys { it >= 0 }
            .mapValues { normalizeZoom(it.value) }
    }

    /** The preview reports how many cameras the device has. A saved index
     *  past the end (a different HUD, a camera gone) falls back to the
     *  first camera. */
    fun onCamerasFound(count: Int) {
        if (count <= 0) return
        cameraCount = count
        if (cameraIndex >= count) cameraIndex = 0
    }

    /** Most recent HUD connection status, surfaced as a banner. */
    var status: HudServer.Status by mutableStateOf(HudServer.Status.LISTENING)
        private set

    /** True once the rider has pressed any button to dismiss the
     *  disconnected modal. The modal shrinks to a corner badge so the
     *  rider can keep using the screens (camera, map) without the IP
     *  splash covering everything. Reset back to false on every fresh
     *  transition into LISTENING so a reconnect-disconnect cycle restores
     *  the full modal. */
    var disconnectedModalDismissed: Boolean by mutableStateOf(false)
        private set

    fun updateStatus(s: HudServer.Status) {
        // Reset the dismiss flag every time we re-enter the disconnected
        // state -- the rider should see the full IP splash again on a
        // new disconnect, not a stale "I dismissed it" carryover.
        if (s == HudServer.Status.LISTENING && status != HudServer.Status.LISTENING) {
            disconnectedModalDismissed = false
        }
        status = s
    }

    /** Called by the Activity on any DPAD key while the disconnected modal
     *  is on screen. Collapses the modal to a small corner badge. */
    fun dismissDisconnectedModal() {
        if (status != HudServer.Status.CONNECTED) {
            disconnectedModalDismissed = true
        }
    }

    fun nextScreen() {
        // Clamp at the end -- no wrap-around. The N/M counter on the
        // screen toast lets the rider see they've hit the boundary.
        val idx = screens.indexOf(current)
        if (idx in 0 until screens.size - 1) current = screens[idx + 1]
    }

    fun previousScreen() {
        val idx = screens.indexOf(current)
        if (idx > 0) current = screens[idx - 1]
    }

    /** 1-based screen index, useful for "3/6" overlays. */
    fun currentIndex1Based(): Int = screens.indexOf(current) + 1
    /** Total screen count. */
    fun totalScreens(): Int = screens.size

    fun upAction() {
        when (current) {
            Screen.Dashboard -> dashboardGpsView = false
            Screen.Map, Screen.MapNav, Screen.CustomMap ->
                mapZoom = (mapZoom + 1f).coerceAtMost(MAP_ZOOM_MAX)
            Screen.Camera, Screen.CustomCam -> if (cameraHandedOff) {
                // Recording: the picture stays off, see [cameraRecording].
                if (!cameraRecording) {
                    cameraHandedOff = false
                    cameraTakeBack = true
                }
            } else if (cameraSetup) {
                cameraIndex = (cameraIndex + 1) % cameraCount
                onCameraChanged?.invoke(cameraIndex, cameraRotation)
            } else {
                stepCameraZoom(1)
            }
            else -> Unit
        }
    }

    fun downAction() {
        when (current) {
            Screen.Dashboard -> dashboardGpsView = true
            Screen.Map, Screen.MapNav, Screen.CustomMap ->
                mapZoom = (mapZoom - 1f).coerceAtLeast(MAP_ZOOM_MIN)
            Screen.Camera, Screen.CustomCam -> if (cameraHandedOff) {
                // Recording: the picture stays off, see [cameraRecording].
                if (!cameraRecording) {
                    cameraHandedOff = false
                    cameraTakeBack = true
                }
            } else if (cameraSetup) {
                cameraRotations = cameraRotations +
                    (cameraIndex to normalizeRotation(cameraRotation + 90))
                onCameraChanged?.invoke(cameraIndex, cameraRotation)
            } else {
                stepCameraZoom(-1)
            }
            else -> Unit
        }
    }

    /** Short-press behaviour labels for the button-action guide overlay
     *  (line A). Each describes what a SHORT d-pad press does on the CURRENT
     *  screen, derived from the same logic as [upAction] / [downAction] /
     *  [previousScreen] / [nextScreen] so the two never drift. A null entry
     *  means the direction has no screen-specific short action here (the
     *  overlay then omits line A for that arm).
     *
     *  LEFT/RIGHT only carry a label when there's somewhere to go: null on the
     *  first screen (no prev) and on the last (no next); a single screen has
     *  neither. The overlay hides an arm with no short line and no long action.
     *
     *  [center] is OK, named only where it changes what UP and DOWN do. */
    class ShortActions(
        val up: String?,
        val down: String?,
        val left: String?,
        val right: String?,
        val center: String? = null
    )

    fun shortActions(): ShortActions {
        val idx = screens.indexOf(current)
        // Prev only when not on the first screen, Next only when not on the last
        // -- the carousel clamps (no wrap); a single screen has neither.
        val left = if (idx > 0) "Prev screen" else null
        val right = if (idx in 0 until screens.size - 1) "Next screen" else null
        val (up, down) = when (current) {
            Screen.Map, Screen.MapNav, Screen.CustomMap -> "Zoom in" to "Zoom out"
            Screen.Dashboard -> "Speed view" to "GPS view"
            Screen.Camera, Screen.CustomCam ->
                when {
                    cameraHandedOff && cameraRecording -> null to null
                    cameraHandedOff -> "Show camera" to "Show camera"
                    cameraSetup -> "Next camera" to "Rotate"
                    else -> "Zoom in" to "Zoom out"
                }
            else -> null to null
        }
        val center = when (current) {
            Screen.Camera, Screen.CustomCam -> when {
                cameraHandedOff -> null
                cameraSetup -> "Done"
                else -> "Camera setup"
            }
            else -> null
        }
        return ShortActions(up = up, down = down, left = left, right = right, center = center)
    }

    /** Optional sink wired up by HudActivity so the controller can forward
     *  commands back to the phone over the WebSocket. */
    var onCommand: ((HudCommand) -> Unit)? = null

    /** Hook for the OK button. Behaviour is screen-dependent:
     *  - Dashboard: toggle the wheel headlight on the phone
     *  - Nav (active route): stop navigation
     *  - camera screens: switch UP and DOWN between zoom and camera setup
     *  - everything else: no-op (reserved for re-pair retry on a future
     *    pairing screen) */
    fun centerAction() {
        when (current) {
            Screen.Dashboard -> onCommand?.invoke(HudCommand.ToggleLight)
            Screen.Nav -> onCommand?.invoke(HudCommand.StopNavigation)
            // Handed off, UP and DOWN bring the picture back: nothing to set up.
            Screen.Camera, Screen.CustomCam -> if (!cameraHandedOff) cameraSetup = !cameraSetup
            else -> Unit
        }
    }

    companion object {
        const val MAP_ZOOM_MIN: Float = 3f
        const val MAP_ZOOM_MAX: Float = 19f
        const val DEFAULT_CAMERA_ROTATION: Int = 270
        /** How long the camera must stay free after the button is let go
         *  before the preview takes it: the recorder's start comes after
         *  the release. */
        const val BUTTON_SETTLE_MS: Long = 4_000L
        /** A camera button press held this long is the recorder, not the
         *  rear view (Josh: 120 ms for the rear view, 3.7 s to record). */
        const val RECORDER_HOLD_MS: Long = 1_000L
        /** More cameras than any HUD has; the wrap until the preview has
         *  counted the real ones. */
        const val MAX_CAMERAS: Int = 8
        /** The zoom UP and DOWN step through. Past 4 a HUD picture is too
         *  soft to tell a car from a van. */
        val CAMERA_ZOOM_STOPS: List<Float> = listOf(1f, 1.5f, 2f, 3f, 4f)

        /** A saved zoom back inside the stops; anything unreadable is the
         *  whole picture. */
        fun normalizeZoom(zoom: Float): Float =
            if (zoom.isNaN()) 1f else zoom.coerceIn(CAMERA_ZOOM_STOPS.first(), CAMERA_ZOOM_STOPS.last())

        /** Any angle to 0, 90, 180 or 270; anything else falls back to the
         *  default so a corrupt saved value cannot tilt the picture. */
        fun normalizeRotation(deg: Int): Int {
            val r = ((deg % 360) + 360) % 360
            return if (r % 90 == 0) r else DEFAULT_CAMERA_ROTATION
        }
    }
}
