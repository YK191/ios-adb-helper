package com.adbhelper.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.ui.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
    val tabIcons = listOf(Icons.Default.Link, Icons.Default.Terminal, Icons.Default.Apps, Icons.Default.Folder, Icons.Default.Settings)

    Scaffold(
        bottomBar = {
            NavigationBar(containerColor = Color.White) {
                tabLabels.forEachIndexed { index, label ->
                    NavigationBarItem(
                        selected = tab == index,
                        onClick = { tab = index },
                        icon = { Icon(tabIcons[index], null) },
                        label = { Text(label, fontSize = 10.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = AppColors.Mint,
                            selectedTextColor = AppColors.Mint,
                            unselectedIconColor = AppColors.Faint,
                            unselectedTextColor = AppColors.Faint,
                            indicatorColor = AppColors.MintSoft
                        )
                    )
                }
            }
        },
        containerColor = AppColors.Background
    ) { padding ->
        Box(Modifier.padding(padding)) {
            when (tab) {
                0 -> ConnectionScreen(vm, Modifier)
                1 -> ShellScreen(vm, Modifier)
                2 -> AppsScreen(vm, Modifier)
                3 -> FilesScreen(vm, Modifier)
                4 -> SettingsScreen(vm, Modifier)
            }
        }
    }

    // Toast
    val toast by vm.toast.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(toast) {
        if (toast.isNotBlank()) {
            android.widget.Toast.makeText(context, toast, android.widget.Toast.LENGTH_SHORT).show()
            kotlinx.coroutines.delay(2500)
            vm.clearToast()
        }
    }
}
