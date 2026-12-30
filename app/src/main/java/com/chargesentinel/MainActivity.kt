package com.chargesentinel

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.chargesentinel.notification.NotificationHelper
import com.chargesentinel.ui.ChargeSentinelApp
import com.chargesentinel.ui.ChargeSentinelViewModel
import com.chargesentinel.ui.theme.ChargeSentinelTheme

class MainActivity : ComponentActivity() {
    private val viewModel: ChargeSentinelViewModel by viewModels()
    private var overviewRequest by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == NotificationHelper.OPEN_DEVICES) overviewRequest++
        enableEdgeToEdge()
        setContent {
            ChargeSentinelTheme {
                ChargeSentinelApp(viewModel, overviewRequest)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.checkRetryDeadline()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == NotificationHelper.OPEN_DEVICES) overviewRequest++
    }
}
