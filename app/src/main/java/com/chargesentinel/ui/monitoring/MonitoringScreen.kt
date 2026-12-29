package com.chargesentinel.ui.monitoring

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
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
import com.chargesentinel.domain.model.StationSnapshot
import com.chargesentinel.ui.AlertMode
import com.chargesentinel.ui.MonitorSettings
import com.chargesentinel.ui.components.PageHeading
import com.chargesentinel.ui.components.PageList
import com.chargesentinel.ui.components.Panel
import com.chargesentinel.ui.components.SupportingText
import com.chargesentinel.ui.components.formatDistance

@Composable
internal fun MonitoringScreen(
    stations: List<StationSnapshot>,
    settings: MonitorSettings,
    onChange: (MonitorSettings) -> Unit,
    onOverview: () -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    val byDistance = remember(stations, settings.maxDistanceMeters) {
        val limit = settings.maxDistanceMeters
        stations.filter { limit == null || it.distanceMeters <= limit }.sortedBy { it.distanceMeters }
    }
    val eligibleIds = remember(byDistance) { byDistance.mapTo(hashSetOf()) { it.qrNo } }
    val visible = byDistance.filter { it.stationName.contains(search.trim(), ignoreCase = true) || it.qrNo.contains(search.trim()) }
    val outside = settings.selectedIds.count { it !in eligibleIds }

    PageList {
        item { PageHeading("监控配置", "自动监控尚未启用，可以先设置关注设备和提醒规则。") }
        item {
            Panel {
                Text("当前配置", style = MaterialTheme.typography.titleMedium)
                Text("已关注 ${settings.selectedIds.size} 台 · 每 ${settings.intervalSeconds} 秒 · ${settings.durationMinutes} 分钟")
                val limit = settings.maxDistanceMeters?.let { "$it 米内" } ?: "距离不限"
                val first = if (settings.notifyOnFirstQuery) "首次提醒开启" else "首次提醒关闭"
                val mode = if (settings.alertMode == AlertMode.THRESHOLD) "达到 ${settings.minFree} 个空闲位" else settings.alertMode.title
                SupportingText("$limit · $mode · $first")
                if (outside > 0) SupportingText("有 $outside 台已选设备不在当前查询结果或距离范围内。")
            }
        }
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
