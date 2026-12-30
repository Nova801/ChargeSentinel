package com.chargesentinel

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.chargesentinel.data.local.CredentialStore
import com.chargesentinel.data.session.AuthorizationState
import com.chargesentinel.data.session.HistoryKind
import com.chargesentinel.data.session.MonitorSettings
import com.chargesentinel.notification.NotificationHelper
import com.chargesentinel.service.MonitorService
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class MonitorServiceTest {
    @Test
    fun pollsAfterTheActivityStopsAndStopsFromTheNotification() = runBlocking<Unit> {
        val target = ApplicationProvider.getApplicationContext<Application>()
        assumeTrue("后台服务测试使用独立的 MonitorTestRunner", target is MonitorTestApplication)
        val app = target as MonitorTestApplication
        val arguments = InstrumentationRegistry.getArguments()
        val intervalSeconds = arguments.getString("monitorIntervalSeconds", "60").toInt()
        require(intervalSeconds in setOf(60, 120, 300))
        assertTrue("请先在手机上允许充电哨兵发送通知", NotificationHelper(app).permissionGranted())
        val session = app.chargeSession
        val stored = CredentialStore(app, "${app.storageNamespace}_request_v1")
        val manager = app.getSystemService(NotificationManager::class.java)
        val curl = File.createTempFile("test-request", ".txt", app.cacheDir)
        curl.writeText("curl 'https://charger-user.confong.cn/user/devices?latitude=37&longitude=112'")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                withTimeout(5_000) { session.state.first { !it.isRestoring } }
                scenario.onActivity {
                    session.deleteAuthorization { MonitorService.stop(app, session) }
                }
                withTimeout(5_000) { session.state.first { it.authorization == AuthorizationState.MISSING && !it.isImporting } }
                scenario.onActivity {
                    session.clearHistory()
                    session.updateMonitor(MonitorSettings(intervalSeconds = intervalSeconds))
                    app.queries.set(0)
                    app.queryStarts.clear()
                    session.importAuthorization(app.contentResolver, Uri.fromFile(curl))
                }
                withTimeout(5_000) { session.state.first { it.authorization == AuthorizationState.UNVERIFIED && !it.isImporting } }
                withTimeout(5_000) { session.state.first { it.history.isEmpty() } }
                scenario.onActivity { session.query() }
                withTimeout(5_000) { session.state.first { it.canStartMonitoring } }
                assertNotNull(stored.read())
                scenario.onActivity { MonitorService.start(app, session) }
                withTimeout(10_000) { session.state.first { it.history.any { entry -> entry.kind == HistoryKind.AVAILABILITY } } }
                assertEquals(2, app.queries.get())
                withTimeout(5_000) {
                    while (manager.activeNotifications.none { it.notification.channelId == NotificationHelper.AVAILABILITY_CHANNEL }) delay(50)
                }

                scenario.moveToState(Lifecycle.State.CREATED)
                val background = withTimeout(intervalSeconds * 1_000L + 30_000L) {
                    session.state.first { it.history.count { entry -> entry.kind == HistoryKind.AVAILABILITY } == 2 }
                }
                assertTrue(background.isMonitoring)
                assertEquals(2, background.stations.single().free)
                val starts = app.queryStarts.toList()
                assertEquals(3, starts.size)
                val measuredInterval = starts[2] - starts[1]
                assertTrue("Measured interval: $measuredInterval ms", measuredInterval >= intervalSeconds * 1000L)
                Log.i("ChargeSentinelDeviceTest", "requested_interval_s=$intervalSeconds measured_interval_ms=$measuredInterval")
                val ongoing = manager.activeNotifications.single { it.id == NotificationHelper.STATUS_ID }.notification
                val stop = ongoing.actions.single { it.title == "停止监控" }.actionIntent
                assertNotNull(stop)
                stop.send()
                val stopped = withTimeout(10_000) { session.state.first { !it.isMonitoring } }
                assertEquals("已手动停止监控", stopped.monitorMessage)
                withTimeout(5_000) {
                    while (manager.activeNotifications.any { it.id == NotificationHelper.STATUS_ID }) delay(50)
                }
                scenario.onActivity {
                    session.deleteAuthorization { MonitorService.stop(app, session) }
                    session.clearHistory()
                }
                withTimeout(5_000) { session.state.first { it.authorization == AuthorizationState.MISSING && !it.isImporting } }
            }
        } finally {
            app.stopService(Intent(app, MonitorService::class.java))
            NotificationHelper(app).clearPreviousSession()
            curl.delete()
        }
    }
}
