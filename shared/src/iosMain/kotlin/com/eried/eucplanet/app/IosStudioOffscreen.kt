package com.eried.eucplanet.app

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Density
import com.eried.eucplanet.ui.studio.LocalStudioRender
import com.eried.eucplanet.ui.studio.LocalStudioRotation
import com.eried.eucplanet.ui.studio.StudioElementLayer
import com.eried.eucplanet.ui.studio.StudioOffscreen
import com.eried.eucplanet.ui.studio.StudioRender
import com.eried.eucplanet.ui.studio.StudioViewportLayer
import com.eried.eucplanet.ui.studio.camera.StudioCameraHub
import com.eried.eucplanet.ui.studio.recording.OverlayFrameSpec
import com.eried.eucplanet.ui.theme.AppThemeColors
import com.eried.eucplanet.ui.theme.EucPlanetTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.UIKit.UIScreen

/**
 * Android's StudioOffscreenSession on the iPhone: renders the replay overlay
 * off the display's clock, so an export runs as fast as the phone draws and
 * the rider does not watch it play. The same layers as the on-screen replay
 * (each pane's replay face under the elements) compose in an
 * [ImageComposeScene], which Skia draws straight to an image with its alpha,
 * at the screen's density so the layout matches what the rider designed.
 * Video frames arrive already decoded in each [OverlayFrameSpec].
 */
internal class IosStudioOffscreen private constructor(
    private val scene: ImageComposeScene,
    private val state: MutableState<OverlayFrameSpec>,
    private val produce: (Int) -> OverlayFrameSpec,
) : StudioOffscreen {

    override suspend fun frame(index: Int): ImageBitmap = withContext(Dispatchers.Main) {
        state.value = produce(index)
        scene.render(index.toLong() * FRAME_NANOS).toComposeImageBitmap()
    }

    override suspend fun close() = withContext(Dispatchers.Main) { scene.close() }

    companion object {
        private const val FRAME_NANOS = 16_666_666L

        suspend fun create(
            widthPx: Int,
            heightPx: Int,
            rotation: Int,
            themeColors: AppThemeColors,
            render: StudioRender,
            produce: (Int) -> OverlayFrameSpec,
        ): IosStudioOffscreen = withContext(Dispatchers.Main) {
            val state = mutableStateOf(produce(0))
            // Never opened: replay mode draws each pane's replay face, not a camera.
            val unusedCameraHub = StudioCameraHub()
            val scene = ImageComposeScene(
                width = widthPx,
                height = heightPx,
                density = Density(UIScreen.mainScreen.scale.toFloat()),
            ) {
                EucPlanetTheme(colors = themeColors) {
                    CompositionLocalProvider(
                        LocalStudioRotation provides rotation,
                        LocalStudioRender provides render,
                    ) {
                        val spec = state.value
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            StudioViewportLayer(
                                preset = spec.preset,
                                hub = unusedCameraHub,
                                hasCameraPermission = false,
                                editable = false,
                                replayMode = true,
                                prebuiltVideoFrame = { spec.videoFrames[it] },
                                prebuiltVideoFill = { spec.videoFills[it] },
                                onDividerChange = {},
                                onConfigViewport = {},
                                onConfigDivider = {},
                                onTapEmpty = {},
                                onDoubleTapEmpty = {},
                                onLongPressEmpty = {},
                            )
                            StudioElementLayer(
                                elements = spec.elements,
                                data = spec.data,
                                editable = false,
                                selectedId = null,
                                replayMode = true,
                                snapToGrid = false,
                                onSelect = {},
                                onConfigure = {},
                                onDelete = {},
                                onChange = {},
                            )
                        }
                    }
                }
            }
            // The first composition and layout before the first frame, as Android primes.
            scene.render(0L)
            IosStudioOffscreen(scene, state, produce)
        }
    }
}
