package com.chargesentinel.domain.monitor

import com.chargesentinel.domain.model.StationSnapshot

internal data class MonitorFilter(
    val selectedIds: Set<String> = emptySet(),
    val maxDistanceMeters: Int? = null,
    val favoriteIds: Set<String>? = null,
)

internal object FilterEngine {
    fun select(stations: List<StationSnapshot>, filter: MonitorFilter): List<StationSnapshot> {
        val maxDistance = filter.maxDistanceMeters
        val favorites = filter.favoriteIds
        return stations.filter { station ->
            (filter.selectedIds.isEmpty() || station.qrNo in filter.selectedIds) &&
                (maxDistance == null || station.distanceMeters <= maxDistance) &&
                (favorites == null || station.qrNo in favorites)
        }
    }
}
