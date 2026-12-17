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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adbhelper.android.adb.RemoteFile
import com.adbhelper.android.model.MainViewModel
import com.adbhelper.android.model.OpResult
import com.adbhelper.android.model.getDisplayMessage
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun FilesScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var path by remember { mutableStateOf("/sdcard/Download/") }
    var files by remember { mutableStateOf<List<RemoteFile>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<RemoteFile?>(null) }

    val load: () -> Unit = {
        scope.launch {
            loading = true
            val result = vm.withDevice { it.listFiles(path) }
            loading = false
            when (result) {
                is OpResult.Ok -> files = result.value
                is OpResult.Err -> vm.showToast(result.exception.getDisplayMessage())
            }
        }
    }
        val uploadPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val local = try {
                val f = File(context.cacheDir, "upload-${System.currentTimeMillis()}")
                context.contentResolver.openInputStream(uri)?.use { it.copyTo(f.outputStream()) }
                f.absolutePath
            } catch (_: Exception) { null }
            if (local == null) { vm.showToast("无法读取文件"); return@launch }
            vm.showToast("正在上传…")
            val result = vm.withDevice { d ->
                d.pushFile(local, path + File(local).name)
            }
            File(local).delete()
            if (result is OpResult.Err) vm.showToast(result.exception.getDisplayMessage())
            else { vm.showToast("上传完成"); load() }
        }
    }

    LaunchedEffect(path) { load() }

    Column(modifier = modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppCard {
            SectionHeader("文件管理", Icons.Default.Folder, "浏览车机文件")
            OutlinedTextField(
                value = path,
                onValueChange = { path = it },
                label = { Text("目录路径") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AppColors.Mint,
                    focusedLabelColor = AppColors.Mint
                )
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradientButton("进入", Icons.Default.ArrowForward, {
                    if (!path.endsWith("/")) path += "/"
                    load()
                }, Modifier.weight(1f))
                SoftButton("上传", Icons.Default.Upload, { uploadPicker.launch("*/*") }, Modifier.weight(1f))
                SoftButton("刷新", Icons.Default.Refresh, { load() }, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftButton("上级目录", Icons.Default.ArrowUpward, {
                    val p = path.trimEnd('/')
                    path = if (p.contains("/")) p.substringBeforeLast("/") + "/" else "/"
                }, Modifier.weight(1f))
                SoftButton("Download", Icons.Default.Download, { path = "/sdcard/Download/" }, Modifier.weight(1f))
            }
        }

        if (loading) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AppColors.Mint)
            }
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(files) { file ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(AppColors.Surface)
                        .androidClickable {
                            if (file.mode.toIntOrNull()?.and(0x4000) == 0x4000) {
                                path = file.path + "/"
                            }
                        }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        if (file.mode.toIntOrNull()?.and(0x4000) == 0x4000) Icons.Default.Folder else Icons.Default.InsertDriveFile,
                        null, tint = AppColors.Mint, modifier = Modifier.size(22.dp)
                    )
                    Column(Modifier.weight(1f)) {
                        Text(file.name, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("${file.size} 字节", fontSize = 10.sp, color = AppColors.Muted)
                    }
                    IconButton(onClick = {
                        scope.launch {
                            val result = vm.withDevice { d ->
                                val local = File(context.getExternalFilesDir("downloads"), file.name)
                                local.parentFile?.mkdirs()
                                d.pullFile(file.path, local.absolutePath)
                                local.absolutePath
                            }
                            when (result) {
                                is OpResult.Ok -> vm.showToast("已下载到：${result.value}")
                                is OpResult.Err -> vm.showToast(result.exception.getDisplayMessage())
                            }
                        }
                    }) { Icon(Icons.Default.Download, "下载", tint = AppColors.Blue) }
                    IconButton(onClick = { deleteTarget = file }) {
                        Icon(Icons.Default.Delete, "删除", tint = AppColors.Danger)
                    }
                }
            }
        }
    }

    deleteTarget?.let { file ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("确认删除") },
            text = { Text("删除 ${file.name}？") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        val result = vm.withDevice { it.shell("rm -rf '${file.path.replace("'", "'\\''")}'") }
                        if (result is OpResult.Err) vm.showToast(result.exception.getDisplayMessage())
                        else { vm.showToast("已删除"); load() }
                    }
                }) { Text("删除", color = AppColors.Danger) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } }
        )
    }
}
