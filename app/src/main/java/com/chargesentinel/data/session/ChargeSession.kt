package com.chargesentinel.data.session

import android.content.ContentResolver
import android.net.Uri
import com.chargesentinel.data.local.CredentialStorageException
import com.chargesentinel.data.local.CredentialStore
import com.chargesentinel.data.local.DashboardPreferences
import com.chargesentinel.data.local.HistoryStore
import com.chargesentinel.data.local.SavedSettings
import com.chargesentinel.data.local.SettingsStore
import com.chargesentinel.data.remote.ChargingException
import com.chargesentinel.data.remote.ChargingRequest
import com.chargesentinel.data.remote.readChargingRequest
import com.chargesentinel.data.repository.ChargingRepository
import com.chargesentinel.domain.model.StationSnapshot
import com.chargesentinel.domain.monitor.AlertMode
import com.chargesentinel.domain.monitor.AlertRule
import com.chargesentinel.domain.monitor.AvailabilityChange
import com.chargesentinel.domain.monitor.MonitorConfig
import com.chargesentinel.domain.monitor.MonitorFilter
import com.chargesentinel.domain.monitor.MonitorQueryResult
import com.chargesentinel.domain.monitor.MonitorQueryResult.Failure.Reason
import com.chargesentinel.domain.monitor.MonitorRetry
import com.chargesentinel.domain.monitor.MonitorUpdate
import com.chargesentinel.domain.monitor.NotificationSubmission
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class AuthorizationState(val label: String) {
    MISSING("未导入"), UNVERIFIED("待验证"), VERIFIED("已验证"), NEEDS_ATTENTION("需要更新"),
}

internal data class MonitorSettings(
    val selectedIds: Set<String> = emptySet(),
    val maxDistanceMeters: Int? = null,
    val intervalSeconds: Int = 60,
    val durationMinutes: Int = 120,
    val notifyOnFirstQuery: Boolean = true,
    val alertMode: AlertMode = AlertMode.INCREASE,
    val minFree: Int = 2,
    val favoriteOnly: Boolean = false,
)

internal enum class HistoryKind(val label: String, val isError: Boolean = false) {
    QUERY("查询"), NETWORK("网络异常", true), AUTHORIZATION("授权异常", true),
    ERROR("查询异常", true), TEST_NOTIFICATION("测试通知"),
    MONITOR("监控"), AVAILABILITY("空闲变化"),
}

internal data class HistoryEntry(
    val at: Instant,
    val kind: HistoryKind,
    val description: String,
)

internal data class ChargeSentinelState(
    val stations: List<StationSnapshot> = emptyList(),
    val authorization: AuthorizationState = AuthorizationState.MISSING,
    val isRestoring: Boolean = true,
    val credentialUnreadable: Boolean = false,
    val isImporting: Boolean = false,
    val isQuerying: Boolean = false,
    val isMonitoring: Boolean = false,
    val needsMonitorNotifications: Boolean = false,
    val monitorMessage: String = "监控未启动",
    val monitorRetryAt: Instant? = null,
    val monitorRetryQueued: Boolean = false,
    val retryNotBefore: Instant? = null,
    val importError: String? = null,
    val queryError: String? = null,
    val snapshotStale: Boolean = false,
    val storageError: String? = null,
    val favoriteIds: Set<String> = emptySet(),
    val monitor: MonitorSettings = MonitorSettings(),
    val dashboard: DashboardPreferences = DashboardPreferences(),
    val retentionDays: Int = 30,
    val history: List<HistoryEntry> = emptyList(),
) {
    val isBusy get() = isRestoring || isImporting || isQuerying
    val canChangeAuthorization get() = !isBusy && !isMonitoring
    val canDeleteAuthorization get() = !isRestoring && !isImporting && (!isQuerying || isMonitoring) && authorization != AuthorizationState.MISSING
    val canQuery get() = canChangeAuthorization && retryNotBefore == null && authorization != AuthorizationState.MISSING && !credentialUnreadable
    val canRetryMonitor get() = isMonitoring && monitorRetryAt != null && !isQuerying && !monitorRetryQueued
    val canRefresh get() = canQuery || canRetryMonitor
    val canStartMonitoring get() = canChangeAuthorization && retryNotBefore == null && authorization == AuthorizationState.VERIFIED
    val lastSuccess get() = stations.firstOrNull()?.fetchedAt
}

internal data class ActiveMonitor(
    val id: String,
    val request: ChargingRequest,
    val config: MonitorConfig,
    val retry: MonitorRetry = MonitorRetry(),
)

/** Process-scoped state shared by the screen and the started service. Mutate from the main thread. */
internal class ChargeSession(
    interrupted: Boolean,
    private val repository: ChargingRepository,
    private val credentials: CredentialStore,
    private val settings: SettingsStore,
    private val historyStore: HistoryStore,
    private val markRunning: (Boolean) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var request: ChargingRequest? = null
    private var pendingRequest: ChargingRequest? = null
    private val writes = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private var rateLimitTimer: Job? = null
    private var lastPrune: Instant? = null
    var activeMonitor: ActiveMonitor? = null
        private set
    private val mutableState = MutableStateFlow(ChargeSentinelState())
    val state = mutableState.asStateFlow()

    init {
        scope.launch {
            restore(interrupted)
            for (write in writes) storageOperation { write() }
        }
        scope.launch {
            historyStore.history.catch { storageFailed() }.collect { history ->
                mutableState.update { it.copy(history = history) }
            }
        }
    }

    private suspend fun restore(interrupted: Boolean) {
        storageOperation {
            val saved = settings.read()
            mutableState.update {
                it.copy(favoriteIds = saved.favorites, monitor = saved.monitor, dashboard = saved.dashboard, retentionDays = saved.retentionDays)
            }
            saved.retryNotBefore?.let(::applyRetryDeadline)
        }
        try {
            request = credentials.read()
            if (request != null) mutableState.update { it.copy(authorization = AuthorizationState.UNVERIFIED) }
        } catch (_: CredentialStorageException) {
            mutableState.update {
                it.copy(
                    authorization = AuthorizationState.NEEDS_ATTENTION,
                    credentialUnreadable = true,
                    importError = "无法读取已加密授权，请重新导入并验证。",
                )
            }
        }
        storageOperation {
            val message = historyStore.restore(interrupted, Instant.now())
            markRunning(false)
            prune(force = true)
            val stations = if (request != null) historyStore.latestStations() else emptyList()
            mutableState.update {
                it.copy(stations = stations, snapshotStale = stations.isNotEmpty(), monitorMessage = message ?: it.monitorMessage)
            }
        }
        mutableState.update { it.copy(isRestoring = false) }
    }

    fun importAuthorization(resolver: ContentResolver, uri: Uri) {
        if (!state.value.canChangeAuthorization) return
        mutableState.update { it.copy(isImporting = true, importError = null) }
        scope.launch {
            try {
                val config = withContext(Dispatchers.IO) { readChargingRequest(resolver, uri) }
                pendingRequest = config
                mutableState.update {
                    it.copy(
                        authorization = AuthorizationState.UNVERIFIED,
                        credentialUnreadable = false,
                        stations = emptyList(),
                        queryError = null,
                    )
                }
            } catch (error: ChargingException) {
                reportImportError(error.message.orEmpty())
            } catch (_: IOException) {
                reportImportError("无法读取文件。请选择不超过 256 KiB 的 cURL 文本。")
            } catch (_: SecurityException) {
                reportImportError("无法访问文件，请从手机本地重新选择。")
            } finally {
                mutableState.update { it.copy(isImporting = false) }
            }
        }
    }

    fun query() {
        checkRetryDeadline()
        val config = pendingRequest ?: request ?: return
        if (!state.value.canQuery) return
        mutableState.update { it.copy(isQuerying = true) }
        scope.launch {
            try {
                when (val result = fetch(config)) {
                    is MonitorQueryResult.Success -> {
                        if (config === pendingRequest) {
                            credentials.write(config)
                            request = config
                            pendingRequest = null
                        }
                        val stations = result.stations
                        val entry = HistoryEntry(stations.first().fetchedAt, HistoryKind.QUERY, "查询成功，获取 ${stations.size} 台设备。")
                        applyStations(stations)
                        recordStations(stations, entry)
                    }
                    is MonitorQueryResult.Failure -> {
                        applyFailure(result)
                        if (result.reason == Reason.AUTHORIZATION && config === pendingRequest && request != null) {
                            pendingRequest = null
                            mutableState.update {
                                it.copy(authorization = AuthorizationState.UNVERIFIED, importError = "新授权未通过，已保留先前保存的授权。")
                            }
                        }
                    }
                }
            } catch (_: CredentialStorageException) {
                reportImportError("授权验证通过，但无法保存加密授权。请稍后重试。")
            } finally {
                mutableState.update { it.copy(isQuerying = false) }
            }
        }
    }

    fun refresh() {
        val monitor = activeMonitor
        if (monitor == null) {
            query()
        } else if (state.value.canRetryMonitor) {
            mutableState.update {
                it.copy(monitorRetryQueued = true, monitorMessage = "已安排重试 · 等待查询间隔")
            }
            monitor.retry.request()
        }
    }

    fun deleteAuthorization(stopMonitor: () -> Unit) {
        if (!state.value.canDeleteAuthorization) return
        mutableState.update { it.copy(isImporting = true, importError = null) }
        scope.launch {
            try {
                if (state.value.isMonitoring) {
                    stopMonitor()
                    if (withTimeoutOrNull(10_000) { state.first { !it.isMonitoring } } == null) {
                        reportImportError("监控未确认停止，授权仍保留。请停止监控后重试。")
                        return@launch
                    }
                }
                credentials.delete()
                request = null
                pendingRequest = null
                enqueue { historyStore.clearStations() }
                mutableState.update {
                    it.copy(
                        authorization = AuthorizationState.MISSING, credentialUnreadable = false,
                        stations = emptyList(), snapshotStale = false, queryError = null,
                    )
                }
            } catch (_: CredentialStorageException) {
                reportImportError("无法删除加密授权，请稍后重试。")
            } catch (_: SecurityException) {
                reportImportError("系统未允许停止监控，授权仍保留。")
            } finally {
                mutableState.update { it.copy(isImporting = false) }
            }
        }
    }

    fun toggleFavorite(id: String) {
        if (state.value.isRestoring) return
        mutableState.update {
            it.copy(favoriteIds = if (id in it.favoriteIds) it.favoriteIds - id else it.favoriteIds + id)
        }
        saveSettings()
    }

    fun updateMonitor(settings: MonitorSettings) {
        if (state.value.isMonitoring || state.value.isRestoring) return
        mutableState.update { it.copy(monitor = settings) }
        saveSettings()
    }

    fun updateDashboard(change: (DashboardPreferences) -> DashboardPreferences) {
        if (state.value.isRestoring) return
        mutableState.update { it.copy(dashboard = change(it.dashboard)) }
        saveSettings()
    }

    fun setRetentionDays(days: Int) {
        if (state.value.isRestoring || days !in SettingsStore.RETENTION_OPTIONS) return
        mutableState.update { it.copy(retentionDays = days) }
        saveSettings()
        enqueue { prune(force = true) }
    }

    fun prepareMonitoring(): ActiveMonitor? {
        val request = request ?: return null
        val current = state.value
        if (!current.canStartMonitoring) return null
        val settings = current.monitor
        val config = MonitorConfig(
            intervalSeconds = settings.intervalSeconds,
            durationMinutes = settings.durationMinutes,
            filter = MonitorFilter(
                selectedIds = settings.selectedIds,
                maxDistanceMeters = settings.maxDistanceMeters,
                favoriteIds = current.favoriteIds.takeIf { settings.favoriteOnly },
            ),
            alert = AlertRule(settings.alertMode, settings.notifyOnFirstQuery, settings.minFree),
        )
        val monitor = ActiveMonitor(UUID.randomUUID().toString(), request, config)
        activeMonitor = monitor
        mutableState.update {
            it.copy(isMonitoring = true, needsMonitorNotifications = false, monitorMessage = "正在启动监控…")
        }
        return monitor
    }

    fun monitoringStarted() {
        val monitor = activeMonitor ?: return
        markRunning(true)
        val entry = HistoryEntry(Instant.now(), HistoryKind.MONITOR, "开始后台监控。")
        enqueue { historyStore.start(monitor.id, monitor.config, entry) }
    }

    fun monitoringBlocked(message: String) {
        mutableState.update { it.copy(monitorMessage = message, needsMonitorNotifications = true) }
    }

    fun finishMonitoring(id: String, message: String) {
        if (activeMonitor?.id != id) return
        activeMonitor = null
        markRunning(false)
        val entry = HistoryEntry(Instant.now(), HistoryKind.MONITOR, message)
        mutableState.update {
            it.copy(
                isMonitoring = false,
                isQuerying = false,
                monitorMessage = message,
                monitorRetryAt = null,
                monitorRetryQueued = false,
            )
        }
        enqueue { historyStore.finish(id, entry) }
    }

    fun clearHistory() { enqueue { historyStore.clear() } }

    fun recordTestNotification() {
        val entry = HistoryEntry(Instant.now(), HistoryKind.TEST_NOTIFICATION, "已向系统提交测试通知。")
        enqueue { historyStore.add(entry) }
    }

    private fun reportImportError(message: String) = mutableState.update { it.copy(importError = message) }

    suspend fun fetch(config: ChargingRequest): MonitorQueryResult = repository.fetchForMonitor(config).also { result ->
        if (result is MonitorQueryResult.Failure && result.reason == Reason.RATE_LIMITED) {
            result.retryNotBefore?.let(::applyRetryDeadline)
        }
    }

    fun checkRetryDeadline() {
        val deadline = state.value.retryNotBefore ?: return
        if (!deadline.isAfter(Instant.now())) {
            mutableState.update { it.copy(retryNotBefore = null) }
            enqueue { settings.writeRetryDeadline(null) }
        }
    }

    private fun applyRetryDeadline(deadline: Instant) {
        if (state.value.retryNotBefore?.isAfter(deadline) == true) return
        if (!deadline.isAfter(Instant.now())) {
            enqueue { settings.writeRetryDeadline(null) }
            return
        }
        mutableState.update { it.copy(retryNotBefore = deadline) }
        enqueue { settings.writeRetryDeadline(deadline) }
        rateLimitTimer?.cancel()
        rateLimitTimer = scope.launch {
            while (deadline.isAfter(Instant.now())) {
                delay((deadline.toEpochMilli() - System.currentTimeMillis()).coerceIn(1L, 60_000L))
            }
            checkRetryDeadline()
        }
    }

    fun handleMonitorUpdate(update: MonitorUpdate, submission: NotificationSubmission? = null) {
        when (update) {
            MonitorUpdate.Querying -> mutableState.update {
                it.copy(
                    isQuerying = true,
                    monitorMessage = "监控中 · 正在查询",
                    monitorRetryAt = null,
                    monitorRetryQueued = false,
                )
            }
            is MonitorUpdate.Refreshed -> {
                val entry = update.changes.takeIf { it.isNotEmpty() }?.let { changes ->
                    val description = changes.joinToString("\n") { change ->
                        val before = change.previousFree?.toString() ?: "首次"
                        "${change.station.stationName}（${change.station.qrNo}） $before → ${change.currentFree} 个空闲位"
                    }
                    HistoryEntry(update.stations.first().fetchedAt, HistoryKind.AVAILABILITY, "$description\n${(submission ?: NotificationSubmission.NOT_SUBMITTED).label}")
                }
                applyStations(update.stations, "监控中 · 等待下一轮")
                recordStations(update.stations, entry, update.changes, submission)
            }
            is MonitorUpdate.Failed -> applyFailure(update.error, update.retryInSeconds)
        }
    }

    private fun applyStations(stations: List<StationSnapshot>, status: String? = null) {
        mutableState.update {
            it.copy(
                stations = stations,
                authorization = AuthorizationState.VERIFIED,
                importError = null,
                queryError = null,
                snapshotStale = false,
                isQuerying = false,
                monitorMessage = status ?: it.monitorMessage,
            )
        }
    }

    private fun applyFailure(error: MonitorQueryResult.Failure, retryInSeconds: Int? = null) {
        val kind = when (error.reason) {
            Reason.AUTHORIZATION -> HistoryKind.AUTHORIZATION
            Reason.NETWORK -> HistoryKind.NETWORK
            else -> HistoryKind.ERROR
        }
        val now = Instant.now()
        val entry = HistoryEntry(now, kind, error.message)
        mutableState.update {
            it.copy(
                authorization = if (kind == HistoryKind.AUTHORIZATION) AuthorizationState.NEEDS_ATTENTION else it.authorization,
                queryError = error.message,
                isQuerying = false,
                monitorRetryAt = retryInSeconds?.let { seconds -> now.plusSeconds(seconds.toLong()) },
                monitorMessage = if (retryInSeconds != null) "查询异常 · 等待自动重试" else it.monitorMessage,
                snapshotStale = it.stations.isNotEmpty(),
            )
        }
        enqueue { historyStore.recordFailure(entry) }
    }

    private fun recordStations(
        stations: List<StationSnapshot>, entry: HistoryEntry?, changes: List<AvailabilityChange> = emptyList(),
        submission: NotificationSubmission? = null,
    ) {
        val monitor = activeMonitor
        val submittedAt = Instant.now().takeIf { submission == NotificationSubmission.POSTED }
        enqueue {
            historyStore.recordQuery(stations, entry, monitor?.id, monitor?.config, changes, submission, submittedAt)
            prune()
        }
    }

    private fun saveSettings() {
        val current = state.value
        val snapshot = SavedSettings(current.monitor, current.favoriteIds, current.dashboard, current.retentionDays)
        enqueue { settings.write(snapshot) }
    }

    private fun enqueue(write: suspend () -> Unit) { writes.trySend(write) }

    private suspend fun prune(force: Boolean = false) {
        val now = Instant.now()
        if (!force && lastPrune?.plusSeconds(21_600)?.isAfter(now) == true) return
        historyStore.prune(now, state.value.retentionDays)
        lastPrune = now
    }

    private suspend fun storageOperation(action: suspend () -> Unit) {
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            storageFailed()
        }
    }

    private fun storageFailed() {
        mutableState.update { it.copy(storageError = "无法读取或写入本机数据，请稍后重试。") }
    }
}
