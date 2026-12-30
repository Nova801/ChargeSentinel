package com.chargesentinel.ui

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.chargesentinel.R
import com.chargesentinel.ui.dashboard.DashboardScreen
import com.chargesentinel.ui.history.HistoryScreen
import com.chargesentinel.ui.monitoring.MonitoringScreen
import com.chargesentinel.ui.settings.SettingsScreen

private enum class Destination(val route: String, val title: String, val icon: Int) {
    OVERVIEW("overview", "总览", R.drawable.ic_dashboard),
    MONITORING("monitoring", "监控", R.drawable.ic_monitor),
    HISTORY("history", "历史", R.drawable.ic_history),
    SETTINGS("settings", "设置", R.drawable.ic_settings),
}

@Composable
internal fun ChargeSentinelApp(viewModel: ChargeSentinelViewModel, overviewRequest: Int) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: Destination.OVERVIEW.route

    fun open(destination: Destination) {
        if (navController.currentDestination?.route == destination.route) return
        navController.navigate(destination.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    LaunchedEffect(overviewRequest) {
        if (overviewRequest > 0) open(Destination.OVERVIEW)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppHeader(
                showRefresh = currentRoute == Destination.OVERVIEW.route,
                refreshEnabled = state.canRefresh,
                onRefresh = viewModel::refresh,
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                for (destination in Destination.entries) {
                    NavigationBarItem(
                        selected = currentRoute == destination.route,
                        onClick = { open(destination) },
                        icon = { Icon(painterResource(destination.icon), contentDescription = null) },
                        label = { Text(destination.title) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Destination.OVERVIEW.route,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding(),
            enterTransition = { fadeIn(tween(170)) },
            exitTransition = { fadeOut(tween(120)) },
        ) {
            composable(Destination.OVERVIEW.route) {
                DashboardScreen(
                    state = state,
                    onRefresh = viewModel::refresh,
                    onFavorite = viewModel::toggleFavorite,
                    onDashboardChange = viewModel::updateDashboard,
                    onSettings = { open(Destination.SETTINGS) },
                    onMonitor = { open(Destination.MONITORING) },
                    onStopMonitoring = { viewModel.stopMonitoring() },
                )
            }
            composable(Destination.MONITORING.route) {
                MonitoringScreen(
                    state = state,
                    onChange = viewModel::updateMonitor,
                    onStart = viewModel::startMonitoring,
                    onStop = { viewModel.stopMonitoring() },
                    onRetry = viewModel::refresh,
                    onOverview = { open(Destination.OVERVIEW) },
                    onSettings = { open(Destination.SETTINGS) },
                )
            }
            composable(Destination.HISTORY.route) { HistoryScreen(state.history, viewModel::clearHistory) }
            composable(Destination.SETTINGS.route) { SettingsScreen(state, viewModel) }
        }
    }
}

@Composable
private fun AppHeader(showRefresh: Boolean, refreshEnabled: Boolean, onRefresh: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Row(
            modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(shape = RoundedCornerShape(11.dp), color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_charge), null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onPrimary)
                }
            }
            Text(stringResource(R.string.app_name), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (showRefresh) {
                IconButton(onClick = onRefresh, enabled = refreshEnabled) {
                    Icon(painterResource(R.drawable.ic_refresh), contentDescription = "刷新设备")
                }
            } else {
                Box(Modifier.size(48.dp))
            }
        }
    }
}
