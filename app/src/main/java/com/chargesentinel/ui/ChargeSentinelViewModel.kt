package com.chargesentinel.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chargesentinel.data.remote.ChargingException
import com.chargesentinel.data.remote.ChargingRequest
import com.chargesentinel.data.remote.readChargingRequest
import com.chargesentinel.data.repository.ChargingRepository
import com.chargesentinel.domain.model.StationSnapshot
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class AuthorizationState(val label: String) {
    MISSING("未导入"), UNVERIFIED("待验证"), VERIFIED("已验证"), NEEDS_ATTENTION("需要更新"),
}

internal enum class AlertMode(val title: String, val description: String) {
    INCREASE("新增空闲", "空闲位比上次增加时提醒"),
    FROM_FULL("从满载到空闲", "空闲位从 0 增加到 1 个或更多时提醒"),
    THRESHOLD("达到空闲阈值", "空闲位从低于阈值增加到阈值时提醒"),
}

internal data class MonitorSettings(
    val selectedIds: Set<String> = emptySet(),
    val maxDistanceMeters: Int? = null,
    val intervalSeconds: Int = 60,
    val durationMinutes: Int = 120,
    val notifyOnFirstQuery: Boolean = true,
    val alertMode: AlertMode = AlertMode.INCREASE,
    val minFree: Int = 2,
)

internal enum class HistoryKind(val label: String, val isError: Boolean = false) {
    QUERY("查询"), NETWORK("网络异常", true), AUTHORIZATION("授权异常", true),
    ERROR("查询异常", true), TEST_NOTIFICATION("测试通知"),
}

internal data class HistoryEntry(
    val at: Instant,
    val kind: HistoryKind,
    val description: String,
)

internal data class ChargeSentinelState(
    val stations: List<StationSnapshot> = emptyList(),
    val authorization: AuthorizationState = AuthorizationState.MISSING,
    val isImporting: Boolean = false,
    val isQuerying: Boolean = false,
    val importError: String? = null,
    val queryError: String? = null,
    val favoriteIds: Set<String> = emptySet(),
    val monitor: MonitorSettings = MonitorSettings(),
    val history: List<HistoryEntry> = emptyList(),
    val sound: Boolean = true,
    val vibration: Boolean = true,
) {
    val isBusy get() = isImporting || isQuerying
    val lastSuccess get() = stations.firstOrNull()?.fetchedAt
}

internal class ChargeSentinelViewModel : ViewModel() {
    private val repository = ChargingRepository()
    private var request: ChargingRequest? = null
    private val mutableState = MutableStateFlow(ChargeSentinelState())
    val state = mutableState.asStateFlow()

    fun importAuthorization(resolver: ContentResolver, uri: Uri) {
        if (state.value.isBusy) return
        mutableState.update { it.copy(isImporting = true, importError = null) }
        viewModelScope.launch {
            try {
                val config = withContext(Dispatchers.IO) { readChargingRequest(resolver, uri) }
                request = config
                mutableState.update {
                    it.copy(
                        authorization = AuthorizationState.UNVERIFIED,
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
        val config = request ?: return
        if (state.value.isBusy) return
        mutableState.update { it.copy(isQuerying = true) }
        viewModelScope.launch {
            try {
                val stations = repository.fetchStations(config)
                val entry = HistoryEntry(stations.first().fetchedAt, HistoryKind.QUERY, "查询成功，获取 ${stations.size} 台设备。")
                mutableState.update {
                    it.copy(
                        stations = stations,
                        authorization = AuthorizationState.VERIFIED,
                        queryError = null,
                        history = it.history.withEntry(entry),
                    )
                }
            } catch (error: ChargingException) {
                val kind = when (error.kind) {
                    ChargingException.Kind.AUTHORIZATION -> HistoryKind.AUTHORIZATION
                    ChargingException.Kind.TIMEOUT, ChargingException.Kind.NETWORK -> HistoryKind.NETWORK
                    else -> HistoryKind.ERROR
                }
                val message = error.message.orEmpty()
                val entry = HistoryEntry(Instant.now(), kind, message)
                mutableState.update {
                    it.copy(
                        authorization = if (kind == HistoryKind.AUTHORIZATION) {
                            AuthorizationState.NEEDS_ATTENTION
                        } else it.authorization,
                        queryError = message,
                        history = it.history.withEntry(entry),
                    )
                }
            } finally {
                mutableState.update { it.copy(isQuerying = false) }
            }
        }
    }

    fun deleteAuthorization() {
        if (state.value.isBusy) return
        request = null
        mutableState.update {
            it.copy(authorization = AuthorizationState.MISSING, stations = emptyList(), importError = null, queryError = null)
        }
    }

    fun toggleFavorite(id: String) {
        mutableState.update {
            it.copy(favoriteIds = if (id in it.favoriteIds) it.favoriteIds - id else it.favoriteIds + id)
        }
    }

    fun updateMonitor(settings: MonitorSettings) = mutableState.update { it.copy(monitor = settings) }
    fun setSound(enabled: Boolean) = mutableState.update { it.copy(sound = enabled) }
    fun setVibration(enabled: Boolean) = mutableState.update { it.copy(vibration = enabled) }
    fun clearHistory() = mutableState.update { it.copy(history = emptyList()) }

    fun recordTestNotification() {
        val entry = HistoryEntry(Instant.now(), HistoryKind.TEST_NOTIFICATION, "已向系统提交测试通知。")
        mutableState.update { it.copy(history = it.history.withEntry(entry)) }
    }

    private fun reportImportError(message: String) = mutableState.update { it.copy(importError = message) }

    private fun List<HistoryEntry>.withEntry(entry: HistoryEntry): List<HistoryEntry> =
        listOf(entry) + take(199)
}
