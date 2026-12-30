package com.chargesentinel.data.local

import androidx.room.withTransaction
import com.chargesentinel.data.session.HistoryEntry
import com.chargesentinel.data.session.HistoryKind
import com.chargesentinel.domain.model.StationSnapshot
import com.chargesentinel.domain.monitor.AvailabilityChange
import com.chargesentinel.domain.monitor.FilterEngine
import com.chargesentinel.domain.monitor.MonitorConfig
import com.chargesentinel.domain.monitor.NotificationSubmission
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.map

internal class HistoryStore(private val database: ChargeDatabase) {
    private val dao = database.dao()
    val history = dao.history().map { rows ->
        rows.mapNotNull { row ->
            HistoryKind.entries.firstOrNull { it.name == row.kind }?.let { kind ->
                HistoryEntry(Instant.ofEpochMilli(row.at), kind, row.description)
            }
        }
    }

    suspend fun restore(interrupted: Boolean, now: Instant): String? = database.withTransaction {
        val reason = "上次监控因应用进程退出而中断，请重新启动监控。"
        val closed = dao.interruptSessions(now.toEpochMilli(), reason)
        dao.markStationsStale()
        dao.clearBaselines()
        if (interrupted || closed > 0) {
            dao.insertActivity(HistoryEntry(now, HistoryKind.MONITOR, reason).row())
            reason
        } else null
    }

    suspend fun latestStations(): List<StationSnapshot> = dao.latestStations().map { it.station.toSnapshot(it.stationId) }

    suspend fun add(entry: HistoryEntry) { dao.insertActivity(entry.row()) }

    suspend fun start(id: String, config: MonitorConfig, entry: HistoryEntry) = database.withTransaction {
        dao.insertSession(MonitorSessionRow(
            id = id, startedAt = entry.at.toEpochMilli(), intervalSeconds = config.intervalSeconds,
            durationMinutes = config.durationMinutes, maxDistanceMeters = config.filter.maxDistanceMeters,
            selectedCount = config.filter.selectedIds.size, favoritesOnly = config.filter.favoriteIds != null,
            alertMode = config.alert.mode.name, firstQueryAlert = config.alert.notifyOnFirstQuery, minFree = config.alert.minFree,
        ))
        add(entry)
    }

    suspend fun finish(id: String, entry: HistoryEntry) = database.withTransaction {
        dao.finishSession(id, entry.at.toEpochMilli(), entry.description)
        dao.clearBaselines()
        add(entry)
    }

    suspend fun recordFailure(entry: HistoryEntry) = database.withTransaction {
        dao.markStationsStale()
        add(entry)
    }

    suspend fun recordQuery(
        stations: List<StationSnapshot>,
        entry: HistoryEntry?,
        sessionId: String? = null,
        config: MonitorConfig? = null,
        changes: List<AvailabilityChange> = emptyList(),
        submission: NotificationSubmission? = null,
        submittedAt: Instant? = null,
    ) = database.withTransaction {
        val before = dao.stationStates().associateBy { it.stationId }
        val eligible = config?.let { FilterEngine.select(stations, it.filter).mapTo(hashSetOf()) { station -> station.qrNo } }.orEmpty()
        dao.clearLatestBatch()
        dao.upsertStations(stations.map { current ->
            val previous = before[current.qrNo]
            val free = current.free
            val values = StationValues(current)
            val baseline = when {
                sessionId == null -> null
                current.qrNo in eligible && free != null -> free
                previous?.baselineSessionId == sessionId -> previous.baselineFree
                else -> null
            }
            StationStateRow(
                current.qrNo, values, inLatestBatch = true, stale = free == null,
                lastKnownFree = free ?: previous?.lastKnownFree,
                lastKnownAt = if (free != null) values.fetchedAt else previous?.lastKnownAt,
                baselineSessionId = sessionId.takeIf { baseline != null }, baselineFree = baseline,
            )
        })
        dao.insertSnapshots(stations.filter { it.free != null }.map {
            StationSnapshotRow(stationId = it.qrNo, sessionId = sessionId, station = StationValues(it))
        })
        if (entry != null) {
            val batchId = dao.insertActivity(entry.row())
            if (sessionId != null && changes.isNotEmpty()) {
                val result = submission ?: NotificationSubmission.NOT_SUBMITTED
                dao.insertEvents(changes.map {
                    NotificationEventRow(
                        batchId = batchId, sessionId = sessionId, stationId = it.station.qrNo, stationName = it.station.stationName,
                        previousFree = it.previousFree, currentFree = it.currentFree,
                        triggeredAt = it.station.fetchedAt.toEpochMilli(), submittedAt = submittedAt?.toEpochMilli(), submissionResult = result.name,
                    )
                })
            }
        }
    }

    suspend fun clearStations() = dao.clearStationStates()

    suspend fun clear() = database.withTransaction {
        dao.clearEvents()
        dao.clearSnapshots()
        dao.clearFinishedSessions()
        dao.clearHistory()
    }

    suspend fun prune(now: Instant, days: Int) = database.withTransaction {
        val before = now.minus(days.toLong(), ChronoUnit.DAYS).toEpochMilli()
        dao.pruneEvents(before)
        dao.pruneSnapshots(before)
        dao.pruneSessions(before)
        dao.pruneHistory(before)
    }

    private fun HistoryEntry.row() = ActivityRow(at = at.toEpochMilli(), kind = kind.name, description = description)
}
