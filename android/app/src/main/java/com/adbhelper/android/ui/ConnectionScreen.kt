package com.adbhelper.android.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adbhelper.android.model.ConnectionRecord
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.model.OpResult
import com.adbhelper.android.model.getDisplayMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

private data class InfoKey(val title: String, val key: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

private val infoKeys = listOf(
    InfoKey("型号", "ro.product.model", Icons.Default.Smartphone),
    InfoKey("品牌", "ro.product.brand", Icons.Default.Business),
    InfoKey("设备名", "ro.product.device", Icons.Default.Devices),
    InfoKey("安卓版本", "ro.build.version.release", Icons.Default.Layers),
    InfoKey("SDK", "ro.build.version.sdk", Icons.Default.Code),
    InfoKey("序列号", "ro.serialno", Icons.Default.Numbers),
    InfoKey("制造商", "ro.product.manufacturer", Icons.Default.Business),
    InfoKey("产品代号", "ro.product.name", Icons.Default.Sell),
    InfoKey("硬件平台", "ro.board.platform", Icons.Default.Memory),
    InfoKey("CPU 架构", "ro.product.cpu.abilist", Icons.Default.DeveloperBoard),
    InfoKey("编译 ID", "ro.build.id", Icons.Default.Numbers),
    InfoKey("编译日期", "ro.build.date", Icons.Default.DateRange),
    InfoKey("增量版本", "ro.build.version.incremental", Icons.Default.ConfirmationNumber),
    InfoKey("安全补丁", "ro.build.version.security_patch", Icons.Default.Security),
    InfoKey("系统代号", "ro.build.version.codename", Icons.Default.Layers),
    InfoKey("当前活动槽", "ro.boot.slot_suffix", Icons.Default.ViewAgenda),
    InfoKey("A/B 分区", "ro.build.ab_update", Icons.Default.ContentCopy),
    InfoKey("启动验证", "adbhelper.bootstate", Icons.Default.VerifiedUser),
    InfoKey("屏幕密度", "ro.sf.lcd_density", Icons.Default.CenterFocusStrong),
    InfoKey("内核版本", "adbhelper.kernel", Icons.Default.Settings),
    InfoKey("SELinux", "adbhelper.selinux", Icons.Default.Lock),
    InfoKey("存储用量", "adbhelper.storage", Icons.Default.Storage),
)

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ConnectionScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connected by vm.isConnected.collectAsState()
    val status by vm.status.collectAsState()
    val banner by vm.banner.collectAsState()
    val info by vm.deviceInfo.collectAsState()
    val recording by vm.recording.collectAsState()

    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("5555") }
    var connecting by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<ConnectionRecord?>(null) }
    var showHelp by remember { mutableStateOf(false) }
    var showScreenshot by remember { mutableStateOf(false) }
    var screenshot by remember { mutableStateOf<ImageBitmap?>(null) }
    var screenshotBytes by remember { mutableStateOf<ByteArray?>(null) }
    var capturing by remember { mutableStateOf(false) }
    var startingRecording by remember { mutableStateOf(false) }
    var stoppingRecording by remember { mutableStateOf(false) }
    var elapsed by remember { mutableIntStateOf(0) }

    LaunchedEffect(recording) {
        if (recording == null) {
            elapsed = 0
        } else {
            while (true) {
                delay(1000)
                elapsed += 1
            }
        }
    }

    fun toggleRecording() {
        if (!connected) {
            vm.showToast("请先连接设备")
            return
        }
        if (recording != null) {
            if (stoppingRecording) return
            stoppingRecording = true
            vm.showToast("正在保存录像…")
            vm.stopRecording { result ->
                stoppingRecording = false
                when (result) {
                    is OpResult.Ok -> vm.showToast(result.value)
                    is OpResult.Err -> vm.showToast("保存失败：${result.exception.getDisplayMessage()}")
                }
            }
        } else {
            if (startingRecording) return
            startingRecording = true
            vm.showToast("正在启动录像…")
            vm.startRecording { result ->
                startingRecording = false
                when (result) {
                    is OpResult.Ok -> vm.showToast("已开始录像，可随时点击停止")
                    is OpResult.Err -> vm.showToast("录制失败：${result.exception.getDisplayMessage()}")
                }
            }
        }
    }

    fun runQuick(command: String, success: String) {
        if (!connected) {
            vm.showToast("请先连接设备")
            return
        }
        scope.launch {
            val result = vm.runShell(command)
            when (result) {
                is OpResult.Ok -> vm.showToast(success)
                is OpResult.Err -> vm.showToast(result.exception.getDisplayMessage())
            }
        }
    }

    fun takeScreenshot() {
        if (!connected) {
            vm.showToast("请先连接设备")
            return
        }
        screenshot = null
        screenshotBytes = null
        capturing = true
        showScreenshot = true
        scope.launch {
            val result = vm.withDevice { it.screenshot() }
            capturing = false
            when (result) {
                is OpResult.Ok -> {
                    val bitmap = try {
                        BitmapFactory.decodeByteArray(result.value, 0, result.value.size)?.asImageBitmap()
                    } catch (_: Exception) {
                        null
                    }
                    if (bitmap == null) {
                        showScreenshot = false
                        vm.showToast("截图数据无法解析（${result.value.size} 字节）")
                    } else {
                        screenshot = bitmap
                        screenshotBytes = result.value
                    }
                }
                is OpResult.Err -> {
                    showScreenshot = false
                    vm.showToast("截图失败：${result.exception.getDisplayMessage()}")
                }
            }
        }
    }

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
        ScreenTitle("ADB 助手", trailing = {
            GlassIconButton(Icons.Default.HelpOutline, "连接说明") { showHelp = true }
        })

        // 连接卡片
        AppCard(padding = 16.dp, spacing = 14.dp) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(AccentGradient),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Link, null, Modifier.size(26.dp), tint = Color.White)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("无线 ADB 连接", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = AppColors.TextPrimary)
                    Text("IP + 端口，需在同一局域网", fontSize = 12.sp, color = AppColors.Muted)
                }
                StatusPill(connected = connected, text = if (connected) "已连接" else "未连接")
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                InsetField(
                    value = host,
                    onValueChange = { host = it },
                    placeholder = "设备 IP，例如 192.168.1.20",
                    icon = Icons.Default.Wifi,
                    iconTint = AppColors.MintDark,
                    mono = true,
                    keyboardType = KeyboardType.Decimal
                )
                InsetField(
                    value = port,
                    onValueChange = { port = it.filter { ch -> ch.isDigit() }.take(5) },
                    placeholder = "端口",
                    icon = Icons.Default.Tag,
                    iconTint = AppColors.Blue,
                    mono = true,
                    keyboardType = KeyboardType.Number
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GradientButton(
                    text = if (connecting) "连接中…" else if (connected) "已连接" else "连接设备",
                    icon = Icons.Default.Wifi,
                    enabled = !connected && !connecting,
                    onClick = {
                        val p = port.toIntOrNull()
                        if (host.isBlank() || p == null || p !in 1..65535) {
                            vm.showToast("请填写设备 IP 和端口（默认 5555）")
                        } else {
                            connecting = true
                            vm.connect(host.trim(), p) { connecting = false }
                        }
                    }
                )
                SoftButton(
                    text = "断开",
                    icon = Icons.Default.LinkOff,
                    enabled = connected,
                    onClick = { vm.disconnect() }
                )
            }

            if (banner.isNotBlank()) {
                Text(
                    banner,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = AppColors.Muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (connected) {
            // 快捷控制
            AppCard {
                SectionHeader("快捷控制", Icons.Default.Bolt, "Home · 返回 · 截图 · 录像")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ControlTile(Icons.Default.Home, "Home", Modifier.weight(1f)) {
                        runQuick("input keyevent 3", "Home 已执行")
                    }
                    ControlTile(Icons.AutoMirrored.Filled.ArrowBack, "返回", Modifier.weight(1f)) {
                        runQuick("input keyevent 4", "返回 已执行")
                    }
                    ControlTile(Icons.Default.CameraAlt, "截图", Modifier.weight(1f)) {
                        takeScreenshot()
                    }
                    val recTint = when {
                        recording != null -> AppColors.Danger
                        startingRecording -> AppColors.Blue
                        else -> AppColors.Mint
                    }
                    val recLabel = when {
                        recording != null -> if (stoppingRecording) "保存中" else "%02d:%02d".format(elapsed / 60, elapsed % 60)
                        startingRecording -> "启动中"
                        else -> "录像"
                    }
                    ControlTile(
                        icon = if (recording != null) Icons.Default.StopCircle else Icons.Default.Videocam,
                        label = recLabel,
                        modifier = Modifier.weight(1f),
                        tint = recTint
                    ) {
                        toggleRecording()
                    }
                }
            }

            // 设备信息（22 项）
            AppCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SectionHeader("设备信息", Icons.Default.Smartphone, status, Modifier.weight(1f))
                    SoftButton(icon = Icons.Default.Refresh, onClick = { vm.refreshInfo() })
                }
                infoKeys.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        pair.forEach { item ->
                            InfoTile(
                                title = item.title,
                                value = info[item.key] ?: "—",
                                icon = item.icon,
                                modifier = Modifier.weight(1f).fillMaxHeight()
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        // 连接记录
        if (vm.history.isNotEmpty()) {
            AppCard {
                SectionHeader("连接记录", Icons.Default.History, "点击连接 · 长按删除")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    vm.history.forEach { record ->
                        HistoryChip(
                            record = record,
                            onClick = {
                                host = record.host
                                port = record.port.toString()
                                vm.connect(record.host, record.port) {}
                            },
                            onLongClick = { confirmDelete = record }
                        )
                    }
                }
            }
        }
    }

    confirmDelete?.let { record ->
        GlassDialog(
            onDismissRequest = { confirmDelete = null },
            title = "删除连接记录",
            content = {
                Text(
                    "删除 ${record.host}:${record.port}？",
                    fontSize = 14.sp,
                    color = AppColors.Muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            buttons = {
                DialogTextButton("取消", Modifier.weight(1f), primary = false) { confirmDelete = null }
                DialogTextButton("删除", Modifier.weight(1f), destructive = true) {
                    vm.deleteHistory(record)
                    confirmDelete = null
                }
            }
        )
    }

    if (showHelp) {
        ConnectionHelpSheet(onClose = { showHelp = false })
    }

    if (showScreenshot) {
        Dialog(
            onDismissRequest = { showScreenshot = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(AppColors.Ink)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DarkBarButton("关闭", Color.White.copy(alpha = 0.78f)) { showScreenshot = false }
                        Text(
                            "设备截图",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f)
                        )
                        DarkBarButton("保存", AppColors.Mint, enabled = screenshotBytes != null) {
                            val bytes = screenshotBytes ?: return@DarkBarButton
                            if (savePngToGallery(context, bytes)) {
                                showScreenshot = false
                                vm.showToast("截图已保存到相册")
                            } else {
                                vm.showToast("保存失败：无法写入相册")
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val bitmap = screenshot
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap,
                                contentDescription = "设备截图",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (capturing) CircularProgressIndicator(color = AppColors.Mint, strokeWidth = 2.dp)
                                Text(
                                    if (capturing) "正在截取屏幕…" else "截图数据无法预览",
                                    fontSize = 13.sp,
                                    color = Color.White.copy(alpha = 0.6f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DarkBarButton(
    text: String,
    color: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(CapsuleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = color.copy(alpha = if (enabled) color.alpha else 0.35f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryChip(
    record: ConnectionRecord,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(CapsuleShape)
            .background(AppColors.BlueSoft)
            .border(0.8.dp, Color.White.copy(alpha = 0.6f), CapsuleShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(Icons.Default.Wifi, null, Modifier.size(13.dp), tint = AppColors.BlueDark)
        Text("${record.host}:${record.port}", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = AppColors.BlueDark)
    }
}

@Composable
private fun ConnectionHelpSheet(onClose: () -> Unit) {
    data class Step(val no: String, val title: String, val desc: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)
    val steps = listOf(
        Step("1", "开启开发者选项", "Android 设备进入「设置 → 开发者选项」，打开「USB 调试」。", Icons.Default.Settings),
        Step("2", "打开无线 ADB", "部分 ROM 有「无线 ADB」开关（端口通常 5555），或先用电脑执行一次 adb tcpip 5555。", Icons.Default.Wifi),
        Step("3", "同一局域网", "手机与 Android 连接同一个 Wi-Fi，路由器不能开启访客网络或 AP 隔离。", Icons.Default.Router),
        Step("4", "确认授权", "首次连接时手机上会弹出 RSA 指纹确认，勾选「一律允许」后确定。", Icons.Default.PanTool),
    )
    FullScreenSheet(title = "连接说明", onClose = onClose) {
        AppCard(padding = 16.dp, spacing = 8.dp) {
            Icon(Icons.Default.SettingsInputAntenna, null, Modifier.size(30.dp), tint = AppColors.MintDark)
            Text("连接前准备", style = AppText.Title3)
            Text(
                "本应用通过 Wi-Fi 直连 Android 的 ADB 守护进程（TCP 5555），不需要电脑，也不需要 root 或 Shizuku。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = AppColors.Muted
            )
        }
        steps.forEach { step ->
            AppCard(spacing = 0.dp) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CapsuleShape)
                            .background(AccentGradient),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(step.no, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(step.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = AppColors.TextPrimary)
                        Text(step.desc, fontSize = 12.sp, lineHeight = 17.sp, color = AppColors.Muted)
                    }
                    Icon(step.icon, null, Modifier.size(20.dp), tint = AppColors.Mint.copy(alpha = 0.85f))
                }
            }
        }
        AppCard(spacing = 6.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Warning, null, Modifier.size(16.dp), tint = AppColors.Orange)
                Text("平台说明", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = AppColors.Orange)
            }
            Text(
                "部分车机的无线 ADB 端口不是 5555，请以设备实际端口为准；首次连接需要在设备上确认调试授权。",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = AppColors.Muted
            )
        }
    }
}

/** 把 PNG 字节保存到系统相册（Pictures/ADBHelper）。 */
private fun savePngToGallery(context: Context, bytes: ByteArray): Boolean {
    val name = "adbhelper-${System.currentTimeMillis()}.png"
    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ADBHelper")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return false
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            true
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "ADBHelper")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, name)
            file.writeBytes(bytes)
            MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf("image/png"), null)
            true
        }
    } catch (_: Exception) {
        false
    }
}
