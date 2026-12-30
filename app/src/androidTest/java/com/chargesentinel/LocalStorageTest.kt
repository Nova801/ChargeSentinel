package com.chargesentinel

import android.content.Context
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chargesentinel.data.local.ChargeDatabase
import com.chargesentinel.data.local.CredentialStore
import com.chargesentinel.data.local.CredentialStorageException
import com.chargesentinel.data.local.DashboardPreferences
import com.chargesentinel.data.local.HistoryStore
import com.chargesentinel.data.local.SavedSettings
import com.chargesentinel.data.local.SettingsStore
import com.chargesentinel.data.remote.ChargingRequest
import com.chargesentinel.data.session.HistoryEntry
import com.chargesentinel.data.session.HistoryKind
import com.chargesentinel.data.session.MonitorSettings
import com.chargesentinel.domain.model.StationSnapshot
import com.chargesentinel.domain.monitor.AvailabilityChange
import com.chargesentinel.domain.monitor.MonitorConfig
import com.chargesentinel.domain.monitor.NotificationSubmission
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalStorageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun credentialsSurviveReopenAndCanBeDeleted() = runBlocking<Unit> {
        val alias = "test_credential_${UUID.randomUUID()}"
        val store = CredentialStore(context, alias)
        try {
            val request = ChargingRequest.fromCurl("curl 'https://charger-user.confong.cn/user/devices?latitude=37&longitude=112' -b 'token=test-cookie'")
            store.write(request)
            val file = File(context.noBackupFilesDir, "$alias.enc")
            val first = file.readBytes()
            assertFalse(first.decodeToString().contains("test-cookie"))
            assertEquals(request.normalizedText(), CredentialStore(context, alias).read()?.normalizedText())
            store.write(request)
            val second = file.readBytes()
            assertFalse(first.contentEquals(second))
            file.writeBytes(second.copyOf(second.size - 1))
            assertTrue(runCatching { store.read() }.exceptionOrNull() is CredentialStorageException)
            store.delete()
            assertNull(CredentialStore(context, alias).read())
        } finally {
            store.delete()
        }
    }

    @Test
    fun settingsSurviveADataStoreReopen() = runBlocking<Unit> {
        val name = "test_settings_${UUID.randomUUID()}"
        val firstScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val secondScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val config = SavedSettings(
            monitor = MonitorSettings(selectedIds = setOf("012345678"), intervalSeconds = 120, durationMinutes = 60),
            favorites = setOf("012345678"), dashboard = DashboardPreferences(onlyFree = true), retentionDays = 7,
        )
        val serverDeadline = Instant.parse("2026-12-31T00:00:00Z")
        try {
            val store = SettingsStore(context, name, firstScope)
            store.writeRetryDeadline(serverDeadline)
            store.write(config)
            firstScope.coroutineContext[Job]?.cancelAndJoin()
            assertEquals(config.copy(retryNotBefore = serverDeadline), SettingsStore(context, name, secondScope).read())
        } finally {
            firstScope.coroutineContext[Job]?.cancelAndJoin()
            secondScope.coroutineContext[Job]?.cancelAndJoin()
            context.preferencesDataStoreFile(name).delete()
        }
    }

    @Test
    fun roomReopensHistoryAndPreservesTheLastValidBaselineForUnknownDevices() = runBlocking<Unit> {
        val name = "test_history_${UUID.randomUUID()}.db"
        val now = Instant.parse("2026-12-30T10:00:00Z")
        val station = StationSnapshot("012345678", "测试充电点", 80.0, 10, 8, 0, StationSnapshot.Status.NORMAL, now)
        val unknown = station.copy(status = StationSnapshot.Status.UNKNOWN, fetchedAt = now.plusSeconds(60))
        val config = MonitorConfig(60, 30)
        try {
            withDatabase(name) { database ->
                val store = HistoryStore(database)
                store.start("test-session", config, HistoryEntry(now, HistoryKind.MONITOR, "开始后台监控。"))
                store.recordQuery(
                    listOf(station), HistoryEntry(now, HistoryKind.AVAILABILITY, "首次空闲 2"), "test-session", config,
                    listOf(AvailabilityChange(station, null, 2)), NotificationSubmission.POSTED, now.plusMillis(30),
                )
                store.recordQuery(listOf(unknown), null, "test-session", config)
                val saved = database.dao().latestStations().single()
                assertTrue(saved.stale)
                assertEquals(2, saved.lastKnownFree)
                assertEquals(2, saved.baselineFree)
            }
            withDatabase(name) { database ->
                val store = HistoryStore(database)
                assertEquals(listOf(unknown), store.latestStations())
                assertEquals(2, store.history.first().size)
                assertEquals(now.plusMillis(30).toEpochMilli(), database.dao().eventsForSession("test-session").single().submittedAt)
                assertNotNull(store.restore(interrupted = false, now.plusSeconds(90)))
                assertEquals("INTERRUPTED", database.dao().session("test-session")?.state)
                assertNull(database.dao().latestStations().single().baselineFree)
                store.clear()
                assertTrue(store.history.first().isEmpty())
                assertTrue(database.dao().eventsForSession("test-session").isEmpty())
                assertNull(database.dao().session("test-session"))
                assertEquals(listOf(unknown), store.latestStations())
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private suspend fun withDatabase(name: String, block: suspend (ChargeDatabase) -> Unit) {
        val database = Room.databaseBuilder(context, ChargeDatabase::class.java, name).build()
        try {
            block(database)
        } finally {
            database.close()
        }
    }
}
