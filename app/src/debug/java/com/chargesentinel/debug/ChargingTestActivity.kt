package com.chargesentinel.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.chargesentinel.data.remote.ChargingException
import com.chargesentinel.data.remote.ChargingRequest
import com.chargesentinel.data.remote.readChargingRequest
import com.chargesentinel.data.repository.ChargingRepository
import com.chargesentinel.domain.model.StationSnapshot
import com.chargesentinel.ui.theme.ChargeSentinelTheme
import java.io.IOException
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChargingTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ChargeSentinelTheme {
                ChargingTestScreen()
            }
        }
    }
}

@Composable
private fun ChargingTestScreen() {
    val resolver = LocalContext.current.contentResolver
    val repository = remember { ChargingRepository() }
    val scope = rememberCoroutineScope()
    var request by remember { mutableStateOf<ChargingRequest?>(null) }
    var stations by remember { mutableStateOf(emptyList<StationSnapshot>()) }
    var message by remember { mutableStateOf("请选择本人授权的 cURL (bash) 文本文件。") }
    var busy by remember { mutableStateOf(false) }

    val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        request = null
        stations = emptyList()
        busy = true
        message = "正在读取配置…"
        scope.launch {
            try {
                request = withContext(Dispatchers.IO) { readChargingRequest(resolver, uri) }
                message = "配置格式通过。点击「查询一次」验证授权。"
            } catch (error: ChargingException) {
                message = error.message.orEmpty()
            } catch (_: IOException) {
                message = "无法读取文件，请选择不超过 256 KiB 的 cURL 文本。"
            } catch (_: SecurityException) {
                message = "无法访问文件，请从手机本地重新选择。"
            } finally {
                busy = false
            }
        }
    }

    Scaffold { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text("充电接口测试", style = MaterialTheme.typography.headlineSmall)
            }
            item {
                OutlinedButton(onClick = { chooseFile.launch("text/plain") }, enabled = !busy) {
                    Text("选择 cURL 文件")
                }
            }
            item {
                Button(enabled = request != null && !busy, onClick = {
                    val config = request ?: return@Button
                    busy = true
                    message = "查询中…"
                    scope.launch {
                        try {
                            stations = repository.fetchStations(config)
                            message = "查询成功，共 ${stations.size} 台设备。"
                        } catch (error: ChargingException) {
                            message = "查询失败（${error.kind.name}）\n${error.message.orEmpty()}"
                        } finally {
                            busy = false
                        }
                    }
                }) {
                    Text("查询一次")
                }
            }
            item {
                Text(message)
                stations.firstOrNull()?.let { station ->
                    val fetchedAt = TIME_FORMAT.format(station.fetchedAt.atZone(ZoneId.systemDefault()))
                    Text("最近成功查询 $fetchedAt")
                }
            }
            items(stations, key = { it.qrNo }) { station ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${station.stationName} · ${station.qrNo}", style = MaterialTheme.typography.titleMedium)
                    val availability = station.free?.let { "空闲 $it / ${station.total}" } ?: "状态待核实"
                    Text("$availability · 占用 ${station.used} · 距离 ${station.distanceMeters} 米")
                }
            }
        }
    }
}

private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss")
