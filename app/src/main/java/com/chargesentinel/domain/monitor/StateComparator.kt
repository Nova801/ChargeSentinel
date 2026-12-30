package com.chargesentinel.domain.monitor

import com.chargesentinel.domain.model.StationSnapshot

internal enum class AlertMode { INCREASE, FROM_FULL, THRESHOLD }

internal data class AlertRule(
    val mode: AlertMode = AlertMode.INCREASE,
    val notifyOnFirstQuery: Boolean = true,
    val minFree: Int = 2,
) {
    init { require(minFree > 0) }
}

internal data class AvailabilityChange(
    val station: StationSnapshot,
    val previousFree: Int?,
    val currentFree: Int,
)

internal enum class NotificationSubmission(val label: String) {
    POSTED("已向系统提交空闲提醒。"),
    UNAVAILABLE("通知权限或空闲提醒渠道不可用。"),
    NOT_SUBMITTED("未提交系统通知。"),
}

/** One comparator per monitor session. Missing or unknown stations keep their last valid baseline. */
internal class StateComparator(private val rule: AlertRule) {
    private val baseline = mutableMapOf<String, Int>()

    fun compare(stations: List<StationSnapshot>): List<AvailabilityChange> = buildList {
        for (station in stations) {
            if (station.total <= 0 || station.disabled !in 0..station.total ||
                station.used !in 0..(station.total - station.disabled)
            ) continue
            val free = station.free ?: continue
            val previous = baseline.put(station.qrNo, free)
            if (previous == null && !rule.notifyOnFirstQuery) continue
            val before = previous ?: 0
            val alert = when (rule.mode) {
                AlertMode.INCREASE -> free > before
                AlertMode.FROM_FULL -> before == 0 && free > 0
                AlertMode.THRESHOLD -> before < rule.minFree && free >= rule.minFree
            }
            if (alert) add(AvailabilityChange(station, previous, free))
        }
    }
}
