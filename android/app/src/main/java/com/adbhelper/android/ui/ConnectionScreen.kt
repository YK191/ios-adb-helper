package com.adbhelper.android.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adbhelper.android.model.ConnectionRecord
import com.adbhelper.android.model.MainViewModel

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConnectionScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("5555") }
    var connecting by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<ConnectionRecord?>(null) }

    Column(modifier = modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // 连接卡片
        AppCard {
            SectionHeader("连接车机", Icons.Default.Link, "输入 IP 与端口，或从下方历史记录快速连接")
            OutlinedTextField(
                value = host,
                onValueChange = { host = it },
                label = { Text("IP 地址") },
                placeholder = { Text("192.168.43.1") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AppColors.Mint,
                    focusedLabelColor = AppColors.Mint
                )
            )
            OutlinedTextField(
                value = port,
                onValueChange = { port = it },
                label = { Text("端口") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AppColors.Mint,
                    focusedLabelColor = AppColors.Mint
                )
            )
            GradientButton(
                text = if (connecting) "连接中…" else if (vm.isConnected.value) "重新连接" else "连接",
                icon = Icons.Default.Wifi,
                onClick = {
                    val p = port.toIntOrNull()
                    if (host.isBlank() || p == null) {
                        vm.showToast("请填写有效的 IP 和端口")
                        return@GradientButton
                    }
                    connecting = true
                    vm.connect(host.trim(), p) { connecting = false }
                },
                modifier = Modifier.fillMaxWidth()
            )
            if (vm.isConnected.value) {
                SoftButton("断开连接", Icons.Default.LinkOff, { vm.disconnect() }, Modifier.fillMaxWidth())
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(
                        if (vm.isConnected.value) AppColors.Mint else AppColors.Faint
                    )
                )
                Text(vm.status.value, fontSize = 12.sp, color = AppColors.Muted)
            }
        }

        // 历史记录
        if (vm.history.isNotEmpty()) {
            AppCard {
                SectionHeader("连接记录", Icons.Default.History, "点击连接 · 长按删除")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(vm.history) { record ->
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(AppColors.BlueSoft)
                                .combinedClickable(
                                    onClick = {
                                        host = record.host
                                        port = record.port.toString()
                                        vm.connect(record.host, record.port) {}
                                    },
                                    onLongClick = { confirmDelete = record }
                                )
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Default.Wifi, null, modifier = Modifier.size(14.dp), tint = AppColors.Blue)
                            Text("${record.host}:${record.port}", color = AppColors.Blue, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // 设备信息
        if (vm.isConnected.value && vm.deviceInfo.value.isNotEmpty()) {
            AppCard {
                SectionHeader("设备信息", Icons.Default.Info, "自动读取")
                val info = vm.deviceInfo.value
                InfoRow(Icons.Default.Build, "品牌", info["ro.product.brand"] ?: "-")
                InfoRow(Icons.Default.PhoneAndroid, "型号", info["ro.product.model"] ?: "-")
                InfoRow(Icons.Default.Memory, "安卓版本", info["ro.build.version.release"] ?: "-")
                InfoRow(Icons.Default.Numbers, "SDK", info["ro.build.version.sdk"] ?: "-")
            }
        }
    }

    confirmDelete?.let { record ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("删除连接记录") },
            text = { Text("删除 ${record.host}:${record.port}？") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteHistory(record)
                    confirmDelete = null
                }) { Text("删除", color = AppColors.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } }
        )
    }
}
