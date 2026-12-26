package com.adbhelper.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.model.OpResult
import com.adbhelper.android.model.ShellCommandSanitizer
import com.adbhelper.android.model.getDisplayMessage
import kotlinx.coroutines.launch

private enum class LineKind { Hint, Command, Result, Error, Info }

private data class TerminalLine(val id: Long, val text: String, val kind: LineKind)

private const val SHELL_HINT =
    "连接设备后输入 adb shell 命令，例如：\n  getprop ro.product.model\n  pm list packages -3\n"

@Composable
fun ShellScreen(vm: MainViewModel) {
    val connected by vm.isConnected.collectAsState()
    var input by remember { mutableStateOf("") }
    val lines = remember { mutableStateListOf<TerminalLine>() }
    var nextId by remember { mutableLongStateOf(0L) }
    val history = remember { mutableStateListOf<String>() }
    var pending by remember { mutableIntStateOf(0) }
    var showQuick by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        if (lines.isEmpty()) {
            lines.add(TerminalLine(nextId++, SHELL_HINT, LineKind.Hint))
        }
    }
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) {
            listState.animateScrollToItem(lines.lastIndex)
        }
    }

    fun append(text: String, kind: LineKind) {
        lines.add(TerminalLine(nextId++, text, kind))
    }

    fun commit(raw: String) {
        history.remove(raw)
        history.add(0, raw)
        while (history.size > 50) history.removeAt(history.size - 1)
        input = ""
        val hintIndex = lines.indexOfFirst { it.kind == LineKind.Hint }
        if (hintIndex >= 0) lines.removeAt(hintIndex)
    }

    fun execute(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        if (!connected) {
            vm.showToast("请先连接设备")
            return
        }
        val sanitized = ShellCommandSanitizer.sanitize(text)
        sanitized.onFailure { error ->
            commit(text)
            append("${error.message ?: "命令无法执行"}\n", LineKind.Error)
            return
        }
        val command = sanitized.getOrThrow()
        commit(text)
        append("$ $text\n", LineKind.Command)
        pending += 1
        scope.launch {
            val result = vm.runShell(command)
            pending = (pending - 1).coerceAtLeast(0)
            when (result) {
                is OpResult.Ok -> append(result.value.ifEmpty { "(无输出)" } + "\n", LineKind.Result)
                is OpResult.Err -> append("错误：${result.exception.getDisplayMessage()}\n", LineKind.Error)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 92.dp)
    ) {
        ScreenTitle("Shell 终端")
        Spacer(Modifier.height(8.dp))

        // 终端面板：深色底 + 三色圆点 + 连接状态 + 分色等宽输出
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .shadow(
                    elevation = 16.dp,
                    shape = RoundedCornerShape(22.dp),
                    clip = false,
                    ambientColor = AppColors.Mint.copy(alpha = 0.22f),
                    spotColor = AppColors.Mint.copy(alpha = 0.22f)
                )
                .clip(RoundedCornerShape(22.dp))
                .background(AppColors.Ink)
                .border(1.dp, AppColors.Mint.copy(alpha = 0.20f), RoundedCornerShape(22.dp))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White.copy(alpha = 0.045f))
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Dot(0xFFFF6B6B)
                    Dot(0xFFFFC75B)
                    Dot(0xFF5BD68B)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(
                        "shell@android",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = Color.White.copy(alpha = 0.45f)
                    )
                }
                TerminalOnlinePill(connected)
            }
            Divider(color = Color.White.copy(alpha = 0.06f))

            SelectionContainer {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(lines, key = { it.id }) { line ->
                        Text(
                            text = line.text,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = lineColor(line.kind)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // 命令输入条
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(cornerRadius = 16.dp, alpha = 0.62f, shadow = 8.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "$",
                fontFamily = FontFamily.Monospace,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = AppColors.MintDark
            )
            Box(Modifier.weight(1f)) {
                if (input.isEmpty()) {
                    Text(
                        "输入命令…",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        color = AppColors.Faint
                    )
                }
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    textStyle = AppText.Mono.copy(color = AppColors.TextPrimary),
                    cursorBrush = SolidColor(AppColors.MintDark),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        autoCorrect = false,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(onSend = {
                        execute(input)
                        keyboard?.hide()
                    }),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            val canSend = input.isNotBlank()
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .graphicsLayer { alpha = if (canSend) 1f else 0.38f }
                    .clip(CircleShape)
                    .background(AccentGradient)
                    .clickable(enabled = canSend) {
                        execute(input)
                        keyboard?.hide()
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.ArrowUpward, "执行", Modifier.size(18.dp), tint = Color.White)
            }
        }

        Spacer(Modifier.height(10.dp))

        // 工具按钮：快捷命令 / 清空 / Ctrl+C / 历史
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SoftButton(text = "快捷命令", icon = Icons.Default.Bolt, onClick = { showQuick = true })
            SoftButton(text = "清空", icon = Icons.Default.DeleteOutline, onClick = { lines.clear() })
            SoftButton(
                text = "Ctrl+C",
                icon = Icons.Default.Stop,
                tint = AppColors.Danger,
                enabled = pending > 0 && connected,
                onClick = {
                    vm.stopActiveCommand { message ->
                        vm.showToast(message)
                        append("[Ctrl+C] $message\n", LineKind.Info)
                    }
                }
            )
            if (history.isNotEmpty()) {
                SoftButton(text = "历史", icon = Icons.Default.History, tint = AppColors.Blue, onClick = { showHistory = true })
            }
        }
    }

    if (showQuick) {
        QuickCommandSheet(
            vm = vm,
            onClose = { showQuick = false },
            onRun = { command ->
                showQuick = false
                execute(command)
                keyboard?.hide()
            }
        )
    }

    if (showHistory) {
        ActionSheet(
            visible = showHistory,
            title = "命令历史",
            actions = history.take(12).map { item ->
                SheetAction(label = item, icon = Icons.Default.History, onClick = {
                    input = item
                    showHistory = false
                })
            },
            onDismiss = { showHistory = false }
        )
    }
}

private fun lineColor(kind: LineKind): Color = when (kind) {
    LineKind.Hint -> Color.White.copy(alpha = 0.38f)
    LineKind.Command -> AppColors.Mint
    LineKind.Result -> Color(0xFFD6F5E9)
    LineKind.Error -> Color(0xFFFF7A72)
    LineKind.Info -> AppColors.Blue
}

@Composable
private fun Dot(color: Long) {
    Box(
        Modifier
            .size(9.dp)
            .clip(CircleShape)
            .background(Color(color))
    )
}

@Composable
private fun TerminalOnlinePill(connected: Boolean) {
    Row(
        modifier = Modifier
            .clip(CapsuleShape)
            .background(if (connected) AppColors.Success.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.08f))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (connected) AppColors.Success else Color.White.copy(alpha = 0.4f))
        )
        Text(
            if (connected) "ONLINE" else "OFFLINE",
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (connected) Color(0xFF7BE8B0) else Color.White.copy(alpha = 0.5f)
        )
    }
}

@Composable
private fun QuickCommandSheet(
    vm: MainViewModel,
    onClose: () -> Unit,
    onRun: (String) -> Unit
) {
    FullScreenSheet(title = "快捷命令", onClose = onClose) {
        if (vm.quickCommands.isEmpty()) {
            EmptyStateView(
                icon = Icons.Default.OfflineBolt,
                title = "还没有快捷命令",
                message = "到「设置 → 我的快捷命令」添加，添加后这里会同步显示。",
                modifier = Modifier.padding(top = 48.dp)
            )
        } else {
            AppCard {
                SectionHeader("我的快捷命令", Icons.Default.Bolt, "${vm.quickCommands.size} 条命令")
                vm.quickCommands.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AppColors.TileFill)
                            .border(1.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(12.dp))
                            .clickable { onRun(item.command) }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(item.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = AppColors.TextPrimary)
                            Text(
                                item.command,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = AppColors.Muted,
                                maxLines = 1
                            )
                        }
                        Icon(Icons.Default.PlayCircle, "执行", Modifier.size(24.dp), tint = AppColors.Mint)
                    }
                }
            }
        }
    }
}
