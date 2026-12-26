package com.adbhelper.android.adb

import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** ADB 协议错误。 */
class AdbException(message: String, val kind: Kind = Kind.DEVICE) : Exception(message) {
    enum class Kind { CONNECTION, PROTOCOL, AUTH, TIMEOUT, IO, DEVICE }
}

object AdbCommand {
    const val CNXN: Int = 0x4e584e43 // "CNXN" little endian
    const val AUTH: Int = 0x48545541 // "AUTH"
    const val OPEN: Int = 0x4e45504f // "OPEN"
    const val OKAY: Int = 0x59414b4f // "OKAY"
    const val CLSE: Int = 0x45534c43 // "CLSE"
    const val WRTE: Int = 0x45545257 // "WRTE"
    const val FAIL: Int = 0x4c494146 // "FAIL"

    const val AUTH_TOKEN = 1
    const val AUTH_SIGNATURE = 2
    const val AUTH_PUBLIC_KEY = 3

    const val VERSION = 0x0100_0000
    const val MAX_PAYLOAD = 1024 * 1024

    fun name(cmd: Int): String {
        val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(cmd).array()
        return String(b, Charsets.US_ASCII)
    }
}

data class AdbPacket(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

/** 紧凑型可读字节缓冲：避免每次读包都整块复制（大文件传输时 O(n²) 卡顿）。 */
internal class PacketBuffer {
    private var data = ByteArray(128 * 1024)
    private var start = 0
    private var end = 0

    val size: Int get() = end - start

    fun ensure(extra: Int) {
        if (data.size - end >= extra) return
        val needed = size + extra
        if (needed <= data.size && start > 0) {
            System.arraycopy(data, start, data, 0, size)
            start = 0
            end = size
            return
        }
        val grown = ByteArray(maxOf(needed, data.size * 2))
        System.arraycopy(data, start, grown, 0, size)
        data = grown
        start = 0
        end = size
    }

    fun append(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        ensure(length)
        System.arraycopy(bytes, offset, data, end, length)
        end += length
    }

    fun prepend(bytes: ByteArray) {
        if (start >= bytes.size) {
            start -= bytes.size
            System.arraycopy(bytes, 0, data, start, bytes.size)
            return
        }
        val merged = ByteArray(size + bytes.size)
        System.arraycopy(bytes, 0, merged, 0, bytes.size)
        System.arraycopy(data, start, merged, bytes.size, size)
        data = merged
        start = 0
        end = merged.size
    }

    fun intAt(offset: Int): Int {
        val i = start + offset
        return (data[i].toInt() and 0xff) or
            ((data[i + 1].toInt() and 0xff) shl 8) or
            ((data[i + 2].toInt() and 0xff) shl 16) or
            ((data[i + 3].toInt() and 0xff) shl 24)
    }

    fun copyOfRange(from: Int, to: Int): ByteArray =
        data.copyOfRange(start + from, start + to)

    fun consume(count: Int) {
        start += count
        if (start == end) {
            start = 0
            end = 0
        }
    }

    fun reset() {
        start = 0
        end = 0
    }
}

/** 同步 TCP 传输（所有调用必须在单线程/串行协程上下文执行）。 */
class AdbSocket {
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    private val buffer = PacketBuffer()

    val isOpen: Boolean get() = socket?.isConnected == true && socket?.isClosed == false

    fun connect(host: String, port: Int) {
        close()
        try {
            val s = Socket()
            s.connect(InetSocketAddress(host, port), 15_000)
            s.soTimeout = 30_000
            s.tcpNoDelay = true
            socket = s
            input = DataInputStream(s.getInputStream())
            output = s.getOutputStream()
        } catch (e: SocketTimeoutException) {
            throw AdbException("连接超时：请确认 IP 和端口", AdbException.Kind.CONNECTION)
        } catch (e: IOException) {
            throw AdbException("无法连接 $host:$port — ${e.message}", AdbException.Kind.CONNECTION)
        }
    }

    fun setReadTimeout(seconds: Int) {
        try { socket?.soTimeout = seconds * 1000 } catch (_: Exception) {}
    }

    fun sendPacket(command: Int, arg0: Int, arg1: Int = 0, payload: ByteArray = ByteArray(0)) {
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(command)
        header.putInt(arg0)
        header.putInt(arg1)
        header.putInt(payload.size)
        var checksum = 0
        for (b in payload) checksum = (checksum + (b.toInt() and 0xff))
        header.putInt(checksum)
        header.putInt(command xor 0xffff_ffff.toInt())
        try {
            output!!.write(header.array())
            output!!.write(payload)
            output!!.flush()
        } catch (e: SocketTimeoutException) {
            throw AdbException("发送超时", AdbException.Kind.TIMEOUT)
        } catch (e: IOException) {
            throw AdbException("发送失败：${e.message}", AdbException.Kind.IO)
        }
    }

    fun readPacket(): AdbPacket {
        while (true) {
            if (buffer.size >= 24) {
                val len = buffer.intAt(12)
                if (len > AdbCommand.MAX_PAYLOAD) {
                    throw AdbException("数据包过大", AdbException.Kind.PROTOCOL)
                }
                if (buffer.size >= 24 + len) {
                    val cmd = buffer.intAt(0)
                    val a0 = buffer.intAt(4)
                    val a1 = buffer.intAt(8)
                    val magic = buffer.intAt(20)
                    val payload = buffer.copyOfRange(24, 24 + len)
                    buffer.consume(24 + len)
                    if (magic != (cmd xor 0xffff_ffff.toInt())) {
                        throw AdbException("收到损坏的数据包", AdbException.Kind.PROTOCOL)
                    }
                    return AdbPacket(cmd, a0, a1, payload)
                }
            }
            val chunk = ByteArray(64 * 1024)
            val n = try {
                input!!.read(chunk)
            } catch (e: SocketTimeoutException) {
                throw AdbException("等待设备响应超时", AdbException.Kind.TIMEOUT)
            } catch (e: IOException) {
                throw AdbException("读取失败：${e.message}", AdbException.Kind.IO)
            }
            if (n > 0) buffer.append(chunk, 0, n)
            else if (n < 0) throw AdbException("连接已关闭", AdbException.Kind.CONNECTION)
        }
    }

    /** 把包塞回缓冲，供后续读取。 */
    fun pushBack(packet: AdbPacket) {
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(packet.command)
        header.putInt(packet.arg0)
        header.putInt(packet.arg1)
        header.putInt(packet.payload.size)
        var checksum = 0
        for (b in packet.payload) checksum = (checksum + (b.toInt() and 0xff))
        header.putInt(checksum)
        header.putInt(packet.command xor 0xffff_ffff.toInt())
        buffer.prepend(header.array() + packet.payload)
    }

    /** 读取指定 stream 的下一个包，忽略属于其他 stream 的包（缓存起来）。 */
    fun readPacketFor(localId: Int, remoteId: Int, pendingPackets: MutableList<AdbPacket>): AdbPacket {
        // 先看缓存
        fun belongs(p: AdbPacket): Boolean {
            if ((p.arg1 == localId && p.arg0 == remoteId) ||
                (p.arg0 == localId && p.arg1 == remoteId)) return true
            // 个别 ROM 的 OKAY 只填一个 id，另一个为 0
            return (p.arg1 == localId && p.arg0 == 0) ||
                (p.arg0 == localId && p.arg1 == 0)
        }
        val cachedIndex = pendingPackets.indexOfFirst(::belongs)
        if (cachedIndex >= 0) return pendingPackets.removeAt(cachedIndex)

        while (true) {
            val packet = readPacket()
            if (belongs(packet)) return packet
            pendingPackets.add(packet)
        }
    }

    fun close() {
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        input = null
        output = null
        buffer.reset()
    }
}

/** ADB RSA 认证（PKCS#1 v1.5 / SHA-1）。 */
object AdbAuth {
    fun sign(token: ByteArray): ByteArray {
        return try {
            val keyBytes = Base64.getDecoder().decode(AdbKeyData.PRIVATE_KEY_BASE64)
            // AdbKeyData 是 PKCS#1 (RSA PRIVATE KEY)，转成 PKCS#8 供 Java KeyFactory 使用
            val pkcs8 = pkcs1ToPkcs8(keyBytes)
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
            val sig = Signature.getInstance("SHA1withRSA")
            sig.initSign(key)
            sig.update(token)
            sig.sign()
        } catch (e: Exception) {
            throw AdbException("签名失败：${e.message}", AdbException.Kind.AUTH)
        }
    }

    val publicKey: ByteArray
        get() = try {
            val raw = Base64.getDecoder().decode(AdbKeyData.PUBLIC_KEY_BASE64)
            raw + 0.toByte() // ADB 协议要求公钥以 NUL 结尾
        } catch (_: Exception) { ByteArray(0) }

    /** 把 PKCS#1 RSAPrivateKey 包装成 PKCS#8 PrivateKeyInfo。 */
    private fun pkcs1ToPkcs8(pkcs1: ByteArray): ByteArray {
        // PKCS#8 = SEQUENCE { INTEGER 0, AlgorithmIdentifier, OCTET STRING pkcs1 }
        // AlgorithmIdentifier for rsaEncryption = 30 0d 06 09 2a 86 48 86 f7 0d 01 01 01 05 00
        val alg = byteArrayOf(
            0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86.toByte(), 0x48, 0x86.toByte(),
            0xf7.toByte(), 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00
        )
        val octet = encodeTlv(0x04, pkcs1)
        val body = byteArrayOf(0x02, 0x01, 0x00) + alg + octet
        return encodeTlv(0x30, body)
    }

    private fun encodeTlv(tag: Int, content: ByteArray): ByteArray {
        val lenBytes = when {
            content.size < 128 -> byteArrayOf(content.size.toByte())
            content.size < 256 -> byteArrayOf(0x81.toByte(), content.size.toByte())
            else -> byteArrayOf(0x82.toByte(), (content.size ushr 8).toByte(), content.size.toByte())
        }
        return byteArrayOf(tag.toByte()) + lenBytes + content
    }
}
