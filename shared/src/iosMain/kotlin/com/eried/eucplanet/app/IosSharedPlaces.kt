package com.eried.eucplanet.app

import com.eried.eucplanet.data.repository.IncomingShareRepository
import com.eried.eucplanet.platform.Log
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile

/**
 * A place shared to EUC Planet from the share sheet, as Android takes one on a
 * Share intent (MainActivity.consumeShareIntent).
 *
 * iOS does not let the share extension (iosApp/ShareExtension) open the app,
 * so it leaves what was shared in the app group. It is taken here each time
 * the app comes to the front, read by the parser Android uses, and handed to
 * the route builder, which MainViewController opens.
 */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
internal object IosSharedPlaces {
    private const val TAG = "IosSharedPlaces"

    /** The file ShareViewController.swift writes, in the app group's folder. */
    private const val FILE = "shared-place.txt"

    fun start() {
        MainScope().launch {
            IosForeground.visible.collect { if (it) take() }
        }
    }

    /** Takes a waiting shared place, once. */
    fun take() {
        val dir = NSFileManager.defaultManager
            .containerURLForSecurityApplicationGroupIdentifier(IosWidgets.GROUP)?.path ?: return
        val path = "$dir/$FILE"
        val text = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null) ?: return
        NSFileManager.defaultManager.removeItemAtPath(path, null)
        if (!offer(text)) Log.w(TAG, "a shared place that does not read")
    }

    /** What Android does with a shared text: the place goes to the route builder. */
    internal fun offer(raw: String): Boolean {
        val parsed = IncomingShareRepository.parse(raw.trim()) ?: return false
        IosAppGraph.incomingShares.offer(parsed)
        return true
    }
}
