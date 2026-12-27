package com.adbhelper.android.model

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.adbhelper.android.adb.AdbDevice
import com.adbhelper.android.adb.AdbException
import com.adbhelper.android.adb.AppInfo
import com.adbhelper.android.adb.ScreenRecording
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

sealed class OpResult<out T> {
    data class Ok<out T>(val value: T) : OpResult<T>()
    data class Err(val exception: Throwable) : OpResult<Nothing>()
}

data class ConnectionRecord(val host: String, val port: Int)
data class QuickCommand(val name: String, val command: String)

/**
 * 把从电脑教程复制来的 `adb ...` 命令转换成设备端可执行的 shell 命令（与 iOS 端一致）：
 * - `adb shell input keyevent 3` → `input keyevent 3`
 * - `adb -s XXX shell ls` → `ls`
 * - `adb logcat -d` → `logcat -d`
 * - `adb push / install / devices` 等电脑端命令 → 返回明确提示，不执行
 */
object ShellCommandSanitizer {
    fun sanitize(raw: String): Result<String> {
        var text = raw.trim()
        text = stripOuterQuotes(text)
        val tokens = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val first = tokens.firstOrNull() ?: return Result.success(text)
        if (!first.equals("adb", ignoreCase = true)) return Result.success(text)

        val flagsWithArg = setOf("-s", "-t", "-h", "-p", "-l")
        var rest = tokens.drop(1).toMutableList()
        while (rest.isNotEmpty() && rest.first().startsWith("-")) {
            val flag = rest.first().lowercase()
            if (flag in flagsWithArg) {
                if (rest.size < 2) return Result.failure(AdbException("「$text」缺少 adb 选项的参数"))
                rest = rest.drop(2).toMutableList()
            } else {
                rest = rest.drop(1).toMutableList()
            }
        }
        val sub = rest.firstOrNull()?.lowercase()
            ?: return Result.failure(AdbException("「$text」没有子命令，请直接输入设备端命令"))
        val remainder = rest.drop(1).joinToString(" ")

        if (sub == "shell") {
            val cmd = remainder.trim()
            if (cmd.isEmpty()) return Result.failure(AdbException("「$text」只有 adb shell，没有具体命令"))
            return Result.success(stripOuterQuotes(cmd))
        }
        if (sub == "logcat" || sub == "bugreport") {
            return Result.success(sub + if (remainder.isEmpty()) "" else " $remainder")
        }
        return Result.failure(
            AdbException("「adb $sub」是电脑端的 adb 工具命令，无法在设备 shell 里执行。设备端命令请去掉「adb shell 」前缀后输入，例如「input keyevent 3」。")
        )
    }

    private fun stripOuterQuotes(text: String): String {
        if (text.length >= 2) {
            val first = text.first()
            val last = text.last()
            if ((first == '\'' && last == '\'') || (first == '"' && last == '"')) {
                return text.substring(1, text.length - 1).trim()
            }
        }
        return text
    }
}

class MainViewModel : ViewModel() {
    val device = AdbDevice()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected
    private val _status = MutableStateFlow("未连接")
    val status: StateFlow<String> = _status
    private val _banner = MutableStateFlow("")
    val banner: StateFlow<String> = _banner
    private val _toast = MutableStateFlow("")
    val toast: StateFlow<String> = _toast
    private val _deviceInfo = MutableStateFlow<Map<String, String>>(emptyMap())
    val deviceInfo: StateFlow<Map<String, String>> = _deviceInfo
    private val _recording = MutableStateFlow<ScreenRecording?>(null)
    val recording: StateFlow<ScreenRecording?> = _recording
    /** 应用列表缓存（与 iOS 端 hasLoaded 一致：切 tab 回来不重复跑 pm list packages）。 */
    private val _apps = MutableStateFlow<List<AppInfo>>(emptyList())
    val apps: StateFlow<List<AppInfo>> = _apps
    private var appsSystem = false
    private var appsLoaded = false

    val history = mutableStateListOf<ConnectionRecord>()
    val quickCommands = mutableStateListOf<QuickCommand>()

    private var prefs: android.content.SharedPreferences? = null
    private var appContext: Context? = null

    /** 最近一次连接的地址（终端的 Ctrl+C 通过独立连接终止远端命令时要用）。 */
    @Volatile
    private var lastHost: String = ""

    @Volatile
    private var lastPort: Int = 0

    /** 当前正在执行的 shell 命令文本（用于 Ctrl+C 定位要终止的进程）。 */
    @Volatile
    private var activeCommandText: String = ""

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = context.getSharedPreferences("adbhelper", Context.MODE_PRIVATE)
        loadHistory()
        val saved = loadQuickCommands()
        // 只有「从未保存过」才播种默认命令；用户主动删空（保存了 "[]"）后再启动不应复活
        if (!saved && prefs?.getBoolean("quick_initialized", false) != true) {
            defaultQuickCommands.forEach { quickCommands.add(it) }
            saveQuickCommands()
        } else {
            prefs?.edit()?.putBoolean("quick_initialized", true)?.apply()
        }
    }

    /** 串行执行设备操作（ADB socket 非线程安全）。 */
    private val deviceMutex = Mutex()

    fun connect(host: String, port: Int, onResult: (OpResult<String>) -> Unit) {
        viewModelScope.launch {
            _status.value = "正在连接 $host:$port"
            val result = withContext(Dispatchers.IO) {
                try {
                    OpResult.Ok(device.connect(host, port))
                } catch (e: Exception) {
                    OpResult.Err(e)
                }
            }
            when (result) {
                is OpResult.Ok -> {
                    lastHost = host
                    lastPort = port
                    _isConnected.value = true
                    _banner.value = result.value
                    _status.value = "已连接 $host:$port"
                    addHistory(ConnectionRecord(host, port))
                    showToast("连接成功")
                    refreshInfo()
                }
                is OpResult.Err -> {
                    _isConnected.value = false
                    _status.value = "未连接"
                    _banner.value = ""
                    showToast(result.exception.getDisplayMessage())
                }
            }
            onResult(result)
        }
    }

    fun disconnect() {
        device.disconnect()
        _recording.value = null
        _isConnected.value = false
        _status.value = "未连接"
        _banner.value = ""
        _deviceInfo.value = emptyMap()
        _apps.value = emptyList()
        appsLoaded = false
        activeCommandText = ""
        showToast("已断开连接")
    }

    /** 读取应用列表；同类型已加载过则直接返回缓存，手动刷新传 force=true。 */
    suspend fun loadApps(system: Boolean, force: Boolean = false): OpResult<List<AppInfo>> {
        if (!force && appsLoaded && appsSystem == system) return OpResult.Ok(_apps.value)
        val result = withDevice { it.listPackages(system = system) }
        if (result is OpResult.Ok) {
            appsSystem = system
            appsLoaded = true
            _apps.value = result.value.sortedBy { it.packageName }
        }
        return result
    }

    /** 启动录像（与 iOS 端一致：常开 shell 通道，停止时 SIGINT 正常收尾）。 */
    fun startRecording(onResult: (OpResult<ScreenRecording>) -> Unit) {
        if (_recording.value != null) {
            onResult(OpResult.Err(AdbException("已经在录像中")))
            return
        }
        viewModelScope.launch {
            val result = withDevice { it.startScreenRecording() }
            if (result is OpResult.Ok) _recording.value = result.value
            onResult(result)
        }
    }

    /** 停止录像并保存到系统相册（Movies/ADBHelper），失败时回退到 App 外部目录。 */
    fun stopRecording(onResult: (OpResult<String>) -> Unit) {
        val rec = _recording.value
        if (rec == null) {
            onResult(OpResult.Err(AdbException("当前没有进行中的录像")))
            return
        }
        viewModelScope.launch {
            val result = withDevice { device.stopScreenRecording(rec) }
            _recording.value = null
            when (result) {
                is OpResult.Ok -> {
                    val name = rec.remotePath.substringAfterLast('/')
                    onResult(saveMp4ToGallery(result.value, name))
                }
                is OpResult.Err -> onResult(result)
            }
        }
    }

    private fun saveMp4ToGallery(bytes: ByteArray, name: String): OpResult<String> {
        val ctx = appContext ?: return OpResult.Err(AdbException("应用上下文不可用"))
        val fileName = name.ifBlank { "Screenrecord_${System.currentTimeMillis()}.mp4" }
        return try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, fileName)
                    put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(
                        android.provider.MediaStore.Video.Media.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_MOVIES + "/ADBHelper"
                    )
                    put(android.provider.MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = ctx.contentResolver.insert(
                    android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values
                ) ?: throw AdbException("无法创建视频文件")
                try {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        ?: throw AdbException("无法写入视频文件")
                    values.clear()
                    values.put(android.provider.MediaStore.Video.Media.IS_PENDING, 0)
                    ctx.contentResolver.update(uri, values, null, null)
                } catch (e: Exception) {
                    ctx.contentResolver.delete(uri, null, null)
                    throw e
                }
                OpResult.Ok("录像已保存到相册（Movies/ADBHelper/$fileName）")
            } else {
                @Suppress("DEPRECATION")
                val dir = java.io.File(
                    android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES),
                    "ADBHelper"
                )
                if (!dir.exists()) dir.mkdirs()
                val file = java.io.File(dir, fileName)
                file.writeBytes(bytes)
                android.media.MediaScannerConnection.scanFile(
                    ctx, arrayOf(file.absolutePath), arrayOf("video/mp4"), null
                )
                OpResult.Ok("录像已保存到：${file.absolutePath}")
            }
        } catch (e: Exception) {
            // 相册写入失败时回退到 App 外部私有目录，绝不丢录像
            try {
                val dir = java.io.File(ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES), "")
                if (!dir.exists()) dir.mkdirs()
                val file = java.io.File(dir, fileName)
                file.writeBytes(bytes)
                android.media.MediaScannerConnection.scanFile(
                    ctx, arrayOf(file.absolutePath), arrayOf("video/mp4"), null
                )
                OpResult.Ok("录像已保存到：${file.absolutePath}")
            } catch (_: Exception) {
                OpResult.Err(AdbException("保存录像失败：${e.message}"))
            }
        }
    }

    /** 重新读取设备信息（22 项只读属性）。 */
    fun refreshInfo() {
        if (!_isConnected.value) {
            showToast("请先连接设备")
            return
        }
        viewModelScope.launch {
            val info = withDevice { it.deviceInfo() }
            when (info) {
                is OpResult.Ok -> _deviceInfo.value = info.value
                is OpResult.Err -> showToast(info.exception.getDisplayMessage())
            }
        }
    }

    fun showToast(message: String) {
        _toast.value = message
    }

    fun clearToast() {
        _toast.value = ""
    }

    // MARK: - History

    private fun loadHistory() {
        val raw = prefs?.getString("history", null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                history.add(ConnectionRecord(obj.getString("host"), obj.getInt("port")))
            }
        } catch (_: Exception) {}
    }

    private fun saveHistory() {
        val arr = JSONArray()
        history.forEach {
            arr.put(JSONObject().apply {
                put("host", it.host)
                put("port", it.port)
            })
        }
        prefs?.edit()?.putString("history", arr.toString())?.apply()
    }

    private fun addHistory(record: ConnectionRecord) {
        history.removeAll { it.host == record.host && it.port == record.port }
        history.add(0, record)
        while (history.size > 20) history.removeAt(history.size - 1)
        saveHistory()
    }

    fun deleteHistory(record: ConnectionRecord) {
        history.remove(record)
        saveHistory()
        showToast("已删除连接记录")
    }

    fun clearHistory() {
        history.clear()
        saveHistory()
        showToast("连接记录已清空")
    }

    // MARK: - Quick commands

    /** 返回是否读到了已保存的快捷命令列表（包括用户主动清空的空数组）。 */
    private fun loadQuickCommands(): Boolean {
        val raw = prefs?.getString("quick", null) ?: return false
        return try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                quickCommands.add(QuickCommand(obj.getString("name"), obj.getString("command")))
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun saveQuickCommands() {
        val arr = JSONArray()
        quickCommands.forEach {
            arr.put(JSONObject().apply {
                put("name", it.name)
                put("command", it.command)
            })
        }
        prefs?.edit()
            ?.putString("quick", arr.toString())
            ?.putBoolean("quick_initialized", true)
            ?.apply()
    }

    fun addQuickCommand(name: String, command: String) {
        quickCommands.add(QuickCommand(name, command))
        saveQuickCommands()
        showToast("已添加快捷命令")
    }

    fun updateQuickCommand(index: Int, name: String, command: String) {
        if (index in quickCommands.indices) {
            quickCommands[index] = QuickCommand(name, command)
            saveQuickCommands()
            showToast("已更新快捷命令")
        }
    }

    fun deleteQuickCommand(index: Int) {
        if (index in quickCommands.indices) {
            quickCommands.removeAt(index)
            saveQuickCommands()
            showToast("已删除快捷命令")
        }
    }

    fun restoreDefaultQuickCommands() {
        quickCommands.clear()
        defaultQuickCommands.forEach { quickCommands.add(it) }
        saveQuickCommands()
        showToast("已恢复默认命令")
    }

    /** 执行 shell 命令（串行）。 */
    suspend fun runShell(command: String): OpResult<String> = withContext(Dispatchers.IO) {
        deviceMutex.withLock {
            activeCommandText = command
            try {
                OpResult.Ok(device.shell(command, 60))
            } catch (e: Exception) {
                OpResult.Err(e)
            } finally {
                if (activeCommandText == command) activeCommandText = ""
            }
        }
    }

    /** 通用设备操作（串行）。 */
    suspend fun <T> withDevice(action: suspend (AdbDevice) -> T): OpResult<T> = withContext(Dispatchers.IO) {
        deviceMutex.withLock {
            try {
                OpResult.Ok(action(device))
            } catch (e: Exception) {
                if (!device.isConnected) {
                    _isConnected.value = false
                    _status.value = "连接已断开"
                }
                OpResult.Err(e)
            }
        }
    }

    /**
     * 终端的 Ctrl+C：主连接正被长命令占用，通过独立临时连接向设备发 pkill
     * （先精确进程名，再整条命令行正则）终止它（与 iOS 端实现一致）。
     */
    fun stopActiveCommand(onDone: (String) -> Unit) {
        val command = activeCommandText
        val host = lastHost
        val port = lastPort
        if (command.isEmpty() || host.isEmpty() || port == 0) {
            onDone("当前没有正在执行的命令")
            return
        }
        val kill = killCommandFor(command)
        if (kill == null) {
            onDone("无法识别要停止的命令进程")
            return
        }
        viewModelScope.launch {
            val killer = AdbDevice()
            val result = withContext(Dispatchers.IO) {
                try {
                    killer.connect(host, port)
                    killer.shell(kill, 15)
                    OpResult.Ok(Unit)
                } catch (e: Exception) {
                    OpResult.Err(e)
                } finally {
                    try { killer.disconnect() } catch (_: Exception) {}
                }
            }
            when (result) {
                is OpResult.Ok -> onDone("已发送 Ctrl+C 停止信号，正在终止「$command」")
                is OpResult.Err -> onDone("停止失败：${result.exception.getDisplayMessage()}")
            }
        }
    }

    /** 构造终止命令：pkill 精确匹配进程名 + 整条命令行（正则转义）。 */
    private fun killCommandFor(commandText: String): String? {
        var text = commandText
        ShellCommandSanitizer.sanitize(commandText).getOrNull()?.let { text = it }
        val tokens = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val first = tokens.firstOrNull() ?: return null
        val name = first.substringAfterLast('/')
        val allowed = Regex("^[A-Za-z0-9._-]+$")
        if (name.isEmpty() || !allowed.matches(name)) return null
        val escaped = Regex.escape(text).replace("'", "'\\''")
        return "pkill -INT -x $name; pkill -INT -f '$escaped'"
    }

    companion object {
        val defaultQuickCommands = listOf(
            QuickCommand("点亮屏幕", "input keyevent 224"),
            QuickCommand("熄灭屏幕", "input keyevent 223"),
            QuickCommand("Home", "input keyevent 3"),
            QuickCommand("返回", "input keyevent 4"),
            QuickCommand("最近任务", "input keyevent 187"),
            QuickCommand("音量+", "input keyevent 24"),
            QuickCommand("音量-", "input keyevent 25"),
            QuickCommand("打开设置", "am start -a android.settings.SETTINGS"),
            QuickCommand("重启 SystemUI", "killall com.android.systemui"),
        )
    }
}

fun Throwable.getDisplayMessage(): String = when (this) {
    is AdbException -> message ?: "设备错误"
    else -> message ?: "未知错误"
}
