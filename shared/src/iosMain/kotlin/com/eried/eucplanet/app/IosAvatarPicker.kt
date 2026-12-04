package com.eried.eucplanet.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.eried.eucplanet.platform.toByteArray
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIImagePickerController
import platform.UIKit.UIImagePickerControllerDelegateProtocol
import platform.UIKit.UIImagePickerControllerOriginalImage
import platform.UIKit.UIImagePickerControllerSourceType
import platform.UIKit.UINavigationControllerDelegateProtocol
import platform.darwin.NSObject

/**
 * The photo library for the leaderboard picture and the navigator's marker
 * photo. It hands over the whole photo, downsampled as Android's
 * decodeDownsampledBitmap does, and the host shows the shared circular crop
 * (ui/navigator/UserMarkerCropDialog), so both phones crop alike and write
 * the same round PNG.
 */
internal object IosAvatarPicker {
    /** The long edge a picked photo is brought down to, as Android's decode cap. */
    private const val MAX_EDGE_PX = 1024.0

    // UIImagePickerController holds its delegate weakly: the open one lives here.
    private var delegate: Delegate? = null

    fun pickImage(onImage: (ImageBitmap) -> Unit) {
        val top = topViewController() ?: return
        val picker = UIImagePickerController()
        picker.sourceType = UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypePhotoLibrary
        picker.allowsEditing = false
        val d = Delegate({ image -> downsampled(image)?.let(onImage) }) { delegate = null }
        delegate = d
        picker.delegate = d
        top.presentViewController(picker, animated = true, completion = null)
    }

    /**
     * [image] upright with its long edge at most [MAX_EDGE_PX], as a Compose
     * picture. A full-size photo would cost tens of megabytes to crop.
     */
    @OptIn(ExperimentalForeignApi::class)
    private fun downsampled(image: UIImage): ImageBitmap? {
        val (w, h) = image.size.useContents { width to height }
        if (w <= 0.0 || h <= 0.0) return null
        val scale = minOf(1.0, MAX_EDGE_PX / maxOf(w, h))
        val dw = w * scale
        val dh = h * scale
        // Drawing also applies the photo's orientation, so the pixels come out upright.
        UIGraphicsBeginImageContextWithOptions(CGSizeMake(dw, dh), true, 1.0)
        image.drawInRect(CGRectMake(0.0, 0.0, dw, dh))
        val small = UIGraphicsGetImageFromCurrentImageContext()
        UIGraphicsEndImageContext()
        val jpeg = small?.let { UIImageJPEGRepresentation(it, 0.95) }?.toByteArray() ?: return null
        return runCatching { org.jetbrains.skia.Image.makeFromEncoded(jpeg).toComposeImageBitmap() }.getOrNull()
    }

    private class Delegate(
        private val onImage: (UIImage) -> Unit,
        private val onDone: () -> Unit,
    ) : NSObject(), UIImagePickerControllerDelegateProtocol, UINavigationControllerDelegateProtocol {
        override fun imagePickerController(picker: UIImagePickerController, didFinishPickingMediaWithInfo: Map<Any?, *>) {
            val image = didFinishPickingMediaWithInfo[UIImagePickerControllerOriginalImage] as? UIImage
            picker.dismissViewControllerAnimated(true, completion = null)
            onDone()
            if (image == null) return
            onImage(image)
        }

        override fun imagePickerControllerDidCancel(picker: UIImagePickerController) {
            picker.dismissViewControllerAnimated(true, completion = null)
            onDone()
        }
    }
}
