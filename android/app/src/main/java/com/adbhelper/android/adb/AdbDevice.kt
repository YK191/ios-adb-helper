package com.adbhelper.android.adb

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

data class AdbStream(val localId: Int, val remoteId: Int)
data class RemoteFile(val name: String, val path: String, val mode: String, val size: String, val mtime: String)
data class AppInfo(val packageName: String, val label: String = "", val isSystem: Boolean = false, val versionName: String = "", val versionCode: Long = 0)

/** ADB 设备操作。所有方法都是 suspend，在 IO 线程执行；调用方需保证串行（用 Mutex）。 */
class AdbDevice {
    private val socket = AdbSocket()
    private val pendingPackets = mutableListOf<AdbPacket>()
    private val nextId = AtomicInteger(1)
    private var deviceInfoCache: Map<String, String> = emptyMap()

    val isConnected: Boolean get() = socket.isOpen

    /** 连接并完成 RSA 握手。返回 banner。 */
    suspend fun connect(host: String, port: Int): String = withContext(Dispatchers.IO) {
        socket.connect(host, port)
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
        socket.close()
        pendingPackets.clear()
        deviceInfoCache = emptyMap()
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

    private fun closeStream(stream: AdbStream) {
        try { socket.sendPacket(AdbCommand.CLSE, stream.localId, stream.remoteId) } catch (_: Exception) {}
        socket.setReadTimeout(2)
        repeat(3) {
            try {
                val p = takePacket(stream)
                if (p.command == AdbCommand.CLSE) return
            } catch (_: Exception) { return }
        }
        socket.setReadTimeout(30)
        pendingPackets.removeAll {
            (it.arg1 == stream.localId && it.arg0 == stream.remoteId) ||
                (it.arg0 == stream.localId && it.arg1 == stream.remoteId)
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
        if (deviceInfoCache.isNotEmpty()) deviceInfoCache else getProp()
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

    /** 列出远程目录。path 必须以 / 结尾。 */
    suspend fun listFiles(path: String): List<RemoteFile> = withContext(Dispatchers.IO) {
        requireConnected()
        val stream = openSync()
        val result = mutableListOf<RemoteFile>()
        try {
            val pathBytes = path.toByteArray(Charsets.UTF_8)
            val header = ByteBuffer.allocate(8 + pathBytes.size).order(ByteOrder.LITTLE_ENDIAN)
            header.put("LIST".toByteArray())
            header.putInt(pathBytes.size)
            header.put(pathBytes)
            socket.sendPacket(AdbCommand.WRTE, stream.localId, stream.remoteId, header.array())

            while (true) {
                val packet = takePacket(stream)
                if (packet.command != AdbCommand.WRTE) break
                if (packet.payload.size < 4) break
                val id = String(packet.payload.copyOfRange(0, 4), Charsets.US_ASCII)
                if (id == "DONE") break
                if (id != "DENT") {
                    socket.sendPacket(AdbCommand.OKAY, stream.localId, stream.remoteId)
                    continue
                }
                // DENT: mode(4) size(4) mtime(4) nameLen(4) name\0
                if (packet.payload.size < 16) break
                val bb = ByteBuffer.wrap(packet.payload, 4, packet.payload.size - 4).order(ByteOrder.LITTLE_ENDIAN)
                val mode = bb.int
                val size = bb.int
                val mtime = bb.int
                val nameLen = bb.int
                val nameBytes = packet.payload.copyOfRange(20, 20 + nameLen)
                val (name, _) = syncString(nameBytes, 0)
                socket.sendPacket(AdbCommand.OKAY, stream.localId, stream.remoteId)
                if (name == "." || name == "..") continue
                val full = if (path.endsWith("/")) path + name else "$path/$name"
                result.add(RemoteFile(name, full, mode.toString(), size.toString(), mtime.toString()))
            }
            result.sortedBy { it.name }
        } finally {
            closeStream(stream)
        }
    }

    /** 上传本地文件到设备。 */
    suspend fun pushFile(localPath: String, remotePath: String,
                         progress: ((Float) -> Unit)? = null): String = withContext(Dispatchers.IO) {
        requireConnected()
        val file = java.io.File(localPath)
        val total = file.length()
        val stream = openSync()
        try {
            val mode = 0x81a4 // 0644
            val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            header.put("SEND".toByteArray())
            header.putInt(mode)
            val pathBytes = (remotePath + ",$mode").toByteArray(Charsets.UTF_8)
            val pathHeader = ByteBuffer.allocate(4 + pathBytes.size).order(ByteOrder.LITTLE_ENDIAN)
            pathHeader.putInt(pathBytes.size)
            pathHeader.put(pathBytes)
            socket.sendPacket(AdbCommand.WRTE, stream.localId, stream.remoteId, header.array() + pathHeader.array())
            // 等 OKAY
            takePacket(stream).let {
                if (it.command == AdbCommand.FAIL) throw AdbException(String(it.payload, Charsets.UTF_8))
            }

            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                var sent = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    val dataHeader = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                    dataHeader.put("DATA".toByteArray())
                    dataHeader.putInt(n)
                    socket.sendPacket(AdbCommand.WRTE, stream.localId, stream.remoteId, dataHeader.array() + buf.copyOfRange(0, n))
                    takePacket(stream).let {
                        if (it.command == AdbCommand.FAIL) throw AdbException(String(it.payload, Charsets.UTF_8))
                    }
                    sent += n
                    if (total > 0) progress?.invoke(sent.toFloat() / total)
                }
            }
            val done = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            done.put("DONE".toByteArray())
            done.putInt((System.currentTimeMillis() / 1000).toInt())
            socket.sendPacket(AdbCommand.WRTE, stream.localId, stream.remoteId, done.array())
            takePacket(stream).let {
                if (it.command == AdbCommand.FAIL) throw AdbException(String(it.payload, Charsets.UTF_8))
            }
            "已上传 $remotePath"
        } finally {
            closeStream(stream)
        }
    }

    /** 下载设备文件到本地。 */
    suspend fun pullFile(remotePath: String, localPath: String): String = withContext(Dispatchers.IO) {
        requireConnected()
        val stream = openSync()
        try {
            val pathBytes = remotePath.toByteArray(Charsets.UTF_8)
            val header = ByteBuffer.allocate(8 + pathBytes.size).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RECV".toByteArray())
            header.putInt(pathBytes.size)
            header.put(pathBytes)
            socket.sendPacket(AdbCommand.WRTE, stream.localId, stream.remoteId, header.array())

            java.io.File(localPath).outputStream().use { out ->
                while (true) {
                    val packet = takePacket(stream)
                    if (packet.command != AdbCommand.WRTE) break
                    val id = String(packet.payload.copyOfRange(0, 4), Charsets.US_ASCII)
                    when (id) {
                        "DATA" -> {
                            val len = ByteBuffer.wrap(packet.payload, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                            out.write(packet.payload, 8, len)
                            socket.sendPacket(AdbCommand.OKAY, stream.localId, stream.remoteId)
                        }
                        "DONE" -> {
                            socket.sendPacket(AdbCommand.OKAY, stream.localId, stream.remoteId)
                            break
                        }
                        "FAIL" -> {
                            val len = ByteBuffer.wrap(packet.payload, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                            throw AdbException(String(packet.payload, 8, len, Charsets.UTF_8))
                        }
                    }
                }
            }
            "已下载 $localPath"
        } finally {
            closeStream(stream)
        }
    }

    // MARK: - App management

    suspend fun listPackages(thirdPartyOnly: Boolean = false): List<AppInfo> = withContext(Dispatchers.IO) {
        val flag = if (thirdPartyOnly) "-3" else ""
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
        pullBytes(remote)
    }

    /** 拉取远程文件为字节（落盘截图用）。 */
    private fun pullBytes(remotePath: String): ByteArray {
        val stream = openSync()
        try {
            val pathBytes = remotePath.toByteArray(Charsets.UTF_8)
            val header = ByteBuffer.allocate(8 + pathBytes.size).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RECV".toByteArray())
            header.putInt(pathBytes.size)
            header.put(pathBytes)
            socket.sendPacket(AdbCommand.WRTE, stream.localId, stream.remoteId, header.array())
            val out = ByteArrayOutputStream()
            while (true) {
                val packet = takePacket(stream)
                if (packet.command != AdbCommand.WRTE) break
                val id = String(packet.payload.copyOfRange(0, 4), Charsets.US_ASCII)
                when (id) {
                    "DATA" -> {
                        val len = ByteBuffer.wrap(packet.payload, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                        out.write(packet.payload, 8, len)
                        socket.sendPacket(AdbCommand.OKAY, stream.localId, stream.remoteId)
                    }
                    "DONE" -> {
                        socket.sendPacket(AdbCommand.OKAY, stream.localId, stream.remoteId)
                        break
                    }
                    else -> break
                }
            }
            return out.toByteArray()
        } finally {
            closeStream(stream)
        }
    }

    suspend fun reboot() = withContext(Dispatchers.IO) { shell("reboot") }
}
