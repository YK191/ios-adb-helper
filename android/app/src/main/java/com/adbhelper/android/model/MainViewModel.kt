package com.adbhelper.android.model

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.adbhelper.android.adb.AdbDevice
import com.adbhelper.android.adb.AdbException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

sealed class OpResult<out T> {
    data class Ok<out T>(val value: T) : OpResult<T>()
    data class Err(val exception: Throwable) : OpResult<Nothing>()
}

data class ConnectionRecord(val host: String, val port: Int)
data class QuickCommand(val name: String, val command: String)

class MainViewModel : ViewModel() {
    val device = AdbDevice()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected
    private val _status = MutableStateFlow("未连接")
    val status: StateFlow<String> = _status
    private val _toast = MutableStateFlow("")
    val toast: StateFlow<String> = _toast
    private val _deviceInfo = MutableStateFlow<Map<String, String>>(emptyMap())
    val deviceInfo: StateFlow<Map<String, String>> = _deviceInfo

    val history = mutableStateListOf<ConnectionRecord>()
    val quickCommands = mutableStateListOf<QuickCommand>()

    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.getSharedPreferences("adbhelper", Context.MODE_PRIVATE)
        loadHistory()
        loadQuickCommands()
        if (quickCommands.isEmpty()) {
            defaultQuickCommands.forEach { quickCommands.add(it) }
        }
    }

    /** 串行执行设备操作（ADB socket 非线程安全）。 */
    private val deviceMutex = Mutex()

    fun connect(host: String, port: Int, onResult: (OpResult<String>) -> Unit) {
        viewModelScope.launch {
            _status.value = "正在连接 $host:$port"
            val result = withContext(Dispatchers.IO) {
                try { OpResult.Ok(device.connect(host, port)) }
                catch (e: Exception) { OpResult.Err<String>(e) }
            }
            when (result) {
                is OpResult.Ok -> {
                    _isConnected.value = true
                    _status.value = "已连接 $host:$port"
                    addHistory(ConnectionRecord(host, port))
                    showToast("连接成功")
                    viewModelScope.launch {
                        val info = withDevice { it.deviceInfo() }
                        if (info is OpResult.Ok) _deviceInfo.value = info.value
                    }
                }
                is OpResult.Err -> {
                    _isConnected.value = false
                    _status.value = "连接失败"
                    showToast(result.exception.getDisplayMessage())
                }
            }
            onResult(result)
        }
    }

    fun disconnect() {
        synchronized(deviceLock) {
            device.disconnect()
        }
        _isConnected.value = false
        _status.value = "未连接"
        _deviceInfo.value = emptyMap()
        showToast("已断开")
    }

    fun showToast(message: String) {
        _toast.value = message
    }

    fun clearToast() { _toast.value = "" }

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
                put("host", it.host); put("port", it.port)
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

    private fun loadQuickCommands() {
        val raw = prefs?.getString("quick", null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                quickCommands.add(QuickCommand(obj.getString("name"), obj.getString("command")))
            }
        } catch (_: Exception) {}
    }

    fun saveQuickCommands() {
        val arr = JSONArray()
        quickCommands.forEach {
            arr.put(JSONObject().apply {
                put("name", it.name); put("command", it.command)
            })
        }
        prefs?.edit()?.putString("quick", arr.toString())?.apply()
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
        deviceMutex.lock()
        try { OpResult.Ok(device.shell(command, 60)) }
        catch (e: Exception) { OpResult.Err<String>(e) }
        finally { deviceMutex.unlock() }
    }

    /** 通用设备操作（串行）。 */
    suspend fun <T> withDevice(action: suspend (AdbDevice) -> T): OpResult<T> = withContext(Dispatchers.IO) {
        deviceMutex.lock()
        try { OpResult.Ok(action(device)) }
        catch (e: Exception) { OpResult.Err<T>(e) }
        finally { deviceMutex.unlock() }
    }

    companion object {
        val defaultQuickCommands = listOf(
            QuickCommand("点亮屏幕", "input keyevent 224"),
            QuickCommand("熄灭屏幕", "input keyevent 223"),
            QuickCommand("Home", "input keyevent 3"),
            QuickCommand("返回", "input keyevent 4"),
            QuickCommand("查看 IP", "ifconfig wlan0 | grep inet"),
            QuickCommand("电量", "dumpsys battery"),
            QuickCommand("已装应用", "pm list packages -3"),
            QuickCommand("内存", "cat /proc/meminfo | head -5"),
        )
    }
}

fun Exception.getDisplayMessage(): String = when (this) {
    is AdbException -> message ?: "设备错误"
    else -> message ?: "未知错误"
}
