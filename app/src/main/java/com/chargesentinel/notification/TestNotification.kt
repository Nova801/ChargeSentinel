package com.chargesentinel.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.chargesentinel.MainActivity
import com.chargesentinel.R

private const val TEST_CHANNEL = "charge_sentinel_test"
private const val TEST_ID = 1001

internal enum class TestNotificationResult(val message: String) {
    POSTED("已向系统提交测试通知。"),
    PERMISSION_REQUIRED("请先开启应用通知权限。"),
    CHANNEL_DISABLED("测试通知渠道已关闭，请在系统通知设置中开启。"),
}

internal fun sendTestNotification(context: Context): TestNotificationResult {
    val manager = context.getSystemService(NotificationManager::class.java)
    if (!NotificationHelper(context).permissionGranted()) {
        return TestNotificationResult.PERMISSION_REQUIRED
    }

    manager.createNotificationChannel(NotificationChannel(TEST_CHANNEL, "测试通知", NotificationManager.IMPORTANCE_DEFAULT))
    if (manager.getNotificationChannel(TEST_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) {
        return TestNotificationResult.CHANNEL_DISABLED
    }
    val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    val content = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val notification = NotificationCompat.Builder(context, TEST_CHANNEL)
        .setSmallIcon(R.drawable.ic_charge)
        .setContentTitle("充电哨兵")
        .setContentText("测试通知")
        .setContentIntent(content)
        .setAutoCancel(true)
        .build()
    return try {
        manager.notify(TEST_ID, notification)
        TestNotificationResult.POSTED
    } catch (_: SecurityException) {
        TestNotificationResult.PERMISSION_REQUIRED
    }
}
