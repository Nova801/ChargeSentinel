package com.chargesentinel

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.chargesentinel.data.local.ChargeDatabase
import com.chargesentinel.data.local.CredentialStore
import com.chargesentinel.data.local.HistoryStore
import com.chargesentinel.data.local.SettingsStore
import com.chargesentinel.data.repository.ChargingRepository
import com.chargesentinel.data.session.ChargeSession

private const val SESSION_MARKER = "monitor_running"

open class ChargeSentinelApplication : Application() {
    internal open fun createRepository(): ChargingRepository = ChargingRepository()
    internal open val storageNamespace = "charge_sentinel"

    internal val chargeSession: ChargeSession by lazy {
        val prefix = storageNamespace
        val preferences = getSharedPreferences(
            if (prefix == "charge_sentinel") "monitor_status" else "${prefix}_monitor_status", Context.MODE_PRIVATE,
        )
        val interrupted = preferences.getBoolean(SESSION_MARKER, false)
        val database = Room.databaseBuilder(this, ChargeDatabase::class.java, "$prefix.db").build()
        ChargeSession(
            interrupted, createRepository(), CredentialStore(this, "${prefix}_request_v1"),
            SettingsStore(this, "${prefix}_settings"), HistoryStore(database),
        ) { active ->
            preferences.edit().apply {
                if (active) putBoolean(SESSION_MARKER, true) else remove(SESSION_MARKER)
            }.apply()
        }
    }
}
