package com.chargesentinel.data.repository

import com.chargesentinel.data.remote.ChargingApi
import com.chargesentinel.data.remote.ChargingException
import com.chargesentinel.data.remote.ChargingRequest
import com.chargesentinel.domain.model.StationSnapshot
import java.time.Clock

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
}
