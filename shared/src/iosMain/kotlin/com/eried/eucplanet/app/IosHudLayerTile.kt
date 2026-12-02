package com.eried.eucplanet.app

import com.eried.eucplanet.data.model.OfflineRoutingMode
import com.eried.eucplanet.map.TileRules
import com.eried.eucplanet.platform.HttpClient
import com.eried.eucplanet.platform.HttpRequest
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

/**
 * One finished tile of a map layer for the HUD, as Android's
 * MapTileCache.layerTile: the shared [TileRules.layerTile] order, with the
 * fetch and the label drawing done here in Skia. Blocking; called from the
 * tile listener's own coroutines.
 */
internal object IosHudLayerTile {
    private val http by lazy { HttpClient(connectTimeoutMs = 5_000L, readTimeoutMs = 7_000L) }

    fun png(layerId: String, z: Int, x: Int, y: Int): ByteArray? = TileRules.layerTile(
        layerId, z, x, y,
        preferOffline = IosAppGraph.settings.current.value.offlineRouting.mode == OfflineRoutingMode.PREFER,
        offlinePng = { IosOfflineMap.png(z, x, y, TileRules.OFFLINE_PIXELS) },
        fetch = ::fetch,
        overlay = ::overlay,
    )

    /** The labels drawn over the base picture, or null to keep the base. */
    private fun overlay(base: ByteArray, labels: List<String>): ByteArray? = runCatching {
        val picture = Image.makeFromEncoded(base)
        val surface = Surface.makeRasterN32Premul(picture.width, picture.height)
        surface.canvas.drawImage(picture, 0f, 0f)
        // A label layer that fails still leaves the base picture.
        for (url in labels) {
            fetch(url)?.let { runCatching { surface.canvas.drawImage(Image.makeFromEncoded(it), 0f, 0f) } }
        }
        surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG, 100)?.bytes
            .also { surface.close() }
    }.getOrNull()

    private fun fetch(url: String): ByteArray? = runCatching {
        val response = http.execute(
            HttpRequest(url, HttpRequest.Body.None, headers = listOf("User-Agent" to TileRules.USER_AGENT)),
        )
        response.body.takeIf { response.isSuccessful && it.isNotEmpty() && it.size <= TileRules.MAX_LAYER_TILE_BYTES }
    }.getOrNull()
}
