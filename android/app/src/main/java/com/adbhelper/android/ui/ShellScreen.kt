package com.adbhelper.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.model.OpResult
import com.adbhelper.android.model.getDisplayMessage
import kotlinx.coroutines.launch

@Composable
fun ShellScreen(vm: MainViewModel) {
    var input by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var showQuick by remember { mutableStateOf(false) }
    val history = remember { mutableStateListOf<String>() }
    val scope = rememberCoroutineScope()

    val runCommand: (String) -> Unit = { text ->
        val command = text.trim()
        if (command.isNotEmpty()) {
            input = ""
            history.add(0, command)
            while (history.size > 50) history.removeAt(history.size - 1)
            running = true
            scope.launch {
                val result = vm.runShell(command)
                running = false
                output = when (result) {
                    is OpResult.Ok -> result.value.ifEmpty { "（无输出）" }
                    is OpResult.Err -> "错误：${result.exception.getDisplayMessage()}"
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 命令输入
        AppCard {
            SectionHeader("终端", Icons.Default.Terminal, "设备端 shell 命令")
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text("命令") },
                placeholder = { Text("input keyevent 3") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AppColors.Mint,
                    focusedLabelColor = AppColors.MintDark
                )
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradientButton("执行", Icons.Default.PlayArrow, { runCommand(input) }, Modifier.weight(1f))
                SoftButton("快捷", Icons.Default.Bolt, { showQuick = !showQuick }, Modifier.weight(1f))
            }
        }

        // 快捷命令
        if (showQuick) {
            AppCard {
                SectionHeader("快捷命令", Icons.Default.Bolt, "到设置里可增删改")
                if (vm.quickCommands.isEmpty()) {
                    Text("还没有快捷命令", color = AppColors.Muted, fontSize = 12.sp)
                } else {
                    vm.quickCommands.forEach { cmd ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(AppColors.MintSoft)
                                .androidClickable { runCommand(cmd.command) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.ChevronRight, null, modifier = Modifier.size(14.dp), tint = AppColors.MintDark)
                            Column {
                                Text(cmd.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Text(cmd.command, fontSize = 10.sp, color = AppColors.Muted)
                            }
                        }
                    }
                }
            }
        }

        // 输出
        AppCard {
            SectionHeader("输出", Icons.Default.Article, if (running) "执行中…" else null)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 400.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(AppColors.Ink)
                    .padding(12.dp)
            ) {
                Text(
                    output.ifEmpty { "在此显示命令输出…" },
                    fontSize = 12.sp,
                    color = Color(0xFFB8E986)
                )
            }
        }

        // 历史
        if (history.isNotEmpty()) {
            AppCard {
                SectionHeader("命令历史", Icons.Default.History, "点击重新执行")
                history.take(12).forEach { item ->
                    Text(
                        item,
                        fontSize = 11.sp,
                        color = AppColors.Muted,
                        modifier = Modifier
                            .fillMaxWidth()
                            .androidClickable { runCommand(item) }
                            .padding(vertical = 6.dp)
                    )
                }
            }
        }
    }
}
