package com.adbhelper.android.ui

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.model.OpResult
import com.adbhelper.android.model.getDisplayMessage
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showEditor by remember { mutableStateOf(false) }
    var editIndex by remember { mutableStateOf(-1) }
    var editName by remember { mutableStateOf("") }
    var editCommand by remember { mutableStateOf("") }

    LazyColumn(modifier = modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            AppCard {
                SectionHeader("我的快捷命令", Icons.Default.Bolt, "${vm.quickCommands.size} 条")
                vm.quickCommands.forEachIndexed { index, cmd ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(cmd.name, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(cmd.command, fontSize = 10.sp, color = AppColors.Muted)
                        }
                        IconButton(onClick = {
                            editIndex = index
                            editName = cmd.name
                            editCommand = cmd.command
                            showEditor = true
                        }) { Icon(Icons.Default.Edit, "编辑", tint = AppColors.Blue) }
                        IconButton(onClick = { vm.deleteQuickCommand(index) }) {
                            Icon(Icons.Default.Delete, "删除", tint = AppColors.Danger)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GradientButton("添加命令", Icons.Default.Add, {
                        editIndex = -1
                        editName = ""
                        editCommand = ""
                        showEditor = true
                    }, Modifier.weight(1f))
                    SoftButton("恢复默认", Icons.Default.Restore, { vm.restoreDefaultQuickCommands() }, Modifier.weight(1f))
                }
            }
        }

        item {
            AppCard {
                SectionHeader("设备操作", Icons.Default.Build, "需先连接设备")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SoftButton("截图", Icons.Default.CameraAlt, {
                        scope.launch {
                            vm.showToast("正在截图…")
                            val r = vm.withDevice { it.screenshot() }
                            when (r) {
                                is OpResult.Ok -> {
                                    val f = File(context.cacheDir, "screenshot-${System.currentTimeMillis()}.png")
                                    f.writeBytes(r.value)
                                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                                    val intent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(uri, "image/png")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(intent)
                                }
                                is OpResult.Err -> vm.showToast(r.exception.getDisplayMessage())
                            }
                        }
                    }, Modifier.weight(1f))
                    SoftButton("重启车机", Icons.Default.PowerSettingsNew, {
                        scope.launch { vm.withDevice { it.reboot() }; vm.showToast("已发送重启命令") }
                    }, Modifier.weight(1f))
                }
            }
        }

        item {
            AppCard {
                SectionHeader("数据", Icons.Default.Storage, "仅保存在本机")
                TextButton(onClick = { vm.clearHistory() }) {
                    Text("清空连接记录（${vm.history.size}）", color = AppColors.Danger)
                }
            }
        }

        item {
            AppCard {
                SectionHeader("关于", Icons.Default.Info)
                InfoRow(Icons.Default.Tag, "版本", "1.0.0")
                InfoRow(Icons.Default.PhoneAndroid, "平台", "Android")
                Text(
                    "纯 ADB 协议实现，无需 root 或 Shizuku。首次连接需在设备上确认调试授权。",
                    fontSize = 11.sp, color = AppColors.Muted
                )
            }
        }
    }

    if (showEditor) {
        AlertDialog(
            onDismissRequest = { showEditor = false },
            title = { Text(if (editIndex < 0) "新增快捷命令" else "编辑快捷命令") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = editName, onValueChange = { editName = it }, label = { Text("名称") }, singleLine = true)
                    OutlinedTextField(value = editCommand, onValueChange = { editCommand = it }, label = { Text("命令") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (editName.isNotBlank() && editCommand.isNotBlank()) {
                        if (editIndex < 0) vm.addQuickCommand(editName.trim(), editCommand.trim())
                        else vm.updateQuickCommand(editIndex, editName.trim(), editCommand.trim())
                        showEditor = false
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showEditor = false }) { Text("取消") } }
        )
    }
}
