package com.chargesentinel.domain.model

import java.time.Instant

data class StationSnapshot(
    val qrNo: String,
    val stationName: String,
    val distanceMeters: Double,
    val total: Int,
    val used: Int,
    val disabled: Int,
    val status: Status,
    val fetchedAt: Instant,
) {
    enum class Status { NORMAL, UNKNOWN }

    val free: Int?
        get() = if (status == Status.NORMAL) total - used - disabled else null
}
