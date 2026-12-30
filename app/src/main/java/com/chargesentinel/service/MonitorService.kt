package com.chargesentinel.service

import android.app.Service
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.chargesentinel.ChargeSentinelApplication
import com.chargesentinel.data.session.ActiveMonitor
import com.chargesentinel.data.session.ChargeSession
import com.chargesentinel.domain.monitor.FilterEngine
import com.chargesentinel.domain.monitor.MonitorEnd
import com.chargesentinel.domain.monitor.MonitorEngine
import com.chargesentinel.domain.monitor.MonitorFailureTracker
import com.chargesentinel.domain.monitor.MonitorQueryResult.Failure
import com.chargesentinel.domain.monitor.MonitorUpdate
import com.chargesentinel.domain.monitor.NotificationSubmission
import com.chargesentinel.notification.NotificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MonitorService : Service() {
    private val session get() = (application as ChargeSentinelApplication).chargeSession
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine = MonitorEngine(SystemClock::elapsedRealtime)
    private val failures = MonitorFailureTracker()
    private lateinit var notifications: NotificationHelper
    private var running: ActiveMonitor? = null
    private var job: Job? = null
    private val notificationSettingsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (running == null) return
            permissionFailure()?.let { finish("监控已停止 · ${it.message}", warn = true) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        notifications = NotificationHelper(this)
        notifications.createChannels()
        val notificationChanges = IntentFilter().apply {
            addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
            addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(this, notificationSettingsReceiver, notificationChanges, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(SESSION_ID)
        if (intent?.action == STOP) {
            if (running?.id == id && id != null) finish("已手动停止监控")
            else if (running == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (running != null) return START_NOT_STICKY
        val monitor = session.activeMonitor
        if (intent?.action != START || monitor == null || monitor.id != id) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        running = monitor
        try {
            val notification = notifications.ongoing(monitor.id, "正在启动监控…", targetCount(monitor), session.state.value.lastSuccess)
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NotificationHelper.STATUS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NotificationHelper.STATUS_ID, notification)
            }
        } catch (_: SecurityException) {
            finish("系统权限不足，无法启动后台监控。")
            return START_NOT_STICKY
        } catch (_: IllegalStateException) {
            finish("系统暂时不允许后台监控，请回到应用后重试。")
            return START_NOT_STICKY
        }
        notifications.clearPreviousSession()
        failures.onSuccess()
        session.monitoringStarted()
        job = scope.launch(start = CoroutineStart.LAZY) { monitor(monitor) }
        job?.start()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        finish("达到 Android 后台服务时限，监控已停止。", warn = true)
    }

    override fun onDestroy() {
        unregisterReceiver(notificationSettingsReceiver)
        val interrupted = running
        running = null
        scope.cancel()
        if (interrupted != null) {
            val message = "后台服务已中断，监控停止。"
            session.finishMonitoring(interrupted.id, message)
            notifications.problem(message)
        }
        super.onDestroy()
    }

    private suspend fun monitor(command: ActiveMonitor) {
        try {
            val end = engine.run(command.config, query = {
                permissionFailure() ?: session.fetch(command.request).let { permissionFailure() ?: it }
            }, onUpdate = { update -> applyUpdate(command, update) }, retry = command.retry)
            when (end) {
                MonitorEnd.Expired -> finish("监控时间已到")
                is MonitorEnd.Rejected -> finish("监控已停止 · ${end.error.message}", warn = true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            finish("后台监控出现异常，已停止。", warn = true)
        }
    }

    private fun permissionFailure(): Failure? = notifications.startBlock()?.let {
        session.monitoringBlocked(it)
        Failure(Failure.Reason.REJECTED, it)
    }

    private fun applyUpdate(command: ActiveMonitor, update: MonitorUpdate) {
        var submitted: NotificationSubmission? = null
        when (update) {
            is MonitorUpdate.Refreshed -> {
                failures.onSuccess()
                notifications.clearProblem()
                if (update.changes.isNotEmpty()) submitted = notifications.available(command.id, update.changes)
            }
            is MonitorUpdate.Failed -> if (update.retryInSeconds != null && failures.shouldWarn()) {
                notifications.problem("监控连续查询失败。${update.error.message}；将在 ${update.retryInSeconds} 秒后重试。")
            }
            MonitorUpdate.Querying -> Unit
        }
        session.handleMonitorUpdate(update, submitted)
        val state = session.state.value
        notifications.updateOngoing(command.id, state.monitorMessage, targetCount(command), state.lastSuccess)
    }

    private fun targetCount(command: ActiveMonitor): Int = FilterEngine.select(session.state.value.stations, command.config.filter).size

    private fun finish(message: String, warn: Boolean = false) {
        val monitor = running
        running = null
        job?.cancel()
        job = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        if (monitor != null) {
            session.finishMonitoring(monitor.id, message)
            if (warn) notifications.problem(message)
        }
    }

    companion object {
        private const val START = "com.chargesentinel.monitor.START"
        private const val STOP = "com.chargesentinel.monitor.STOP"
        private const val SESSION_ID = "session_id"

        internal fun start(context: Context, session: ChargeSession) {
            session.checkRetryDeadline()
            if (!session.state.value.canStartMonitoring) return
            val helper = NotificationHelper(context)
            helper.createChannels()
            helper.startBlock()?.let {
                session.monitoringBlocked(it)
                return
            }
            val command = session.prepareMonitoring() ?: return
            val intent = Intent(context, MonitorService::class.java).setAction(START).putExtra(SESSION_ID, command.id)
            try {
                context.startForegroundService(intent)
            } catch (_: SecurityException) {
                session.finishMonitoring(command.id, "系统权限不足，无法启动后台监控。")
            } catch (_: IllegalStateException) {
                session.finishMonitoring(command.id, "系统暂时不允许启动后台监控，请回到应用后重试。")
            }
        }

        internal fun stop(context: Context, session: ChargeSession) {
            val command = session.activeMonitor ?: return
            try {
                context.startService(stopIntent(context, command.id))
            } catch (_: IllegalStateException) {
                context.stopService(Intent(context, MonitorService::class.java))
            }
        }

        internal fun stopIntent(context: Context, id: String): Intent = Intent(context, MonitorService::class.java)
            .setAction(STOP)
            .setData(Uri.Builder().scheme("chargesentinel").authority("monitor").appendPath(id).build())
            .putExtra(SESSION_ID, id)
    }
}
