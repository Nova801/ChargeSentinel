package com.chargesentinel

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.chargesentinel.ui.ChargeSentinelApp
import com.chargesentinel.ui.ChargeSentinelViewModel
import com.chargesentinel.ui.theme.ChargeSentinelTheme

class MainActivity : ComponentActivity() {
    private val viewModel: ChargeSentinelViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ChargeSentinelTheme {
                ChargeSentinelApp(viewModel)
            }
        }
    }
}
