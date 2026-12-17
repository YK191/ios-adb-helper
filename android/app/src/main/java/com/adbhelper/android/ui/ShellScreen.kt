package com.adbhelper.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.model.OpResult
import com.adbhelper.android.model.getDisplayMessage
import kotlinx.coroutines.launch

@Composable
fun ShellScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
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

    Column(modifier = modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                fontFamily = FontFamily.Monospace,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { runCommand(input) }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AppColors.Mint,
                    focusedLabelColor = AppColors.Mint
                )
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradientButton("执行", Icons.Default.PlayArrow, { runCommand(input) }, Modifier.weight(1f))
                SoftButton("快捷", Icons.Default.Bolt, { showQuick = !showQuick }, Modifier.weight(1f))
            }
        }

        // 快捷命令 chips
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
                            Icon(Icons.Default.ChevronRight, null, modifier = Modifier.size(14.dp), tint = AppColors.Mint)
                            Column {
                                Text(cmd.name, fontSize = 12.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                                Text(cmd.command, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = AppColors.Muted)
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
                    .background(Color(0xFF172C32))
                    .padding(12.dp)
                    .horizontalScroll(rememberScrollState())
            ) {
                LazyColumn {
                    item {
                        Text(
                            output.ifEmpty { "在此显示命令输出…" },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = Color(0xFFB8E986)
                        )
                    }
                }
            }
        }

        // 历史
        if (history.isNotEmpty()) {
            AppCard {
                SectionHeader("命令历史", Icons.Default.History, "最近的命令")
                LazyColumn(modifier = Modifier.heightIn(max = 180.dp)) {
                    items(history.take(12)) { item ->
                        Text(
                            item,
                            fontFamily = FontFamily.Monospace,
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
}
