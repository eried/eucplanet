package com.eried.eucplanet.app

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.ui.pip.PipFace
import com.eried.eucplanet.ui.theme.EucPlanetTheme
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ImageInfo
import platform.Foundation.NSData
import platform.Foundation.create

/**
 * Apple's picture-in-picture, written in Swift (iosApp/PipBridge.swift):
 * a sample buffer layer that the controller floats over other apps.
 */
interface IosPipBridge {
    /** The phone can float a window (every iPhone on iOS 15 or later). */
    fun supported(): Boolean

    /** Floats the window by itself when the rider leaves the app, or not. */
    fun setAutomatic(on: Boolean)

    /** One frame: [bgra] is [height] rows of [rowBytes], premultiplied BGRA. */
    fun show(bgra: NSData, width: Int, height: Int, rowBytes: Int)
}

/**
 * The iPhone's picture-in-picture, Android's PIP window (MainActivity
 * onUserLeaveHint): with the rider's PIP mode on, leaving the app floats the
 * shared face (PipFace) over other apps, the same two faces and the same
 * wide shape as Android.
 *
 * iOS floats only video, so the face is drawn offscreen with Compose
 * ([ImageComposeScene], as the Overlay Studio's export) into frames for the
 * bridge: one a second while the app is in front, so there is a picture to
 * float when the rider leaves, and five a second while it floats. Nothing is
 * drawn with the mode off or the app in the background without the window.
 * The Overlay Studio holds it off ([suppressed]), as PipHost.suppressPip does
 * on Android: floating would drop its camera and recording.
 */
@OptIn(ExperimentalForeignApi::class)
object IosPip {
    private const val TAG = "IosPip"

    /** The frame, 16:9 as Android's window, drawn at twice its layout size. */
    private const val WIDTH = 640
    private const val HEIGHT = 360
    private const val DENSITY = 2f

    private const val FLOATING_FRAME_MS = 200L
    private const val READY_FRAME_MS = 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _bridge = MutableStateFlow<IosPipBridge?>(null)
    var bridge: IosPipBridge?
        get() = _bridge.value
        set(value) { _bridge.value = value }

    private val _floating = MutableStateFlow(false)
    /** True while the window floats over other apps. */
    val floating: StateFlow<Boolean> = _floating.asStateFlow()

    /** Set while the Overlay Studio is on screen. */
    val suppressed = MutableStateFlow(false)

    private var started = false

    /** The bridge tells: the window started floating, or went. */
    fun onFloating(active: Boolean) {
        Log.i(TAG, if (active) "floating" else "back in the app")
        _floating.value = active
    }

    fun start() {
        if (started) return
        started = true
        scope.launch {
            val mode = IosAppGraph.settings.settings.filterNotNull()
            combine(_bridge, mode, IosForeground.visible, _floating, suppressed) { b, s, visible, floating, held ->
                val on = b != null && b.supported() && s.pipMode != "OFF" && !held
                Triple(on, visible, floating)
            }.distinctUntilChanged().collectLatest { (on, visible, floating) ->
                val b = bridge ?: return@collectLatest
                if (on) IosAudioSession.playbackCategoryWhileIdle()
                b.setAutomatic(on)
                if (!(on || floating) || !(visible || floating)) return@collectLatest
                draw(b, if (floating) FLOATING_FRAME_MS else READY_FRAME_MS)
            }
        }
    }

    /** Draws the face into frames for [b] until cancelled. */
    private suspend fun draw(b: IosPipBridge, everyMs: Long) {
        val settings = mutableStateOf(IosAppGraph.settings.currentOrLoad())
        val data = mutableStateOf(IosAppGraph.wheel.wheelData.value)
        val connected = mutableStateOf(false)
        // Read every frame, so a theme change reaches the window too.
        val colors = mutableStateOf(IosAppGraph.theme.activeColors.value)
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(DENSITY)) {
            EucPlanetTheme(colors = colors.value) {
                PipFace(settings = settings.value, data = data.value, connected = connected.value)
            }
        }
        val bitmap = Bitmap().apply {
            allocPixels(ImageInfo.makeN32(WIDTH, HEIGHT, ColorAlphaType.PREMUL))
        }
        try {
            var frame = 0L
            while (true) {
                settings.value = IosAppGraph.settings.currentOrLoad()
                data.value = IosAppGraph.wheel.wheelData.value
                connected.value = IosAppGraph.link.connectionState.value == ConnectionState.CONNECTED
                colors.value = IosAppGraph.theme.activeColors.value
                val image = scene.render(frame++ * everyMs * 1_000_000L)
                if (image.readPixels(bitmap, 0, 0)) {
                    val bytes = bitmap.readPixels() ?: ByteArray(0)
                    if (bytes.isNotEmpty()) b.show(bytes.toNSData(), WIDTH, HEIGHT, bitmap.rowBytes)
                }
                image.close()
                delay(everyMs)
            }
        } finally {
            scene.close()
            bitmap.close()
        }
    }

    private fun ByteArray.toNSData(): NSData = usePinned {
        NSData.create(bytes = it.addressOf(0), length = size.toULong())
    }
}
