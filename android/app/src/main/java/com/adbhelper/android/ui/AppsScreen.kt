package com.adbhelper.android.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adbhelper.android.adb.AppInfo
import com.adbhelper.android.apk.ApkParser
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.model.OpResult
import com.adbhelper.android.model.getDisplayMessage
import kotlinx.coroutines.launch
import java.io.File

private data class PendingInstall(val localPath: String, val pkg: String)

private val iconPalettes: List<Pair<Long, Long>> = listOf(
    0x4F8DF7L to 0x36C9C0L, 0xF2994AL to 0xF2C94CL, 0x9B6BEAL to 0xE76DD0L,
    0x2FBF71L to 0x8BD450L, 0xE5534BL to 0xF28B5DL, 0x3AA7F2L to 0x5B6EE8L,
    0x00A8A8L to 0x3FD0C9L, 0xB6794EL to 0xE0A76BL, 0x706FD3L to 0x9799EEL,
    0xEB5757L to 0xF7696BL, 0x27A0A6L to 0x6FD3C7L, 0xC2569DL to 0xF08BBEL,
)

/** 与 iOS 端一致的稳定哈希（djb2）：同一个包名永远得到同一组渐变色。 */
private fun appColors(pkg: String): Pair<Color, Color> {
    var hash = 5381L
    for (b in pkg.toByteArray(Charsets.UTF_8)) {
        hash = ((hash shl 5) + hash) + (b.toLong() and 0xFF)
    }
    val index = ((hash % iconPalettes.size + iconPalettes.size) % iconPalettes.size).toInt()
    val pair = iconPalettes[index]
    return Color(pair.first) to Color(pair.second)
}

private fun appInitial(pkg: String): String {
    val last = pkg.split('.').lastOrNull()?.takeIf { it.isNotEmpty() } ?: pkg
    return last.firstOrNull()?.uppercase() ?: "A"
}

@Composable
fun AppsScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connected by vm.isConnected.collectAsState()
    val apps by vm.apps.collectAsState()
    var query by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var loadToken by remember { mutableIntStateOf(0) }
    var actionMenu by remember { mutableStateOf<AppInfo?>(null) }
    var pendingInstall by remember { mutableStateOf<PendingInstall?>(null) }

    fun load(force: Boolean = false) {
        if (!connected) {
            loading = false
            vm.showToast("请先连接设备")
            return
        }
        loading = true
        loadToken += 1
        val token = loadToken
        val wantSystem = showSystem
        scope.launch {
            val result = vm.loadApps(wantSystem, force = force)
            if (token != loadToken) return@launch
            loading = false
            if (result is OpResult.Err) vm.showToast(result.exception.getDisplayMessage())
        }
    }

    // 首次进入 / 连接状态变化 / 切换用户应用-系统应用 时读取列表
    LaunchedEffect(showSystem, connected) {
        if (connected) {
            load()
        } else {
            // 断开连接时 ViewModel 会清空应用缓存
        }
    }

    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (!connected) {
            vm.showToast("请先连接设备")
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val localPath = copyUriToCache(context, uri)
            if (localPath == null) {
                vm.showToast("无法读取 APK 文件")
                return@launch
            }
            vm.showToast("已选择 ${File(localPath).name}")
            val pkg = ApkParser.packageName(localPath)
            if (pkg == null) {
                vm.showToast("无法解析 APK 包名")
                return@launch
            }
            val isXpeng = vm.deviceInfo.value["ro.product.brand"]?.equals("XPENG", ignoreCase = true) == true
            val installed = apps.any { it.packageName == pkg }
            if (isXpeng && !installed && canChooseLocation(pkg)) {
                pendingInstall = PendingInstall(localPath, pkg)
            } else {
                installFromLocal(vm, scope, localPath, pkg, null) { load() }
            }
        }
    }

    val filtered = remember(apps, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) apps else apps.filter { it.packageName.lowercase().contains(q) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            ScreenTitle("应用管理", trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassIconButton(
                        icon = Icons.Default.Refresh,
                        contentDescription = "刷新",
                        enabled = !loading,
                        onClick = { load(force = true) }
                    )
                    GlassIconButton(
                        icon = Icons.Default.InstallMobile,
                        contentDescription = "安装 APK",
                        tint = AppColors.MintDark,
                        onClick = {
                            if (!connected) vm.showToast("请先连接设备")
                            else apkPicker.launch("application/vnd.android.package-archive")
                        }
                    )
                }
            })
            Spacer(Modifier.height(8.dp))
            SearchField(value = query, onValueChange = { query = it }, placeholder = "搜索包名")
            Spacer(Modifier.height(10.dp))
            SegmentedPicker(
                options = listOf("用户应用", "系统应用"),
                selectedIndex = if (showSystem) 1 else 0,
                onSelect = { index -> showSystem = index == 1 }
            )
            Spacer(Modifier.height(10.dp))
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                loading && apps.isEmpty() -> {
                    EmptyStateView(
                        icon = Icons.Default.HourglassEmpty,
                        title = "正在读取应用…",
                        message = "正在通过 ADB 获取已安装包",
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                }
                filtered.isEmpty() -> {
                    EmptyStateView(
                        icon = Icons.Default.Inbox,
                        title = if (query.isBlank()) "暂无应用列表" else "没有匹配的应用",
                        message = if (!connected) "请先在「设备」页连接 Android 设备" else "点击右上角刷新按钮重新读取",
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 106.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(filtered, key = { it.packageName }) { app ->
                            AppRow(app = app, onClick = { actionMenu = app })
                        }
                    }
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp).size(22.dp),
                            color = AppColors.MintDark,
                            strokeWidth = 2.dp
                        )
                    }
                }
            }
        }
    }

    actionMenu?.let { app ->
        ActionSheet(
            visible = true,
            title = app.packageName,
            actions = listOf(
                SheetAction("启动", Icons.Default.PlayArrow) {
                    actionMenu = null
                    act(vm, scope, app, "launch", "已发送启动命令") { load() }
                },
                SheetAction("强行停止", Icons.Default.Stop) {
                    actionMenu = null
                    act(vm, scope, app, "stop", "已强行停止") { load() }
                },
                SheetAction("冻结 / 停用", Icons.Default.AcUnit) {
                    actionMenu = null
                    act(vm, scope, app, "freeze", "已冻结") { load() }
                },
                SheetAction("解冻 / 启用", Icons.Default.WbSunny) {
                    actionMenu = null
                    act(vm, scope, app, "unfreeze", "已解冻") { load() }
                },
                SheetAction("清除数据", Icons.Default.DeleteSweep) {
                    actionMenu = null
                    act(vm, scope, app, "clear", "已清除数据") { load() }
                },
                SheetAction("卸载", Icons.Default.Delete, destructive = true) {
                    actionMenu = null
                    act(vm, scope, app, "uninstall", "已卸载") { load() }
                }
            ),
            onDismiss = { actionMenu = null }
        )
    }

    // 车载设备首次安装：选择安装位置
    pendingInstall?.let { pending ->
        GlassDialog(
            onDismissRequest = {
                File(pending.localPath).delete()
                pendingInstall = null
            },
            title = "选择安装位置",
            content = {
                Text(
                    "首次安装「${pending.pkg}」选择位置。选好后会在后台上传并静默安装。",
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = AppColors.Muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            buttons = {
                DialogTextButton("取消", Modifier.weight(0.8f), primary = false) {
                    File(pending.localPath).delete()
                    pendingInstall = null
                }
                DialogTextButton("X-Pad", Modifier.weight(0.8f)) {
                    pendingInstall = null
                    installFromLocal(vm, scope, pending.localPath, pending.pkg, 8) { load() }
                }
                DialogTextButton("车机桌面", Modifier.weight(1f)) {
                    pendingInstall = null
                    installFromLocal(vm, scope, pending.localPath, pending.pkg, 0) { load() }
                }
            }
        )
    }
}

@Composable
private fun AppRow(app: AppInfo, onClick: () -> Unit) {
    val (start, end) = remember(app.packageName) { appColors(app.packageName) }
    val initial = remember(app.packageName) { appInitial(app.packageName) }
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 18.dp, alpha = 0.56f, shadow = 6.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .shadow(3.dp, RoundedCornerShape(11.dp), clip = false, ambientColor = start.copy(alpha = 0.5f), spotColor = end.copy(alpha = 0.5f))
                .clip(RoundedCornerShape(11.dp))
                .background(Brush.linearGradient(listOf(start, end))),
            contentAlignment = Alignment.Center
        ) {
            Text(
                initial,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                app.packageName,
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Medium,
                color = AppColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (app.isSystem) {
                Text("系统应用", fontSize = 11.sp, color = AppColors.Muted)
            }
        }
        Icon(Icons.Default.ChevronRight, null, Modifier.size(18.dp), tint = AppColors.Faint)
    }
}

private fun act(
    vm: MainViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    app: AppInfo,
    action: String,
    success: String,
    onDone: () -> Unit
) {
    scope.launch {
        val result = vm.withDevice { it.appAction(action, app.packageName) }
        when (result) {
            is OpResult.Ok -> {
                vm.showToast(success)
                if (action == "uninstall") onDone()
            }
            is OpResult.Err -> vm.showToast(result.exception.getDisplayMessage())
        }
    }
}

/** 从本地 APK 安装：先 push，再设置位置，最后 pm install。 */
private fun installFromLocal(
    vm: MainViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    localPath: String,
    pkg: String,
    appType: Int?,
    onDone: () -> Unit
) {
    scope.launch {
        vm.showToast("正在上传安装包…")
        val remote = "/data/local/tmp/adbhelper-app-${System.currentTimeMillis()}.apk"
        val result = vm.withDevice { device ->
            var lastStep = -1
            device.pushFile(localPath, remote) { p ->
                val step = (p * 10).toInt()
                if (step != lastStep) {
                    lastStep = step
                    vm.showToast("正在上传安装包… ${(p * 100).toInt()}%")
                }
            }
            if (appType != null) {
                val snap = try {
                    com.adbhelper.android.apk.Placement.apply(device, pkg, appType)
                } catch (e: Exception) {
                    throw com.adbhelper.android.adb.AdbException("设置安装位置失败：${e.message}")
                }
                val out = try {
                    device.installApk(remote, installer = "com.xp.xpad")
                } catch (e: Exception) {
                    throw com.adbhelper.android.adb.AdbException("执行安装失败：${e.message}")
                }
                com.adbhelper.android.apk.Placement.finish(device, snap, pkg, appType)
                out
            } else {
                device.installApk(remote)
            }
        }
        vm.withDevice { it.shell("rm -f $remote") }
        File(localPath).delete()
        when (result) {
            is OpResult.Ok -> {
                vm.showToast("安装完成")
                onDone()
            }
            is OpResult.Err -> vm.showToast("安装失败：${result.exception.getDisplayMessage()}")
        }
    }
}

private fun canChooseLocation(pkg: String): Boolean {
    if (!pkg.matches(Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$"))) return false
    if (pkg.startsWith("com.xiaopeng.") || pkg.startsWith("com.android.")) return false
    return pkg != "com.xp.xpad" && pkg != "android"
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
