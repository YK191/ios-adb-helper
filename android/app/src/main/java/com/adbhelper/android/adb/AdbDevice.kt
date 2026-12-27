package com.adbhelper.android.adb

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

data class AdbStream(val localId: Int, val remoteId: Int)
data class ScreenRecording(val pid: Int, val remotePath: String)
data class RemoteFile(val name: String, val path: String, val mode: String, val size: String, val mtime: String)
data class AppInfo(val packageName: String, val label: String = "", val isSystem: Boolean = false, val versionName: String = "", val versionCode: Long = 0)

/** ADB 设备操作。所有方法都是 suspend，在 IO 线程执行；调用方需保证串行（用 Mutex）。 */
class AdbDevice {
    private val socket = AdbSocket()
    private val pendingPackets = mutableListOf<AdbPacket>()
    private val nextId = AtomicInteger(1)
    private var deviceInfoCache: Map<String, String> = emptyMap()
    private var lastHost: String = ""
    private var lastPort: Int = 0

    val isConnected: Boolean get() = socket.isOpen

    /** 连接并完成 RSA 握手。返回 banner。 */
    suspend fun connect(host: String, port: Int): String = withContext(Dispatchers.IO) {
        socket.connect(host, port)
        lastHost = host
        lastPort = port
        socket.sendPacket(AdbCommand.CNXN, AdbCommand.VERSION, AdbCommand.MAX_PAYLOAD, ("host::" + '\u0000').toByteArray())

        var packet = socket.readPacket()
        if (packet.command == AdbCommand.CNXN) return@withContext banner(packet.payload)

        if (packet.command != AdbCommand.AUTH || packet.arg0 != AdbCommand.AUTH_TOKEN) {
            socket.close()
            throw AdbException("设备响应异常：${AdbCommand.name(packet.command)}", AdbException.Kind.AUTH)
        }
        // 第一次：用内置 RSA 私钥签名 token
        socket.sendPacket(AdbCommand.AUTH, AdbCommand.AUTH_SIGNATURE, payload = AdbAuth.sign(packet.payload))

        packet = socket.readPacket()
        if (packet.command == AdbCommand.CNXN) return@withContext banner(packet.payload)
        // 签名未被接受（设备没保存我们的公钥）→ 发送公钥，等用户在设备上授权
        if (packet.command == AdbCommand.AUTH && packet.arg0 == AdbCommand.AUTH_TOKEN) {
            socket.sendPacket(AdbCommand.AUTH, AdbCommand.AUTH_PUBLIC_KEY, payload = AdbAuth.publicKey)
            socket.setReadTimeout(120)
            packet = socket.readPacket()
            socket.setReadTimeout(30)
        }
        if (packet.command != AdbCommand.CNXN) {
            socket.close()
            throw AdbException("请检查设备上的调试授权弹窗", AdbException.Kind.AUTH)
        }
        banner(packet.payload)
    }

    fun disconnect() {
        resetRecording()
        socket.close()
        pendingPackets.clear()
        deviceInfoCache = emptyMap()
    }

    /** 断开连接时直接丢弃录像通道，避免后续包污染。 */
    fun resetRecording() {
        recordingStream = null
    }

    /** 传输中断后按上次地址重连。 */
    suspend fun reconnect(): String {
        if (lastHost.isEmpty() || lastPort == 0) throw AdbException("无法重连：未记录设备地址", AdbException.Kind.CONNECTION)
        resetRecording()
        pendingPackets.clear()
        deviceInfoCache = emptyMap()
        return connect(lastHost, lastPort)
    }

    private fun banner(data: ByteArray): String {
        val bytes = if (data.lastOrNull() == 0.toByte()) data.copyOfRange(0, data.size - 1) else data
        return String(bytes, Charsets.UTF_8)
    }

    private fun openService(service: String): AdbStream {
        val localId = nextId.getAndIncrement().let { if (it == 0) 1 else it }
        socket.sendPacket(AdbCommand.OPEN, localId, 0, (service + '\u0000').toByteArray(Charsets.UTF_8))
        // OPEN 的回复是 OKAY/FAIL，此时还不知道 remote id
        val reply = takeOpenReply(localId)
        if (reply.command == AdbCommand.FAIL) {
            throw AdbException(String(reply.payload, Charsets.UTF_8))
        }
        if (reply.command != AdbCommand.OKAY) {
            throw AdbException("无法打开服务 $service（收到 ${AdbCommand.name(reply.command)}）", AdbException.Kind.PROTOCOL)
        }
        val remoteId = when {
            reply.arg1 == localId -> reply.arg0
            reply.arg0 == localId -> reply.arg1
            reply.arg0 != 0 -> reply.arg0
            else -> 1
        }
        return AdbStream(localId, remoteId)
    }

    private fun takeOpenReply(localId: Int): AdbPacket {
        fun isReply(p: AdbPacket) =
            (p.command == AdbCommand.OKAY || p.command == AdbCommand.FAIL) &&
                (p.arg1 == localId || p.arg0 == localId)
        val idx = pendingPackets.indexOfFirst(::isReply)
        if (idx >= 0) return pendingPackets.removeAt(idx)
        while (true) {
            val packet = socket.readPacket()
            if (isReply(packet)) return packet
            pendingPackets.add(packet)
        }
    }

    private fun takePacket(stream: AdbStream): AdbPacket {
        val localId = stream.localId
        val remoteId = stream.remoteId
        fun belongs(p: AdbPacket): Boolean {
            if ((p.arg1 == localId && p.arg0 == remoteId) ||
                (p.arg0 == localId && p.arg1 == remoteId)) return true
            return (p.arg1 == localId && p.arg0 == 0) || (p.arg0 == localId && p.arg1 == 0)
        }
        val idx = pendingPackets.indexOfFirst(::belongs)
        if (idx >= 0) return pendingPackets.removeAt(idx)
        while (true) {
            val packet = socket.readPacket()
            if (belongs(packet)) return packet
            pendingPackets.add(packet)
        }
    }

    private fun closeStream(stream: AdbStream, timeoutSec: Int = 30) {
        try { socket.sendPacket(AdbCommand.CLSE, stream.localId, stream.remoteId) } catch (_: Exception) {}
        // 无论是否正常收到 CLSE，都必须恢复超时，否则后续 openSync/openService 会残留 2 秒超时而频繁失败
        socket.setReadTimeout(1)
        try {
            repeat(3) {
                try {
                    val p = takePacket(stream)
                    if (p.command == AdbCommand.CLSE) return
                } catch (_: Exception) {
                    return
                }
            }
        } finally {
            socket.setReadTimeout(timeoutSec)
            pendingPackets.removeAll {
                (it.arg1 == stream.localId && it.arg0 == stream.remoteId) ||
                    (it.arg0 == stream.localId && it.arg1 == stream.remoteId)
            }
        }
    }

    /** 打开一个 service:command 流，读完整输出。 */
    private fun serviceData(service: String, command: String, timeoutSec: Int = 30): String {
        socket.setReadTimeout(timeoutSec)
        try {
            val stream = openService("$service:$command")
            val out = ByteArrayOutputStream()
            try {
                while (true) {
                    val packet = takePacket(stream)
                    when (packet.command) {
                        AdbCommand.WRTE -> {
                            out.write(packet.payload)
                            socket.sendPacket(AdbCommand.OKAY, stream.localId, stream.remoteId)
                        }
                        AdbCommand.CLSE -> break
                        AdbCommand.FAIL -> throw AdbException(String(packet.payload, Charsets.UTF_8))
                        else -> {}
                    }
                }
            } finally {
                closeStream(stream)
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        } finally {
            socket.setReadTimeout(30)
        }
    }

    /** 打开 service:command 流，读完整二进制输出（exec-out 用）。 */
    private fun serviceBytes(service: String, command: String, timeoutSec: Int = 30): ByteArray {
        socket.setReadTimeout(timeoutSec)
        try {
            val stream = openService("$service:$command")
            val out = ByteArrayOutputStream()
            try {
                while (true) {
                    val packet = takePacket(stream)
                    when (packet.command) {
                        AdbCommand.WRTE -> {
                            out.write(packet.payload)
                            socket.sendPacket(AdbCommand.OKAY, stream.localId, stream.remoteId)
                        }
                        AdbCommand.CLSE -> break
                        AdbCommand.FAIL -> throw AdbException(String(packet.payload, Charsets.UTF_8))
                        else -> {}
                    }
                }
            } finally {
                closeStream(stream)
            }
            return out.toByteArray()
        } finally {
            socket.setReadTimeout(30)
        }
    }

    // MARK: - Shell

    suspend fun shell(command: String, timeoutSec: Int = 30): String = withContext(Dispatchers.IO) {
        requireConnected()
        serviceData("shell", command, timeoutSec).trimEnd('\r', '\n')
    }

    /** 检测 shell 命令退出码：追加 "; echo __EXIT__:$?" */
    suspend fun shellWithExit(command: String, timeoutSec: Int = 30): Pair<String, Int> = withContext(Dispatchers.IO) {
        val output = shell("$command; echo __EXIT_CODE__:\$?", timeoutSec)
        val marker = "__EXIT_CODE__:"
        val idx = output.lastIndexOf(marker)
        if (idx < 0) return@withContext output to -1
        val code = output.substring(idx + marker.length).trim().lines().firstOrNull()?.toIntOrNull() ?: -1
        output.substring(0, idx).trimEnd() to code
    }

    suspend fun getProp(): Map<String, String> = withContext(Dispatchers.IO) {
        val out = shell("getprop", 20)
        val map = mutableMapOf<String, String>()
        out.lines().forEach { line ->
            val m = Regex("""\[([^]]+)\]: \[([^]]*)\]""").find(line)
            if (m != null) map[m.groupValues[1]] = m.groupValues[2]
        }
        deviceInfoCache = map
        map
    }

    suspend fun deviceInfo(): Map<String, String> = withContext(Dispatchers.IO) {
        if (deviceInfoCache.isNotEmpty()) return@withContext deviceInfoCache
        val result = getProp().toMutableMap()

        // 派生：启动验证状态 + 引导锁状态（与 iOS 端一致）
        val state = result["ro.boot.verifiedbootstate"]
        if (!state.isNullOrEmpty()) {
            val lockText = when (result["ro.boot.flash.locked"]) {
                "1" -> "已锁"
                "0" -> "已解锁"
                else -> ""
            }
            result["adbhelper.bootstate"] = if (lockText.isEmpty()) state else "$state · $lockText"
        }

        // 额外只读探针：内核、SELinux、存储。逐项尽力而为，失败不影响其余信息。
        try {
            val probe = "echo \"APH_KERNEL=$(uname -r 2>/dev/null)\"; " +
                "echo \"APH_SELINUX=$(getenforce 2>/dev/null)\"; " +
                "echo \"APH_STORAGE=$(df -h /data 2>/dev/null | tail -1)\""
            val extra = shell(probe, 20)
            extra.lines().forEach { raw ->
                val line = raw.trim()
                val eq = line.indexOf('=')
                if (eq > 0) {
                    val key = line.substring(0, eq)
                    val value = line.substring(eq + 1).trim()
                    if (value.isNotEmpty()) {
                        when (key) {
                            "APH_KERNEL" -> result["adbhelper.kernel"] = value
                            "APH_SELINUX" -> result["adbhelper.selinux"] = value
                            "APH_STORAGE" -> {
                                val columns = value.split(Regex("\\s+")).filter { it.isNotEmpty() }
                                result["adbhelper.storage"] = if (columns.size >= 4) {
                                    // df: Filesystem Size Used Avail Use% Mounted
                                    "可用 ${columns[3]} · 已用 ${columns[2]} · 共 ${columns[1]}"
                                } else value
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        deviceInfoCache = result
        result
    }

    private fun requireConnected() {
        if (!socket.isOpen) throw AdbException("请先连接设备", AdbException.Kind.CONNECTION)
    }

    // MARK: - Sync protocol (push / pull / list)

    private fun openSync(): AdbStream = openService("sync")

    private fun syncSend(stream: AdbStream, id: String, data: ByteArray? = null) {
        socket.sendPacket(AdbCommand.WRTE, stream.localId, stream.remoteId, id.toByteArray(Charsets.UTF_8) + (data ?: ByteArray(0)))
        val reply = takePacket(stream)
        if (reply.command == AdbCommand.FAIL) {
            throw AdbException(String(reply.payload, Charsets.UTF_8))
        }
    }

    private fun syncRead(stream: AdbStream, expectedId: String, maxLen: Int = 1 shl 20): ByteArray {
        val packet = takePacket(stream)
        if (packet.command != AdbCommand.WRTE) throw AdbException("sync 协议错误：${AdbCommand.name(packet.command)}", AdbException.Kind.PROTOCOL)
        val idLen = expectedId.length
        if (packet.payload.size < idLen || !packet.payload.copyOfRange(0, idLen).contentEquals(expectedId.toByteArray())) {
            throw AdbException("sync 响应 ID 不匹配", AdbException.Kind.PROTOCOL)
        }
        val data = packet.payload.copyOfRange(idLen, packet.payload.size)
        socket.sendPacket(AdbCommand.OKAY, stream.localId, stream.remoteId)
        return data
    }

    private fun syncString(bytes: ByteArray, offset: Int): Pair<String, Int> {
        var end = offset
        while (end < bytes.size && bytes[end] != 0.toByte()) end++
        return String(bytes.copyOfRange(offset, end), Charsets.UTF_8) to end + 1
    }

    private data class SyncMessage(val id: String, val fields: IntArray, val data: ByteArray)

    /**
     * sync 协议的消息流解析器：adbd 会把多条 DENT/DATA 记录打包进同一个 WRTE 包，
     * 必须按 8 字节头 + DENT 20 字节头 + nameLen 连续切分，不能假设「一个包一条记录」。
     */
    private inner class SyncChannel(val stream: AdbStream) {
        private val buffer = PacketBuffer()

        fun send(id: String, data: ByteArray = ByteArray(0), size: Int? = null) {
            val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            header.put(id.toByteArray(Charsets.US_ASCII))
            header.putInt(size ?: data.size)
            sendRaw(header.array() + data)
        }

        /** 发送已拼好的 sync 负载并等待传输层 OKAY。 */
        fun sendRaw(payload: ByteArray) {
            socket.sendPacket(AdbCommand.WRTE, stream.localId, stream.remoteId, payload)
            val reply = takePacket(stream)
            if (reply.command != AdbCommand.OKAY) {
                throw AdbException(String(reply.payload, Charsets.UTF_8))
            }
        }

        fun receive(): SyncMessage {
            while (true) {
                if (buffer.size >= 8) {
                    val id = String(buffer.copyOfRange(0, 4), Charsets.US_ASCII)
                    val size = buffer.intAt(4)
                    val fixedHeader = when (id) {
                        "DENT" -> 20
                        "STAT" -> 16
                        else -> 8
                    }
                    if (buffer.size >= fixedHeader) {
                        val fields = if (id == "DENT" || id == "STAT") {
                            intArrayOf(buffer.intAt(4), buffer.intAt(8), buffer.intAt(12))
                        } else intArrayOf()
                        val payloadLen = when (id) {
                            "DENT" -> buffer.intAt(16)
                            "STAT" -> 0
                            else -> size
                        }
                        if (payloadLen < 0 || payloadLen > 1024 * 1024) {
                            throw AdbException("sync 消息长度异常", AdbException.Kind.PROTOCOL)
                        }
                        if (buffer.size >= fixedHeader + payloadLen) {
                            val data = buffer.copyOfRange(fixedHeader, fixedHeader + payloadLen)
                            buffer.consume(fixedHeader + payloadLen)
                            return SyncMessage(id, fields, data)
                        }
                    }
                }
                val packet = takePacket(stream)
                when (packet.command) {
                    AdbCommand.WRTE -> {
                        socket.sendPacket(AdbCommand.OKAY, stream.localId, stream.remoteId)
                        buffer.append(packet.payload)
                    }
                    AdbCommand.CLSE -> throw AdbException("文件通道已关闭", AdbException.Kind.CONNECTION)
                    AdbCommand.FAIL -> throw AdbException(String(packet.payload, Charsets.UTF_8))
                    else -> {}
                }
            }
        }
    }

    /** 列出远程目录：优先 sync LIST，权限不足时回退 `ls -la`（与 iOS 端一致）。 */
    suspend fun listFiles(path: String): List<RemoteFile> = withContext(Dispatchers.IO) {
        requireConnected()
        try {
            listFilesSync(path)
        } catch (e: Exception) {
            listFilesShell(path)
        }
    }

    private fun listFilesSync(path: String): List<RemoteFile> {
        val dir = if (path.endsWith("/")) path else "$path/"
        val stream = openSync()
        try {
            val channel = SyncChannel(stream)
            channel.send("LIST", dir.toByteArray(Charsets.UTF_8))
            val result = mutableListOf<RemoteFile>()
            while (true) {
                val msg = channel.receive()
                when (msg.id) {
                    "DENT" -> {
                        val name = String(msg.data, Charsets.UTF_8).trimEnd('\u0000')
                        if (name.isEmpty() || name == "." || name == "..") continue
                        result.add(RemoteFile(name, dir + name, msg.fields[0].toString(), msg.fields[1].toString(), msg.fields[2].toString()))
                    }
                    "DONE" -> break
                    "FAIL" -> throw AdbException(String(msg.data, Charsets.UTF_8))
                }
            }
            return result.sortedBy { it.name }
        } finally {
            closeStream(stream)
        }
    }

    /** 系统路径（如 /data）sync LIST 常被拒绝，用 shell ls -la 兜底。 */
    private suspend fun listFilesShell(path: String): List<RemoteFile> {
        val safe = path.replace("\"", "\\\"")
        val text = shell("ls -la \"$safe\" 2>/dev/null", 30)
        val result = mutableListOf<RemoteFile>()
        for (raw in text.lines()) {
            val cols = raw.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (cols.size < 8) continue
            val perm = cols[0]
            if (perm.length < 10) continue
            val name = cols.drop(7).joinToString(" ")
            if (name == "." || name == "..") continue
            val mode = (if (perm.startsWith("d")) 0x4000 else 0x8000) or 0x01ff
            val size = cols[4].toIntOrNull() ?: 0
            val full = if (path.endsWith("/")) path + name else "$path/$name"
            result.add(RemoteFile(name, full, mode.toString(), size.toString(), "0"))
        }
        return result.sortedBy { it.name }
    }

    /** 上传本地文件到设备。 */
    suspend fun pushFile(localPath: String, remotePath: String,
                         progress: ((Float) -> Unit)? = null): String = withContext(Dispatchers.IO) {
        requireConnected()
        val file = java.io.File(localPath)
        var lastError: Exception? = null
        // 大 APK 在 Wi-Fi 上传输时设备端可能重置 TCP（software caused connection abort），
        // 断开后自动重连并从 0 重传一次；32KB 分块降低单次写入压力。
        for (attempt in 0..1) {
            try {
                return@withContext pushFileOnce(file, remotePath, progress)
            } catch (e: Exception) {
                lastError = e
                val recoverable = e is AdbException && e.kind in setOf(
                    AdbException.Kind.IO, AdbException.Kind.CONNECTION, AdbException.Kind.TIMEOUT
                )
                if (attempt == 1 || !recoverable) throw AdbException("上传失败：${e.message}", AdbException.Kind.IO)
                try {
                    reconnect()
                    try { shell("rm -f $remotePath", 10) } catch (_: Exception) {}
                } catch (_: Exception) {
                    throw AdbException("上传中断且重连失败：${e.message}", AdbException.Kind.CONNECTION)
                }
            }
        }
        throw lastError ?: AdbException("上传失败", AdbException.Kind.IO)
    }

    private fun pushFileOnce(file: java.io.File, remotePath: String,
                             progress: ((Float) -> Unit)? = null): String {
        val total = file.length()
        val stream = openSync()
        return try {
            val channel = SyncChannel(stream)
            val mode = 0x81a4 // 0644
            // sync SEND 头是 12 字节： "SEND" + mode + path_length，随后才是 path 字节
            val pathBytes = "$remotePath,$mode".toByteArray(Charsets.UTF_8)
            val sendHeader = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            sendHeader.put("SEND".toByteArray(Charsets.US_ASCII))
            sendHeader.putInt(mode)
            sendHeader.putInt(pathBytes.size)
            channel.sendRaw(sendHeader.array() + pathBytes)
            file.inputStream().use { input ->
                val buf = ByteArray(32 * 1024)
                var sent = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    channel.send("DATA", buf.copyOfRange(0, n), n)
                    sent += n
                    if (total > 0) progress?.invoke(sent.toFloat() / total)
                }
            }
            channel.send("DONE", size = (System.currentTimeMillis() / 1000).toInt())
            val reply = channel.receive()
            if (reply.id != "OKAY") throw AdbException(String(reply.data, Charsets.UTF_8))
            progress?.invoke(1f)
            "已上传 $remotePath"
        } finally {
            closeStream(stream)
        }
    }

    /** 下载设备文件到本地。 */
    suspend fun pullFile(remotePath: String, localPath: String): String = withContext(Dispatchers.IO) {
        val data = pullFileBytes(remotePath)
        java.io.File(localPath).outputStream().use { it.write(data) }
        "已下载 $localPath"
    }

    /** 以字节形式拉取设备文件（截图回退与录像共用）。 */
    private fun pullFileBytes(remotePath: String): ByteArray {
        val stream = openSync()
        try {
            val channel = SyncChannel(stream)
            channel.send("RECV", remotePath.toByteArray(Charsets.UTF_8))
            val out = ByteArrayOutputStream()
            while (true) {
                val msg = channel.receive()
                when (msg.id) {
                    "DATA" -> out.write(msg.data)
                    "DONE" -> return out.toByteArray()
                    "FAIL" -> throw AdbException(String(msg.data, Charsets.UTF_8))
                }
            }
        } finally {
            closeStream(stream)
        }
    }

    // MARK: - App management

    /** 应用列表：system=false 只列第三方应用（-3），system=true 只列系统应用（-s）。 */
    suspend fun listPackages(system: Boolean = false): List<AppInfo> = withContext(Dispatchers.IO) {
        val flag = if (system) "-s" else "-3"
        val out = shell("pm list packages $flag")
        out.lines().mapNotNull { line ->
            val name = line.removePrefix("package:").trim()
            if (name.contains(".") && name.isNotBlank()) AppInfo(name) else null
        }
    }

    suspend fun appAction(action: String, packageName: String): String = withContext(Dispatchers.IO) {
        val cmd = when (action) {
            "launch" -> "monkey -p $packageName -c android.intent.category.LAUNCHER 1"
            "stop" -> "am force-stop $packageName"
            "freeze" -> "pm disable-user --user 0 $packageName"
            "unfreeze" -> "pm enable $packageName"
            "clear" -> "pm clear $packageName"
            "uninstall" -> "pm uninstall $packageName"
            else -> throw AdbException("未知操作：$action")
        }
        shell(cmd)
    }

    suspend fun installApk(remotePath: String, installer: String? = null): String = withContext(Dispatchers.IO) {
        val flag = installer?.let { "-i $it " } ?: ""
        val out = shell("pm install -r $flag$remotePath", 300)
        if (out.contains("Success", ignoreCase = true)) out
        else throw AdbException(out.trim())
    }

    suspend fun screenshot(): ByteArray = withContext(Dispatchers.IO) {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)
        // exec-out 直接输出原始 PNG（无 shell 的 \n → \r\n 转换）
        val data = serviceBytes("exec-out", "screencap -p", 20)
        if (data.size > 4 && data.copyOfRange(0, 4).contentEquals(png)) return@withContext data
        // 回退：落盘再 pull
        val remote = "/data/local/tmp/adbhelper-shot-${System.currentTimeMillis()}.png"
        shell("screencap -p $remote && echo SHOT_OK", 30)
        try {
            pullFileBytes(remote)
        } finally {
            try { shell("rm -f $remote", 10) } catch (_: Exception) {}
        }
    }

    // MARK: - Screen recording（与 iOS 端一致：常开 shell 通道 + SIGINT 正常收尾 + 拉回 MP4）

    private var recordingStream: AdbStream? = null

    /** 启动录像：默认分辨率 → 降级 1280x720 → 降级 /sdcard 目录。 */
    suspend fun startScreenRecording(): ScreenRecording = withContext(Dispatchers.IO) {
        requireConnected()
        closeRecordingStream()
        val base = "Screenrecord_" + java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.US)
            .format(java.util.Date())
        val attempts = listOf(
            "" to "/data/local/tmp",
            "--size 1280x720" to "/data/local/tmp",
            "--size 1280x720" to "/sdcard"
        )
        var lastError: Exception? = null
        for ((option, dir) in attempts) {
            val remote = "$dir/$base.mp4"
            try {
                return@withContext launchScreenRecord(remote, option)
            } catch (e: Exception) {
                lastError = e
                closeRecordingStream()
                try { shell("rm -f $remote", 10) } catch (_: Exception) {}
                Thread.sleep(500)
            }
        }
        throw lastError ?: AdbException("设备不支持 screenrecord")
    }

    private suspend fun launchScreenRecord(remote: String, option: String): ScreenRecording {
        try { shell("rm -f $remote", 10) } catch (_: Exception) {}
        val args = if (option.isEmpty()) "" else "$option "
        // exec 让 screenrecord 接管 shell 进程 pid，之后 kill -INT <pid> 可正常写完 moov 再退出
        val command = "echo ADBH_PID:\$\$; exec screenrecord $args$remote"
        socket.setReadTimeout(4)
        var text = ""
        try {
            val stream = openService("shell:$command")
            val deadline = System.currentTimeMillis() + 2500
            var pid: Int? = null
            while (System.currentTimeMillis() < deadline) {
                val chunk = try {
                    readStreamChunk(stream)
                } catch (_: Exception) {
                    break
                }
                text += String(chunk, Charsets.UTF_8)
                val marker = "ADBH_PID:"
                val idx = text.indexOf(marker)
                if (idx >= 0) {
                    val digits = text.substring(idx + marker.length).takeWhile { it.isDigit() }
                    if (digits.isNotEmpty()) {
                        pid = digits.toIntOrNull()
                        break
                    }
                }
            }
            val processId = pid ?: throw AdbException(
                cleanMessage(text + drainStream(stream)).ifEmpty { "screenrecord 没有响应" }
            )
            // 等编码器初始化：进程仍存活且文件开始写入
            var alive = true
            for (i in 0..<12) {
                Thread.sleep(250)
                val state = try {
                    shell("if kill -0 $processId 2>/dev/null; then echo alive; else echo gone; fi", 10)
                } catch (_: Exception) {
                    "gone"
                }
                if (state.contains("gone")) {
                    alive = false
                    break
                }
                val bytes = try {
                    shell("wc -c < $remote 2>/dev/null", 10).trim().toIntOrNull() ?: 0
                } catch (_: Exception) {
                    0
                }
                if (bytes > 0) break
            }
            if (!alive) {
                val detail = cleanMessage(text + drainStream(stream))
                closeStream(stream)
                throw AdbException(detail.ifEmpty { "screenrecord 进程退出，设备可能不支持录像或没有存储空间" })
            }
            recordingStream = stream
            return ScreenRecording(processId, remote)
        } finally {
            socket.setReadTimeout(30)
        }
    }

    /** 停止录像并拉回 MP4 字节，设备端临时文件始终清理。 */
    suspend fun stopScreenRecording(recording: ScreenRecording): ByteArray = withContext(Dispatchers.IO) {
        try {
            try { shell("kill -INT ${recording.pid} 2>/dev/null", 10) } catch (_: Exception) {}
            val deadline = System.currentTimeMillis() + 10_000
            var stopped = false
            while (System.currentTimeMillis() < deadline) {
                val state = try {
                    shell("if kill -0 ${recording.pid} 2>/dev/null; then echo alive; else echo gone; fi", 10)
                } catch (_: Exception) {
                    "gone"
                }
                if (state.contains("gone")) {
                    stopped = true
                    break
                }
                Thread.sleep(200)
            }
            if (!stopped) {
                try { shell("kill -TERM ${recording.pid} 2>/dev/null", 10) } catch (_: Exception) {}
                Thread.sleep(600)
            }
            // 等文件大小稳定，确保 moov 已写完
            var lastSize = -1
            for (i in 0..<20) {
                val size = try {
                    shell("wc -c < ${recording.remotePath} 2>/dev/null", 10).trim().toIntOrNull() ?: 0
                } catch (_: Exception) {
                    0
                }
                if (size > 0 && size == lastSize) break
                lastSize = size
                Thread.sleep(300)
            }
            closeRecordingStream()
            val data = pullFileBytes(recording.remotePath)
            if (data.isEmpty()) throw AdbException("录像文件为空，设备可能不支持录像")
            data
        } finally {
            closeRecordingStream()
            try { shell("rm -f ${recording.remotePath}", 10) } catch (_: Exception) {}
        }
    }

    private fun readStreamChunk(stream: AdbStream): ByteArray {
        while (true) {
            val packet = takePacket(stream)
            when (packet.command) {
                AdbCommand.WRTE -> {
                    socket.sendPacket(AdbCommand.OKAY, stream.localId, stream.remoteId)
                    return packet.payload
                }
                AdbCommand.CLSE -> throw AdbException("通道已关闭", AdbException.Kind.CONNECTION)
                AdbCommand.FAIL -> throw AdbException(String(packet.payload, Charsets.UTF_8))
            }
        }
    }

    private suspend fun drainStream(stream: AdbStream): String {
        socket.setReadTimeout(1)
        val sb = StringBuilder()
        try {
            for (i in 0..<6) {
                val chunk = try {
                    readStreamChunk(stream)
                } catch (_: Exception) {
                    break
                }
                sb.append(String(chunk, Charsets.UTF_8))
                if (sb.length > 4000) break
            }
        } finally {
            socket.setReadTimeout(30)
        }
        return sb.toString()
    }

    private suspend fun closeRecordingStream() {
        val stream = recordingStream ?: return
        recordingStream = null
        closeStream(stream, timeoutSec = 30)
    }

    private fun cleanMessage(text: String): String =
        text.replace("\r", "").split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("ADBH_PID:") }
            .takeLast(3)
            .joinToString(" · ")

    suspend fun reboot() = withContext(Dispatchers.IO) { shell("reboot") }
}
