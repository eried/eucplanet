package com.eried.eucplanet.hud.ui

import android.view.KeyEvent
import com.eried.eucplanet.hud.ui.screens.otherAppBusy
import com.eried.eucplanet.hud.ui.screens.splitZoom
import com.eried.eucplanet.hud.ui.screens.zoomLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UP and DOWN on the camera screens zoom, and in camera setup (OK) pick the
 * camera and turn the picture.
 *
 * A MotoEye can report its rear camera as the front one and mount the sensor
 * another way round than the E6 the 270 degree default was tuned on, so the
 * rider sets both once on the glasses and the HUD keeps them.
 */
class HudCameraControlTest {

    private fun onScreen(screen: HudUiController.Screen) = HudUiController().apply {
        applyEnabledScreens(listOf(screen.name))
    }

    /** On [screen] with OK pressed once: UP and DOWN set up the camera. */
    private fun inSetup(screen: HudUiController.Screen) = onScreen(screen).apply { centerAction() }

    @Test
    fun defaultsAreTheE6Setup() {
        val c = HudUiController()
        assertEquals(0, c.cameraIndex)
        assertEquals(270, c.cameraRotation)
    }

    @Test
    fun upStepsToTheNextCameraAndSaves() {
        val c = inSetup(HudUiController.Screen.Camera)
        var saved: Pair<Int, Int>? = null
        c.onCameraChanged = { i, r -> saved = i to r }
        c.upAction()
        assertEquals(1, c.cameraIndex)
        assertEquals(1 to 270, saved)
    }

    @Test
    fun downTurnsNinetyDegreesAndWraps() {
        val c = inSetup(HudUiController.Screen.CustomCam)
        c.downAction()
        assertEquals(0, c.cameraRotation)
        c.downAction()
        c.downAction()
        // Two presses from the default is the 180 degree turn Josh needs.
        assertEquals(180, c.cameraRotation)
    }

    @Test
    fun upAndDownLeaveTheCameraAloneOnOtherScreens() {
        val c = onScreen(HudUiController.Screen.Telemetry)
        c.upAction()
        c.downAction()
        assertEquals(0, c.cameraIndex)
        assertEquals(270, c.cameraRotation)
    }

    @Test
    fun guideNamesTheCameraActions() {
        val a = inSetup(HudUiController.Screen.Camera).shortActions()
        assertEquals("Next camera", a.up)
        assertEquals("Rotate", a.down)
        assertEquals("Done", a.center)
    }

    @Test
    fun upAndDownZoomUntilOkSwitchesThem() {
        // Remy, Dec 2026: zoom the rear camera with UP and DOWN. Those keys
        // picked the camera and turned it, which a rider sets once.
        val c = onScreen(HudUiController.Screen.Camera)
        val a = c.shortActions()
        assertEquals("Zoom in", a.up)
        assertEquals("Zoom out", a.down)
        assertEquals("Camera setup", a.center)
        c.upAction()
        assertEquals(1.5f, c.cameraZoom)
        assertEquals("the camera stays", 0, c.cameraIndex)
        c.downAction()
        assertEquals(1f, c.cameraZoom)
        assertEquals("and so does its turn", 270, c.cameraRotation)
    }

    @Test
    fun zoomStopsAtBothEnds() {
        val c = onScreen(HudUiController.Screen.CustomCam)
        c.downAction()
        assertEquals(1f, c.cameraZoom)
        repeat(10) { c.upAction() }
        assertEquals(4f, c.cameraZoom)
        repeat(10) { c.downAction() }
        assertEquals(1f, c.cameraZoom)
    }

    @Test
    fun zoomIsSavedOnlyWhenItChanges() {
        val c = onScreen(HudUiController.Screen.Camera)
        val saved = mutableListOf<Pair<Int, Float>>()
        c.onCameraZoomChanged = { i, z -> saved += i to z }
        c.downAction()
        c.upAction()
        c.upAction()
        assertEquals(listOf(0 to 1.5f, 0 to 2f), saved)
    }

    @Test
    fun eachCameraKeepsItsOwnZoom() {
        val c = onScreen(HudUiController.Screen.Camera)
        c.onCamerasFound(2)
        c.upAction()
        c.upAction()
        c.centerAction()
        c.upAction()
        assertEquals(1, c.cameraIndex)
        assertEquals("the other camera opens at the whole picture", 1f, c.cameraZoom)
        c.upAction()
        assertEquals(2f, c.cameraZoom)
    }

    @Test
    fun okSwitchesBackToZoom() {
        val c = inSetup(HudUiController.Screen.Camera)
        assertTrue(c.cameraSetup)
        c.centerAction()
        assertFalse(c.cameraSetup)
        c.upAction()
        assertEquals(0, c.cameraIndex)
        assertEquals(1.5f, c.cameraZoom)
    }

    @Test
    fun anotherScreenEndsCameraSetup() {
        val c = HudUiController().apply {
            applyEnabledScreens(listOf("Camera", "Telemetry"))
        }
        c.previousScreen()
        c.centerAction()
        assertTrue(c.cameraSetup)
        c.nextScreen()
        c.previousScreen()
        assertFalse("a ride starts on zoom", c.cameraSetup)
    }

    @Test
    fun okLeavesTheKeysAloneWhileThePictureIsOff() {
        val c = onScreen(HudUiController.Screen.Camera)
        c.handOffCamera()
        c.centerAction()
        assertFalse(c.cameraSetup)
        assertEquals(null, c.shortActions().center)
    }

    @Test
    fun okStillTogglesTheLightOnTheDashboard() {
        val c = onScreen(HudUiController.Screen.Dashboard)
        val sent = mutableListOf<com.eried.eucplanet.hud.protocol.HudCommand>()
        c.onCommand = { sent += it }
        c.centerAction()
        assertEquals(listOf<Any>(com.eried.eucplanet.hud.protocol.HudCommand.ToggleLight), sent)
        assertFalse(c.cameraSetup)
    }

    @Test
    fun restoreKeepsASavedZoomInsideTheStops() {
        val c = HudUiController()
        c.restoreCamera(index = 1, rotations = emptyMap(), zooms = mapOf(1 to 3f, 0 to 99f, -1 to 2f))
        assertEquals(3f, c.cameraZoom)
        c.restoreCamera(index = 0, rotations = emptyMap(), zooms = mapOf(0 to 99f))
        assertEquals(4f, c.cameraZoom)
        c.restoreCamera(index = 0, rotations = emptyMap(), zooms = mapOf(0 to Float.NaN))
        assertEquals(1f, c.cameraZoom)
    }

    @Test
    fun theCameraZoomsFirstAndThePictureDoesTheRest() {
        assertEquals("a lens that reaches it does it all", 2f to 1f, splitZoom(2f, 4f))
        assertEquals("a lens that stops at 2", 2f to 2f, splitZoom(4f, 2f))
        assertEquals("a camera that cannot zoom", 1f to 3f, splitZoom(3f, 1f))
        assertEquals(1f to 1f, splitZoom(1f, 8f))
        assertEquals("a broken report counts as no zoom", 1f to 1.5f, splitZoom(1.5f, Float.NaN))
        assertEquals(1f to 1f, splitZoom(0.5f, 0f))
    }

    @Test
    fun theZoomReadsAsTheRiderSaysIt() {
        assertEquals("2x", zoomLabel(2f))
        assertEquals("1.5x", zoomLabel(1.5f))
    }

    @Test
    fun restoreRejectsAnglesThatAreNotQuarterTurns() {
        val c = HudUiController()
        c.restoreCamera(index = 3, rotations = mapOf(3 to 45))
        assertEquals(3, c.cameraIndex)
        assertEquals(270, c.cameraRotation)
        c.restoreCamera(index = -2, rotations = mapOf(0 to -90))
        assertEquals(0, c.cameraIndex)
        assertEquals(270, c.cameraRotation)
    }

    @Test
    fun eachCameraKeepsItsOwnTurn() {
        // Josh: turning the front camera also turned the rear one.
        val c = inSetup(HudUiController.Screen.Camera)
        c.onCamerasFound(2)
        val saved = mutableListOf<Pair<Int, Int>>()
        c.onCameraChanged = { i, r -> saved += i to r }
        c.upAction()
        c.downAction()
        c.downAction()
        assertEquals(1, c.cameraIndex)
        assertEquals(90, c.cameraRotation)
        c.upAction()
        assertEquals(0, c.cameraIndex)
        assertEquals(270, c.cameraRotation)
        c.upAction()
        assertEquals(90, c.cameraRotation)
        assertEquals(1 to 90, saved.last())
    }

    @Test
    fun upWrapsAtTheCamerasFound() {
        val c = inSetup(HudUiController.Screen.Camera)
        c.onCamerasFound(2)
        c.upAction()
        c.upAction()
        assertEquals(0, c.cameraIndex)
    }

    @Test
    fun savedIndexPastTheLastCameraFallsBackToTheFirst() {
        val c = HudUiController()
        c.restoreCamera(index = 3, rotations = mapOf(0 to 180))
        c.onCamerasFound(2)
        assertEquals(0, c.cameraIndex)
        assertEquals(180, c.cameraRotation)
    }

    @Test
    fun cameraButtonOnACameraScreenHandsTheCameraToTheRecorder() {
        // Josh: the MotoEye camera button starts the recorder, which needs
        // the camera the preview has. While a camera screen was up the
        // recorder failed on every camera.
        val c = onScreen(HudUiController.Screen.Camera)
        c.handOffCamera()
        assertTrue(c.cameraHandedOff)
    }

    @Test
    fun cameraButtonOnOtherScreensLeavesTheCameraAlone() {
        val c = onScreen(HudUiController.Screen.Telemetry)
        c.handOffCamera()
        assertFalse(c.cameraHandedOff)
    }

    @Test
    fun upOrDownTakesTheCameraBackWithoutChangingIt() {
        val c = onScreen(HudUiController.Screen.CustomCam)
        c.handOffCamera()
        c.upAction()
        assertFalse(c.cameraHandedOff)
        assertEquals("the first press only brings the picture back", 0, c.cameraIndex)
        c.handOffCamera()
        c.downAction()
        assertFalse(c.cameraHandedOff)
        assertEquals(270, c.cameraRotation)
    }

    @Test
    fun anotherScreenTakesTheCameraBack() {
        val c = HudUiController().apply {
            applyEnabledScreens(listOf("Camera", "Telemetry"))
        }
        c.handOffCamera()
        c.nextScreen()
        assertFalse(c.cameraHandedOff)
    }

    @Test
    fun theCameraButtonIsPassedOnAndHandsOff() {
        // The camera button is not one of ours: it must reach the MotoEye
        // and free the camera on the way.
        assertTrue(HudKeys.handsOffCamera(android.view.KeyEvent.KEYCODE_CAMERA))
        assertTrue("an unknown remote key too", HudKeys.handsOffCamera(android.view.KeyEvent.KEYCODE_FOCUS))
    }

    @Test
    fun ourOwnButtonsKeepTheCamera() {
        listOf(
            android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN,
            android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER,
            android.view.KeyEvent.KEYCODE_BACK, android.view.KeyEvent.KEYCODE_ESCAPE,
            android.view.KeyEvent.KEYCODE_BUTTON_L1, android.view.KeyEvent.KEYCODE_BUTTON_R1,
            android.view.KeyEvent.KEYCODE_VOLUME_UP, android.view.KeyEvent.KEYCODE_VOLUME_DOWN,
        ).forEach { assertFalse("key $it", HudKeys.handsOffCamera(it)) }
    }

    @Test
    fun anotherAppHoldingTheCameraHandsItOff() {
        // Josh: the recorder stopped fine, then could not start again while
        // the HUD was open, because the preview opened the camera the moment
        // it was free.
        val inUse = androidx.camera.core.CameraState.ERROR_CAMERA_IN_USE
        val tooMany = androidx.camera.core.CameraState.ERROR_MAX_CAMERAS_IN_USE
        assertTrue(com.eried.eucplanet.hud.ui.screens.takenByAnotherApp(inUse, 0))
        assertTrue(com.eried.eucplanet.hud.ui.screens.takenByAnotherApp(tooMany, 5_000))
        assertFalse("our own camera switch", com.eried.eucplanet.hud.ui.screens.takenByAnotherApp(tooMany, 300))
        assertFalse(com.eried.eucplanet.hud.ui.screens.takenByAnotherApp(null, 5_000))
        assertFalse(com.eried.eucplanet.hud.ui.screens.takenByAnotherApp(
            androidx.camera.core.CameraState.ERROR_CAMERA_DISABLED, 5_000))
    }

    @Test
    fun guideSaysHowToGetThePictureBack() {
        val c = onScreen(HudUiController.Screen.Camera)
        c.handOffCamera()
        assertEquals("Show camera", c.shortActions().up)
    }

    @Test
    fun thePreviewComesBackWhenTheRecorderLetsGo() {
        // Josh: the DVR works, but the picture had to be brought back by hand
        // after every clip.
        val c = onScreen(HudUiController.Screen.Camera)
        c.handOffCamera(byKey = true)
        c.onOtherAppCamera(inUse = false)
        assertTrue("our own camera closing is not the recorder", c.cameraHandedOff)
        c.onOtherAppCamera(inUse = true)
        c.handOffCamera(byKey = true)
        assertTrue("the stop press keeps it off while recording", c.cameraHandedOff)
        c.onOtherAppCamera(inUse = false)
        assertFalse(c.cameraHandedOff)
    }

    @Test
    fun withoutTheCameraButtonThePreviewStaysOff() {
        // The recorder's next start only frees the camera if its button
        // reaches the HUD; otherwise taking it back would block that start.
        val c = onScreen(HudUiController.Screen.Camera)
        c.handOffCamera()
        c.onOtherAppCamera(inUse = true)
        c.onOtherAppCamera(inUse = false)
        assertTrue(c.cameraHandedOff)
    }

    @Test
    fun aNewHandOffWaitsForTheRecorderAgain() {
        val c = onScreen(HudUiController.Screen.Camera)
        c.handOffCamera(byKey = true)
        c.onOtherAppCamera(inUse = true)
        c.onOtherAppCamera(inUse = false)
        c.handOffCamera(byKey = true)
        c.onOtherAppCamera(inUse = false)
        assertTrue(c.cameraHandedOff)
    }

    @Test
    fun theRearViewKeepsTheCameraWhileItIsOnScreen() {
        // The camera app let go for a moment while still in front, and the
        // preview took the camera back under it.
        val c = onScreen(HudUiController.Screen.Camera)
        c.handOffCamera(byKey = true)
        c.onHudFocus(false)
        c.onOtherAppCamera(inUse = true)
        c.onOtherAppCamera(inUse = false)
        assertTrue(c.cameraHandedOff)
        c.onHudFocus(true)
        assertFalse(c.cameraHandedOff)
    }

    @Test
    fun anyCameraAnotherAppHoldsKeepsThePreviewOff() {
        // Josh, Dec 2026: with the Camera screen up, DVR clips stopped after
        // 2 to 20 s. The preview came back once its own camera was free while
        // the recorder ran on another, and the app in front won the camera
        // hardware. Any camera another app holds now keeps it off.
        val busy = ::otherAppBusy
        assertTrue("the recorder on another camera", busy(setOf("1")))
        assertTrue(busy(setOf("0", "1")))
        assertFalse(busy(emptySet()))
    }

    @Test
    fun diagTellsARearViewPressFromARecorderHold() {
        // Josh: a press shows the rear view, a hold starts or stops the
        // recorder, and both arrive as key 132.
        val c = onScreen(HudUiController.Screen.Camera)
        c.noteKey(132, down = true, atMs = 1_000)
        c.noteKey(132, down = false, atMs = 1_120)
        c.handOffCamera(byKey = true, reason = "key 132")
        assertTrue(c.cameraDiag, "presses 1, last held 120 ms" in c.cameraDiag)
        // A hold the remote streams as down and up pairs is one press.
        c.noteKey(132, down = true, atMs = 5_000)
        c.noteKey(132, down = false, atMs = 5_050)
        c.noteKey(132, down = true, atMs = 5_100)
        assertTrue(c.cameraDiag, "presses 2, last still down" in c.cameraDiag)
        c.noteKey(132, down = false, atMs = 6_400)
        assertTrue(c.cameraDiag, "presses 2, last held 1400 ms" in c.cameraDiag)
    }

    @Test
    fun upTakesTheCameraEvenWhileAnotherAppHasIt() {
        // A camera screen opened while the recorder runs stays off on its
        // own; UP is the rider asking for the picture anyway.
        val c = onScreen(HudUiController.Screen.Camera)
        c.handOffCamera()
        assertFalse(c.cameraTakeBack)
        c.upAction()
        assertFalse(c.cameraHandedOff)
        assertTrue(c.cameraTakeBack)
        // The next camera button press hands it to the MotoEye again.
        c.handOffCamera(byKey = true)
        assertFalse(c.cameraTakeBack)
        c.downAction()
        assertTrue(c.cameraTakeBack)
    }

    @Test
    fun anotherScreenEndsTheTakeBack() {
        val c = HudUiController().apply {
            applyEnabledScreens(listOf("Camera", "Dashboard"))
        }
        c.handOffCamera()
        c.upAction()
        c.nextScreen()
        c.previousScreen()
        assertFalse(c.cameraTakeBack)
    }

    @Test
    fun theRearViewPressComesBackOnceTheCameraStaysFree() {
        // Josh (c7f8dbe7b): no camera open, yet the picture stayed off,
        // "other app not seen". A short press is the rear view.
        var now = 0L
        val c = onScreen(HudUiController.Screen.Camera).apply { clock = { now } }
        c.noteKey(132, down = true, atMs = 0)
        c.handOffCamera(byKey = true, reason = "key 132")
        now = 120
        c.noteKey(132, down = false, atMs = 120)
        now = 2_000
        c.onOtherAppCamera(inUse = false)
        assertTrue("too soon after the release", c.cameraHandedOff)
        now = 120 + HudUiController.BUTTON_SETTLE_MS
        c.onOtherAppCamera(inUse = false)
        assertFalse(c.cameraHandedOff)
    }

    @Test
    fun whileRecordingNothingBringsThePictureBack() {
        // Josh, Dec 2026: clips stopped 2 to 20 s in on the Camera screen.
        // The HUD never sees the MotoEye recorder open a camera, and the
        // picture coming back, by itself or on UP, took the camera from the
        // clip. His ask: no override while it records, back after the stop.
        var now = 0L
        val c = HudUiController().apply {
            applyEnabledScreens(listOf("Camera", "Dashboard"))
            clock = { now }
        }
        c.previousScreen()
        assertEquals(HudUiController.Screen.Camera, c.current)
        c.noteKey(132, down = true, atMs = 0)
        c.handOffCamera(byKey = true, reason = "key 132")
        now = 3_700
        c.noteKey(132, down = false, atMs = 3_700)
        assertTrue(c.cameraRecording)
        for (t in 4_000L..60_000L step 1_000L) {
            now = t
            c.onOtherAppCamera(inUse = false)
        }
        assertTrue("recording, unseen", c.cameraHandedOff)
        assertTrue(c.cameraDiag, "recorder on" in c.cameraDiag)
        c.upAction()
        c.downAction()
        assertTrue("UP and DOWN leave the recorder alone", c.cameraHandedOff)
        assertFalse(c.cameraTakeBack)
        assertEquals(null, c.shortActions().up)
        c.nextScreen()
        c.previousScreen()
        assertTrue("back on the Camera screen", c.cameraHandedOff)
        // The stop hold: the picture comes back once the button has settled.
        now = 70_000
        c.noteKey(132, down = true, atMs = 70_000)
        c.handOffCamera(byKey = true, reason = "key 132")
        now = 72_000
        c.noteKey(132, down = false, atMs = 72_000)
        assertFalse(c.cameraRecording)
        c.onOtherAppCamera(inUse = false)
        assertTrue("the stop has not settled", c.cameraHandedOff)
        now = 72_000 + HudUiController.BUTTON_SETTLE_MS
        c.onOtherAppCamera(inUse = false)
        assertFalse(c.cameraHandedOff)
    }

    @Test
    fun aRearViewPeekDuringARecordingKeepsWaiting() {
        var now = 0L
        val c = onScreen(HudUiController.Screen.Camera).apply { clock = { now } }
        c.noteKey(132, down = true, atMs = 0)
        c.handOffCamera(byKey = true)
        c.noteKey(132, down = false, atMs = 3_700)
        c.noteKey(132, down = true, atMs = 10_000)
        c.handOffCamera(byKey = true)
        c.noteKey(132, down = false, atMs = 10_120)
        now = 30_000
        c.onOtherAppCamera(inUse = true)
        c.onOtherAppCamera(inUse = false)
        assertTrue(c.cameraHandedOff)
        assertTrue(c.cameraRecording)
    }

    @Test
    fun aStartHoldKeepsTheCameraFreeForTheRecorder() {
        // Josh held 3.7 s to start; the recorder opens the cameras after.
        var now = 0L
        val c = onScreen(HudUiController.Screen.Camera).apply { clock = { now } }
        c.noteKey(132, down = true, atMs = 0)
        c.handOffCamera(byKey = true, reason = "key 132")
        now = 10_000
        c.onOtherAppCamera(inUse = false)
        assertTrue("still held", c.cameraHandedOff)
        c.noteKey(132, down = false, atMs = 10_000)
        c.onOtherAppCamera(inUse = true)
        now = 20_000
        assertTrue("recording", c.cameraHandedOff)
    }

    @Test
    fun aNewPressWaitsAgain() {
        var now = 0L
        val c = onScreen(HudUiController.Screen.Camera).apply { clock = { now } }
        c.noteKey(132, down = true, atMs = 0)
        c.handOffCamera(byKey = true)
        c.noteKey(132, down = false, atMs = 100)
        c.onHudFocus(false)
        now = 10_000
        c.onOtherAppCamera(inUse = false)
        assertTrue("rear view on top", c.cameraHandedOff)
        c.noteKey(132, down = true, atMs = 10_000)
        c.handOffCamera(byKey = true)
        c.noteKey(132, down = false, atMs = 10_100)
        c.onHudFocus(true)
        assertTrue("the new press has not settled", c.cameraHandedOff)
    }

    @Test
    fun ourOwnKeysAreNotCameraPresses() {
        val c = onScreen(HudUiController.Screen.Camera)
        c.noteKey(KeyEvent.KEYCODE_DPAD_UP, down = true, atMs = 0)
        c.noteKey(KeyEvent.KEYCODE_DPAD_UP, down = false, atMs = 900)
        c.handOffCamera(byKey = true)
        assertTrue(c.cameraDiag, "presses none" in c.cameraDiag)
    }

    /** Start and stop a clip on the Camera screen, as Josh does. The sound
     *  recordings read [idle] before and after, one more during the clip
     *  (Josh: 2 and 3), unless [micAfter] says otherwise. */
    private fun recordAndStop(
        c: HudUiController,
        idle: Int = 2,
        micAfter: Int = idle,
        set: (Long) -> Unit,
    ) {
        c.onMicCount(idle)
        set(0); c.noteKey(132, down = true, atMs = 0); c.handOffCamera(byKey = true, reason = "key 132")
        set(3_700); c.noteKey(132, down = false, atMs = 3_700)
        c.onMicCount(idle)
        c.onMicCount(idle + 1)
        set(60_000); c.noteKey(132, down = true, atMs = 60_000); c.handOffCamera(byKey = true, reason = "key 132")
        set(62_000); c.noteKey(132, down = false, atMs = 62_000)
        c.onMicCount(micAfter)
    }

    /** The camera watch reports each second for [ms] that cameras stay open. */
    private fun camerasStayOpen(c: HudUiController, from: Long, ms: Long, set: (Long) -> Unit) {
        for (t in from..from + ms step 500L) {
            set(t)
            c.onOtherAppCamera(inUse = true)
        }
    }

    @Test
    fun joshsGreyLineAfterTheStopBringsThePictureBack() {
        // 10fed186a after the stop: "presses 2, last held 1527 ms, button
        // seen, other app has camera, HUD in front, recorder off, open
        // cameras [0, 1], mic 2". Every rule held but "all cameras free".
        var now = 0L
        val c = onScreen(HudUiController.Screen.Camera).apply { clock = { now } }
        recordAndStop(c) { now = it }
        assertTrue("not before the button settles", c.cameraHandedOff)
        camerasStayOpen(c, 62_000, HudUiController.BUTTON_SETTLE_MS) { now = it }
        assertFalse(c.cameraHandedOff)
        assertTrue(c.cameraTakeBack)
        assertTrue(c.cameraDiag, "clip ended yes" in c.cameraDiag)
    }

    @Test
    fun soundStillAtTheClipLevelKeepsThePictureOff() {
        // The hold reads as a stop but the recorder still records sound:
        // the HUD's count is off, so a clip may run. Leave it to UP.
        var now = 0L
        val c = onScreen(HudUiController.Screen.Camera).apply { clock = { now } }
        recordAndStop(c, micAfter = 3) { now = it }
        assertFalse(c.cameraRecording)
        camerasStayOpen(c, 62_000, 30_000) { now = it }
        assertTrue(c.cameraHandedOff)
        assertFalse(c.cameraTakeBack)
        assertTrue(c.cameraDiag, "clip ended no" in c.cameraDiag)
    }

    @Test
    fun aClipStartedWhileTheHudWasBehindIsNotCut() {
        // The rider starts a clip from the MotoEye's own screen: the HUD
        // never sees that hold, takes the stop for a start and the next
        // start for a stop. The sound level says a clip runs.
        var now = 0L
        val c = onScreen(HudUiController.Screen.Camera).apply { clock = { now } }
        c.onMicCount(2)
        c.onMicCount(3) // the unseen clip
        now = 0; c.noteKey(132, down = true, atMs = 0); c.handOffCamera(byKey = true)
        now = 2_000; c.noteKey(132, down = false, atMs = 2_000) // the real stop
        assertTrue("the HUD's count is now wrong", c.cameraRecording)
        c.onMicCount(2)
        now = 30_000; c.noteKey(132, down = true, atMs = 30_000); c.handOffCamera(byKey = true)
        now = 32_000; c.noteKey(132, down = false, atMs = 32_000) // a real start
        c.onMicCount(3)
        assertFalse(c.cameraRecording)
        camerasStayOpen(c, 32_000, 30_000) { now = it }
        assertTrue("the new clip keeps its camera", c.cameraHandedOff)
        c.nextScreen()
        c.previousScreen()
        assertFalse("a screen opened later does not take it either", c.cameraTakeBack)
    }

    @Test
    fun withoutASoundCountTheOpenCamerasWaitForUp() {
        var now = 0L
        val c = onScreen(HudUiController.Screen.Camera).apply { clock = { now } }
        recordAndStop(c, idle = -1, micAfter = -1) { now = it }
        camerasStayOpen(c, 62_000, 30_000) { now = it }
        assertTrue(c.cameraHandedOff)
    }

    @Test
    fun aClipRecordedOnAnotherScreenStillCounts() {
        // The sound is counted on every screen: start on the map, stop, then
        // slide to the Camera screen.
        var now = 0L
        val c = HudUiController().apply {
            applyEnabledScreens(listOf("Camera", "Dashboard"))
            clock = { now }
        }
        recordAndStop(c) { now = it }
        now = 90_000
        c.previousScreen()
        assertEquals(HudUiController.Screen.Camera, c.current)
        assertFalse(c.cameraHandedOff)
        assertTrue(c.cameraTakeBack)
    }

    @Test
    fun afterTheStopThePictureComesBackWhileTheMotoEyeKeepsACameraOpen() {
        // Josh on 10fed186a: the picture did not come back after the stop,
        // UP did. The MotoEye keeps camera 1 open while idle (a31dcf18e),
        // so the camera never reads all free.
        var now = 0L
        val c = onScreen(HudUiController.Screen.Camera).apply { clock = { now } }
        recordAndStop(c) { now = it }
        assertFalse(c.cameraRecording)
        for (t in 62_000L..62_000L + HudUiController.BUTTON_SETTLE_MS step 500L) {
            now = t
            c.onOtherAppCamera(inUse = true)
        }
        assertFalse("back after the stop", c.cameraHandedOff)
        assertTrue("opens past the idle MotoEye camera", c.cameraTakeBack)
    }

    @Test
    fun aCameraScreenOpenedAfterTheStopTakesTheCamera() {
        var now = 0L
        val c = HudUiController().apply {
            applyEnabledScreens(listOf("Camera", "Dashboard"))
            clock = { now }
        }
        c.previousScreen()
        recordAndStop(c) { now = it }
        c.nextScreen()
        now = 90_000
        c.previousScreen()
        assertFalse(c.cameraHandedOff)
        assertTrue(c.cameraTakeBack)
    }

    @Test
    fun beforeAnyClipAnOpenCameraStillKeepsThePictureOff() {
        // No stop seen: an open camera may be a clip, so keep the 3c1654f37 rule.
        var now = 0L
        val c = onScreen(HudUiController.Screen.Camera).apply { clock = { now } }
        c.handOffCamera()
        now = 30_000
        c.onOtherAppCamera(inUse = true)
        assertTrue(c.cameraHandedOff)
    }
}
