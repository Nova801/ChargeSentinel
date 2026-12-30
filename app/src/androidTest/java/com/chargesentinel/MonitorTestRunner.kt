package com.chargesentinel

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.test.runner.AndroidJUnitRunner
import com.chargesentinel.data.remote.ChargingApi
import com.chargesentinel.data.remote.HttpClient
import com.chargesentinel.data.repository.ChargingRepository
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentLinkedQueue
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class IsolatedTestRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application =
        super.newApplication(cl, IsolatedTestApplication::class.java.name, context)
}

class IsolatedTestApplication : ChargeSentinelApplication() {
    internal override val storageNamespace = "charge_sentinel_ui_test"
}

class MonitorTestRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application =
        super.newApplication(cl, MonitorTestApplication::class.java.name, context)
}

class MonitorTestApplication : ChargeSentinelApplication() {
    internal override val storageNamespace = "charge_sentinel_test"
    val queries = AtomicInteger()
    val queryStarts = ConcurrentLinkedQueue<Long>()

    internal override fun createRepository(): ChargingRepository {
        val client = HttpClient.instance.newBuilder().addInterceptor { chain ->
            queryStarts.add(SystemClock.elapsedRealtime())
            val used = (10 - queries.getAndIncrement()).coerceAtLeast(0)
            val payload = """{"code":200,"data":[{"qrNo":"012345678","stationName":"测试充电点",
                "distance":80,"onlineStatus":1,"deviceStatus":1,
                "itemStatusNum":{"totalNum":10,"useNum":$used,"disableNum":0}}]}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(payload.toResponseBody("application/json".toMediaType())).build()
        }.build()
        return ChargingRepository(ChargingApi(client))
    }
}
