package com.eried.eucplanet.tpms

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore

/** The caps' last readings, `<app>/files/datastore/eucplanet_tpms_readings.preferences_pb`. */
val Context.tpmsReadingsDataStore: DataStore<Preferences>
        by preferencesDataStore(
            name = DataStoreTpmsReadingCache.FILE_NAME,
            // A damaged file starts empty; the caps refill it within minutes.
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        )
