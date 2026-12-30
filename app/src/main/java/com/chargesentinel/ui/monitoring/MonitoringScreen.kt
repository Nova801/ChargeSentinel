package com.chargesentinel.ui.monitoring

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.chargesentinel.domain.monitor.AlertMode
import com.chargesentinel.domain.monitor.FilterEngine
import com.chargesentinel.domain.monitor.MonitorFilter
import com.chargesentinel.data.session.AuthorizationState
import com.chargesentinel.data.session.ChargeSentinelState
import com.chargesentinel.data.session.MonitorSettings
import com.chargesentinel.ui.components.PageHeading
import com.chargesentinel.ui.components.PageList
import com.chargesentinel.ui.components.Panel
import com.chargesentinel.ui.components.SupportingText
import com.chargesentinel.ui.components.displayTime
import com.chargesentinel.ui.components.formatDistance
import com.chargesentinel.ui.components.retryDeadlineText

@Composable
internal fun MonitoringScreen(
    state: ChargeSentinelState,
    onChange: (MonitorSettings) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onOverview: () -> Unit,
    onSettings: () -> Unit,
) {
    val stations = state.stations
    val settings = state.monitor
    var search by rememberSaveable { mutableStateOf("") }
    val candidates = remember(stations, settings.maxDistanceMeters, settings.favoriteOnly, state.favoriteIds) {
        val filter = MonitorFilter(
            maxDistanceMeters = settings.maxDistanceMeters,
            favoriteIds = state.favoriteIds.takeIf { settings.favoriteOnly },
        )
        FilterEngine.select(stations, filter).sortedBy { it.distanceMeters }
    }
    val eligibleIds = remember(candidates) { candidates.mapTo(hashSetOf()) { it.qrNo } }
    val visible = candidates.filter { it.stationName.contains(search.trim(), ignoreCase = true) || it.qrNo.contains(search.trim()) }
    val outside = settings.selectedIds.count { it !in eligibleIds }

    PageList {
        item { PageHeading("监控配置", "锁屏后继续查询，空闲变化会发送通知并记入历史。") }
        item {
            Panel {
                Text(state.monitorMessage, style = MaterialTheme.typography.titleMedium)
                if (state.isMonitoring) {
                    val retryAt = state.monitorRetryAt
                    if (retryAt != null && !state.monitorRetryQueued) {
                        SupportingText("预计 ${retryAt.displayTime()} 自动重试。")
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onStop) { Text("停止监控") }
                        if (state.canRetryMonitor) TextButton(onClick = onRetry) { Text("重试查询") }
                    }
                } else {
                    Button(onClick = onStart, enabled = state.canStartMonitoring) { Text("开始监控") }
                    state.retryNotBefore?.let { SupportingText(it.retryDeadlineText()) }
                    val authorizationHint = when (state.authorization) {
                        AuthorizationState.MISSING -> "请在设置中导入授权并验证。"
                        AuthorizationState.UNVERIFIED -> "授权文件已导入，请在设置中点击「验证授权」。"
                        AuthorizationState.NEEDS_ATTENTION -> "请在设置中更新授权并重新验证。"
                        AuthorizationState.VERIFIED -> null
                    }
                    when {
                        state.isImporting -> SupportingText("正在导入授权…")
                        state.isQuerying -> SupportingText("正在查询设备，完成后可开始监控。")
                        authorizationHint != null -> {
                            SupportingText(authorizationHint)
                            TextButton(onClick = onSettings) { Text("前往设置") }
                        }
                        state.needsMonitorNotifications -> TextButton(onClick = onSettings) { Text("前往通知设置") }
                    }
                }
            }
        }
        item {
            Panel {
                Text("当前配置", style = MaterialTheme.typography.titleMedium)
                Text("已关注 ${settings.selectedIds.size} 台 · 每 ${settings.intervalSeconds} 秒 · ${settings.durationMinutes} 分钟")
                val limit = settings.maxDistanceMeters?.let { "$it 米内" } ?: "距离不限"
                val first = if (settings.notifyOnFirstQuery) "首次提醒开启" else "首次提醒关闭"
                val mode = if (settings.alertMode == AlertMode.THRESHOLD) "达到 ${settings.minFree} 个空闲位" else settings.alertMode.title
                SupportingText("$limit · $mode · $first")
                if (settings.selectedIds.isEmpty()) SupportingText("监控全部符合条件的设备。")
                if (settings.favoriteOnly) SupportingText("仅监控收藏设备")
                if (outside > 0) SupportingText("有 $outside 台已选设备不符合当前设备筛选条件。")
            }
        }
        if (state.isMonitoring) return@PageList
        item {
            Panel {
                ChoiceChips("查询间隔", listOf(60, 120, 300), settings.intervalSeconds, { "$it 秒" }) {
                    onChange(settings.copy(intervalSeconds = it))
                }
                ChoiceChips("监控时长", listOf(30, 60, 120, 240), settings.durationMinutes, { "$it 分钟" }) {
                    onChange(settings.copy(durationMinutes = it))
                }
                ChoiceChips("最大距离", listOf(null, 200, 500, 1000), settings.maxDistanceMeters, { it?.let { meters -> "$meters 米" } ?: "不限" }) {
                    onChange(settings.copy(maxDistanceMeters = it))
                }
                FilterChip(settings.favoriteOnly, { onChange(settings.copy(favoriteOnly = !settings.favoriteOnly)) }, label = { Text("仅监控收藏") })
            }
        }
        item {
            Panel {
                ChoiceChips("提醒模式", AlertMode.entries, settings.alertMode, { it.title }) {
                    onChange(settings.copy(alertMode = it))
                }
                SupportingText(settings.alertMode.description)
                if (settings.alertMode == AlertMode.THRESHOLD) {
                    ChoiceChips("空闲位阈值", listOf(1, 2, 3, 4, 5), settings.minFree, { "$it 个" }) {
                        onChange(settings.copy(minFree = it))
                    }
                }
                Row(
                    Modifier.fillMaxWidth().toggleable(
                        value = settings.notifyOnFirstQuery, role = Role.Switch,
                        onValueChange = { onChange(settings.copy(notifyOnFirstQuery = it)) },
                    ).padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("首次查询提醒", style = MaterialTheme.typography.titleMedium)
                        SupportingText("首次查询已有空闲位时提醒")
                    }
                    Switch(settings.notifyOnFirstQuery, onCheckedChange = null)
                }
            }
        }
        item {
            if (stations.isEmpty()) {
                Panel {
                    Text("关注设备", style = MaterialTheme.typography.titleMedium)
                    SupportingText("总览查询成功后，可以在这里选择设备。")
                    TextButton(onClick = onOverview) { Text("返回总览") }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("关注设备", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), label = { Text("筛选地点或设备编号") }, singleLine = true)
                    if (visible.isEmpty()) SupportingText("没有符合条件的设备。")
                }
            }
        }
        items(visible, key = { it.qrNo }) { station ->
            val selected = station.qrNo in settings.selectedIds
            Panel(
                Modifier.toggleable(selected, role = Role.Checkbox, onValueChange = { checked ->
                    val ids = if (checked) settings.selectedIds + station.qrNo else settings.selectedIds - station.qrNo
                    onChange(settings.copy(selectedIds = ids))
                }),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Checkbox(checked = selected, onCheckedChange = null)
                    Column(Modifier.weight(1f)) {
                        Text(station.stationName.ifBlank { "未命名设备" }, style = MaterialTheme.typography.titleMedium)
                        SupportingText("${station.qrNo} · ${formatDistance(station.distanceMeters)}")
                    }
                }
            }
        }
    }
}

private val AlertMode.title: String
    get() = when (this) {
        AlertMode.INCREASE -> "新增空闲"
        AlertMode.FROM_FULL -> "从满载到空闲"
        AlertMode.THRESHOLD -> "达到空闲阈值"
    }

private val AlertMode.description: String
    get() = when (this) {
        AlertMode.INCREASE -> "空闲位比上次增加时记录"
        AlertMode.FROM_FULL -> "空闲位从 0 增加到 1 个或更多时记录"
        AlertMode.THRESHOLD -> "空闲位从低于阈值增加到阈值时记录"
    }

@Composable
private fun <T> ChoiceChips(title: String, choices: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (item in choices) {
                FilterChip(selected == item, { onSelect(item) }, label = { Text(label(item)) })
            }
        }
    }
}
