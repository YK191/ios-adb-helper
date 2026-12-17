package com.adbhelper.android.apk

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

/** 从 APK 本地解析包名（二进制 AndroidManifest.xml）。 */
object ApkParser {
    fun packageName(path: String): String? {
        val manifest = extractManifest(File(path)) ?: return null
        return parsePackage(manifest)
    }

    /** 从 ZIP 中定位 AndroidManifest.xml（通过 EOCD → central directory）。 */
    private fun extractManifest(file: File): ByteArray? {
        val bytes = file.readBytes()
        // 找 EOCD (PK\x05\x06)，从尾部最多查 66KB
        var eocd = -1
        val lower = maxOf(0, bytes.size - 66_000 - 22)
        for (i in bytes.indices.reversed()) {
            if (i < lower) break
            if (i + 4 <= bytes.size && bytes[i] == 0x50.toByte() && bytes[i + 1] == 0x4b.toByte() &&
                bytes[i + 2] == 0x05.toByte() && bytes[i + 3] == 0x06.toByte()) {
                eocd = i
                break
            }
        }
        if (eocd < 0 || eocd + 22 > bytes.size) return null
        val cdOffset = le32(bytes, eocd + 16)
        val count = le16(bytes, eocd + 10)
        var pos = cdOffset
        for (i in 0 until count) {
            if (pos + 46 > bytes.size || le32(bytes, pos) != 0x02014b50L) break
            val method = le16(bytes, pos + 10)
            val compSize = le32(bytes, pos + 20).toInt()
            val uncompSize = le32(bytes, pos + 24).toInt()
            val nameLen = le16(bytes, pos + 28)
            val extraLen = le16(bytes, pos + 30)
            val commentLen = le16(bytes, pos + 32)
            val localOffset = le32(bytes, pos + 42).toInt()
            val nameStart = pos + 46
            if (nameStart + nameLen > bytes.size) break
            val name = String(bytes, nameStart, nameLen, Charsets.UTF_8)
            if (name == "AndroidManifest.xml") {
                if (localOffset + 30 > bytes.size || le32(bytes, localOffset) != 0x04034b50L) return null
                val lNameLen = le16(bytes, localOffset + 26)
                val lExtraLen = le16(bytes, localOffset + 28)
                val dataStart = localOffset + 30 + lNameLen + lExtraLen
                if (dataStart + compSize > bytes.size) return null
                val raw = bytes.copyOfRange(dataStart, dataStart + compSize)
                return if (method == 0) raw else if (method == 8) inflateRaw(raw, uncompSize) else null
            }
            pos = nameStart + nameLen + extraLen + commentLen
        }
        return null
    }

    /** RAW deflate 解压。 */
    private fun inflateRaw(data: ByteArray, expected: Int): ByteArray? {
        val inflater = Inflater(true) // nowrap = true
        return try {
            inflater.setInput(data)
            val out = ByteArray(maxOf(expected, 1024))
            val n = inflater.inflate(out)
            if (n <= 0 && !inflater.finished()) null else out.copyOfRange(0, n)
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
            val size = le32(data, offset + 4).toInt()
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
        val count = le32(b, start + 8).toInt()
        val flags = le32(b, start + 16)
        val stringsStart = le32(b, start + 20).toInt()
        val utf8 = (flags and 0x100L) != 0L
        val offsetsStart = start + headerSize
        val result = mutableListOf<String>()
        for (i in 0 until count) {
            val e = offsetsStart + i * 4
            if (e + 4 > start + size || e + 4 > b.size) break
            val rel = le32(b, e).toInt()
            val pos = start + stringsStart + rel
            if (pos >= start + size) continue
            decodeString(b, pos, utf8, start + size)?.let { result.add(it) }
        }
        return result
    }

    private fun findPackage(b: ByteArray, start: Int, size: Int, strings: List<String>): String? {
        if (start + 36 > b.size) return null
        val nameIndex = le32(b, start + 20).toInt()
        if (nameIndex >= strings.size || strings[nameIndex] != "manifest") return null
        val attrStart = le16(b, start + 24)
        val attrSize = le16(b, start + 26)
        val attrCount = le16(b, start + 28)
        if (attrSize < 20) return null
        var p = start + 16 + attrStart
        for (i in 0 until attrCount) {
            if (p + 20 > b.size || p + 20 > start + size) return null
            val attrNameIndex = le32(b, p + 4).toInt()
            val rawValue = le32(b, p + 8)
            if (attrNameIndex < strings.size && strings[attrNameIndex] == "package") {
                val valueIndex = if (rawValue == 0xffffffffL) le32(b, p + 16).toInt() else rawValue.toInt()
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
    private fun le32(b: ByteArray, i: Int): Long =
        (b[i].toLong() and 0xff) or ((b[i + 1].toLong() and 0xff) shl 8) or
            ((b[i + 2].toLong() and 0xff) shl 16) or ((b[i + 3].toLong() and 0xff) shl 24)
}
