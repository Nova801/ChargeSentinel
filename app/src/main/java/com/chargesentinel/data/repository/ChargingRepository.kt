package com.chargesentinel.data.repository

import com.chargesentinel.data.remote.ChargingApi
import com.chargesentinel.data.remote.ChargingException
import com.chargesentinel.data.remote.ChargingRequest
import com.chargesentinel.domain.model.StationSnapshot
import com.chargesentinel.domain.monitor.MonitorQueryResult
import com.chargesentinel.domain.monitor.MonitorQueryResult.Failure.Reason
import java.time.Clock
import java.time.DateTimeException
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class ChargingRepository internal constructor(
    private val api: ChargingApi,
    private val clock: Clock = Clock.systemUTC(),
) {
    constructor() : this(ChargingApi())

    /** 返回本轮有效快照。查询失败时抛出 [ChargingException]，调用方可以继续保留上次结果。 */
    suspend fun fetchStations(request: ChargingRequest): List<StationSnapshot> {
        val devices = api.fetchDevices(request)
        val fetchedAt = clock.instant()
        return devices.map { device ->
            StationSnapshot(
                qrNo = device.qrNo,
                stationName = device.stationName,
                distanceMeters = device.distanceMeters,
                total = device.total,
                used = device.used,
                disabled = device.disabled,
                status = if (device.isNormal) StationSnapshot.Status.NORMAL else StationSnapshot.Status.UNKNOWN,
                fetchedAt = fetchedAt,
            )
        }
    }

    internal suspend fun fetchForMonitor(request: ChargingRequest): MonitorQueryResult = try {
        MonitorQueryResult.Success(fetchStations(request))
    } catch (error: ChargingException) {
        val reason = when (error.kind) {
            ChargingException.Kind.AUTHORIZATION -> Reason.AUTHORIZATION
            ChargingException.Kind.RATE_LIMITED -> Reason.RATE_LIMITED
            ChargingException.Kind.TIMEOUT, ChargingException.Kind.NETWORK -> Reason.NETWORK
            ChargingException.Kind.SERVICE_UNAVAILABLE -> Reason.SERVICE
            ChargingException.Kind.INVALID_RESPONSE -> Reason.INVALID_DATA
            ChargingException.Kind.INVALID_REQUEST, ChargingException.Kind.REQUEST_REJECTED -> Reason.REJECTED
        }
        MonitorQueryResult.Failure(reason, error.message.orEmpty(), error.retryAfter?.let { parseRetryAfter(it, clock.instant()) })
    }
}

private fun parseRetryAfter(value: String, receivedAt: Instant): Instant? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    return try {
        val deadline = if (trimmed.all { it in '0'..'9' }) {
            val seconds = trimmed.toLongOrNull() ?: return null
            receivedAt.plusSeconds(seconds)
        } else {
            ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
        }
        // The absolute deadline is stored as epoch milliseconds.
        if (!deadline.isAfter(receivedAt)) return null
        val millis = deadline.toEpochMilli()
        Instant.ofEpochMilli(if (deadline.nano % 1_000_000 == 0) millis else Math.addExact(millis, 1))
    } catch (_: DateTimeException) {
        null
    } catch (_: ArithmeticException) {
        null
    }
}
