package com.chargesentinel.notification

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.chargesentinel.MainActivity
import com.chargesentinel.R
import com.chargesentinel.domain.monitor.AvailabilityChange
import com.chargesentinel.domain.monitor.NotificationSubmission
import com.chargesentinel.service.MonitorService
import java.text.DateFormat
import java.time.Instant
import java.util.Date
import kotlin.math.roundToLong

internal class NotificationHelper(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun createChannels() {
        manager.createNotificationChannels(listOf(
            NotificationChannel(STATUS_CHANNEL, "后台监控", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(AVAILABILITY_CHANNEL, "空闲充电位", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
            },
            NotificationChannel(PROBLEM_CHANNEL, "监控异常", NotificationManager.IMPORTANCE_DEFAULT),
        ))
    }

    fun permissionGranted(): Boolean = manager.areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED)

    fun startBlock(): String? = when {
        !permissionGranted() -> "请在设置中开启通知权限，再开始监控。"
        channelBlocked(STATUS_CHANNEL) -> "后台监控通知已关闭，请在系统通知设置中开启。"
        channelBlocked(AVAILABILITY_CHANNEL) -> "空闲充电位通知已关闭，请在系统通知设置中开启。"
        else -> null
    }

    fun ongoing(id: String, message: String, targets: Int, lastSuccess: Instant?): Notification {
        val summary = "关注 $targets 台 · ${lastSuccess?.let { "上次查询 ${it.displayTime()}" } ?: "等待首次查询"}"
        return builder(STATUS_CHANNEL, "充电哨兵 · 后台监控")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$message\n$summary"))
            .setSubText(summary)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "停止监控", stopAction(id))
            .build()
    }

    fun updateOngoing(id: String, message: String, targets: Int, lastSuccess: Instant?) {
        post(STATUS_ID, STATUS_CHANNEL, ongoing(id, message, targets, lastSuccess))
    }

    fun available(id: String, changes: List<AvailabilityChange>): NotificationSubmission {
        val title = "${changes.size} 台设备发现空闲位"
        val detail = changes.take(5).joinToString("\n") { change ->
            val device = change.station
            val before = change.previousFree?.toString() ?: "首次"
            "${device.stationName}（${device.qrNo}） $before → ${change.currentFree} 空闲 · ${device.distanceMeters.roundToLong()} 米"
        }
        val more = if (changes.size > 5) "\n其余 ${changes.size - 5} 台可在历史中查看。" else ""
        val fetched = changes.first().station.fetchedAt.displayTime()
        val notification = builder(AVAILABILITY_CHANNEL, title)
            .setContentText(detail.substringBefore('\n'))
            .setStyle(NotificationCompat.BigTextStyle().bigText("$detail$more\n采集时间 $fetched"))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(0, "查看设备", openDevices())
            .addAction(0, "停止监控", stopAction(id))
            .build()
        return if (post(AVAILABILITY_ID, AVAILABILITY_CHANNEL, notification)) NotificationSubmission.POSTED
        else NotificationSubmission.UNAVAILABLE
    }

    fun problem(message: String) {
        val notification = builder(PROBLEM_CHANNEL, "充电哨兵 · 监控异常")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .build()
        post(PROBLEM_ID, PROBLEM_CHANNEL, notification)
    }

    fun clearProblem() = manager.cancel(PROBLEM_ID)

    fun clearPreviousSession() {
        manager.cancel(AVAILABILITY_ID)
        clearProblem()
    }

    private fun post(id: Int, channel: String, notification: Notification): Boolean {
        if (!permissionGranted() || channelBlocked(channel)) return false
        return try {
            manager.notify(id, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun channelBlocked(id: String) = manager.getNotificationChannel(id)?.importance == NotificationManager.IMPORTANCE_NONE

    private fun builder(channel: String, title: String) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_charge)
        .setContentTitle(title)
        .setContentIntent(openDevices())
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

    private fun openDevices() = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java)
            .setAction(OPEN_DEVICES)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun stopAction(id: String) = PendingIntent.getService(
        context, 0, MonitorService.stopIntent(context, id), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun Instant.displayTime(): String = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date.from(this))

    companion object {
        const val AVAILABILITY_CHANNEL = "charge_sentinel_availability"
        const val OPEN_DEVICES = "com.chargesentinel.action.OPEN_DEVICES"
        const val STATUS_ID = 2001
        private const val STATUS_CHANNEL = "charge_sentinel_monitor_status"
        private const val PROBLEM_CHANNEL = "charge_sentinel_monitor_problem"
        private const val AVAILABILITY_ID = 2002
        private const val PROBLEM_ID = 2003
    }
}
