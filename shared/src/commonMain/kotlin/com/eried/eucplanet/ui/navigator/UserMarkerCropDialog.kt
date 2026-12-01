package com.eried.eucplanet.ui.navigator

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.eried.eucplanet.resources.Res
import com.eried.eucplanet.resources.action_apply
import com.eried.eucplanet.resources.action_cancel
import com.eried.eucplanet.ui.theme.appColors
import org.jetbrains.compose.resources.stringResource
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.max

/**
 * Crop / zoom / position dialog used by the rider to turn a picked photo
 * into a small circular avatar for their map marker. The visual model is
 * "the round head of the marker stays put in the centre of the screen, the
 * rider drags / pinches the photo behind it until the part they want is
 * inside the circle". A dimmed overlay with a transparent hole shows the
 * crop region, and `Apply` renders the visible disk to a square bitmap of
 * `outputSize` px which the caller saves.
 *
 * Constraints we enforce while the user pans / pinches:
 *   * The image must always cover the crop circle, we never let the rider
 *     pan an edge into the circle or zoom out below the cover threshold,
 *     because a marker with a transparent wedge is just weird.
 *   * The minimum scale auto-adjusts so an image of any aspect ratio can
 *     cover the circle: `minScale = max(diameter / srcW, diameter / srcH)`.
 *   * Pan is clamped so the smaller-dimension edge never enters the circle.
 *
 * No external dependencies. Output is an ImageBitmap with a circular alpha
 * mask already burned in; the caller encodes it ([toPngBase64], [toBase64DataUrl]).
 * Shared by both phones: each host only picks and downsamples the photo.
 */
@Composable
fun UserMarkerCropDialog(
    source: ImageBitmap,
    onCancel: () -> Unit,
    onApply: (ImageBitmap) -> Unit,
    /** Output PNG size in px. Nav marker uses 64; the eucstats avatar uses a
     *  larger value so its preview isn't an upscaled, pixelated 64px image. */
    outputSize: Int = 64,
) {
    // Crop circle radius on screen: fixed 120 dp.
    val density = LocalDensity.current
    val circleRadiusDp = 120.dp
    val circleRadiusPx = with(density) { circleRadiusDp.toPx() }

    // Display size for the picked image: shrink-fit into the visible area
    // by the LONGER dimension, so the rider sees the whole photo at a sane
    // starting size and zooms IN from there.
    val displayBaseW: Float
    val displayBaseH: Float
    run {
        // Use a generous reference width, actual position math uses
        // current center / scale, not these base values directly.
        val refMaxW = with(density) { 360.dp.toPx() }
        val refMaxH = with(density) { 480.dp.toPx() }
        val srcW = source.width.toFloat()
        val srcH = source.height.toFloat()
        val fitScale = minOf(refMaxW / srcW, refMaxH / srcH)
        displayBaseW = srcW * fitScale
        displayBaseH = srcH * fitScale
    }

    // Smallest scale that still covers the circle, see class doc.
    val minScale = remember(source) {
        max(
            (circleRadiusPx * 2f) / displayBaseW,
            (circleRadiusPx * 2f) / displayBaseH
        ).coerceAtLeast(1f)
    }

    // Current zoom (1.0 = displayBaseW × displayBaseH) and pan offset, in
    // *screen px*, relative to the centre of the dialog box.
    var scale by remember { mutableFloatStateOf(minScale) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    // Clamp pan so the image's smaller edge never enters the crop circle.
    // When the photo is at minScale it just exactly covers the circle, so
    // (halfW - circleRadiusPx) is mathematically 0 but float precision can
    // make it infinitesimally negative -- which then turns coerceIn into
    // coerceIn(+1e-5, -1e-5) and throws IllegalArgumentException, killing
    // the gesture coroutine mid-drag and freezing the dialog. Floor each
    // limit to 0 so the range is always valid.
    fun clampPan() {
        val halfW = displayBaseW * scale / 2f
        val halfH = displayBaseH * scale / 2f
        val limX = (halfW - circleRadiusPx).coerceAtLeast(0f)
        val limY = (halfH - circleRadiusPx).coerceAtLeast(0f)
        offsetX = offsetX.coerceIn(-limX, limX)
        offsetY = offsetY.coerceIn(-limY, limY)
    }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false
        )
    ) {
        // Full-screen layout: the dim and the punch-out circle now cover the
        // entire screen, the image sits behind the dim and is freely panned
        // / pinched, and the Cancel / Apply buttons are anchored at the
        // centre of the screen and offset down by exactly the circle radius
        // so they always land just below the visible crop circle. Using
        // absolute positioning here so the buttons can never be clipped off
        // the bottom of the dialog window (the Column / weight version
        // could end up off-screen on some screen sizes).
        Box(modifier = Modifier.fillMaxSize()) {
            // The image, drawn FIRST so the dim overlay covers it.
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = source,
                    contentDescription = null,
                    modifier = Modifier
                        .size(
                            with(density) { displayBaseW.toDp() },
                            with(density) { displayBaseH.toDp() }
                        )
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offsetX
                            translationY = offsetY
                        }
                )
            }
            // Dim overlay covering the WHOLE screen with a transparent
            // circular hole at the centre. Compositing offscreen so the
            // DstOut blend only erases inside this layer (the screen below
            // stays opaque). The pointer-input sits on this layer so pan /
            // pinch gestures land anywhere on the dim area.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawRect(Color.Black.copy(alpha = 0.7f))
                        drawCircle(
                            color = Color.Black,
                            radius = circleRadiusPx,
                            blendMode = BlendMode.DstOut
                        )
                    }
                    .pointerInput(source) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceAtLeast(minScale)
                            offsetX += pan.x
                            offsetY += pan.y
                            clampPan()
                        }
                    }
            )
            // Buttons anchored at the centre and offset down by the circle
            // radius + a small gap, so they sit JUST BELOW the visible crop
            // circle on every screen size.
            // Solid-filled buttons so they read clearly against any
            // underlying photo. The old translucent text buttons could
            // blend with bright / busy crops.
            Row(
                modifier = Modifier
                    .align(Alignment.Center)
                    .offset(y = circleRadiusDp + 28.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                androidx.compose.material3.Button(
                    onClick = onCancel,
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.appColors.surfaceVariant,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(Res.string.action_cancel))
                }
                androidx.compose.material3.Button(
                    onClick = {
                        val out = renderCircleCrop(
                            source, scale, offsetX, offsetY,
                            displayBaseW, circleRadiusPx, outputSize
                        )
                        onApply(out)
                    },
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(Res.string.action_apply))
                }
            }
        }
    }
}

/**
 * Renders the circular region the rider chose, [outputSize] px square, with
 * the alpha mask already burned in so the marker JS can drop the image
 * straight into a CSS background without further compositing.
 *
 * Math: a source pixel at (sx, sy) shows at
 *
 *     screenX = displayCenterX + (sx - srcW/2) * displayScale * scale + offsetX
 *
 * where displayScale = displayBaseW / srcW. Inverting it for the centre of the
 * crop circle gives the source coordinates of the disc to copy out.
 */
internal fun renderCircleCrop(
    source: ImageBitmap,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
    displayBaseW: Float,
    circleRadiusPx: Float,
    outputSize: Int = 64
): ImageBitmap {
    val srcW = source.width.toFloat()
    val srcH = source.height.toFloat()
    val effectiveScale = displayBaseW / srcW * scale   // screen px per source px now

    // Where the crop circle's centre lands in source coordinates.
    val srcCx = srcW / 2f - offsetX / effectiveScale
    val srcCy = srcH / 2f - offsetY / effectiveScale
    val srcR = circleRadiusPx / effectiveScale

    val left = (srcCx - srcR).toInt().coerceIn(0, source.width - 1)
    val top = (srcCy - srcR).toInt().coerceIn(0, source.height - 1)
    val right = (srcCx + srcR).toInt().coerceIn(left + 1, source.width)
    val bottom = (srcCy + srcR).toInt().coerceIn(top + 1, source.height)

    val output = ImageBitmap(outputSize, outputSize)
    val canvas = Canvas(output)
    canvas.drawImageRect(
        image = source,
        srcOffset = IntOffset(left, top),
        srcSize = IntSize(right - left, bottom - top),
        dstOffset = IntOffset.Zero,
        dstSize = IntSize(outputSize, outputSize),
        paint = Paint().apply { isAntiAlias = true; filterQuality = FilterQuality.High },
    )
    // Everything outside the circle is cleared, with a smooth edge: the square
    // minus the circle (even-odd) drawn with Clear. A DstIn circle alone would
    // only touch the pixels it covers and leave the corners, which is why
    // Android's version once drew a full-size mask.
    val size = outputSize.toFloat()
    val outside = Path().apply {
        fillType = PathFillType.EvenOdd
        addRect(Rect(0f, 0f, size, size))
        addOval(Rect(0f, 0f, size, size))
    }
    canvas.drawPath(outside, Paint().apply {
        isAntiAlias = true
        color = Color.Black
        blendMode = BlendMode.Clear
    })
    return output
}

/** The picture as a PNG, the platform's encoder (Android's Bitmap.compress, Skia on the iPhone). */
expect fun ImageBitmap.encodePng(): ByteArray

/** A base64 PNG with no data-URL prefix, as the leaderboard server takes an avatar. */
@OptIn(ExperimentalEncodingApi::class)
fun ImageBitmap.toPngBase64(): String = Base64.Default.encode(encodePng())

/** A `data:image/png;base64,` URL, as the map JS and NavMarkerStore take the marker photo. */
fun ImageBitmap.toBase64DataUrl(): String = "data:image/png;base64," + toPngBase64()
