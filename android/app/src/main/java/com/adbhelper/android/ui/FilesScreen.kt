package com.adbhelper.android.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adbhelper.android.adb.RemoteFile
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.model.OpResult
import com.adbhelper.android.model.getDisplayMessage
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

private val shortcuts = listOf("/sdcard", "/sdcard/Download", "/sdcard/DCIM", "/")

@Composable
fun FilesScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connected by vm.isConnected.collectAsState()
    var path by rememberSaveable { mutableStateOf("/sdcard") }
    var files by remember { mutableStateOf<List<RemoteFile>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var loadToken by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<RemoteFile?>(null) }

    fun load() {
        if (!connected) {
            files = emptyList()
            loading = false
            vm.showToast("请先连接设备")
            return
        }
        loading = true
        loadToken += 1
        val token = loadToken
        val targetPath = path
        scope.launch {
            val result = vm.withDevice { it.listFiles(targetPath) }
            if (token != loadToken) return@launch
            loading = false
            when (result) {
                is OpResult.Ok -> files = result.value
                is OpResult.Err -> vm.showToast(result.exception.getDisplayMessage())
            }
        }
    }

    fun goUp() {
        if (path == "/" || path.isEmpty()) return
        val trimmed = path.trimEnd('/')
        val parent = if (trimmed.contains("/")) trimmed.substringBeforeLast("/") else "/"
        val next = if (parent.isEmpty()) "/" else parent
        if (next == path) load() else path = next
    }

    fun download(file: RemoteFile) {
        scope.launch {
            vm.showToast("正在下载 ${file.name} …")
            val result = vm.withDevice { d ->
                val dir = context.getExternalFilesDir("downloads") ?: context.filesDir
                val local = File(dir, file.name)
                local.parentFile?.mkdirs()
                d.pullFile(file.path, local.absolutePath)
                local.absolutePath
            }
            when (result) {
                is OpResult.Ok -> vm.showToast("已下载到：${result.value}")
                is OpResult.Err -> vm.showToast("下载失败：${result.exception.getDisplayMessage()}")
            }
        }
    }

    fun delete(file: RemoteFile) {
        scope.launch {
            val result = vm.withDevice { it.shell("rm -rf '${file.path.replace("'", "'\\''")}'") }
            when (result) {
                is OpResult.Ok -> {
                    vm.showToast("已删除")
                    load()
                }
                is OpResult.Err -> vm.showToast(result.exception.getDisplayMessage())
            }
        }
    }

    val uploadPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (!connected) {
            vm.showToast("请先连接设备")
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val local = try {
                val f = File(context.cacheDir, "upload-${System.currentTimeMillis()}")
                context.contentResolver.openInputStream(uri)?.use { it.copyTo(f.outputStream()) }
                f
            } catch (_: Exception) {
                null
            }
            if (local == null) {
                vm.showToast("无法读取文件")
                return@launch
            }
            vm.showToast("已选择 ${local.name}")
            val remote = if (path.endsWith("/")) path + local.name else "$path/${local.name}"
            vm.showToast("正在上传…")
            val result = vm.withDevice { d -> d.pushFile(local.absolutePath, remote) }
            local.delete()
            when (result) {
                is OpResult.Ok -> {
                    vm.showToast("上传完成")
                    load()
                }
                is OpResult.Err -> vm.showToast(result.exception.getDisplayMessage())
            }
        }
    }

    LaunchedEffect(path, connected) {
        if (connected) load() else files = emptyList()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassIconButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "上级目录",
                    enabled = path != "/" && path.isNotEmpty(),
                    onClick = { goUp() }
                )
                Text(
                    "文件管理",
                    style = AppText.LargeTitle,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                GlassIconButton(
                    icon = Icons.Default.Upload,
                    contentDescription = "上传",
                    tint = AppColors.MintDark,
                    onClick = { uploadPicker.launch("*/*") }
                )
            }
            Spacer(Modifier.height(10.dp))

            // 路径栏
            val shape = RoundedCornerShape(14.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(cornerRadius = 14.dp, alpha = 0.6f, shadow = 6.dp)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.Folder, null, Modifier.size(20.dp), tint = AppColors.MintDark)
                Box(Modifier.weight(1f)) {
                    if (path.isEmpty()) {
                        Text("设备路径", fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = AppColors.Faint)
                    }
                    BasicTextField(
                        value = path,
                        onValueChange = { path = it },
                        singleLine = true,
                        textStyle = AppText.Mono.copy(color = AppColors.TextPrimary),
                        cursorBrush = SolidColor(AppColors.MintDark),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Ascii,
                            autoCorrect = false,
                            imeAction = ImeAction.Go
                        ),
                        keyboardActions = KeyboardActions(onGo = { load() }, onDone = { load() }),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Icon(
                    Icons.Default.ArrowCircleRight,
                    contentDescription = "进入",
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .clickable { load() },
                    tint = AppColors.Blue
                )
            }

            Spacer(Modifier.height(10.dp))

            // 快捷路径
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                shortcuts.forEach { item ->
                    val active = path.trimEnd('/') == item.trimEnd('/')
                    val chipShape = CapsuleShape
                    Box(
                        modifier = Modifier
                            .clip(chipShape)
                            .background(
                                if (active) AppColors.Mint.copy(alpha = 0.20f) else AppColors.Ink.copy(alpha = 0.06f)
                            )
                            .border(0.8.dp, Color.White.copy(alpha = if (active) 0.8f else 0.5f), chipShape)
                            .clickable {
                                if (item == path) load() else path = item
                            }
                            .padding(horizontal = 11.dp, vertical = 7.dp)
                    ) {
                        Text(
                            item,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) AppColors.MintDark else AppColors.Muted
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                files.isEmpty() && loading -> {
                    EmptyStateView(
                        icon = Icons.Default.HourglassEmpty,
                        title = "正在读取目录…",
                        message = "正在通过 ADB 列出文件",
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                }
                files.isEmpty() -> {
                    EmptyStateView(
                        icon = Icons.Default.FolderOpen,
                        title = "目录为空",
                        message = if (!connected) "请先在「设备」页连接 Android 设备" else "换个路径试试，或上传文件到当前目录",
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 106.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(files, key = { it.path }) { file ->
                            val isDir = file.mode.toIntOrNull()?.and(0xF000) == 0x4000
                            FileRow(file = file, isDir = isDir) {
                                if (isDir) {
                                    val next = file.path.trimEnd('/')
                                    if (next == path) load() else path = next
                                } else {
                                    selected = file
                                }
                            }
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

    selected?.let { file ->
        ActionSheet(
            visible = true,
            title = file.name,
            actions = listOf(
                SheetAction("下载到本地", Icons.Default.Download) {
                    selected = null
                    download(file)
                },
                SheetAction("删除", Icons.Default.Delete, destructive = true) {
                    selected = null
                    delete(file)
                }
            ),
            onDismiss = { selected = null }
        )
    }
}

@Composable
private fun FileRow(file: RemoteFile, isDir: Boolean, onClick: () -> Unit) {
    val tint = if (isDir) AppColors.Orange else AppColors.Blue
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 16.dp, alpha = 0.56f, shadow = 5.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(tint.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                if (isDir) Icons.Default.Folder else fileIconFor(file.name),
                null,
                Modifier.size(19.dp),
                tint = tint
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                file.name,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                color = AppColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                if (isDir) "目录" else formatSize(file.size),
                fontSize = 11.sp,
                lineHeight = 14.sp,
                color = AppColors.Muted
            )
        }
        if (isDir) {
            Icon(Icons.Default.ChevronRight, null, Modifier.size(18.dp), tint = AppColors.Faint)
        }
    }
}

private fun fileIconFor(name: String): ImageVector {
    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return when (ext) {
        "png", "jpg", "jpeg", "gif", "webp" -> Icons.Default.Image
        "mp4", "mkv", "avi", "mov" -> Icons.Default.Movie
        "mp3", "wav", "m4a", "ogg" -> Icons.Default.MusicNote
        "apk" -> Icons.Default.Android
        "txt", "log", "json", "xml" -> Icons.Default.Description
        "zip", "rar", "7z", "tar", "gz" -> Icons.Default.FolderZip
        else -> Icons.Default.InsertDriveFile
    }
}

private fun formatSize(raw: String): String {
    val bytes = raw.toLongOrNull() ?: return "$raw 字节"
    return when {
        bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes 字节"
    }
}
