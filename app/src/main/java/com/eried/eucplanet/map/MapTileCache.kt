package com.eried.eucplanet.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.eried.eucplanet.data.model.ADVANCED_DEFAULTS
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.hud.protocol.WatchMapProtocol
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Process-wide raster cache shared by Studio maps, Android Auto and the Wear map publisher.
 *  A tile the provider cannot give, with no signal say, is drawn from the
 *  downloaded offline map when one covers it. */
internal object MapTileCache {
    private const val OFFLINE_PIXELS = TileRules.OFFLINE_PIXELS
    private val DEFAULT_ENCODED_BYTES = ADVANCED_DEFAULTS.mapEncodedCacheMiB.toLong() * 1024L * 1024L
    private val DEFAULT_HTTP_BYTES = ADVANCED_DEFAULTS.mapHttpCacheMiB.toLong() * 1024L * 1024L

    private data class DecodedTile(
        val bitmap: Bitmap,
        val image: ImageBitmap,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // The 64 decoded tiles, their fetch dedupe and the offline order, as the iPhone's.
    private val decoded = TileCache(
        scope = scope,
        preferOffline = { preferOffline },
        online = { url -> appContext?.let { fetchDecoded(it, url) } },
        offline = { xyz -> offlineDecoded(TileXyz(xyz.z, xyz.x, xyz.y)) },
    )
    private val encoded = object : LruCache<String, ByteArray>(DEFAULT_ENCODED_BYTES.toInt()) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }
    private val encodedInFlight = ConcurrentHashMap<String, Deferred<ByteArray?>>()
    private val clientLock = Any()
    private val settingsStarted = AtomicBoolean(false)

    /** "Prefer offline": a downloaded square's own tile before the online one. */
    @Volatile
    private var preferOffline = false

    /** For the shared cache's fetches; the HTTP cache only reads it once. */
    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var requestedHttpBytes = DEFAULT_HTTP_BYTES
    private var httpCache: MapTileHttpCache? = null

    fun start(settingsRepository: SettingsRepository) {
        if (!settingsStarted.compareAndSet(false, true)) return
        scope.launch {
            settingsRepository.settings
                .map { settings ->
                    settings.advanced.mapEncodedCacheMiB.toLong() * 1024L * 1024L to
                        settings.advanced.mapHttpCacheMiB.toLong() * 1024L * 1024L
                }
                .distinctUntilChanged()
                .collect { (encodedBytes, httpBytes) ->
                    synchronized(encoded) {
                        if (encoded.maxSize() != encodedBytes.toInt()) encoded.resize(encodedBytes.toInt())
                    }
                    synchronized(clientLock) {
                        requestedHttpBytes = httpBytes
                        httpCache?.let { owner ->
                            runCatching { owner.resize(httpBytes) }
                                .onFailure { error ->
                                    Log.w("MapTileCache", "Failed to resize HTTP tile cache", error)
                                }
                        }
                    }
                }
        }
        scope.launch {
            settingsRepository.settings
                .map { it.offlineRouting.mode == com.eried.eucplanet.data.model.OfflineRoutingMode.PREFER }
                .distinctUntilChanged()
                .collect { on ->
                    preferOffline = on
                    com.eried.eucplanet.nav.offline.map.OfflineMapWeb.prefer = on
                }
        }
    }

    fun get(url: String): ImageBitmap? = decoded.get(url)?.image

    /** A tile's place on the map, for the offline fallback. */
    data class TileXyz(val z: Int, val x: Int, val y: Int)

    suspend fun load(context: Context, url: String, xyz: TileXyz? = null): Boolean =
        decodedTile(context.applicationContext, url, xyz) != null

    suspend fun encodedTile(context: Context, url: String, xyz: TileXyz? = null): ByteArray? {
        synchronized(encoded) { encoded.get(url) }
            ?.takeIf { it.size <= WatchMapProtocol.MAX_TILE_ASSET_BYTES }
            ?.let { return it }

        val candidate = scope.async(start = CoroutineStart.LAZY) {
            val referenceUrl = TileRules.referenceUrl(url)
            if (preferOffline) xyz?.let { offlinePng(it) }?.let { return@async it }
            if (referenceUrl == url) {
                httpOwner(context.applicationContext).fetch(url) { input ->
                    input.readLimitedBytes(WatchMapProtocol.MAX_TILE_ASSET_BYTES)
                        ?.takeIf(::isValidEncodedTile)
                }?.also { bytes ->
                    synchronized(encoded) { encoded.put(url, bytes) }
                } ?: xyz?.let { offlinePng(it) }
            } else {
                val tile = decodedTile(context.applicationContext, url, xyz) ?: return@async null
                withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().use { output ->
                        if (!tile.bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                            return@withContext null
                        }
                        output.toByteArray().takeIf {
                            it.isNotEmpty() && it.size <= WatchMapProtocol.MAX_TILE_ASSET_BYTES
                        }
                    }
                }?.also { bytes ->
                    synchronized(encoded) { encoded.put(url, bytes) }
                }
            }
        }
        val shared = encodedInFlight.putIfAbsent(url, candidate) ?: candidate.also { deferred ->
            deferred.invokeOnCompletion { encodedInFlight.remove(url, deferred) }
            deferred.start()
        }
        if (shared !== candidate) candidate.cancel()
        return shared.await()
    }

    /**
     * One finished tile of a map layer for the HUD, which only draws: the
     * provider's picture with its label layers already on it, the offline
     * map where the rider prefers it or the provider cannot answer, an
     * empty array where the provider has nothing this deep, or null.
     * Blocking; called from the HUD tile server's own threads.
     */
    fun layerTile(context: Context, layerId: String, z: Int, x: Int, y: Int): ByteArray? {
        val app = context.applicationContext
        val limit = WatchMapProtocol.MAX_TILE_ASSET_BYTES
        return TileRules.layerTile(
            layerId, z, x, y,
            preferOffline = preferOffline,
            offlinePng = { offlinePng(TileXyz(z, x, y)) },
            fetch = { url -> httpOwner(app).fetch(url) { it.readLimitedBytes(limit) } },
            overlay = { base, labels -> overlayLabels(app, base, labels) },
        )
    }

    /** The labels drawn over the base picture, or null to keep the base. */
    private fun overlayLabels(context: Context, base: ByteArray, labels: List<String>): ByteArray? {
        val picture = BitmapFactory.decodeByteArray(base, 0, base.size)
            ?.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        val canvas = Canvas(picture)
        // A label layer that fails still leaves the base picture.
        for (url in labels) {
            fetchBitmap(context, url)?.let {
                canvas.drawBitmap(it, 0f, 0f, null)
                it.recycle()
            }
        }
        return ByteArrayOutputStream().use { out ->
            picture.compress(Bitmap.CompressFormat.PNG, 100, out)
            picture.recycle()
            out.toByteArray().takeIf { it.isNotEmpty() }
        }
    }

    private fun isValidEncodedTile(bytes: ByteArray): Boolean {
        if (bytes.isEmpty() || bytes.size > WatchMapProtocol.MAX_TILE_ASSET_BYTES) return false
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return options.outWidth > 0 &&
            options.outHeight > 0 &&
            options.outWidth == options.outHeight &&
            options.outWidth <= 16_384
    }

    private suspend fun decodedTile(context: Context, url: String, xyz: TileXyz? = null): DecodedTile? {
        appContext = context
        return decoded.load(url, xyz?.let { com.eried.eucplanet.map.TileXyz(it.z, it.x, it.y) })
    }

    private fun fetchDecoded(context: Context, url: String): DecodedTile? {
        val base = fetchBitmap(context, url) ?: return null
        val referenceUrl = TileRules.referenceUrl(url)
        val composite = if (referenceUrl != url) {
            val reference = fetchBitmap(context, referenceUrl)
            if (reference != null) {
                val mutable = base.copy(Bitmap.Config.ARGB_8888, true)
                if (mutable != null) {
                    Canvas(mutable).drawBitmap(reference, 0f, 0f, null)
                    base.recycle()
                    reference.recycle()
                    mutable
                } else {
                    reference.recycle()
                    base
                }
            } else {
                base
            }
        } else {
            base
        }
        return DecodedTile(composite, composite.asImageBitmap())
    }

    /** The downloaded map's picture of a tile, or null when no square has it. */
    private fun offlineBitmap(xyz: TileXyz): Bitmap? = runCatching {
        org.koin.core.context.GlobalContext.getOrNull()
            ?.getOrNull<com.eried.eucplanet.nav.offline.map.OfflineMapRenderer>()
            ?.render(xyz.z, xyz.x, xyz.y, OFFLINE_PIXELS)
    }.getOrNull()

    private fun offlineDecoded(xyz: TileXyz): DecodedTile? =
        offlineBitmap(xyz)?.let { DecodedTile(it, it.asImageBitmap()) }

    /** Not kept in the encoded cache: the online tile replaces it once the
     *  signal is back. */
    private fun offlinePng(xyz: TileXyz): ByteArray? {
        val bmp = offlineBitmap(xyz) ?: return null
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray().takeIf { it.isNotEmpty() && it.size <= WatchMapProtocol.MAX_TILE_ASSET_BYTES }
        }
    }

    private fun fetchBitmap(context: Context, url: String): Bitmap? =
        httpOwner(context).fetch(url) { BitmapFactory.decodeStream(it) }

    private fun httpOwner(context: Context): MapTileHttpCache = synchronized(clientLock) {
        httpCache ?: MapTileHttpCache(
            File(context.cacheDir, "map_tiles_http"),
            requestedHttpBytes,
        ).also { httpCache = it }
    }
}

internal fun InputStream.readLimitedBytes(limit: Int): ByteArray? {
    require(limit > 0)
    val output = ByteArrayOutputStream(minOf(32 * 1024, limit))
    val chunk = ByteArray(minOf(16 * 1024, limit + 1))
    var total = 0
    while (true) {
        val remaining = limit - total
        val read = read(chunk, 0, minOf(chunk.size, remaining + 1))
        if (read < 0) return output.toByteArray()
        total += read
        if (total > limit) return null
        output.write(chunk, 0, read)
    }
}
