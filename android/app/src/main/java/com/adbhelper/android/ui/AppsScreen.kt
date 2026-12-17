package com.adbhelper.android.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adbhelper.android.adb.AppInfo
import com.adbhelper.android.apk.ApkParser
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.model.OpResult
import com.adbhelper.android.model.getDisplayMessage
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun AppsScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<AppInfo>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var confirmUninstall by remember { mutableStateOf<AppInfo?>(null) }
    var actionMenu by remember { mutableStateOf<AppInfo?>(null) }

    // 位置选择弹窗状态
    var pendingInstall by remember { mutableStateOf<Quadruple<String, String, String, String>?>(null) } // localPath, remote, packageName, displayName

    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val localPath = copyUriToCache(context, uri)
            if (localPath == null) {
                vm.showToast("无法读取 APK 文件")
                return@launch
            }
            val pkg = ApkParser.packageName(localPath)
            if (pkg == null) {
                vm.showToast("无法解析 APK 包名")
                return@launch
            }
            val isXpeng = vm.deviceInfo.value["ro.product.brand"]?.equals("XPENG", ignoreCase = true) == true
            val installed = apps.any { it.packageName == pkg }
            if (isXpeng && !installed && canChooseLocation(pkg)) {
                pendingInstall = Quadruple(localPath, "", pkg, File(localPath).name)
            } else {
                installFromLocal(vm, scope, localPath, pkg, null) { apps = loadApps(vm) }
            }
        }
    }

    fun loadApps() {
        scope.launch {
            loading = true
            val result = vm.withDevice { it.listPackages(false) }
            loading = false
            when (result) {
                is OpResult.Ok -> apps = result.value.sortedBy { it.packageName }
                is OpResult.Err -> vm.showToast(result.exception.getDisplayMessage())
            }
        }
    }

    LaunchedEffect(Unit) { loadApps() }

    Column(modifier = modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppCard {
            SectionHeader("应用管理", Icons.Default.Apps, "搜索、安装、卸载、启动")
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("搜索包名") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AppColors.Mint,
                    focusedLabelColor = AppColors.Mint
                )
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradientButton("安装 APK", Icons.Default.InstallMobile, { apkPicker.launch("application/vnd.android.package-archive") }, Modifier.weight(1f))
                SoftButton("刷新", Icons.Default.Refresh, { loadApps() }, Modifier.weight(1f))
            }
        }

        if (loading) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AppColors.Mint)
            }
        }

        val filtered = apps.filter { it.packageName.contains(query, ignoreCase = true) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(filtered) { app ->
                AppCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(AppColors.MintSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(app.packageName.take(1).uppercase(), color = AppColors.Mint, fontWeight = FontWeight.Bold)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(app.packageName, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            if (app.isSystem) Text("系统应用", fontSize = 10.sp, color = AppColors.Muted)
                        }
                        IconButton(onClick = { actionMenu = app }) {
                            Icon(Icons.Default.MoreVert, "操作", tint = AppColors.Mint)
                        }
                    }
                }
            }
        }
    }

    // 应用操作菜单
    actionMenu?.let { app ->
        AlertDialog(
            onDismissRequest = { actionMenu = null },
            title = { Text(app.packageName) },
            text = {
                Column {
                    listOf(
                        "启动" to "launch", "强行停止" to "stop", "冻结" to "freeze",
                        "解冻" to "unfreeze", "清除数据" to "clear"
                    ).forEach { (label, action) ->
                        TextButton(onClick = {
                            actionMenu = null
                            scope.launch {
                                val result = vm.withDevice { it.appAction(action, app.packageName) }
                                if (result is OpResult.Err) vm.showToast(result.exception.getDisplayMessage())
                                else vm.showToast("已$label")
                            }
                        }) { Text(label, color = AppColors.Ink) }
                    }
                    TextButton(onClick = {
                        actionMenu = null
                        confirmUninstall = app
                    }) { Text("卸载", color = AppColors.Danger) }
                }
            },
            confirmButton = { TextButton(onClick = { actionMenu = null }) { Text("关闭") } }
        )
    }

    confirmUninstall?.let { app ->
        AlertDialog(
            onDismissRequest = { confirmUninstall = null },
            title = { Text("确认卸载") },
            text = { Text("卸载 ${app.packageName}？") },
            confirmButton = {
                TextButton(onClick = {
                    confirmUninstall = null
                    scope.launch {
                        val result = vm.withDevice { it.appAction("uninstall", app.packageName) }
                        if (result is OpResult.Err) vm.showToast(result.exception.getDisplayMessage())
                        else { vm.showToast("已卸载"); loadApps() }
                    }
                }) { Text("卸载", color = AppColors.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmUninstall = null }) { Text("取消") } }
        )
    }

    // 小鹏安装位置选择
    pendingInstall?.let { (localPath, remote, pkg, name) ->
        AlertDialog(
            onDismissRequest = {
                pendingInstall = null
                scope.launch { vm.withDevice { it.shell("rm -f $remote") } }
            },
            title = { Text("选择安装位置") },
            text = {
                Text("首次安装「$pkg」选择位置。选好后会在后台上传并静默安装。")
            },
            textContentColor = AppColors.Muted,
            confirmButton = {
                TextButton(onClick = {
                    pendingInstall = null
                    installFromLocal(vm, scope, localPath, pkg, 0) { apps = loadApps(vm) } // 桌面
                }) { Text("车机桌面（默认）") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        pendingInstall = null
                        installFromLocal(vm, scope, localPath, pkg, 8) { apps = loadApps(vm) } // X-Pad
                    }) { Text("X-Pad") }
                    TextButton(onClick = {
                        pendingInstall = null
                        pendingInstall = null
                    }) { Text("取消") }
                }
            }
        )
    }
}

/** 从本地 APK 安装：先 push，再设置位置，最后 pm install。 */
private fun installFromLocal(
    vm: MainViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    localPath: String,
    pkg: String,
    appType: Int?,
    onDone: suspend () -> Unit
) {
    scope.launch {
        vm.showToast("正在上传安装包…")
        val remote = "/data/local/tmp/adbhelper-app-${System.currentTimeMillis()}.apk"
        val result = vm.withDevice { device ->
            device.pushFile(localPath, remote)
            if (appType != null) {
                val snap = com.adbhelper.android.apk.Placement.apply(device, pkg, appType)
                val out = device.installApk(remote, installer = "com.xp.xpad")
                com.adbhelper.android.apk.Placement.finish(device, snap, pkg, appType)
                out
            } else {
                device.installApk(remote)
            }
        }
        vm.withDevice { it.shell("rm -f $remote") }
        when (result) {
            is OpResult.Ok -> {
                vm.showToast("安装完成")
                onDone()
            }
            is OpResult.Err -> vm.showToast("安装失败：${result.exception.getDisplayMessage()}")
        }
    }
}

data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

private fun canChooseLocation(pkg: String): Boolean {
    if (!pkg.matches(Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$"))) return false
    if (pkg.startsWith("com.xiaopeng.") || pkg.startsWith("com.android.")) return false
    return pkg != "com.xp.xpad" && pkg != "android"
}

private suspend fun loadApps(vm: MainViewModel): List<AppInfo> {
    return when (val r = vm.withDevice { it.listPackages(false) }) {
        is OpResult.Ok -> r.value.sortedBy { it.packageName }
        is OpResult.Err -> emptyList()
    }
}

/** 把 content:// URI 复制到 App 缓存目录，返回本地路径。 */
private fun copyUriToCache(context: android.content.Context, uri: Uri): String? {
    return try {
        val name = "apk-${System.currentTimeMillis()}.apk"
        val target = File(context.cacheDir, name)
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { out -> input.copyTo(out) }
        } ?: return null
        target.absolutePath
    } catch (_: Exception) {
        null
    }
}
