package com.eried.eucplanet.map

import com.eried.eucplanet.hud.protocol.HudTiles
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/** A tile's place on the map, for the offline fallback. */
data class TileXyz(val z: Int, val x: Int, val y: Int)

/** The tile rules both phones share, apart from fetching and drawing. */
object TileRules {
    /** Decoded tiles kept in memory. */
    const val DECODED_TILE_COUNT = 64

    /** The size the downloaded offline map draws a tile at. */
    const val OFFLINE_PIXELS = 256

    /** Largest finished tile the HUD is sent. */
    const val MAX_LAYER_TILE_BYTES = 4 * 1024 * 1024

    const val USER_AGENT = "EUCPlanet-Maps/1.0 (github.com/eried/eucplanet)"

    /** The labels tile drawn over a gray base tile, or [url] itself for any other tile. */
    fun referenceUrl(url: String): String = url.replace("_Gray_Base/", "_Gray_Reference/")

    /** The label layers drawn over a HUD tile of [layerId], bottom first. */
    fun labelUrls(layerId: String, z: Int, x: Int, y: Int): List<String> {
        val layer = MapLayers.byId(layerId)
        return listOf(layer.refUrlTemplate, layer.extraRefUrlTemplate)
            .filter { it.isNotBlank() }
            .map { it.replace("{z}", z.toString()).replace("{x}", x.toString()).replace("{y}", y.toString()) }
    }

    /**
     * One finished tile of a map layer for the HUD, which only draws: the
     * provider's picture with its label layers already on it, the offline
     * map where the rider prefers it or the provider cannot answer, an
     * empty array where the provider has nothing this deep, or null.
     * [overlay] draws the labels over the base, null keeps the base as is.
     */
    fun layerTile(
        layerId: String,
        z: Int,
        x: Int,
        y: Int,
        preferOffline: Boolean,
        offlinePng: () -> ByteArray?,
        fetch: (String) -> ByteArray?,
        overlay: (base: ByteArray, labelUrls: List<String>) -> ByteArray?,
    ): ByteArray? {
        if (preferOffline) offlinePng()?.let { return it }
        val base = fetch(MapLayers.tileUrl(layerId, z, x, y))
            ?.takeIf { it.isNotEmpty() }
            ?: return if (preferOffline) null else offlinePng()
        if (HudTiles.isNoDataTile(base)) return ByteArray(0)
        val labels = labelUrls(layerId, z, x, y)
        if (labels.isEmpty()) return base
        return overlay(base, labels) ?: base
    }
}

/**
 * The decoded tiles a map element draws, keyed by the tile's URL: the last
 * [capacity] in memory, least recently used out first, each fetched once
 * however many maps ask. A tile the provider cannot give, with no signal
 * say, comes from the downloaded offline map (first, with "Prefer offline"
 * on) and is kept like the online one. A tile neither gives is not kept.
 * [online] fetches and draws the tile, [offline] draws it from the offline map.
 */
class TileCache<T : Any>(
    private val scope: CoroutineScope,
    private val preferOffline: () -> Boolean,
    private val online: suspend (url: String) -> T?,
    private val offline: suspend (TileXyz) -> T?,
    private val capacity: Int = TileRules.DECODED_TILE_COUNT,
) {
    private val lock = SynchronizedObject()

    // Insertion order is use order: a read moves the tile to the end.
    private val decoded = LinkedHashMap<String, T>()
    private val inFlight = HashMap<String, Deferred<T?>>()

    init {
        require(capacity > 0)
    }

    fun get(url: String): T? = synchronized(lock) { touch(url) }

    suspend fun load(url: String, xyz: TileXyz? = null): T? {
        get(url)?.let { return it }
        var fresh: Deferred<T?>? = null
        val job = synchronized(lock) {
            touch(url)?.let { return it }
            inFlight[url] ?: scope.async(start = CoroutineStart.LAZY) { resolve(url, xyz) }.also { deferred ->
                inFlight[url] = deferred
                fresh = deferred
                deferred.invokeOnCompletion {
                    synchronized(lock) { if (inFlight[url] === deferred) inFlight.remove(url) }
                }
            }
        }
        fresh?.start()
        return job.await()
    }

    private suspend fun resolve(url: String, xyz: TileXyz?): T? {
        val prefer = preferOffline()
        val first = if (prefer) xyz?.let { offline(it) } else null
        val tile = first ?: online(url) ?: if (!prefer) xyz?.let { offline(it) } else null
        tile?.let { put(url, it) }
        return tile
    }

    private fun touch(url: String): T? = decoded.remove(url)?.also { decoded[url] = it }

    private fun put(url: String, tile: T) = synchronized(lock) {
        decoded.remove(url)
        decoded[url] = tile
        while (decoded.size > capacity) decoded.remove(decoded.keys.first())
    }
}
