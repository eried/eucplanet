package com.eried.eucplanet.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.eried.eucplanet.data.model.AlarmRule
import kotlinx.coroutines.flow.Flow

@Dao
interface AlarmDao {
    @Query("SELECT * FROM alarm_rules ORDER BY sortOrder ASC, id ASC")
    fun observeAll(): Flow<List<AlarmRule>>

    /** Enabled rules in list order, re-emitted whenever the table
     *  changes, so the alarm engine can hold them instead of querying per
     *  telemetry frame. */
    @Query("SELECT * FROM alarm_rules WHERE enabled = 1 ORDER BY sortOrder ASC, id ASC")
    fun observeEnabled(): Flow<List<AlarmRule>>

    @Query("SELECT * FROM alarm_rules ORDER BY sortOrder ASC, id ASC")
    suspend fun getAll(): List<AlarmRule>

    @Insert
    suspend fun insert(rule: AlarmRule): Long

    @Update
    suspend fun update(rule: AlarmRule)

    @Delete
    suspend fun delete(rule: AlarmRule)

    @Query("DELETE FROM alarm_rules")
    suspend fun deleteAll()

    /**
     * Swaps the whole rule set in one transaction. As a delete followed by one
     * insert per rule, a failure part way (a full disk, the restore's scope
     * cancelled) left the rider's safety alarms wiped or half restored, and
     * the alarm engine briefly saw no rules at all.
     */
    @Transaction
    suspend fun replaceAll(rules: List<AlarmRule>) {
        deleteAll()
        rules.forEach { insert(it) }
    }

    @Query("SELECT COALESCE(MAX(sortOrder), 0) + 1 FROM alarm_rules")
    suspend fun nextSortOrder(): Int
}
