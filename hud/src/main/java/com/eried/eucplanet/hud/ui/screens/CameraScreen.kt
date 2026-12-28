package com.eried.eucplanet.hud.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraState
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.eried.eucplanet.hud.R
import com.eried.eucplanet.hud.protocol.HudDebug
import com.eried.eucplanet.hud.protocol.HudState
import com.eried.eucplanet.hud.ui.HudUnits
import com.eried.eucplanet.hud.ui.parseHexColor
import kotlinx.coroutines.delay

/**
 * Rear-camera screen. Live preview from the HUD's rear camera with a small
 * speed readout pinned bottom-right.
 *
 * The HUD's rear camera is exposed through the standard camera2 HAL on every
 * E6-class device we've seen, so we use CameraX. UP and DOWN zoom; OK
 * switches them to camera setup, where UP steps through the cameras and DOWN
 * turns the picture. If the device doesn't expose a camera (e.g. an emulator
 * during development), we show a static "unavailable" placeholder rather
 * than crash, the rider can switch screens with LEFT/RIGHT regardless.
 */
@Composable
fun CameraScreen(
    hud: HudState,
    cameraIndex: Int = 0,
    rotation: Int = 270,
    zoom: Float = 1f,
    setup: Boolean = false,
    onCamerasFound: (Int) -> Unit = {},
    cameraHandedOff: Boolean = false,
    cameraTakeBack: Boolean = false,
    cameraRecording: Boolean = false,
    cameraDiag: String = "",
    onCameraTaken: () -> Unit = {},
    onOtherAppCamera: (Boolean) -> Unit = {},
) {
    val accent = parseHexColor(hud.accentArgb)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        RearCameraPreview(
            Modifier.fillMaxSize(),
            cameraIndex = cameraIndex,
            rotation = rotation,
            zoom = zoom,
            setup = setup,
            onCamerasFound = onCamerasFound,
            handedOff = cameraHandedOff,
            takeBack = cameraTakeBack,
            recording = cameraRecording,
            diag = cameraDiag,
            onCameraTaken = onCameraTaken,
            onOtherAppCamera = onOtherAppCamera
        )

        // Zoom (bottom-left), where the map shows its own. Nothing at the
        // whole picture, and the setup line takes the corner while it is up.
        if (zoom > 1f && !setup && !cameraHandedOff) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
                    .background(Color(0xAA000000))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(zoomLabel(zoom), color = Color.White, fontSize = 14.sp)
            }
        }

        // Speed overlay (bottom-right). Same unit code as the dashboard.
        val displaySpeed = HudUnits.speed(hud.speedKmh, hud.unitSpeed)
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp)
                .background(Color(0xAA000000))
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Text(
                text = "%.0f %s".format(displaySpeed, HudUnits.speedSuffix(hud.unitSpeed)),
                color = accent,
                fontSize = 36.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * Just the rear-camera Preview surface, no overlays. Shared by both the
 * standalone [CameraScreen] and the camera-backed Custom overlay screen
 * (see HudApp). Falls back to a centered text placeholder if the camera
 * permission was denied or no camera is available.
 *
 * [cameraIndex] picks from the device's cameras, back ones first, wrapping at
 * the count; a new index rebinds. [rotation] turns the picture clockwise.
 * [zoom] is 1 for the whole picture (see [splitZoom]). [setup] shows the line
 * that says UP and DOWN now pick the camera and turn it.
 * [onCamerasFound] hears how many cameras there are once the provider is up.
 * [takeBack] opens the camera even while another app holds it (UP).
 * [recording] says the MotoEye recorder runs, for the message.
 * [onCameraTaken] hears that another app has the camera open.
 * [onOtherAppCamera] hears, while handed off, whether other apps hold a camera.
 */
@Composable
fun RearCameraPreview(
    modifier: Modifier = Modifier,
    cameraIndex: Int = 0,
    rotation: Int = 270,
    zoom: Float = 1f,
    setup: Boolean = false,
    onCamerasFound: (Int) -> Unit = {},
    handedOff: Boolean = false,
    takeBack: Boolean = false,
    recording: Boolean = false,
    diag: String = "",
    onCameraTaken: () -> Unit = {},
    onOtherAppCamera: (Boolean) -> Unit = {},
) {
    // The camera the preview last opened, for the grey test line.
    var ourCameraId by remember { mutableStateOf<String?>(null) }
    var openIds by remember { mutableStateOf(emptySet<String>()) }
    // Another app already had the camera when the screen opened, so the
    // message says it is in use rather than freed for the recorder.
    var busyAtOpen by remember { mutableStateOf(false) }
    LaunchedEffect(handedOff) { if (!handedOff) busyAtOpen = false }
    // Handed to the MotoEye recorder: the live preview leaves composition,
    // and with it its camera (see LiveCameraPreview's DisposableEffect).
    if (handedOff) {
        val ctx = LocalContext.current
        OtherAppCameraWatch({ openIds = it }, onOtherAppCamera)
        Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = ctx.getString(
                        when {
                            recording -> R.string.hud_camera_recording
                            busyAtOpen -> R.string.hud_camera_in_use
                            else -> R.string.hud_camera_handed_off
                        }
                    ),
                    color = Color.White.copy(alpha = 0.7f)
                )
                // Test builds: what keeps the picture off, for a tester's photo.
                if (diag.isNotEmpty()) {
                    Text(
                        text = "$diag, open cameras ${openIds.sorted()}, ours ${ourCameraId ?: "unknown"}",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 8.dp, start = 24.dp, end = 24.dp)
                    )
                }
            }
        }
    } else {
        LiveCameraPreview(
            modifier, cameraIndex, rotation, zoom, setup, takeBack, onCamerasFound, onCameraTaken,
            onCameraBusy = { id ->
                if (id != null) ourCameraId = id
                busyAtOpen = true
                onCameraTaken()
            }
        ) { ourCameraId = it }
    }
}

@OptIn(ExperimentalCamera2Interop::class)
@Composable
private fun LiveCameraPreview(
    modifier: Modifier,
    cameraIndex: Int,
    rotation: Int,
    zoom: Float,
    setup: Boolean,
    takeBack: Boolean,
    onCamerasFound: (Int) -> Unit,
    onCameraTaken: () -> Unit,
    onCameraBusy: (String?) -> Unit,
    onCameraOpened: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hasPermission = ContextCompat.checkSelfPermission(
        ctx, Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED
    var cameraReady by remember { mutableStateOf(false) }
    var cameraFailed by remember { mutableStateOf(false) }
    // The camera index we last kicked off a bind for -- prevents the
    // AndroidView update callback (which fires on every recomposition)
    // from launching another bindToLifecycle in the same composable
    // instance. Without this, the slide transition between screens
    // re-runs the camera init dozens of times per second and produces a
    // flood of CameraValidator: Camera LensFacing verification failed
    // errors that pegs the main thread and triggers an ANR. Only a new
    // [cameraIndex] (the rider pressed UP) binds again.
    var boundIndex by remember { mutableStateOf<Int?>(null) }
    val binding = remember { CameraBinding() }
    // Hand the camera back the moment this screen goes away. Bound to the
    // activity's lifecycle it stayed ours on every other screen, and the
    // MotoEye's own recorder could not start while the HUD app was open.
    DisposableEffect(Unit) {
        onDispose { binding.release() }
    }
    // How far the camera on screen zooms by itself; the picture is scaled
    // up for the rest (see [splitZoom]).
    var lensMaxZoom by remember { mutableStateOf(1f) }
    // Glide from one stop to the next, as the map does: a jump of half the
    // picture reads as a cut to another camera.
    val animatedZoom by androidx.compose.animation.core.animateFloatAsState(
        targetValue = zoom,
        animationSpec = androidx.compose.animation.core.tween(durationMillis = 300),
        label = "hud-camera-zoom"
    )
    val (lensZoom, pictureScale) = splitZoom(animatedZoom, lensMaxZoom)
    // Again after every bind: a camera opens at its whole picture.
    LaunchedEffect(lensZoom, cameraReady) {
        if (cameraReady) binding.zoomTo(lensZoom)
    }

    Box(modifier = modifier) {
        if (hasPermission && !cameraFailed) {
            // Rotation goes through a Compose graphicsLayer wrapping the
            // PreviewView, NOT through view.rotation. We swept the four
            // techniques on a real MotoEye E6 (camera-rotation-debug
            // branch) and PreviewView's internal transformation reapplies
            // itself on every frame, overriding any view-level rotation
            // we set inside the AndroidView. The compose layer sits
            // OUTSIDE PreviewView's reach so the 270° fix actually holds.
            //
            // Settings the rider confirmed work:
            //   technique = Compose graphicsLayer  (this Box's rotationZ)
            //   angle     = 270° (the default; DOWN turns it for other models)
            //   scale     = PreviewView.ScaleType.FILL_CENTER
            //   mirror    = none
            //
            // We still set ImplementationMode.COMPATIBLE because the
            // default SurfaceView path composites via SurfaceFlinger and
            // ignores graphicsLayer transforms entirely.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        rotationZ = rotation.toFloat()
                        scaleX = pictureScale
                        scaleY = pictureScale
                    }
            ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c ->
                    PreviewView(c).also { view ->
                        view.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        view.scaleType = PreviewView.ScaleType.FILL_CENTER
                    }
                },
                update = { view ->
                    if (boundIndex != cameraIndex) {
                        boundIndex = cameraIndex
                        cameraReady = false
                        val providerFuture = ProcessCameraProvider.getInstance(view.context)
                        providerFuture.addListener({
                            try {
                                // Slid past before the camera was ready.
                                if (binding.released) return@addListener
                                val provider = providerFuture.get()
                                val cameras = orderedCameras(provider.availableCameraInfos)
                                onCamerasFound(cameras.size)
                                val firstId = cameras.getOrNull(cameraIndex % cameras.size.coerceAtLeast(1))
                                    ?.let { runCatching { Camera2CameraInfo.from(it).cameraId }.getOrNull() }
                                // The MotoEye recorder may already be running,
                                // on this camera or another. Opening any camera
                                // from the app in front can take it from the
                                // recorder and stop the clip, so leave it alone.
                                whenCameraFree(view.context, check = !takeBack, onBusy = {
                                    if (!binding.released) onCameraBusy(firstId)
                                }) bind@{
                                    if (binding.released) return@bind
                                    val preview = Preview.Builder().build().also {
                                        it.surfaceProvider = view.surfaceProvider
                                    }
                                    provider.unbindAll()
                                    // Start at the rider's pick and fall through
                                    // the rest, so a camera that will not open
                                    // still leaves a picture.
                                    val selectors = if (cameras.isEmpty()) {
                                        listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA)
                                    } else {
                                        val start = cameraIndex % cameras.size
                                        cameras.indices.map { i ->
                                            val info = cameras[(start + i) % cameras.size]
                                            CameraSelector.Builder()
                                                .addCameraFilter { _ -> listOf(info) }
                                                .build()
                                        }
                                    }
                                    var bound = false
                                    for (sel in selectors) {
                                        try {
                                            val camera = provider.bindToLifecycle(lifecycleOwner, sel, preview)
                                            binding.hold(provider, preview, camera)
                                            lensMaxZoom = lensZoomCap(camera.cameraInfo.zoomState.value?.maxZoomRatio)
                                            runCatching { Camera2CameraInfo.from(camera.cameraInfo).cameraId }
                                                .getOrNull()?.let(onCameraOpened)
                                            // The MotoEye recorder already has
                                            // the camera: let it keep it, rather
                                            // than open it the moment it stops
                                            // and block its next start.
                                            val boundAt = SystemClock.uptimeMillis()
                                            binding.watch(camera, lifecycleOwner) { st ->
                                                if (takenByAnotherApp(st.error?.code, SystemClock.uptimeMillis() - boundAt)) {
                                                    onCameraTaken()
                                                }
                                            }
                                            bound = true
                                            break
                                        } catch (_: Throwable) {
                                            // try next
                                        }
                                    }
                                    if (bound) cameraReady = true
                                    else cameraFailed = true
                                }
                            } catch (_: Throwable) {
                                cameraFailed = true
                            }
                        }, ContextCompat.getMainExecutor(view.context))
                    }
                }
            )
            }
            // Loading state: the PreviewView mounts black and stays
            // black until the camera surface delivers its first frame.
            // [cameraReady] flips only once bindToLifecycle returns
            // successfully -- there's still a perceptible gap between
            // that and the first preview frame, but tracking the bind
            // result is the closest signal we have without subscribing
            // to CameraInfo.cameraState. Without an indicator the rider
            // sees a black void on the Camera screen and a black-bleed
            // through on the Custom + camera screen, both of which
            // read as "broken" rather than "starting up."
            if (!cameraReady) {
                CameraLoadingBadge(modifier = Modifier.align(Alignment.Center))
            }
        } else {
            val msg = when {
                !hasPermission -> ctx.getString(R.string.hud_camera_permission_denied)
                else -> ctx.getString(R.string.hud_camera_unavailable)
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = msg, color = Color.White.copy(alpha = 0.7f))
            }
        }
        // Camera setup stays on screen while it lasts: the guide fades, and
        // UP would then step to another camera where the rider expects zoom.
        if (setup) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
                    .background(Color(0xAA000000))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(ctx.getString(R.string.hud_camera_setup), color = Color.White, fontSize = 14.sp)
            }
        }
    }
}

/**
 * A zoom as the part the camera does itself and the part left to scaling the
 * picture up, in that order. The camera's own zoom keeps the detail of its
 * sensor, so it goes first, up to [lensMax]. A camera that cannot zoom (1,
 * as an external rear camera may report) leaves it all to the picture.
 */
internal fun splitZoom(zoom: Float, lensMax: Float): Pair<Float, Float> {
    val wanted = if (zoom.isNaN()) 1f else zoom.coerceAtLeast(1f)
    val max = if (lensMax.isNaN()) 1f else lensMax.coerceAtLeast(1f)
    val lens = wanted.coerceAtMost(max)
    return lens to wanted / lens
}

/** How far a camera reporting [reported] may zoom by itself. Test harness:
 *  `setprop debug.eucplanet.hud.lenszoom 1` makes the emulator's camera one
 *  that cannot zoom, to see the picture scaled up instead. */
private fun lensZoomCap(reported: Float?): Float {
    val max = reported ?: 1f
    val cap = HudDebug.read("debug.eucplanet.hud.lenszoom")?.toFloatOrNull() ?: return max
    return minOf(max, cap)
}

/** The zoom as the rider reads it: 2x, 1.5x. */
internal fun zoomLabel(zoom: Float): String =
    if (zoom % 1f == 0f) "${zoom.toInt()}x" else String.format(java.util.Locale.US, "%.1fx", zoom)

/** The device's cameras, back-facing first, then front, then the rest: the
 *  order the rider steps through with UP. Index 0 is the camera the HUD
 *  always opened before the choice existed. */
private fun orderedCameras(infos: List<CameraInfo>): List<CameraInfo> =
    infos.sortedBy {
        when (it.lensFacing) {
            CameraSelector.LENS_FACING_BACK -> 0
            CameraSelector.LENS_FACING_FRONT -> 1
            else -> 2
        }
    }

/** Whether another app keeps the preview from coming back: it holds any
 *  camera, not only the one the preview uses. The MotoEye recorder can run
 *  on a camera the preview does not use, and the HUD opening its own camera
 *  then still stops the clip: the app in front wins the camera hardware, and
 *  a HUD unit cannot run the recorder's cameras and ours at once (Josh, Dec
 *  2026: clips stopped after 2 to 20 s while the Camera screen was up). */
internal fun otherAppBusy(open: Set<String>): Boolean = open.isNotEmpty()

/**
 * Reports whether another app holds any camera while the preview holds
 * none, so the preview can come back once the MotoEye lets go of all. Starts listening a moment after the hand-off, when our own
 * camera has closed, and reports "free" only after it has stayed free for
 * a moment: a recorder stop and the next start, or a switch between
 * cameras, should not flash the preview. [onOpenIds] hears every open camera.
 */
@Composable
private fun OtherAppCameraWatch(
    onOpenIds: (Set<String>) -> Unit,
    onOtherAppCamera: (Boolean) -> Unit,
) {
    val ctx = LocalContext.current
    var busy by remember { mutableStateOf<Boolean?>(null) }
    DisposableEffect(Unit) {
        val mgr = ctx.getSystemService(CameraManager::class.java)
        val handler = Handler(Looper.getMainLooper())
        val open = mutableSetOf<String>()
        val callback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(cameraId: String) {
                open -= cameraId
                onOpenIds(open.toSet())
                busy = otherAppBusy(open)
            }

            override fun onCameraUnavailable(cameraId: String) {
                open += cameraId
                onOpenIds(open.toSet())
                busy = otherAppBusy(open)
            }
        }
        var registered = false
        val start = Runnable {
            if (mgr != null) registered = runCatching { mgr.registerAvailabilityCallback(callback, handler) }.isSuccess
        }
        handler.postDelayed(start, OWN_CLOSE_MS)
        onDispose {
            handler.removeCallbacks(start)
            if (registered) runCatching { mgr?.unregisterAvailabilityCallback(callback) }
        }
    }
    LaunchedEffect(busy) {
        when (busy) {
            // Again each second too: after a stop hold the controller
            // comes back even while the idle MotoEye holds a camera.
            true -> while (true) {
                onOtherAppCamera(true)
                delay(1_000)
            }
            false -> {
                delay(FREE_SETTLE_MS)
                // Again each second: the controller may still be waiting
                // for the camera button to settle.
                while (true) {
                    onOtherAppCamera(false)
                    delay(1_000)
                }
            }
            null -> Unit
        }
    }
}

private const val OWN_CLOSE_MS = 1_500L
private const val FREE_SETTLE_MS = 1_500L

/** Whether this app has a preview up, or let one go a moment ago: its own
 *  camera then shows as taken, which says nothing about the recorder. */
private object OwnCamera {
    var holders = 0
    var releasedAt = -OWN_CLOSE_MS
}

/**
 * Runs [onFree] unless another app holds any camera; then [onBusy]. No
 * [check] (the rider asked for the camera) skips it. A
 * preview this app has up, or is still closing, owns the camera itself,
 * so the check waits for it to close or skips when one is still up.
 */
private fun whenCameraFree(ctx: Context, check: Boolean, onBusy: () -> Unit, onFree: () -> Unit) {
    val mgr = ctx.getSystemService(CameraManager::class.java)
    if (!check || mgr == null || OwnCamera.holders > 0) {
        onFree()
        return
    }
    val handler = Handler(Looper.getMainLooper())
    val closing = (OwnCamera.releasedAt + OWN_CLOSE_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
    handler.postDelayed({
        if (OwnCamera.holders > 0) {
            onFree()
            return@postDelayed
        }
        val taken = mutableSetOf<String>()
        val callback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(cameraId: String) { taken -= cameraId }
            override fun onCameraUnavailable(cameraId: String) { taken += cameraId }
        }
        // Registering reports every camera's current state at once.
        if (runCatching { mgr.registerAvailabilityCallback(callback, handler) }.isFailure) {
            onFree()
            return@postDelayed
        }
        handler.postDelayed({
            runCatching { mgr.unregisterAvailabilityCallback(callback) }
            if (otherAppBusy(taken)) onBusy() else onFree()
        }, FREE_CHECK_MS)
    }, closing)
}

private const val FREE_CHECK_MS = 300L

/** True when a camera error means another app holds the camera. Too many
 *  cameras open also shows up for a moment while UP switches ours, so that
 *  one only counts once the bind has settled. */
internal fun takenByAnotherApp(code: Int?, sinceBindMs: Long): Boolean = when (code) {
    CameraState.ERROR_CAMERA_IN_USE -> true
    CameraState.ERROR_MAX_CAMERAS_IN_USE -> sinceBindMs >= SETTLE_MS
    else -> false
}

private const val SETTLE_MS = 2_000L

/** The preview one [RearCameraPreview] bound, so leaving that screen unbinds
 *  only its own use case: sliding from Camera straight to Custom + camera
 *  must not drop the camera the incoming screen just bound. */
private class CameraBinding {
    var released = false
        private set
    private var provider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var camera: Camera? = null
    private var state: LiveData<CameraState>? = null
    private var observer: Observer<CameraState>? = null
    private var counted = false

    fun hold(provider: ProcessCameraProvider, preview: Preview, camera: Camera) {
        this.provider = provider
        this.preview = preview
        this.camera = camera
        if (!counted) {
            counted = true
            OwnCamera.holders++
        }
    }

    /** Follow [camera]'s state until release; one watch at a time. */
    fun watch(camera: Camera, owner: LifecycleOwner, onState: (CameraState) -> Unit) {
        unwatch()
        val o = Observer<CameraState> { if (!released) onState(it) }
        camera.cameraInfo.cameraState.observe(owner, o)
        state = camera.cameraInfo.cameraState
        observer = o
    }

    /** Ask the camera for its own zoom; one that cannot simply stays put. */
    fun zoomTo(ratio: Float) {
        if (released) return
        runCatching { camera?.cameraControl?.setZoomRatio(ratio) }
    }

    private fun unwatch() {
        observer?.let { o -> state?.removeObserver(o) }
        state = null
        observer = null
    }

    fun release() {
        released = true
        if (counted) {
            counted = false
            OwnCamera.holders--
            OwnCamera.releasedAt = SystemClock.uptimeMillis()
        }
        unwatch()
        camera = null
        val p = preview ?: return
        runCatching { provider?.unbind(p) }
        provider = null
        preview = null
    }
}

/** Chrome-matched "starting camera" indicator shown over an empty
 *  PreviewView until the first frame arrives. Same fill and
 *  type as the disconnect badge in HudApp so the HUD feels consistent
 *  across status surfaces. */
@Composable
private fun CameraLoadingBadge(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    Row(
        modifier = modifier
            .clip(RectangleShape)
            .background(Color(0xE6111111))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            color = Color.White.copy(alpha = 0.85f),
            strokeWidth = 2.dp
        )
        Text(
            text = ctx.getString(R.string.hud_camera_loading),
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
