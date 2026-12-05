package com.eried.eucplanet.util

import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Shared, format-tolerant helpers for reading trip CSVs.
 *
 * Trip files reach us from several sources with different conventions:
 *  - EUC Planet / DarknessBot: `25.06.2026 15:30:02.741` (dd.MM.yyyy, ms)
 *  - EUC World export:         `2024-06-29T19:55:32.000000` (ISO, micros)
 *  - older variants:          `yyyy-MM-dd HH:mm:ss`
 *
 * Duration and distance used to be derived three different ways (live-record
 * finalize, import, sync), so a fix in one path never reached the others.
 * Centralise the two fiddly bits here -- timestamp parsing and great-circle
 * distance -- so every surface computes trip metrics identically and a foreign
 * file never shows 0:00 / 0.0 just because its date format wasn't recognised.
 */
object TripCsv {

    // Most-specific first. We normalise the fractional second to 3 digits
    // before parsing (see [parseDate]), so the millisecond variants cover
    // both DarknessBot (.SSS) and EUC World (.SSSSSS, truncated).
    private val FORMATS = listOf(
        "dd.MM.yyyy HH:mm:ss.SSS",
        "dd.MM.yyyy HH:mm:ss",
        "yyyy-MM-dd'T'HH:mm:ss.SSS",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss.SSS",
        "yyyy-MM-dd HH:mm:ss",
    ).map { SimpleDateFormat(it, Locale.US).apply { isLenient = false } }

    /**
     * Parse a trip timestamp to epoch-millis, or null if no known format
     * matches. Sub-second precision beyond milliseconds (EUC World writes 6
     * digits) is truncated to 3 so `SSS` parses it instead of reading
     * "000000" as 0 ms past a wrong second.
     */
    fun parseDate(raw: String?): Long? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        val normalised = normaliseFraction(s)
        for (fmt in FORMATS) {
            try {
                return fmt.parse(normalised)?.time
            } catch (_: Exception) { /* try next */ }
        }
        return null
    }

    /**
     * A parser bound to whichever known format matches [sample], or null when
     * none does.
     *
     * [parseDate] probes every format in turn and swallows a thrown exception
     * for each miss. Building an exception is expensive, so a whole-file pass
     * that pays for four or five misses on every row costs far more than the
     * parsing itself. Every row in one trip CSV shares a format, so callers
     * walking a whole file should resolve it once here and reuse the result.
     *
     * The matched formatter is cloned: SimpleDateFormat is not thread-safe, and
     * the returned parser must not share mutable state with [parseDate].
     */
    fun parserFor(sample: String?): ((String?) -> Long?)? {
        val s = sample?.trim().orEmpty()
        if (s.isEmpty()) return null
        val normalised = normaliseFraction(s)
        for (fmt in FORMATS) {
            try { fmt.parse(normalised) } catch (_: Exception) { null } ?: continue
            val bound = fmt.clone() as SimpleDateFormat
            return { raw ->
                val t = raw?.trim().orEmpty()
                if (t.isEmpty()) null
                else try { bound.parse(normaliseFraction(t))?.time } catch (_: Exception) { null }
            }
        }
        return null
    }

    /** Clamp the fractional-seconds part to at most 3 digits. Handles the
     *  ISO microsecond form and the European ms form; leaves dotted dates
     *  (dd.MM.yyyy) untouched because their dots are before the time. */
    private fun normaliseFraction(s: String): String {
        val dot = s.lastIndexOf('.')
        if (dot < 0) return s
        // Only treat it as a fractional second if everything after the dot is
        // digits (a dd.MM.yyyy date has no trailing all-digit run after the
        // final dot once a time is present, but guard anyway).
        val frac = s.substring(dot + 1)
        if (frac.isEmpty() || !frac.all { it.isDigit() }) return s
        // A European date like "25.06.2026 15:30:02" has its last dot inside
        // the date only when there's no ms; in that case `frac` would start
        // with "2026 15:30:02" which fails the all-digit test above, so we're
        // safe to truncate here.
        return if (frac.length <= 3) s else s.substring(0, dot + 4)
    }

    /** Great-circle distance in metres between two lat/lon points. */
    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2).let { it * it } +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2).let { it * it }
        return r * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
    }

    /** Metrics derived from a trip's samples. [valid] is false when we had no
     *  usable timestamps, so callers can fall back to whatever was stored. */
    data class Metrics(
        val startMs: Long,
        val endMs: Long,
        val distanceKm: Float,
        val valid: Boolean,
    ) {
        val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
    }

    /**
     * Derive duration + distance from per-sample (dateString, lat, lon,
     * totalMileage) tuples. Distance prefers the wheel odometer DELTA
     * (summed per-step "Total mileage" deltas, never the raw lifetime reading
     * and never a delta across a mid-ride wheel swap), falling
     * back to the GPS great-circle (bounded per-step so a jumped fix can't
     * inflate it) only when the wheel never reported a moving odometer, then 0.
     * This is the single definition every surface should use, and it matches
     * live-recording finalize, which also prefers the wheel counter.
     */
    fun metricsFrom(
        rows: List<Quad>,
    ): Metrics {
        var startMs = Long.MAX_VALUE
        var endMs = Long.MIN_VALUE
        var gpsMeters = 0.0
        // GPS distance on rows without a wheel reading: added to the wheel's
        // count, which knows nothing of those stretches (a Bluetooth drop).
        var gpsMetersWithoutWheel = 0.0
        var lastLat = Double.NaN
        var lastLon = Double.NaN
        var wheelKm = 0f
        var lastMileage = Float.NaN

        // One bound parser for the whole file rather than probing every format
        // per row, which threw and caught an exception for each miss. See
        // [parserFor]. Falls back to the probing parser if no row resolves.
        val parse: (String?) -> Long? = rows.firstNotNullOfOrNull { parserFor(it.date) }
            ?: { raw -> parseDate(raw) }

        for (row in rows) {
            parse(row.date)?.let { t ->
                if (t < startMs) startMs = t
                if (t > endMs) endMs = t
            }
            val lat = row.lat
            val lon = row.lon
            if (lat != 0.0 && lon != 0.0 && !lat.isNaN() && !lon.isNaN()) {
                if (!lastLat.isNaN() && !lastLon.isNaN()) {
                    val d = haversineMeters(lastLat, lastLon, lat, lon)
                    if (d in 0.5..200.0) {
                        gpsMeters += d
                        if (row.mileage <= 0f) gpsMetersWithoutWheel += d
                    }
                }
                lastLat = lat
                lastLon = lon
            }
            // Sum per-step odometer deltas rather than max - min: a mid-ride
            // wheel swap jumps the column to the other wheel's lifetime
            // reading, which max - min would count as ridden distance. A step
            // only counts when small and forward (same 1 km/row guard as the
            // recorder); any jump or drop just re-baselines.
            val m = row.mileage
            if (m > 0f) {
                if (!lastMileage.isNaN()) {
                    val d = m - lastMileage
                    if (d in 0f..1f) wheelKm += d
                }
                lastMileage = m
            }
        }

        val hasTime = startMs != Long.MAX_VALUE && endMs != Long.MIN_VALUE
        val distanceKm = when {
            wheelKm > 0f -> wheelKm + (gpsMetersWithoutWheel / 1000.0).toFloat()
            gpsMeters > 0.0 -> (gpsMeters / 1000.0).toFloat()
            else -> 0f
        }
        return Metrics(
            startMs = if (hasTime) startMs else 0L,
            endMs = if (hasTime) endMs else 0L,
            distanceKm = distanceKm,
            valid = hasTime,
        )
    }

    /** One sample's fields relevant to trip metrics. */
    data class Quad(val date: String, val lat: Double, val lon: Double, val mileage: Float)

    /**
     * Resolve a trip-CSV column index from a lowercased, trimmed header row by
     * trying each candidate name in order; -1 when none is present. Canonical
     * EUC Planet / DarknessBot names MUST come first and foreign aliases after,
     * so our own files never change which column wins.
     */
    fun columnIndex(header: List<String>, vararg names: String): Int =
        names.firstNotNullOfOrNull { header.indexOf(it).takeIf { i -> i >= 0 } } ?: -1

    /**
     * Header names we accept for each logical trip column, so every parser reads
     * foreign exports identically. EUC Planet / DarknessBot use the canonical
     * (first) name; EUC World (euc.world) backups name several columns
     * differently - gps_lat / gps_lon / datetime / gps_alt / temp /
     * distance_total / gps_speed - which is why an EUC World file used to import
     * with lat/lon 0 ("no GPS"). Add a new source's names HERE (with a case in
     * TripCsvColumnsTest), never at a call site, so every path stays in sync.
     */
    object Columns {
        fun date(h: List<String>) = columnIndex(h, "date", "datetime")
        fun speed(h: List<String>) = columnIndex(h, "speed")
        fun voltage(h: List<String>) = columnIndex(h, "voltage")
        fun current(h: List<String>) = columnIndex(h, "current")
        fun pwm(h: List<String>) = columnIndex(h, "pwm")
        fun torque(h: List<String>) = columnIndex(h, "torque")
        fun phaseCurrent(h: List<String>) = columnIndex(h, "phase current", "phase_current")
        fun temperature(h: List<String>) = columnIndex(h, "temperature", "temp")
        fun altitude(h: List<String>) = columnIndex(h, "altitude", "gps_alt")
        fun latitude(h: List<String>) = columnIndex(h, "latitude", "gps_lat")
        fun longitude(h: List<String>) = columnIndex(h, "longitude", "gps_lon")
        fun gpsSpeed(h: List<String>) = columnIndex(h, "gps speed", "gps_speed")

        /** First column whose name contains "battery" - EUC Planet
         *  "Battery level", EUC World "battery" - else -1. */
        fun battery(h: List<String>) = h.indexOfFirst { it.contains("battery") }

        /** Odometer / total-distance column. EUC Planet "Total mileage" (any
         *  name containing "mileage"); EUC World has no mileage column, so fall
         *  back to its lifetime odometer "distance_total", then trip "distance". */
        fun mileage(h: List<String>): Int {
            val byMileage = h.indexOfFirst { it.contains("mileage") }
            return if (byMileage >= 0) byMileage else columnIndex(h, "distance_total", "distance")
        }
    }
}
