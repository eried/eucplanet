package com.eried.eucplanet.tpms

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.eried.eucplanet.platform.JSONArray
import com.eried.eucplanet.platform.JSONObject
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Each cap's last reading, kept across app restarts.
 *
 * A parked cap can stay quiet for minutes, so a fresh app showed "waiting"
 * and announced nothing until the cap happened to speak, even though it had
 * said everything a minute before the app closed. The repository brings a
 * reading back only while it is younger than [TpmsPolicy.PAIRED_STALE_AFTER_MS],
 * the same age it would have kept it in memory.
 *
 * Its own small file rather than a settings field: a cap reports every minute
 * or so, and a settings write wakes everything that watches settings.
 */
interface TpmsReadingCache {

    /** Hands back the saved readings, once, whenever it can. */
    fun load(onLoaded: (List<TpmsRepository.SensorState>) -> Unit)

    /** Remembers exactly these readings, replacing whatever was stored. */
    fun save(readings: List<TpmsRepository.SensorState>)

    /** Remembers nothing. The default in tests. */
    object None : TpmsReadingCache {
        override fun load(onLoaded: (List<TpmsRepository.SensorState>) -> Unit) = Unit
        override fun save(readings: List<TpmsRepository.SensorState>) = Unit
    }
}

/** The real one: one JSON blob in its own DataStore file. */
class DataStoreTpmsReadingCache(
    private val dataStore: DataStore<Preferences>,
) : TpmsReadingCache {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = SynchronizedObject()
    private var pending: Job? = null

    override fun load(onLoaded: (List<TpmsRepository.SensorState>) -> Unit) {
        scope.launch {
            val json = runCatching { dataStore.data.first()[KEY_JSON] }.getOrNull()
            onLoaded(json?.let { fromJson(it) }.orEmpty())
        }
    }

    override fun save(readings: List<TpmsRepository.SensorState>) {
        // Pressure, temperature and battery arrive one after the other from
        // the same packet, so wait a moment and write the lot once.
        synchronized(lock) {
            pending?.cancel()
            pending = scope.launch {
                delay(SAVE_DELAY_MS)
                val json = toJson(readings)
                runCatching { dataStore.edit { it[KEY_JSON] = json } }
            }
        }
    }

    companion object {
        /** The file name, `eucplanet_tpms_readings.preferences_pb` on both platforms. */
        const val FILE_NAME = "eucplanet_tpms_readings"
        private val KEY_JSON = stringPreferencesKey("tpms_readings_json")
        private const val SAVE_DELAY_MS = 2_000L

        fun toJson(readings: List<TpmsRepository.SensorState>): String = JSONArray().apply {
            readings.forEach { s ->
                val kpa = s.kpa ?: return@forEach
                put(JSONObject().apply {
                    put("address", s.address)
                    put("kpa", kpa.toDouble())
                    s.tempC?.let { put("tempC", it.toDouble()) }
                    s.volts?.let { put("volts", it.toDouble()) }
                    s.batteryPercent?.let { put("batteryPercent", it) }
                    put("atMs", s.atMs)
                    if (s.onClock) put("onClock", true)
                })
            }
        }.toString()

        /** A damaged blob brings back nothing rather than throwing. */
        fun fromJson(json: String): List<TpmsRepository.SensorState> = runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val address = o.optString("address", "").takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                if (!o.has("kpa")) return@mapNotNull null
                TpmsRepository.SensorState(
                    address = address,
                    kpa = o.optDouble("kpa", 0.0).toFloat(),
                    tempC = if (o.has("tempC")) o.optDouble("tempC", 0.0).toFloat() else null,
                    volts = if (o.has("volts")) o.optDouble("volts", 0.0).toFloat() else null,
                    batteryPercent = if (o.has("batteryPercent")) o.optInt("batteryPercent", 0) else null,
                    atMs = o.optLong("atMs", 0L),
                    onClock = o.optBoolean("onClock", false),
                )
            }
        }.getOrDefault(emptyList())
    }
}
