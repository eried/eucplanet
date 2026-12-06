package com.eried.eucplanet.ui.navigator

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The shared circular crop: round, see-through outside the circle, the photo inside. */
class CircleCropTest {

    private fun solid(w: Int, h: Int, color: Color) = ImageBitmap(w, h).also {
        Canvas(it).drawRect(Rect(0f, 0f, w.toFloat(), h.toFloat()), Paint().apply { this.color = color })
    }

    @Test
    fun cropIsRoundWithClearCorners() {
        val source = solid(400, 300, Color.Red)
        // As the dialog opens: the photo fit to 360 px wide, zoomed to cover a 120 px circle.
        val out = renderCircleCrop(source, scale = 1f, offsetX = 0f, offsetY = 0f,
            displayBaseW = 360f, circleRadiusPx = 120f, outputSize = 64)
        assertEquals(64, out.width)
        assertEquals(64, out.height)
        val px = out.toPixelMap()
        assertTrue(px[0, 0].alpha < 0.05f, "corner should be clear, was ${px[0, 0]}")
        assertTrue(px[63, 63].alpha < 0.05f, "corner should be clear, was ${px[63, 63]}")
        val centre = px[32, 32]
        assertTrue(centre.alpha > 0.95f && centre.red > 0.9f && centre.green < 0.1f, "centre should be the photo, was $centre")
    }

    @Test
    fun pngComesOutAsPng() {
        val png = solid(8, 8, Color.Blue).encodePng()
        // The PNG signature.
        assertEquals(listOf(0x89, 0x50, 0x4E, 0x47), png.take(4).map { it.toInt() and 0xFF })
        assertTrue(solid(8, 8, Color.Blue).toBase64DataUrl().startsWith("data:image/png;base64,iVBOR"))
    }
}
