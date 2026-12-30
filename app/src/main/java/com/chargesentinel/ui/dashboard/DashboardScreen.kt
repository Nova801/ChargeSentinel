package com.chargesentinel.ui.dashboard

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.chargesentinel.R
import com.chargesentinel.data.local.DashboardPreferences
import com.chargesentinel.domain.model.StationSnapshot
import com.chargesentinel.data.session.AuthorizationState
import com.chargesentinel.data.session.ChargeSentinelState
import com.chargesentinel.ui.components.PageList
import com.chargesentinel.ui.components.Panel
import com.chargesentinel.ui.components.StatusLabel
import com.chargesentinel.ui.components.SupportingText
import com.chargesentinel.ui.components.WarningPanel
import com.chargesentinel.ui.components.displayTime
import com.chargesentinel.ui.components.formatDistance
import com.chargesentinel.ui.components.retryDeadlineText
import com.chargesentinel.ui.theme.HeroAccent
import com.chargesentinel.ui.theme.HeroBackground
import com.chargesentinel.ui.theme.HeroForeground
import com.chargesentinel.ui.theme.HeroMuted
import com.chargesentinel.ui.theme.LocalStatusColors

@Composable
internal fun DashboardScreen(
    state: ChargeSentinelState,
    onRefresh: () -> Unit,
    onFavorite: (String) -> Unit,
    onDashboardChange: ((DashboardPreferences) -> DashboardPreferences) -> Unit,
    onSettings: () -> Unit,
    onMonitor: () -> Unit,
    onStopMonitoring: () -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    val preferences = state.dashboard
    val visible = remember(state.stations, state.favoriteIds, search, preferences) {
        val term = search.trim()
        val filtered = state.stations.filter { station ->
            (station.stationName.contains(term, ignoreCase = true) || station.qrNo.contains(term)) &&
                (!preferences.onlyFree || (station.free ?: 0) > 0) &&
                (!preferences.onlyFavorites || station.qrNo in state.favoriteIds)
        }
        if (preferences.distanceOrder) filtered.sortedBy { it.distanceMeters } else filtered
    }

    PageList {
        item { OverviewSummary(state, onMonitor, onStopMonitoring) }
        if (state.snapshotStale && state.queryError == null) {
            item { WarningPanel("上次保存的设备状态", "刷新后可查看当前空闲位。") }
        }
        if (state.isQuerying) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (state.queryError == null) state.retryNotBefore?.let { deadline ->
            item { WarningPanel("查询频率受限", deadline.retryDeadlineText()) }
        }
        state.queryError?.let { error ->
            item {
                val action = if (state.isMonitoring) "监控查询失败" else "查询失败"
                WarningPanel(if (state.lastSuccess != null) "$action · 显示上次结果" else action, error) {
                    state.retryNotBefore?.let { Text(it.retryDeadlineText(), style = MaterialTheme.typography.bodyMedium) }
                    val retryAt = state.monitorRetryAt
                    if (state.monitorRetryQueued) {
                        Text("已安排重试，将在最短查询间隔后执行。", style = MaterialTheme.typography.bodyMedium)
                    } else if (retryAt != null) {
                        Text("预计 ${retryAt.displayTime()} 自动重试。", style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = onRefresh, enabled = state.canRetryMonitor) { Text("重试查询") }
                    }
                }
            }
        }
        item { Text("充电设备", style = MaterialTheme.typography.titleLarge) }

        if (state.stations.isEmpty()) {
            item {
                Panel {
                    when {
                        state.isRestoring -> SupportingText("正在读取本机授权和设备记录…")
                        state.authorization == AuthorizationState.MISSING -> {
                            Text("导入查询授权", style = MaterialTheme.typography.titleMedium)
                            SupportingText("选择已经在电脑端验证过的 cURL 文件，就能查询实时设备状态。")
                            Button(onClick = onSettings) { Text("前往设置") }
                        }
                        state.authorization == AuthorizationState.NEEDS_ATTENTION -> {
                            SupportingText("请在设置中更新授权后再查询。")
                            Button(onClick = onSettings) { Text("更新授权") }
                        }
                        state.isQuerying -> SupportingText("正在查询设备…")
                        else -> {
                            SupportingText("查询成功后将在这里显示设备列表。")
                            Button(onClick = onRefresh, enabled = state.canQuery) { Text("查询设备") }
                        }
                    }
                }
            }
        } else {
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("搜索地点或设备编号") },
                    singleLine = true,
                    shape = RoundedCornerShape(15.dp),
                )
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(preferences.onlyFree, { onDashboardChange { it.copy(onlyFree = !it.onlyFree) } }, label = { Text("只看空闲") })
                    FilterChip(preferences.onlyFavorites, { onDashboardChange { it.copy(onlyFavorites = !it.onlyFavorites) } }, label = { Text("只看收藏") })
                    FilterChip(preferences.distanceOrder, { onDashboardChange { it.copy(distanceOrder = !it.distanceOrder) } }, label = { Text("距离优先") })
                }
                SupportingText("显示 ${visible.size} / ${state.stations.size} 台")
            }
            if (visible.isEmpty()) item { Panel { SupportingText("没有符合筛选条件的设备。") } }
            items(visible, key = { it.qrNo }) { station ->
                StationCard(station, station.qrNo in state.favoriteIds) { onFavorite(station.qrNo) }
            }
        }
    }
}

@Composable
private fun OverviewSummary(state: ChargeSentinelState, onMonitor: () -> Unit, onStopMonitoring: () -> Unit) {
    val selectedIds = state.monitor.selectedIds
    val inScope = if (selectedIds.isEmpty()) state.stations else state.stations.filter { it.qrNo in selectedIds }
    val knownCounts = inScope.mapNotNull { it.free }
    val totalFree = if (knownCounts.isEmpty()) "—" else knownCounts.sumOf(Int::toLong).toString()
    val unknownCount = inScope.size - knownCounts.size

    Surface(shape = RoundedCornerShape(25.dp), color = HeroBackground, contentColor = HeroForeground) {
        Column(Modifier.fillMaxWidth().padding(19.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("山西大学 · 坞城校区", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(if (selectedIds.isEmpty()) "查询范围内的空闲位" else "关注设备的空闲位", color = HeroMuted, style = MaterialTheme.typography.labelMedium)
                    Text(totalFree, color = HeroAccent, style = MaterialTheme.typography.displaySmall)
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("关注设备", color = HeroMuted, style = MaterialTheme.typography.labelMedium)
                    Text("${selectedIds.size} 台", style = MaterialTheme.typography.titleLarge)
                    if (unknownCount > 0) Text("$unknownCount 台状态待核实", color = HeroMuted, style = MaterialTheme.typography.labelMedium)
                }
            }
            HorizontalDivider(color = HeroMuted.copy(alpha = 0.25f))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(state.monitorMessage, style = MaterialTheme.typography.labelMedium)
                    val last = state.lastSuccess?.displayTime()?.let { "最近成功查询 $it" } ?: "等待首次查询"
                    Text(last, color = HeroMuted, style = MaterialTheme.typography.labelMedium)
                }
                if (state.isMonitoring) {
                    TextButton(onClick = onStopMonitoring) { Text("停止监控", color = HeroAccent) }
                } else {
                    TextButton(onClick = onMonitor) { Text("配置监控", color = HeroAccent) }
                }
            }
        }
    }
}

@Composable
private fun StationCard(station: StationSnapshot, favorite: Boolean, onFavorite: () -> Unit) {
    val palette = LocalStatusColors.current
    val colors = MaterialTheme.colorScheme
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(station.stationName.ifBlank { "未命名设备" }, style = MaterialTheme.typography.titleMedium)
                SupportingText("${station.qrNo}  ·  ${formatDistance(station.distanceMeters)}")
            }
            IconButton(onClick = onFavorite) {
                Icon(
                    painterResource(if (favorite) R.drawable.ic_bookmarked else R.drawable.ic_bookmark),
                    contentDescription = if (favorite) "取消收藏 ${station.qrNo}" else "收藏 ${station.qrNo}",
                    tint = if (favorite) colors.primary else colors.onSurfaceVariant,
                )
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        val free = station.free
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                free == null -> StatusLabel("状态待核实", palette.warningBackground, palette.warningText)
                free == 0 -> StatusLabel("满载 · 0 空闲", palette.fullBackground, palette.fullText)
                else -> StatusLabel("$free 空闲", colors.primaryContainer, colors.onPrimaryContainer)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                SupportingText("占用 ${station.used} / 总计 ${station.total}")
                if (station.disabled > 0) SupportingText("禁用 ${station.disabled}")
            }
        }
    }
}
