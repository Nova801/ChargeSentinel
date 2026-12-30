package com.chargesentinel.ui

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import com.chargesentinel.ChargeSentinelApplication
import com.chargesentinel.data.local.DashboardPreferences
import com.chargesentinel.data.session.MonitorSettings
import com.chargesentinel.service.MonitorService

internal class ChargeSentinelViewModel(application: Application) : AndroidViewModel(application) {
    private val session = (application as ChargeSentinelApplication).chargeSession
    val state = session.state

    fun importAuthorization(resolver: ContentResolver, uri: Uri) = session.importAuthorization(resolver, uri)
    fun query() = session.query()
    fun refresh() = session.refresh()
    fun checkRetryDeadline() = session.checkRetryDeadline()
    fun deleteAuthorization() = session.deleteAuthorization(::stopMonitoring)
    fun toggleFavorite(id: String) = session.toggleFavorite(id)
    fun updateMonitor(settings: MonitorSettings) = session.updateMonitor(settings)
    fun updateDashboard(change: (DashboardPreferences) -> DashboardPreferences) = session.updateDashboard(change)
    fun setRetentionDays(days: Int) = session.setRetentionDays(days)
    fun startMonitoring() = MonitorService.start(getApplication(), session)
    fun stopMonitoring() = MonitorService.stop(getApplication(), session)
    fun clearHistory() = session.clearHistory()
    fun recordTestNotification() = session.recordTestNotification()
}
