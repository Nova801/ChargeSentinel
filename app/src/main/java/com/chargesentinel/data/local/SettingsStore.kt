package com.chargesentinel.data.local

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.chargesentinel.data.session.MonitorSettings
import com.chargesentinel.domain.monitor.AlertMode
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first

internal data class DashboardPreferences(val onlyFree: Boolean = false, val onlyFavorites: Boolean = false, val distanceOrder: Boolean = true)

internal data class SavedSettings(
    val monitor: MonitorSettings = MonitorSettings(),
    val favorites: Set<String> = emptySet(),
    val dashboard: DashboardPreferences = DashboardPreferences(),
    val retentionDays: Int = 30,
    val retryNotBefore: Instant? = null,
)

internal class SettingsStore(
    context: Context, name: String, scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
) {
    private val preferences = PreferenceDataStoreFactory.create(scope = scope) { context.preferencesDataStoreFile(name) }

    suspend fun read(): SavedSettings {
        val data = preferences.data.first()
        return SavedSettings(
            monitor = MonitorSettings(
                selectedIds = data[SELECTED].orEmpty(),
                maxDistanceMeters = data[DISTANCE]?.takeIf { it >= 0 },
                intervalSeconds = data[INTERVAL]?.takeIf { it in listOf(60, 120, 300) } ?: 60,
                durationMinutes = data[DURATION]?.takeIf { it in listOf(30, 60, 120, 240) } ?: 120,
                notifyOnFirstQuery = data[FIRST] ?: true,
                alertMode = AlertMode.entries.firstOrNull { it.name == data[MODE] } ?: AlertMode.INCREASE,
                minFree = data[MIN_FREE]?.takeIf { it > 0 } ?: 2,
                favoriteOnly = data[MONITOR_FAVORITES] ?: false,
            ),
            favorites = data[FAVORITES].orEmpty(),
            dashboard = DashboardPreferences(data[ONLY_FREE] ?: false, data[ONLY_FAVORITES] ?: false, data[DISTANCE_ORDER] ?: true),
            retentionDays = data[RETENTION]?.takeIf { it in RETENTION_OPTIONS } ?: 30,
            retryNotBefore = data[RETRY_NOT_BEFORE]?.let(Instant::ofEpochMilli),
        )
    }

    suspend fun write(settings: SavedSettings) {
        val monitor = settings.monitor
        preferences.edit {
            it[SELECTED] = monitor.selectedIds
            if (monitor.maxDistanceMeters == null) it.remove(DISTANCE) else it[DISTANCE] = monitor.maxDistanceMeters
            it[INTERVAL] = monitor.intervalSeconds
            it[DURATION] = monitor.durationMinutes
            it[FIRST] = monitor.notifyOnFirstQuery
            it[MODE] = monitor.alertMode.name
            it[MIN_FREE] = monitor.minFree
            it[MONITOR_FAVORITES] = monitor.favoriteOnly
            it[FAVORITES] = settings.favorites
            it[ONLY_FREE] = settings.dashboard.onlyFree
            it[ONLY_FAVORITES] = settings.dashboard.onlyFavorites
            it[DISTANCE_ORDER] = settings.dashboard.distanceOrder
            it[RETENTION] = settings.retentionDays
        }
    }

    suspend fun writeRetryDeadline(deadline: Instant?) {
        preferences.edit { if (deadline == null) it.remove(RETRY_NOT_BEFORE) else it[RETRY_NOT_BEFORE] = deadline.toEpochMilli() }
    }

    companion object {
        val RETENTION_OPTIONS = listOf(7, 30, 90)
        private val SELECTED = stringSetPreferencesKey("monitor_ids")
        private val DISTANCE = intPreferencesKey("monitor_distance")
        private val INTERVAL = intPreferencesKey("monitor_interval")
        private val DURATION = intPreferencesKey("monitor_duration")
        private val FIRST = booleanPreferencesKey("first_query_alert")
        private val MODE = stringPreferencesKey("alert_mode")
        private val MIN_FREE = intPreferencesKey("min_free")
        private val MONITOR_FAVORITES = booleanPreferencesKey("monitor_favorites_only")
        private val FAVORITES = stringSetPreferencesKey("favorite_ids")
        private val ONLY_FREE = booleanPreferencesKey("show_only_free")
        private val ONLY_FAVORITES = booleanPreferencesKey("show_only_favorites")
        private val DISTANCE_ORDER = booleanPreferencesKey("sort_by_distance")
        private val RETENTION = intPreferencesKey("history_retention_days")
        private val RETRY_NOT_BEFORE = longPreferencesKey("retry_not_before")
    }
}
