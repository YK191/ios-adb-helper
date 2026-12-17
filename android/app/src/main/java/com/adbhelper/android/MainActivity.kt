package com.adbhelper.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.ui.*
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 崩溃捕获：任何未捕获异常写入文件，下次启动弹窗展示，便于反馈问题
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                File(cacheDir, "crash-latest.txt").writeText(
                    "Thread: ${thread.name}\n${android.util.Log.getStackTraceString(e)}"
                )
            } catch (_: Exception) {}
            previousHandler?.uncaughtException(thread, e)
        }
        val vm = MainViewModel()
        vm.init(applicationContext)
        setContent {
            AppTheme {
                MainApp(vm)
            }
        }
    }
}

@Composable
private fun MainApp(vm: MainViewModel) {
    var tab by remember { mutableIntStateOf(0) }
    val tabLabels = listOf("连接", "终端", "应用", "文件", "设置")
    val tabIcons = listOf(Icons.Default.Wifi, Icons.Default.Terminal, Icons.Default.Apps, Icons.Default.Folder, Icons.Default.Settings)

    Box(
        Modifier
            .fillMaxSize()
            .background(AppColors.Background)
            .background(CanvasGradient)
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                NavigationBar(containerColor = Color.White.copy(alpha = 0.96f)) {
                    tabLabels.forEachIndexed { index, label ->
                        NavigationBarItem(
                            selected = tab == index,
                            onClick = { tab = index },
                            icon = { Icon(tabIcons[index], null) },
                            label = { Text(label, fontSize = 10.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = AppColors.MintDark,
                                selectedTextColor = AppColors.MintDark,
                                unselectedIconColor = AppColors.Faint,
                                unselectedTextColor = AppColors.Faint,
                                indicatorColor = AppColors.MintSoft
                            )
                        )
                    }
                }
            }
        ) { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    "ADB 助手",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = AppColors.Ink,
                    modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                )
                when (tab) {
                    0 -> ConnectionScreen(vm)
                    1 -> ShellScreen(vm)
                    2 -> AppsScreen(vm)
                    3 -> FilesScreen(vm)
                    4 -> SettingsScreen(vm)
                }
            }
        }
    }

    // Toast
    val toast by vm.toast.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(toast) {
        if (toast.isNotBlank()) {
            android.widget.Toast.makeText(context, toast, android.widget.Toast.LENGTH_SHORT).show()
            kotlinx.coroutines.delay(2500)
            vm.clearToast()
        }
    }

    // 上次崩溃信息弹窗（便于用户截图反馈）
    val crashText = remember {
        val f = File(context.cacheDir, "crash-latest.txt")
        if (f.exists() && f.length() > 0) f.readText() else null
    }
    crashText?.let { text ->
        AlertDialog(
            onDismissRequest = {
                File(context.cacheDir, "crash-latest.txt").delete()
            },
            title = { Text("上次运行崩溃了") },
            text = {
                Column {
                    Text("把下面的报错发给开发者即可修复：", fontSize = 12.sp, color = AppColors.Muted)
                    Text(
                        text.take(1200),
                        fontSize = 10.sp,
                        color = AppColors.Danger,
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .verticalScroll(rememberScrollState())
                            .heightIn(max = 220.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val cb = context.getSystemService(android.content.ClipboardManager::class.java)
                    cb.setPrimaryClip(android.content.ClipData.newPlainText("crash", text))
                    android.widget.Toast.makeText(context, "已复制崩溃信息", android.widget.Toast.LENGTH_SHORT).show()
                }) { Text("复制") }
            },
            dismissButton = {
                TextButton(onClick = { File(context.cacheDir, "crash-latest.txt").delete() }) { Text("忽略") }
            }
        )
    }
}
