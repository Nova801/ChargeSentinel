package com.chargesentinel.data.local

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import com.chargesentinel.domain.model.StationSnapshot
import java.time.Instant
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "monitor_sessions", indices = [Index("endedAt")])
internal data class MonitorSessionRow(
    @PrimaryKey val id: String,
    val startedAt: Long,
    val endedAt: Long? = null,
    val state: String = "RUNNING",
    val stopReason: String? = null,
    val intervalSeconds: Int,
    val durationMinutes: Int,
    val maxDistanceMeters: Int?,
    val selectedCount: Int,
    val favoritesOnly: Boolean,
    val alertMode: String,
    val firstQueryAlert: Boolean,
    val minFree: Int,
)

internal data class StationValues(
    val name: String,
    val distanceMeters: Double,
    val total: Int,
    val used: Int,
    val disabled: Int,
    val status: String,
    val fetchedAt: Long,
) {
    constructor(station: StationSnapshot) : this(
        station.stationName, station.distanceMeters, station.total, station.used, station.disabled,
        station.status.name, station.fetchedAt.toEpochMilli(),
    )

    fun toSnapshot(id: String) = StationSnapshot(
        id, name, distanceMeters, total, used, disabled,
        if (status == StationSnapshot.Status.NORMAL.name) StationSnapshot.Status.NORMAL else StationSnapshot.Status.UNKNOWN,
        Instant.ofEpochMilli(fetchedAt),
    )
}

@Entity(tableName = "station_states")
internal data class StationStateRow(
    @PrimaryKey val stationId: String,
    @Embedded val station: StationValues,
    val inLatestBatch: Boolean,
    val stale: Boolean,
    val lastKnownFree: Int?,
    val lastKnownAt: Long?,
    val baselineSessionId: String?,
    val baselineFree: Int?,
)

@Entity(tableName = "station_snapshots", indices = [Index("fetchedAt")])
internal data class StationSnapshotRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val stationId: String,
    val sessionId: String?,
    @Embedded val station: StationValues,
)

@Entity(tableName = "notification_events", indices = [Index("triggeredAt"), Index("batchId")])
internal data class NotificationEventRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val batchId: Long,
    val sessionId: String,
    val stationId: String,
    val stationName: String,
    val previousFree: Int?,
    val currentFree: Int,
    val triggeredAt: Long,
    val submittedAt: Long?,
    val submissionResult: String,
)

@Entity(tableName = "activity_history", indices = [Index("at")])
internal data class ActivityRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val kind: String,
    val description: String,
)

@Dao
internal interface ChargeDao {
    @Query("SELECT * FROM activity_history ORDER BY at DESC, id DESC LIMIT 200")
    fun history(): Flow<List<ActivityRow>>

    @Insert suspend fun insertActivity(row: ActivityRow): Long

    @Insert suspend fun insertSession(row: MonitorSessionRow)

    @Query("UPDATE monitor_sessions SET endedAt = :at, state = 'STOPPED', stopReason = :reason WHERE id = :id AND endedAt IS NULL")
    suspend fun finishSession(id: String, at: Long, reason: String)

    @Query("UPDATE monitor_sessions SET endedAt = :at, state = 'INTERRUPTED', stopReason = :reason WHERE endedAt IS NULL")
    suspend fun interruptSessions(at: Long, reason: String): Int

    @Query("SELECT * FROM station_states")
    suspend fun stationStates(): List<StationStateRow>

    @Query("SELECT * FROM station_states WHERE inLatestBatch = 1 ORDER BY distanceMeters, stationId")
    suspend fun latestStations(): List<StationStateRow>

    @Upsert suspend fun upsertStations(rows: List<StationStateRow>)

    @Query("UPDATE station_states SET stale = 1, inLatestBatch = 0")
    suspend fun clearLatestBatch()

    @Query("UPDATE station_states SET stale = 1 WHERE stale = 0")
    suspend fun markStationsStale()

    @Query("UPDATE station_states SET baselineSessionId = NULL, baselineFree = NULL WHERE baselineSessionId IS NOT NULL")
    suspend fun clearBaselines()

    @Insert suspend fun insertSnapshots(rows: List<StationSnapshotRow>)

    @Insert suspend fun insertEvents(rows: List<NotificationEventRow>)

    @Query("SELECT * FROM notification_events WHERE sessionId = :sessionId ORDER BY id")
    suspend fun eventsForSession(sessionId: String): List<NotificationEventRow>

    @Query("SELECT * FROM monitor_sessions WHERE id = :id")
    suspend fun session(id: String): MonitorSessionRow?

    @Query("DELETE FROM activity_history WHERE at < :before") suspend fun pruneHistory(before: Long)
    @Query("DELETE FROM station_snapshots WHERE fetchedAt < :before") suspend fun pruneSnapshots(before: Long)
    @Query("DELETE FROM notification_events WHERE triggeredAt < :before") suspend fun pruneEvents(before: Long)
    @Query("DELETE FROM monitor_sessions WHERE endedAt < :before") suspend fun pruneSessions(before: Long)
    @Query("DELETE FROM activity_history") suspend fun clearHistory()
    @Query("DELETE FROM station_snapshots") suspend fun clearSnapshots()
    @Query("DELETE FROM notification_events") suspend fun clearEvents()
    @Query("DELETE FROM monitor_sessions WHERE endedAt IS NOT NULL") suspend fun clearFinishedSessions()
    @Query("DELETE FROM station_states") suspend fun clearStationStates()
}

@Database(
    entities = [MonitorSessionRow::class, StationStateRow::class, StationSnapshotRow::class, NotificationEventRow::class, ActivityRow::class],
    version = 1,
    exportSchema = true,
)
internal abstract class ChargeDatabase : RoomDatabase() {
    abstract fun dao(): ChargeDao
}
