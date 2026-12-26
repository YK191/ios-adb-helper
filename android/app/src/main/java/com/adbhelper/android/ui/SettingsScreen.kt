package com.adbhelper.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.model.OpResult
import com.adbhelper.android.model.getDisplayMessage
import kotlinx.coroutines.launch

/** 与 iOS 端内置同一把 ADB 密钥，因此公钥指纹一致。 */
private const val KEY_FINGERPRINT = "+6IJs9ePbh2Xs2OpZYVASrfUX2IPyHryESrHqErOzmo="

@Composable
fun SettingsScreen(vm: MainViewModel) {
    var showEditor by remember { mutableStateOf(false) }
    var editIndex by remember { mutableStateOf(-1) }
    var editName by remember { mutableStateOf("") }
    var editCommand by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 106.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        ScreenTitle("设置")

        // 关于
        AppCard(padding = 16.dp, spacing = 14.dp) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(AccentGradient),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Terminal, null, Modifier.size(28.dp), tint = Color.White)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("ADB 助手 for Android", style = AppText.Title3)
                    Text("通过 Wi-Fi 管理你的 Android 设备", fontSize = 12.sp, color = AppColors.Muted)
                }
            }
            Divider(color = AppColors.Ink.copy(alpha = 0.06f))
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                SettingInfoRow(Icons.Default.Tag, "版本", "1.1.0")
                SettingInfoRow(Icons.Default.Key, "授权方式", "RSA 2048 · 首次连接需手机确认")
                SettingInfoRow(Icons.Default.Fingerprint, "密钥指纹", KEY_FINGERPRINT)
            }
        }

        // 我的快捷命令
        AppCard {
            SectionHeader("我的快捷命令", Icons.Default.Bolt, "${vm.quickCommands.size} 条 · 点垃圾桶删除")
            if (vm.quickCommands.isEmpty()) {
                Text(
                    "还没有自定义命令",
                    fontSize = 12.sp,
                    color = AppColors.Muted,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    vm.quickCommands.forEachIndexed { index, cmd ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Default.KeyboardDoubleArrowRight,
                                null,
                                Modifier.size(16.dp),
                                tint = AppColors.Mint
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(cmd.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = AppColors.TextPrimary)
                                Text(
                                    cmd.command,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = AppColors.Muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        editIndex = index
                                        editName = cmd.name
                                        editCommand = cmd.command
                                        showEditor = true
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Edit, "编辑", Modifier.size(17.dp), tint = AppColors.Blue)
                            }
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .clickable { vm.deleteQuickCommand(index) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Delete, "删除", Modifier.size(17.dp), tint = AppColors.Danger)
                            }
                        }
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GradientButton("添加命令", Icons.Default.Add, onClick = {
                    editIndex = -1
                    editName = ""
                    editCommand = ""
                    showEditor = true
                })
                SoftButton("恢复默认", Icons.Default.Restore, onClick = { vm.restoreDefaultQuickCommands() })
            }
        }

        // 设备操作（iOS 端无此项，保留 Android 端重启入口）
        AppCard {
            SectionHeader("设备操作", Icons.Default.Build, "需先连接设备", tint = AppColors.Blue)
            SoftButton("重启设备", Icons.Default.RestartAlt, onClick = {
                scope.launch {
                    val r = vm.withDevice { it.reboot() }
                    when (r) {
                        is OpResult.Ok -> vm.showToast("已发送重启命令")
                        is OpResult.Err -> vm.showToast(r.exception.getDisplayMessage())
                    }
                }
            })
        }

        // 数据
        AppCard(spacing = 10.dp) {
            SectionHeader("数据", Icons.Default.Storage, "仅保存在本机", tint = AppColors.Blue)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { vm.clearHistory() }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Delete, null, Modifier.size(17.dp), tint = AppColors.Danger)
                Text(
                    "清空连接记录（${vm.history.size}）",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = AppColors.Danger,
                    modifier = Modifier.weight(1f)
                )
                Icon(Icons.Default.ChevronRight, null, Modifier.size(17.dp), tint = AppColors.Danger.copy(alpha = 0.7f))
            }
        }
    }

    if (showEditor) {
        GlassDialog(
            onDismissRequest = { showEditor = false },
            title = if (editIndex < 0) "新增快捷命令" else "编辑快捷命令",
            content = {
                InsetField(
                    value = editName,
                    onValueChange = { editName = it },
                    placeholder = "名称，例如 熄屏",
                    icon = Icons.Default.Label,
                    iconTint = AppColors.MintDark
                )
                InsetField(
                    value = editCommand,
                    onValueChange = { editCommand = it },
                    placeholder = "命令，例如 input keyevent 223",
                    icon = Icons.Default.Terminal,
                    iconTint = AppColors.Blue,
                    mono = true
                )
            },
            buttons = {
                DialogTextButton("取消", Modifier.weight(1f), primary = false) { showEditor = false }
                DialogTextButton(
                    text = "保存",
                    modifier = Modifier.weight(1f),
                    enabled = editName.isNotBlank() && editCommand.isNotBlank()
                ) {
                    if (editIndex < 0) vm.addQuickCommand(editName.trim(), editCommand.trim())
                    else vm.updateQuickCommand(editIndex, editName.trim(), editCommand.trim())
                    showEditor = false
                }
            }
        )
    }
}

@Composable
private fun SettingInfoRow(icon: ImageVector, title: String, value: String) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, null, Modifier.padding(top = 1.dp).size(14.dp), tint = AppColors.Blue)
        Text(title, fontSize = 12.sp, lineHeight = 16.sp, color = AppColors.Muted, modifier = Modifier.width(62.dp))
        Text(
            value,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = AppColors.TextPrimary,
            modifier = Modifier.weight(1f)
        )
    }
}
