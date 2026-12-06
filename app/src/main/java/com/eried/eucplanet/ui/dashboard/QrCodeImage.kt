package com.eried.eucplanet.ui.dashboard

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * The widest QR bitmap we will ever encode, in pixels.
 *
 * A QR is a grid of black and white modules, so past a certain resolution the
 * extra pixels carry nothing: 1024 px is already about 25 px per module for a
 * short URL, sharp on any phone or tablet, and the [Image] scales it up to
 * whatever the layout asked for. Without the cap the size follows the view
 * width, and a landscape phone or a tablet would allocate an ARGB_8888 bitmap
 * plus an IntArray of the same size, roughly 19 MB each at 2186 px, next to the
 * map and the WebView.
 */
const val QR_MAX_PX = 1024

// The on-screen code is the shared QrCodeCanvas on both phones (module for
// module ZXing's, QrEncoderZxingTest). ZXing stays for this bitmap, which the
// route QR card draws into a shared image, and for scanning.

/** The bare code as a bitmap, for drawing into something else (a shared image). */
fun qrBitmap(content: String, size: Int, ecc: ErrorCorrectionLevel = ErrorCorrectionLevel.Q): Bitmap =
    encodeQr(content, size, ecc)

private fun encodeQr(content: String, size: Int, ecc: ErrorCorrectionLevel): Bitmap {
    val side = size.coerceAtLeast(64)
    val hints = mapOf<EncodeHintType, Any>(
        EncodeHintType.ERROR_CORRECTION to ecc,
        EncodeHintType.MARGIN to 0
    )
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, side, side, hints)
    val w = matrix.width
    val h = matrix.height
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        val rowOffset = y * w
        for (x in 0 until w) {
            pixels[rowOffset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
        }
    }
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    bmp.setPixels(pixels, 0, w, 0, 0, w, h)
    return bmp
}
