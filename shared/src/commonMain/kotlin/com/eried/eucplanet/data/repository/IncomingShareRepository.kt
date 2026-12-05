package com.eried.eucplanet.data.repository

import com.eried.eucplanet.platform.FormUrl
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Holds a pending "add this place as a stop" request handed off from
 * MainActivity (which received it via an Android Share / VIEW intent) to
 * the Navigator screen. The Navigator observes it on open, consumes it
 * (which clears the slot), and either drops a pin or surfaces a snackbar
 * if a navigation session is already running.
 *
 * Singleton scope so the request survives the trip from MainActivity's
 * onNewIntent through Compose Navigation into the RouteBuilderViewModel.
 */
class IncomingShareRepository {

    /**
     * A place hint extracted from the shared payload. Coordinates are
     * preferred when present; otherwise [query] gets fed into the
     * existing geocoder search flow.
     */
    data class Pending(
        val lat: Double? = null,
        val lng: Double? = null,
        val query: String? = null,
        val label: String? = null,
        /** A whole route (a route link from a QR code or a message), opened like a loaded GPX. */
        val route: com.eried.eucplanet.nav.SharedRoute? = null,
    )

    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending.asStateFlow()

    fun offer(p: Pending) {
        _pending.value = p
    }

    /** Atomically read + clear so observers process exactly once. */
    fun take(): Pending? {
        val v = _pending.value
        _pending.value = null
        return v
    }

    companion object {
        /**
         * Best-effort parser for whatever Android handed us on a SEND /
         * VIEW intent. Looks for, in order:
         *   * a `geo:lat,lng[?q=...]` URI
         *   * an Apple Maps link with `ll=` or `coordinate=`
         *   * an OpenStreetMap link with a marker or `#map=`
         *   * an embedded `lat,lng` decimal pair (Google Maps URLs put
         *     these in `@lat,lng,zoom` or `q=lat,lng`)
         *   * a non-URL line of text usable as a search query (the first
         *     line of a Google Maps share is typically the place name)
         * Returns null if nothing usable was found.
         */
        fun parse(raw: String): Pending? {
            val text = raw.trim()
            if (text.isEmpty()) return null

            // 0. A route link, alone or inside a message's text.
            Regex("""https://eucplanet\.ried\.no/route[#/]\S+""").find(text)?.let { m ->
                com.eried.eucplanet.nav.RouteLinks.parse(m.value)?.let { return Pending(route = it) }
            }

            // 1. Standard Android geo: URI -- geo:LAT,LNG or geo:0,0?q=LAT,LNG
            //    (or ?q=NAME if the source has no coords).
            if (text.startsWith("geo:", ignoreCase = true)) {
                // geo:0,0?q=lat,lng or geo:lat,lng[?q=...]
                val afterScheme = text.substring(4)
                // Try the q= query first since it's authoritative.
                val q = Regex("""[?&]q=([^&]+)""", RegexOption.IGNORE_CASE)
                    .find(afterScheme)?.groupValues?.get(1)
                if (q != null) {
                    val decoded = FormUrl.decode(q)
                    // Only a query that IS a position: "lat,lng", maybe with a
                    // name in brackets. "Karl Johans gate 22, 0026 Oslo" read
                    // as a pin at 22N 26E before; it is an address to search.
                    val coords = parseCoords(decoded.replace(Regex("""\s*\([^)]*\)\s*$"""), ""), whole = true)
                    if (coords != null) {
                        // geo:0,0?q=lat,lng(Name): the name in brackets labels the stop.
                        val label = Regex("""\(([^)]*)\)\s*$""").find(decoded)
                            ?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
                        return Pending(lat = coords.first, lng = coords.second, label = label)
                    }
                    return Pending(query = decoded)
                }
                val coords = parseCoords(afterScheme.substringBefore('?').substringBefore(';'), whole = true)
                if (coords != null) return Pending(lat = coords.first, lng = coords.second)
            }

            // 1b. Apple Maps links: maps.apple.com/?ll=LAT,LNG&q=NAME (older
            //     iPhones) and maps.apple.com/place?coordinate=LAT,LNG&name=NAME
            //     (iOS 18 and later). Read before the generic pair below: the
            //     address parameter that comes first can hold numbers and commas.
            //     A maps.apple/p/... short link has neither and is resolved later.
            appleMaps(text)?.let { return it }

            // 1c. OpenStreetMap links: the marker (mlat=, mlon=) or the map's
            //     middle (#map=ZOOM/LAT/LNG). Read here: the generic pair below
            //     would take the zoom for the latitude.
            openStreetMap(text)?.let { return it }

            // 2a. Google Maps URLs encode coords in their internal protobuf
            //     blob as `!3d<lat>!4d<lng>` inside the `data=...` segment.
            //     This is what `maps.app.goo.gl` shortlinks resolve to after
            //     redirects, so handle it specifically before the generic
            //     comma-pair pattern.
            val gmapsData = Regex("""!3d(-?\d+(?:\.\d+)?)!4d(-?\d+(?:\.\d+)?)""")
                .find(text)
            if (gmapsData != null) {
                val lat = gmapsData.groupValues[1].toDoubleOrNull()
                val lng = gmapsData.groupValues[2].toDoubleOrNull()
                if (lat != null && lng != null &&
                    lat in -90.0..90.0 && lng in -180.0..180.0 &&
                    !(lat == 0.0 && lng == 0.0)
                ) {
                    // Try to pull the place name out of the URL path
                    // (`/maps/place/<name>/`) so the new waypoint isn't
                    // labelled with raw lat/lng. URL-decode + replace +'es
                    // with spaces, then trim.
                    val nameMatch = Regex("""/place/([^/?#]+)""").find(text)
                    val label = nameMatch?.groupValues?.get(1)?.let { raw ->
                        FormUrl.decode(raw.replace('+', ' '))
                    }
                    return Pending(lat = lat, lng = lng, label = label)
                }
            }
            // 2b. Any URL or text containing lat,lng. The pattern matches
            //    "@lat,lng", "q=lat,lng", or just "lat,lng" anywhere. Both
            //    numbers need decimals and a comma between them, and neither
            //    may be part of a longer number: "opens 9/17" in a message
            //    dropped a pin before.
            val coordRegex = Regex(
                """(?<![\d.])(-?\d{1,3}\.\d+)\s*,\s*(-?\d{1,3}\.\d+)(?![\d.])"""
            )
            for (m in coordRegex.findAll(text)) {
                val a = m.groupValues[1].toDoubleOrNull()
                val b = m.groupValues[2].toDoubleOrNull()
                if (a != null && b != null &&
                    a in -90.0..90.0 && b in -180.0..180.0
                ) {
                    // Heuristic: skip obvious "0,0" placeholders that Google
                    // Maps drops into geo:0,0?q=... URIs.
                    if (a == 0.0 && b == 0.0) continue
                    return Pending(lat = a, lng = b)
                }
            }
            // 2c. Google Maps URLs whose data blob didn't carry coords still
            //     usually have a place name in the path. Extract it as a
            //     geocoder query.
            val nameOnly = Regex("""/place/([^/?#]+)""").find(text)
            if (nameOnly != null) {
                val decoded = FormUrl.decode(
                    nameOnly.groupValues[1].replace('+', ' ')
                )
                if (decoded.isNotBlank()) return Pending(query = decoded)
            }

            // 3. Fall back to the first non-URL line as a search query --
            //    Google Maps shares typically put the place name first,
            //    then address, then a goo.gl link.
            val nameLine = text.lines()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("http", ignoreCase = true) }
            if (!nameLine.isNullOrBlank()) return Pending(query = nameLine)
            // 4. Last resort: a shortened maps link (no place name, no
            //    coords in the URL itself, Google's modern share-sheet
            //    usually sends ONLY the `maps.app.goo.gl/xxx` shortcode).
            //    Pass it back as a query string so the VM can follow the
            //    HTTP redirect and re-parse the expanded URL for coords.
            val urlLine = text.lines()
                .map { it.trim() }
                .firstOrNull { it.startsWith("http", ignoreCase = true) }
            return if (urlLine != null) Pending(query = urlLine) else null
        }

        private val APPLE_MAPS = Regex("""https?://maps\.apple\.com/\S*""", RegexOption.IGNORE_CASE)

        /** The place in an Apple Maps link inside [text], or null when there is none with a position. */
        private fun appleMaps(text: String): Pending? {
            val url = APPLE_MAPS.find(text)?.value ?: return null
            val params = url.substringAfter('?', "").substringBefore('#').split('&')
                .mapNotNull { kv ->
                    val k = kv.substringBefore('=', "")
                    if (k.isEmpty()) null else k.lowercase() to (runCatching { FormUrl.decode(kv.substringAfter('=')) }.getOrNull() ?: return@mapNotNull null)
                }.toMap()
            val coords = listOf("coordinate", "ll", "sll", "center")
                .firstNotNullOfOrNull { params[it]?.let(::parseCoords) } ?: return null
            val label = listOf("name", "q").firstNotNullOfOrNull { k ->
                params[k]?.trim()?.takeIf { it.isNotEmpty() && parseCoords(it) == null }
            }
            return Pending(lat = coords.first, lng = coords.second, label = label)
        }

        private val OSM = Regex("""https?://(?:www\.)?openstreetmap\.org/\S*""", RegexOption.IGNORE_CASE)

        /** The place in an OpenStreetMap link inside [text]: its marker, else the map's middle. */
        private fun openStreetMap(text: String): Pending? {
            for (m in OSM.findAll(text)) {
                val url = m.value
                val lat = Regex("""[?&]mlat=(-?\d+(?:\.\d+)?)""").find(url)?.groupValues?.get(1)?.toDoubleOrNull()
                val lng = Regex("""[?&]mlon=(-?\d+(?:\.\d+)?)""").find(url)?.groupValues?.get(1)?.toDoubleOrNull()
                val marker = if (lat != null && lng != null) parseCoords("$lat,$lng") else null
                val middle = Regex("""#map=\d+(?:\.\d+)?/(-?\d+(?:\.\d+)?)/(-?\d+(?:\.\d+)?)""").find(url)
                    ?.let { parseCoords("${it.groupValues[1]},${it.groupValues[2]}") }
                (marker ?: middle)?.let { return Pending(lat = it.first, lng = it.second) }
            }
            return null
        }

        /** A geo: position, "lat,lng" (an altitude after a second comma is
         *  allowed). With [whole] the text must be nothing else. */
        private fun parseCoords(s: String, whole: Boolean = false): Pair<Double, Double>? {
            val pair = """(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)(?:\s*,\s*-?\d+(?:\.\d+)?)?"""
            val m = (if (whole) Regex("""^\s*$pair\s*$""") else Regex(pair)).find(s) ?: return null
            val a = m.groupValues[1].toDoubleOrNull() ?: return null
            val b = m.groupValues[2].toDoubleOrNull() ?: return null
            if (a !in -90.0..90.0 || b !in -180.0..180.0) return null
            if (a == 0.0 && b == 0.0) return null
            return a to b
        }
    }
}
