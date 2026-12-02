package com.eried.eucplanet.map

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The map tile rules both phones share: the decoded LRU, the fetch dedupe,
 * the offline order and the HUD layer tile order, over fake ports.
 */
class TileCacheTest {

    /** Ports that record every call, so a test can say what was asked. */
    private class Fakes(var prefer: Boolean = false) {
        val calls = mutableListOf<String>()
        var online: suspend (String) -> String? = { "online:$it" }
        var offline: (TileXyz) -> String? = { "offline:${it.z}/${it.x}/${it.y}" }

        fun cache(scope: CoroutineScope, capacity: Int = TileRules.DECODED_TILE_COUNT) = TileCache(
            scope = scope,
            preferOffline = { prefer },
            online = { url -> calls += "online $url"; online(url) },
            offline = { xyz -> calls += "offline ${xyz.z}/${xyz.x}/${xyz.y}"; offline(xyz) },
            capacity = capacity,
        )
    }

    private val xyz = TileXyz(15, 17000, 9000)

    @Test
    fun capacityIsSixtyFourTiles() {
        assertEquals(64, TileRules.DECODED_TILE_COUNT)
        assertEquals(256, TileRules.OFFLINE_PIXELS)
        assertEquals(4 * 1024 * 1024, TileRules.MAX_LAYER_TILE_BYTES)
    }

    @Test
    fun lruEvictsLeastRecentlyUsedAtExactlyCapacity() = runBlocking<Unit> {
        val fakes = Fakes()
        val cache = fakes.cache(this)
        for (i in 0 until 64) cache.load("t$i")
        // All 64 fit; reading t0 makes t1 the least recently used.
        for (i in 0 until 64) assertNotNull(cache.get("t$i"), "t$i")
        assertNotNull(cache.get("t0"))
        for (i in 2 until 64) cache.get("t$i")
        cache.load("t64")
        assertNull(cache.get("t1"))
        assertNotNull(cache.get("t0"))
        assertNotNull(cache.get("t64"))
        // The next one out is t2, the oldest left.
        cache.load("t65")
        assertNull(cache.get("t2"))
        assertNotNull(cache.get("t3"))
    }

    @Test
    fun aCachedTileIsNotFetchedAgain() = runBlocking<Unit> {
        val fakes = Fakes()
        val cache = fakes.cache(this)
        assertEquals("online:a", cache.load("a"))
        assertEquals("online:a", cache.load("a"))
        assertEquals(listOf("online a"), fakes.calls)
    }

    @Test
    fun twoConcurrentRequestsForOneTileMakeOneFetch() = runBlocking<Unit> {
        val fakes = Fakes()
        val gate = CompletableDeferred<Unit>()
        fakes.online = { gate.await(); "online:$it" }
        val cache = fakes.cache(this)
        val first = async { cache.load("a", xyz) }
        val second = async { cache.load("a", xyz) }
        repeat(5) { yield() }
        gate.complete(Unit)
        assertEquals("online:a", first.await())
        assertSame(first.await(), second.await())
        assertEquals(listOf("online a"), fakes.calls)
    }

    @Test
    fun preferOfflineServesTheOfflineTileWithoutANetworkCall() = runBlocking<Unit> {
        val fakes = Fakes(prefer = true)
        val cache = fakes.cache(this)
        assertEquals("offline:15/17000/9000", cache.load("a", xyz))
        assertEquals(listOf("offline 15/17000/9000"), fakes.calls)
        // Kept like the online one.
        assertEquals("offline:15/17000/9000", cache.get("a"))
    }

    @Test
    fun preferOfflineGoesOnlineWhereNoSquareHasTheTile() = runBlocking<Unit> {
        val fakes = Fakes(prefer = true)
        fakes.offline = { null }
        fakes.online = { null }
        val cache = fakes.cache(this)
        assertNull(cache.load("a", xyz))
        // No second offline try after the online one fails.
        assertEquals(listOf("offline 15/17000/9000", "online a"), fakes.calls)
    }

    @Test
    fun offlineFallbackGoesOnlineFirst() = runBlocking<Unit> {
        val fakes = Fakes()
        val cache = fakes.cache(this)
        assertEquals("online:a", cache.load("a", xyz))
        assertEquals(listOf("online a"), fakes.calls)
    }

    @Test
    fun offlineFallbackServesOfflineWhenTheFetchFails() = runBlocking<Unit> {
        val fakes = Fakes()
        fakes.online = { null }
        val cache = fakes.cache(this)
        assertEquals("offline:15/17000/9000", cache.load("a", xyz))
        assertEquals(listOf("online a", "offline 15/17000/9000"), fakes.calls)
        assertEquals("offline:15/17000/9000", cache.get("a"))
    }

    @Test
    fun aTileWithoutAPlaceNeverAsksTheOfflineMap() = runBlocking<Unit> {
        for (prefer in listOf(false, true)) {
            val fakes = Fakes(prefer)
            fakes.online = { null }
            assertNull(fakes.cache(this).load("a"))
            assertEquals(listOf("online a"), fakes.calls)
        }
    }

    @Test
    fun aFailedFetchIsNotCached() = runBlocking<Unit> {
        val fakes = Fakes()
        var answer: String? = null
        fakes.online = { answer }
        val cache = fakes.cache(this)
        assertNull(cache.load("a"))
        assertNull(cache.get("a"))
        answer = "late"
        assertEquals("late", cache.load("a"))
        assertEquals(listOf("online a", "online a"), fakes.calls)
        assertEquals("late", cache.get("a"))
    }

    @Test
    fun theKeyIsTheTileUrlAsIs() = runBlocking<Unit> {
        val fakes = Fakes()
        val cache = fakes.cache(this)
        val url = "https://tile.openstreetmap.org/15/17000/9000.png"
        cache.load(url, xyz)
        assertEquals(listOf("online $url"), fakes.calls)
        assertEquals("online:$url", cache.get(url))
        // Same place, another URL: another tile.
        assertNull(cache.get("https://tile.openstreetmap.org/15/17000/9000.png?x"))
        assertNull(cache.get(url.uppercase()))
    }

    @Test
    fun onlyAGrayBaseTileHasAReferenceTile() {
        val base = "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Base/MapServer/tile/16/2/1"
        assertEquals(
            "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Reference/MapServer/tile/16/2/1",
            TileRules.referenceUrl(base),
        )
        val osm = MapLayers.tileUrl(MapLayers.OSM, 16, 1, 2)
        assertEquals(osm, TileRules.referenceUrl(osm))
    }

    @Test
    fun labelLayersComeFromTheLayerTableBottomFirst() {
        assertEquals(emptyList(), TileRules.labelUrls(MapLayers.OSM, 16, 1, 2))
        assertEquals(
            listOf("https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Reference/MapServer/tile/16/2/1"),
            TileRules.labelUrls("dark", 16, 1, 2),
        )
        val satellite = MapLayers.byId(MapLayers.SATELLITE_LABELS)
        val labels = TileRules.labelUrls(MapLayers.SATELLITE_LABELS, 16, 1, 2)
        assertEquals(2, labels.size)
        assertEquals(satellite.refUrlTemplate.replace("{z}", "16").replace("{x}", "1").replace("{y}", "2"), labels[0])
        assertEquals(satellite.extraRefUrlTemplate.replace("{z}", "16").replace("{x}", "1").replace("{y}", "2"), labels[1])
    }

    private class LayerFakes(val prefer: Boolean) {
        val calls = mutableListOf<String>()
        var offline: ByteArray? = byteArrayOf(9)
        var fetch: (String) -> ByteArray? = { byteArrayOf(1) }
        var overlay: (ByteArray, List<String>) -> ByteArray? = { _, _ -> byteArrayOf(2) }

        fun tile(layerId: String) = TileRules.layerTile(
            layerId, 16, 1, 2,
            preferOffline = prefer,
            offlinePng = { calls += "offline"; offline },
            fetch = { url -> calls += "fetch $url"; fetch(url) },
            overlay = { base, labels -> calls += "overlay ${labels.size}"; overlay(base, labels) },
        )
    }

    @Test
    fun layerTilePreferOfflineServesOfflineWithoutANetworkCall() {
        val fakes = LayerFakes(prefer = true)
        assertContentEquals(byteArrayOf(9), fakes.tile(MapLayers.OSM))
        assertEquals(listOf("offline"), fakes.calls)
    }

    @Test
    fun layerTilePreferOfflineWithNoSquareAndNoSignalIsNull() {
        val fakes = LayerFakes(prefer = true)
        fakes.offline = null
        fakes.fetch = { null }
        assertNull(fakes.tile(MapLayers.OSM))
        assertEquals(listOf("offline", "fetch ${MapLayers.tileUrl(MapLayers.OSM, 16, 1, 2)}"), fakes.calls)
    }

    @Test
    fun layerTileFallsBackToOfflineWhenTheFetchFails() {
        val fakes = LayerFakes(prefer = false)
        fakes.fetch = { ByteArray(0) }
        assertContentEquals(byteArrayOf(9), fakes.tile(MapLayers.OSM))
        assertEquals(listOf("fetch ${MapLayers.tileUrl(MapLayers.OSM, 16, 1, 2)}", "offline"), fakes.calls)
    }

    @Test
    fun layerTileWithoutLabelsIsTheBaseAsFetched() {
        val fakes = LayerFakes(prefer = false)
        assertContentEquals(byteArrayOf(1), fakes.tile(MapLayers.OSM))
        assertTrue(fakes.calls.none { it.startsWith("overlay") })
    }

    @Test
    fun layerTileDrawsTheLabelsOrKeepsTheBase() {
        val fakes = LayerFakes(prefer = false)
        assertContentEquals(byteArrayOf(2), fakes.tile(MapLayers.SATELLITE_LABELS))
        assertEquals("overlay 2", fakes.calls.last())
        fakes.overlay = { _, _ -> null }
        assertContentEquals(byteArrayOf(1), fakes.tile(MapLayers.DARK))
        assertEquals("overlay 1", fakes.calls.last())
    }
}
