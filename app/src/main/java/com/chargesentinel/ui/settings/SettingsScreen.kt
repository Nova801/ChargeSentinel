package com.chargesentinel.ui.settings

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.chargesentinel.BuildConfig
import com.chargesentinel.data.local.SettingsStore
import com.chargesentinel.notification.NotificationHelper
import com.chargesentinel.notification.TestNotificationResult
import com.chargesentinel.notification.sendTestNotification
import com.chargesentinel.data.session.AuthorizationState
import com.chargesentinel.data.session.ChargeSentinelState
import com.chargesentinel.ui.ChargeSentinelViewModel
import com.chargesentinel.ui.components.ConfirmAction
import com.chargesentinel.ui.components.PageHeading
import com.chargesentinel.ui.components.PageList
import com.chargesentinel.ui.components.Panel
import com.chargesentinel.ui.components.StatusLabel
import com.chargesentinel.ui.components.SupportingText
import com.chargesentinel.ui.components.WarningPanel
import com.chargesentinel.ui.components.displayTime
import com.chargesentinel.ui.components.retryDeadlineText
import com.chargesentinel.ui.theme.LocalStatusColors

@Composable
internal fun SettingsScreen(state: ChargeSentinelState, viewModel: ChargeSentinelViewModel) {
    val context = LocalContext.current
    var deleteDialog by rememberSaveable { mutableStateOf(false) }
    var clearDialog by rememberSaveable { mutableStateOf(false) }
    var notificationResult by rememberSaveable { mutableStateOf<String?>(null) }
    var notificationsEnabled by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsEnabled = granted && NotificationManagerCompat.from(context).areNotificationsEnabled()
        notificationResult = if (notificationsEnabled) null else "可在系统通知设置中开启权限。"
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) viewModel.importAuthorization(context.contentResolver, uri)
    }
    val hasAuthorization = state.authorization != AuthorizationState.MISSING

    PageList {
        item { PageHeading("应用设置") }
        item {
            Panel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("查询授权", style = MaterialTheme.typography.titleLarge)
                    AuthorizationLabel(state.authorization)
                }
                SupportingText(if (state.isRestoring) "正在读取本机加密授权…" else when (state.authorization) {
                    AuthorizationState.MISSING -> "选择本人已授权的 cURL (bash) 文本文件。"
                    AuthorizationState.UNVERIFIED -> "验证授权会实时查询一次设备，通过后加密保存。"
                    AuthorizationState.VERIFIED -> state.lastSuccess?.displayTime()?.let { "最近验证通过 $it" } ?: "授权验证通过"
                    AuthorizationState.NEEDS_ATTENTION -> "请通过正常登录更新 cURL 文件，再验证授权。"
                })
                if (state.isBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.importError?.let { WarningPanel("授权操作提示", it) }
                state.queryError?.let { WarningPanel("查询失败", it) }
                state.retryNotBefore?.let { SupportingText(it.retryDeadlineText()) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { pickFile.launch("text/plain") }, enabled = state.canChangeAuthorization) {
                        Text(if (hasAuthorization) "更新授权" else "导入授权")
                    }
                    if (hasAuthorization) {
                        OutlinedButton(onClick = viewModel::query, enabled = state.canQuery) { Text("验证授权") }
                        TextButton(onClick = { deleteDialog = true }, enabled = state.canDeleteAuthorization) { Text("删除授权") }
                    }
                }
                SupportingText(if (state.isMonitoring) "删除授权会先停止监控。" else "验证通过的授权加密保存在本机。")
            }
        }
        item {
            Panel {
                Text("通知权限", style = MaterialTheme.typography.titleLarge)
                SupportingText(if (notificationsEnabled) "系统通知已开启" else "系统通知未开启")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!notificationsEnabled && Build.VERSION.SDK_INT >= 33) {
                        Button(onClick = { requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("开启权限") }
                    }
                    OutlinedButton(enabled = notificationsEnabled, onClick = {
                        val result = sendTestNotification(context)
                        if (result == TestNotificationResult.POSTED) viewModel.recordTestNotification()
                        notificationResult = result.message
                        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
                    }) { Text("发送测试通知") }
                    TextButton(onClick = {
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        context.startActivity(intent)
                    }) { Text("系统通知设置") }
                }
                notificationResult?.let { SupportingText(it) }
                HorizontalDivider()
                Text("空闲提醒", style = MaterialTheme.typography.titleMedium)
                SupportingText("声音和振动由系统通知渠道管理。")
                TextButton(onClick = {
                    NotificationHelper(context).createChannels()
                    context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, NotificationHelper.AVAILABILITY_CHANNEL))
                }) { Text("设置声音与振动") }
            }
        }
        item {
            Panel {
                Text("本机历史", style = MaterialTheme.typography.titleLarge)
                SupportingText("超过保留期限的活动记录、会话和快照会自动清理。")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (days in SettingsStore.RETENTION_OPTIONS) {
                        FilterChip(state.retentionDays == days, { viewModel.setRetentionDays(days) },
                            label = { Text("$days 天") }, enabled = !state.isRestoring)
                    }
                }
                OutlinedButton(enabled = !state.isRestoring, onClick = { clearDialog = true }) { Text("清空历史记录") }
                state.storageError?.let { WarningPanel("本机存储异常", it) }
            }
        }
        item {
            Panel {
                Text("关于充电哨兵", style = MaterialTheme.typography.titleMedium)
                SupportingText("版本 ${BuildConfig.VERSION_NAME}")
            }
        }
    }
    if (deleteDialog) {
        ConfirmAction(
            title = "删除查询授权？",
            description = if (state.isMonitoring) "将停止监控并删除本机授权和当前设备结果。" else "将删除本机授权和当前设备结果。",
            action = "删除",
            onConfirm = { viewModel.deleteAuthorization(); deleteDialog = false },
            onDismiss = { deleteDialog = false },
        )
    }
    if (clearDialog) {
        ConfirmAction(
            title = "清空活动记录？",
            description = "将删除本机活动记录、通知记录、设备快照和已结束的监控会话。",
            action = "清空",
            onConfirm = { viewModel.clearHistory(); clearDialog = false },
            onDismiss = { clearDialog = false },
        )
    }
}

@Composable
private fun AuthorizationLabel(state: AuthorizationState) {
    val colors = MaterialTheme.colorScheme
    val status = LocalStatusColors.current
    when (state) {
        AuthorizationState.NEEDS_ATTENTION -> StatusLabel(state.label, status.warningBackground, status.warningText)
        AuthorizationState.VERIFIED -> StatusLabel(state.label, colors.primaryContainer, colors.onPrimaryContainer)
        else -> StatusLabel(state.label, status.fullBackground, status.fullText)
    }
}
