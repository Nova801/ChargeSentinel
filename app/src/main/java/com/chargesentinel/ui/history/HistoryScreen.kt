package com.chargesentinel.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.chargesentinel.ui.HistoryEntry
import com.chargesentinel.ui.HistoryKind
import com.chargesentinel.ui.components.ConfirmAction
import com.chargesentinel.ui.components.PageHeading
import com.chargesentinel.ui.components.PageList
import com.chargesentinel.ui.components.Panel
import com.chargesentinel.ui.components.StatusLabel
import com.chargesentinel.ui.components.SupportingText
import com.chargesentinel.ui.components.displayTime
import com.chargesentinel.ui.theme.LocalStatusColors

private enum class HistoryFilter(val title: String) { ALL("全部"), PROBLEMS("异常"), NOTIFICATIONS("通知") }

@Composable
internal fun HistoryScreen(entries: List<HistoryEntry>, onClear: () -> Unit) {
    var filter by rememberSaveable { mutableStateOf(HistoryFilter.ALL) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val visible = when (filter) {
        HistoryFilter.ALL -> entries
        HistoryFilter.PROBLEMS -> entries.filter { it.kind.isError }
        HistoryFilter.NOTIFICATIONS -> entries.filter { it.kind == HistoryKind.TEST_NOTIFICATION }
    }
    PageList {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { PageHeading("活动记录", "当前应用会话") }
                if (entries.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text("清空") }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in HistoryFilter.entries) {
                    FilterChip(option == filter, { filter = option }, label = { Text(option.title) })
                }
            }
        }
        if (visible.isEmpty()) item {
            Panel {
                Text("暂无记录", style = MaterialTheme.typography.titleMedium)
                SupportingText(when (filter) {
                    HistoryFilter.ALL -> "设备查询和测试通知的结果会显示在这里。"
                    HistoryFilter.PROBLEMS -> "本次会话没有查询异常。"
                    HistoryFilter.NOTIFICATIONS -> "可以在设置中发送测试通知。"
                })
            }
        }
        items(visible) { entry ->
            val colors = MaterialTheme.colorScheme
            val palette = LocalStatusColors.current
            Panel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    StatusLabel(
                        entry.kind.label,
                        if (entry.kind.isError) palette.warningBackground else colors.secondaryContainer,
                        if (entry.kind.isError) palette.warningText else colors.onSecondaryContainer,
                    )
                    SupportingText(entry.at.displayTime())
                }
                Text(entry.description, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (confirmClear) {
        ConfirmAction(
            title = "清空活动记录？",
            description = "当前应用会话中的记录将被删除。",
            action = "清空",
            onConfirm = { onClear(); confirmClear = false },
            onDismiss = { confirmClear = false },
        )
    }
}
