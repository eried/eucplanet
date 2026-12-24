package com.eried.eucplanet.ui.recording

import com.eried.eucplanet.data.model.TripRecord
import com.eried.eucplanet.data.sync.TripCsvMeta
import com.eried.eucplanet.data.sync.TripFile
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.util.TripCsv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** What one import did, in trips. */
data class TripImportResult(
    /** Added to the list. */
    val imported: Int = 0,
    /** In the list already, with the same content: left as they are. */
    val skipped: Int = 0,
    /** No trip in the file, or it could not be saved. */
    val failed: Int = 0,
    /** Of [imported], those with no time the app can read: dated now. */
    val undated: Int = 0,
)

/**
 * Turns the files the rider picked into trips, the same on both phones: the
 * CSV goes into the trips folder and its row into the list, with the name and
 * the wheel the file carries.
 *
 * Logs from EUC World and WheelLog are rewritten into the app's own columns
 * first. One bad file does not end the import, and a trip that is in the list
 * already is skipped, so an archive that overlaps an older one can be
 * imported whole.
 */
class TripImporter(private val trips: RecordingTrips) {
    private var known: MutableList<TripRecord>? = null

    /** What the import did so far. */
    var result = TripImportResult()
        private set

    /** Imports one file. A bad one is counted, it never throws for it. */
    suspend fun add(file: ImportedFile) {
        val rows = known ?: trips.allTrips.first().toMutableList().also { known = it }
        val one = try {
            importOne(file, rows)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Import of ${file.name} failed", e)
            TripImportResult(failed = 1)
        }
        result = TripImportResult(
            result.imported + one.imported, result.skipped + one.skipped,
            result.failed + one.failed, result.undated + one.undated,
        )
    }

    private suspend fun importOne(file: ImportedFile, known: MutableList<TripRecord>): TripImportResult {
        val baseName = baseNameOf(file.name)
        val text = file.bytes.decodeToString().removePrefix("\uFEFF")
        // Stored verbatim, a foreign log mis-parses: the column fallbacks land
        // on speed averages instead of lat/lon, or metres read as kilometres.
        // Other formats pass through untouched.
        val converted = fromEucWorldOrNull(text) ?: fromWheelLogOrNull(text)
        val bytes = converted?.encodeToByteArray() ?: file.bytes
        val lines = (converted ?: text).lines()
        val rows = quadsOf(lines)
        if (rows.isEmpty()) return TripImportResult(failed = 1)

        // writeImportedTrip gives a taken name a counter: a_1.csv.
        val sameName = Regex(Regex.escape(baseName) + "(_\\d+)?\\.csv", RegexOption.IGNORE_CASE)
        if (known.any { sameName.matches(it.fileName) && trips.readTripBytes(it)?.contentEquals(bytes) == true }) {
            return TripImportResult(skipped = 1)
        }

        val fileName = trips.writeImportedTrip(baseName, bytes)
        // One shared definition: duration from first..last timestamp, distance
        // from the odometer's steps or the GPS track, never the raw odometer
        // reading, which is the lifetime total.
        val metrics = TripCsv.metricsFrom(rows)
        val meta = TripCsvMeta.read(LinesFile(fileName, lines))
        val now = System.currentTimeMillis()
        val trip = TripRecord(
            startTime = if (metrics.valid) metrics.startMs else now,
            endTime = if (metrics.valid) metrics.endMs else now,
            fileName = fileName,
            distanceKm = metrics.distanceKm,
            sampleCount = rows.size,
            customName = meta.name,
            wheelMetaJson = meta.wheelJson,
        )
        known.add(trip.copy(id = trips.insertTrip(trip)))
        return TripImportResult(imported = 1, undated = if (metrics.valid) 0 else 1)
    }

    /**
     * The name to save under, without its extension: only the last part of a
     * zip entry (a zip made from a folder names it trips/a.csv), so nothing
     * lands outside the trips folder.
     */
    private fun baseNameOf(entry: String): String {
        val name = entry.substringAfterLast('/').substringAfterLast('\\').trim()
        val base = if (name.endsWith(".csv", ignoreCase = true)) name.dropLast(4) else name
        return base.ifBlank { "imported_${System.currentTimeMillis()}" }
    }

    /** The rows as the trip metrics read them, whatever the columns are called. */
    private fun quadsOf(lines: List<String>): List<TripCsv.Quad> {
        val header = lines.firstOrNull()?.lowercase()?.split(",")?.map { it.trim() } ?: return emptyList()
        val dateIdx = TripCsv.Columns.date(header).takeIf { it >= 0 } ?: 0
        val latIdx = TripCsv.Columns.latitude(header).takeIf { it >= 0 } ?: 6
        val lonIdx = TripCsv.Columns.longitude(header).takeIf { it >= 0 } ?: 7
        val mileageIdx = TripCsv.Columns.mileage(header).takeIf { it >= 0 } ?: 8
        val rows = ArrayList<TripCsv.Quad>(lines.size)
        for (i in 1 until lines.size) {
            val line = lines[i].trim()
            if (line.isEmpty()) continue
            val parts = line.split(",")
            if (parts.size < 2) continue
            rows.add(
                TripCsv.Quad(
                    date = parts.getOrNull(dateIdx)?.trim().orEmpty(),
                    lat = parts.getOrNull(latIdx)?.trim()?.toDoubleOrNull() ?: 0.0,
                    lon = parts.getOrNull(lonIdx)?.trim()?.toDoubleOrNull() ?: 0.0,
                    mileage = parts.getOrNull(mileageIdx)?.trim()?.toFloatOrNull() ?: 0f,
                )
            )
        }
        return rows
    }

    /**
     * Returns the CSV converted to the canonical column layout when it is a
     * euc.world native app export (detected by its `datetime` + `gps_lat`
     * header), else null. Wheel identity from euc.world's extra column
     * (both the 2023 `eucModel` and current `euc.model` key spellings)
     * moves into our Extra column as wheel.* events; phone metadata is
     * dropped. Timestamps lose their timezone suffix so every parser in
     * the ecosystem keeps the ride's wall-clock.
     */
    private fun fromEucWorldOrNull(text: String): String? {
        val nl = text.indexOf('\n')
        if (nl <= 0) return null
        val hdr = text.substring(0, nl).trim().split(",").map { it.trim().lowercase() }
        if (!hdr.contains("datetime") || !hdr.contains("gps_lat")) return null
        fun col(name: String) = hdr.indexOf(name)
        val iDate = col("datetime"); val iSpeed = col("speed"); val iVolt = col("voltage")
        val iTemp = col("temp"); val iBatt = col("battery"); val iAlt = col("gps_alt")
        val iLat = col("gps_lat"); val iLon = col("gps_lon"); val iMil = col("distance_total")
        val iGps = col("gps_speed"); val iCur = col("current"); val iExtra = col("extra")
        val tzTail = Regex("([+-]\\d{2}:?\\d{2})$")

        val lines = text.split('\n')
        val id = HashMap<String, String>()
        val keyMap = mapOf(
            "euc.name" to "name", "eucBluetoothName" to "name",
            "euc.serial" to "serial", "eucSerial" to "serial",
            "euc.model" to "model", "eucModel" to "model",
            "euc.make" to "brand",
            "euc.firmware" to "firmware", "eucFirmware" to "firmware",
            "eucBluetoothAddress" to "mac",
        )
        if (iExtra >= 0) {
            for (i in 1 until minOf(lines.size, 400)) {
                val extra = lines[i].trim('\r').split(",").getOrNull(iExtra)?.trim() ?: continue
                val eq = extra.indexOf('=')
                if (eq <= 0) continue
                val k = keyMap[extra.substring(0, eq).trim()] ?: continue
                if (!id.containsKey(k)) id[k] = extra.substring(eq + 1).trim()
            }
        }
        val pairs = ArrayList<String>()
        id["name"]?.let { pairs.add("wheel.name=$it") }
        id["mac"]?.let { pairs.add("wheel.mac=" + it.replace(":", "").replace("-", "").uppercase()) }
        id["brand"]?.let { pairs.add("wheel.brand=$it") }
        id["model"]?.let { pairs.add("wheel.model=$it") }
        id["serial"]?.let { pairs.add("wheel.serial=$it") }
        id["firmware"]?.let { pairs.add("wheel.firmware=$it") }

        val sb = StringBuilder(text.length)
        sb.append(HEADER)
        var out = 0
        for (i in 1 until lines.size) {
            val line = lines[i].trim('\r')
            if (line.isBlank()) continue
            val c = line.split(",")
            fun cell(idx: Int) = if (idx >= 0) (c.getOrNull(idx)?.trim() ?: "") else ""
            val date = cell(iDate).replace(tzTail, "")
            if (date.isBlank()) continue
            sb.append(date).append(',')
                .append(cell(iSpeed)).append(',')
                .append(cell(iVolt)).append(',')
                .append(cell(iTemp)).append(',')
                .append(cell(iBatt)).append(',')
                .append(cell(iAlt)).append(',')
                .append(cell(iLat)).append(',')
                .append(cell(iLon)).append(',')
                .append(cell(iMil)).append(',')
                .append(cell(iGps)).append(',')
                .append(cell(iCur))
                .append(",,,,,,,") // empty PWM, G-Forces, Torque, Phase current, then Extra
                .append(if (out < pairs.size) pairs[out] else "")
                .append('\n')
            out++
        }
        if (out == 0) return null
        Log.i(TAG, "Import: converted euc.world CSV ($out rows, wheel: ${id["model"] ?: id["name"] ?: "unknown"})")
        return sb.toString()
    }

    /**
     * Returns the log in the app's own columns when it is a WheelLog one
     * (date and time in two columns, the odometer in metres), else null. The
     * GPS columns are only there when the rider logged GPS.
     */
    private fun fromWheelLogOrNull(text: String): String? {
        val nl = text.indexOf('\n')
        if (nl <= 0) return null
        val hdr = text.substring(0, nl).trim().split(",").map { it.trim().lowercase() }
        if (!hdr.containsAll(listOf("date", "time", "totaldistance"))) return null
        val iDate = hdr.indexOf("date")
        val iTime = hdr.indexOf("time")
        val iTotal = hdr.indexOf("totaldistance")
        // The app's columns from Speed to Altitude, then from GPS speed on.
        val before = listOf("speed", "voltage", "system_temp", "battery_level", "gps_alt", "latitude", "longitude").map(hdr::indexOf)
        val iGpsSpeed = hdr.indexOf("gps_speed")
        val iCurrent = hdr.indexOf("current")
        val iPwm = hdr.indexOf("pwm")
        val iTorque = hdr.indexOf("torque")
        val iPhase = hdr.indexOf("phase_current")

        val sb = StringBuilder(text.length)
        sb.append(HEADER)
        var out = 0
        for (raw in text.lineSequence().drop(1)) {
            val c = raw.trim().split(",")
            fun cell(idx: Int) = if (idx >= 0) c.getOrNull(idx)?.trim().orEmpty() else ""
            if (cell(iDate).isEmpty() || cell(iTime).isEmpty()) continue
            sb.append(cell(iDate)).append(' ').append(cell(iTime)).append(',')
            before.forEach { sb.append(cell(it)).append(',') }
            sb.append(cell(iTotal).toDoubleOrNull()?.let { (it / 1000.0).toString() } ?: "").append(',')
                .append(cell(iGpsSpeed)).append(',')
                .append(cell(iCurrent)).append(',')
                .append(cell(iPwm)).append(',')
                .append(",,,") // no G-Forces in a WheelLog log
                .append(cell(iTorque)).append(',')
                .append(cell(iPhase)).append(',')
                .append('\n')
            out++
        }
        if (out == 0) return null
        Log.i(TAG, "Import: converted WheelLog CSV ($out rows)")
        return sb.toString()
    }

    /** The file just written, read back from memory. */
    private class LinesFile(override val name: String, private val lines: List<String>) : TripFile {
        override fun exists() = true
        override fun length() = lines.sumOf { it.length + 1L }
        override fun lastModified() = 0L
        override fun readBytes() = lines.joinToString("\n").encodeToByteArray()
        override fun setLastModified(ms: Long) = false
        override fun delete() = false
        override fun <R> useLines(block: (Sequence<String>) -> R): R = block(lines.asSequence())
    }

    private companion object {
        const val TAG = "TripImporter"
        const val HEADER = "Date,Speed,Voltage,Temperature,Battery level,Altitude,Latitude,Longitude,Total mileage," +
            "GPS speed,Current,PWM,G-Force,G-Force X,G-Force Y,Torque,Phase current,Extra\n"
    }
}
