package com.adbhelper.android.apk

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.Inflater
import kotlin.math.min

/** 从 APK 本地解析包名（二进制 AndroidManifest.xml）。 */
object ApkParser {
    private const val MAX_MANIFEST_BYTES = 16 * 1024 * 1024

    fun packageName(path: String): String? {
        val manifest = extractManifest(File(path)) ?: return null
        return parsePackage(manifest)
    }

    /**
     * 只读取 ZIP 的 EOCD、中央目录和 AndroidManifest.xml 条目，绝不把整个 APK 读进内存。
     * 大 APK（几百 MB）在 256MB 堆限制下也能安全解析。
     */
    private fun extractManifest(file: File): ByteArray? = RandomAccessFile(file, "r").use { raf ->
        val fileLen = raf.length()
        // 1. 从尾部读取 EOCD (PK\x05\x06)，最多 66KB 注释 + 22 字节头
        val tailLen = min(fileLen, 66_000L + 22L).toInt()
        val tail = readAt(raf, fileLen - tailLen, tailLen) ?: return@use null
        var eocdRel = -1
        for (i in tail.indices.reversed()) {
            if (i + 22 > tail.size || i + 4 > tail.size) continue
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4b.toByte() &&
                tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
            ) {
                val commentLen = le16(tail, i + 20)
                if (eocdRel < 0) eocdRel = i
                if (i + 22 + commentLen == tail.size) {
                    eocdRel = i // 注释长度完全吻合，确定是真正的 EOCD
                    break
                }
            }
        }
        if (eocdRel < 0) return@use null

        val cdOffset = le32(tail, eocdRel + 16).toLong() and 0xffff_ffffL
        val count = le16(tail, eocdRel + 10)
        var pos = cdOffset
        for (i in 0 until count) {
            val header = readAt(raf, pos, 46) ?: break
            if (le32(header, 0) != 0x02014b50) break
            val method = le16(header, 10)
            val compSize = le32(header, 20).toLong() and 0xffff_ffffL
            val uncompSize = le32(header, 24).toLong() and 0xffff_ffffL
            val nameLen = le16(header, 28)
            val extraLen = le16(header, 30)
            val commentLen = le16(header, 32)
            val localOffset = le32(header, 42).toLong() and 0xffff_ffffL
            val name = readAt(raf, pos + 46, nameLen)?.toString(Charsets.UTF_8) ?: break
            if (name == "AndroidManifest.xml") {
                val local = readAt(raf, localOffset, 30) ?: return@use null
                if (le32(local, 0) != 0x04034b50) return@use null
                val lNameLen = le16(local, 26)
                val lExtraLen = le16(local, 28)
                val dataStart = localOffset + 30 + lNameLen + lExtraLen
                if (compSize <= 0 || compSize > MAX_MANIFEST_BYTES || uncompSize > MAX_MANIFEST_BYTES) return@use null
                if (dataStart + compSize > fileLen) return@use null
                val raw = readAt(raf, dataStart, compSize.toInt()) ?: return@use null
                return@use if (method == 0) raw else if (method == 8) inflateRaw(raw) else null
            }
            pos += 46L + nameLen + extraLen + commentLen
        }
        null
    }

    private fun readAt(raf: RandomAccessFile, offset: Long, length: Int): ByteArray? {
        if (offset < 0 || length < 0 || offset + length > raf.length()) return null
        raf.seek(offset)
        val buf = ByteArray(length)
        raf.readFully(buf)
        return buf
    }

    /** RAW deflate 解压（分块输出，避免一次性分配大数组）。 */
    private fun inflateRaw(data: ByteArray): ByteArray? {
        val inflater = Inflater(true)
        return try {
            inflater.setInput(data)
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(16 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(chunk)
                if (n > 0) {
                    out.write(chunk, 0, n)
                    if (out.size() > MAX_MANIFEST_BYTES) return null
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    return null
                }
            }
            out.toByteArray()
        } catch (_: Exception) {
            null
        } finally {
            inflater.end()
        }
    }

    /** 解析 AXML 的 <manifest package="...">。 */
    private fun parsePackage(data: ByteArray): String? {
        if (data.size < 8 || le16(data, 0) != 0x0003) return null
        var strings = emptyList<String>()
        var offset = 8
        while (offset + 8 <= data.size) {
            val type = le16(data, offset)
            val headerSize = le16(data, offset + 2)
            val size = le32(data, offset + 4)
            if (size < 8 || headerSize < 8 || offset + size > data.size) break
            when (type) {
                0x0001 -> strings = readStringPool(data, offset, size, headerSize)
                0x0102 -> {
                    val pkg = findPackage(data, offset, size, strings)
                    if (pkg != null) return pkg
                }
            }
            offset += size
        }
        return null
    }

    private fun readStringPool(b: ByteArray, start: Int, size: Int, headerSize: Int): List<String> {
        val count = le32(b, start + 8)
        val flags = le32(b, start + 16).toLong() and 0xffff_ffffL
        val stringsStart = le32(b, start + 20)
        val utf8 = (flags and 0x100L) != 0L
        val offsetsStart = start + headerSize
        val result = mutableListOf<String>()
        for (i in 0 until count) {
            val e = offsetsStart + i * 4
            if (e + 4 > start + size || e + 4 > b.size) break
            val rel = le32(b, e)
            val pos = start + stringsStart + rel
            if (pos >= start + size) continue
            decodeString(b, pos, utf8, start + size)?.let { result.add(it) }
        }
        return result
    }

    private fun findPackage(b: ByteArray, start: Int, size: Int, strings: List<String>): String? {
        if (start + 36 > b.size) return null
        val nameIndex = le32(b, start + 20)
        if (nameIndex >= strings.size || strings[nameIndex] != "manifest") return null
        val attrStart = le16(b, start + 24)
        val attrSize = le16(b, start + 26)
        val attrCount = le16(b, start + 28)
        if (attrSize < 20) return null
        var p = start + 16 + attrStart
        for (i in 0 until attrCount) {
            if (p + 20 > b.size || p + 20 > start + size) return null
            val attrNameIndex = le32(b, p + 4)
            val rawValue = le32(b, p + 8).toLong() and 0xffff_ffffL
            if (attrNameIndex < strings.size && strings[attrNameIndex] == "package") {
                val valueIndex = if (rawValue == 0xffffffffL) le32(b, p + 16) else rawValue.toInt()
                if (valueIndex < strings.size) {
                    val value = strings[valueIndex]
                    if (value.matches(Regex("^[A-Za-z0-9_.]+$")) && value.contains(".")) return value
                }
            }
            p += attrSize
        }
        return null
    }

    private fun decodeString(b: ByteArray, pos: Int, utf8: Boolean, limit: Int): String? {
        return if (utf8) {
            if (pos + 1 >= limit) return null
            var len = b[pos].toInt() and 0xff
            var p = pos + 1
            if (len and 0x80 != 0) {
                if (p >= limit) return null
                len = ((len and 0x7f) shl 8) or (b[p].toInt() and 0xff)
                p++
            }
            if (p + len > limit) return null
            String(b, p, len, Charsets.UTF_8)
        } else {
            if (pos + 2 > limit) return null
            var len = le16(b, pos)
            var p = pos + 2
            if (len and 0x8000 != 0) {
                if (p + 2 > limit) return null
                len = ((len and 0x7fff) shl 16) or le16(b, p)
                p += 2
            }
            if (p + len * 2 > limit) return null
            String(b, p, len * 2, Charsets.UTF_16LE)
        }
    }

    private fun le16(b: ByteArray, i: Int): Int = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
    private fun le32(b: ByteArray, i: Int): Int =
        (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8) or
            ((b[i + 2].toInt() and 0xff) shl 16) or ((b[i + 3].toInt() and 0xff) shl 24)
}
