import Foundation
import Compression

/// 从 APK 里读取包名（解析二进制 AndroidManifest.xml 的 string pool）。
enum ApkMetadata {
    static func packageName(at url: URL) -> String? {
        guard let data = try? Data(contentsOf: url),
              let xml = extractManifest(from: data) else { return nil }
        return parsePackage(from: xml)
    }

    /// 极简 ZIP 读取：遍历 local file header 找 AndroidManifest.xml，支持 stored / deflate。
    private static func extractManifest(from zip: Data) -> Data? {
        let bytes = [UInt8](zip)
        var pos = 0
        // 从 local file headers 顺序扫描
        while pos + 30 <= bytes.count {
            let sig = le32(bytes, pos)
            if sig != 0x04034b50 { break }
            let method = Int(le16(bytes, pos + 8))
            let compressedSize = Int(le32(bytes, pos + 18))
            let uncompressedSize = Int(le32(bytes, pos + 22))
            let nameLen = Int(le16(bytes, pos + 26))
            let extraLen = Int(le16(bytes, pos + 28))
            let nameStart = pos + 30
            guard nameStart + nameLen + extraLen <= bytes.count else { return nil }
            let name = String(decoding: bytes[nameStart..<(nameStart + nameLen)], as: UTF8.self)
            let dataStart = nameStart + nameLen + extraLen
            guard dataStart + compressedSize <= bytes.count else { return nil }
            if name == "AndroidManifest.xml" {
                let raw = Data(bytes[dataStart..<(dataStart + compressedSize)])
                if method == 0 { return raw }
                if method == 8 { return inflate(raw, expected: uncompressedSize) }
                return nil
            }
            pos = dataStart + compressedSize
        }
        return nil
    }

    private static func inflate(_ data: Data, expected: Int) -> Data? {
        // ZIP 里是 RAW deflate，补 zlib 头后用系统 COMPRESSION_ZLIB 解码
        var wrapped = Data([0x78, 0x01])
        wrapped.append(data)
        let bufferSize = max(expected, 1) + 64 * 1024
        var buffer = [UInt8](repeating: 0, count: bufferSize)
        let n = wrapped.withUnsafeBytes { raw in
            guard let base = raw.baseAddress else { return 0 }
            return buffer.withUnsafeMutableBytes { out in
                guard let outBase = out.baseAddress else { return 0 }
                return compression_decode_buffer(outBase.assumingMemoryBound(to: UInt8.self), bufferSize,
                    base.assumingMemoryBound(to: UInt8.self), wrapped.count,
                    nil, COMPRESSION_ZLIB)
            }
        }
        guard n > 0 else { return nil }
        return Data(buffer.prefix(n))
    }

    /// AXML: RES_XML_TYPE(0x0003) -> RES_STRING_POOL_TYPE(0x0001)。
    /// 收集 string pool 中所有 "com.xxx" 形式的字符串，取最长的（package 通常最长且唯一）。
    static func parsePackage(from data: Data) -> String? {
        let bytes = [UInt8](data)
        guard bytes.count >= 8 else { return nil }
        let type = le16(bytes, 0)
        guard type == 0x0003 else { return nil }

        var offset = 8
        var candidates: [String] = []
        while offset + 8 <= bytes.count {
            let chunkType = le16(bytes, offset)
            let headerSize = Int(le16(bytes, offset + 2))
            let chunkSize = Int(le32(bytes, offset + 4))
            guard chunkSize >= 8, headerSize >= 8, offset + chunkSize <= bytes.count else { break }

            if chunkType == 0x0001 { // string pool
                let stringCount = Int(le32(bytes, offset + 8))
                let styleCount = Int(le32(bytes, offset + 12))
                let flags = le32(bytes, offset + 16)
                let stringsStart = Int(le32(bytes, offset + 20))
                let utf8 = (flags & 0x100) != 0
                let offsetsStart = offset + headerSize
                guard stringsStart <= chunkSize else { break }
                for i in 0..<stringCount {
                    let entryOffset = offsetsStart + i * 4
                    guard entryOffset + 4 <= offset + chunkSize else { break }
                    let rel = Int(le32(bytes, entryOffset))
                    let pos = offset + stringsStart + rel
                    guard pos < offset + chunkSize else { continue }
                    if let s = decodeString(bytes, pos, utf8: utf8, limit: offset + chunkSize) {
                        if isValidPackage(s) { candidates.append(s) }
                    }
                }
                _ = styleCount
            }
            offset += chunkSize
        }
        // package 名是所有候选中最长的一个（activity 类名等不以 com. 开头的已排除）
        return candidates.sorted { $0.count > $1.count }.first
    }

    private static func isValidPackage(_ s: String) -> Bool {
        guard s.contains("."), s.count >= 4, s.count <= 200 else { return false }
        guard !s.hasPrefix("."), !s.hasSuffix(".") else { return false }
        guard !s.contains("/"), !s.contains(" "), !s.contains(";") else { return false }
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "._"))
        return s.unicodeScalars.allSatisfy { allowed.contains($0) }
    }

    private static func decodeString(_ bytes: [UInt8], _ pos: Int, utf8: Bool, limit: Int) -> String? {
        if utf8 {
            guard pos + 2 <= limit else { return nil }
            var len = Int(bytes[pos])
            if len & 0x80 != 0 {
                guard pos + 3 <= limit else { return nil }
                len = ((len & 0x7f) << 8) | Int(bytes[pos + 1])
            }
            var p = pos + 2
            if len & 0x80 != 0 { p += 1 }
            guard p + len <= limit else { return nil }
            return String(decoding: bytes[p..<(p + len)], as: UTF8.self)
        } else {
            guard pos + 2 <= limit else { return nil }
            var len = Int(le16(bytes, pos))
            if len & 0x8000 != 0 {
                guard pos + 4 <= limit else { return nil }
                len = ((len & 0x7fff) << 16) | Int(le16(bytes, pos + 2))
            }
            var p = pos + 2
            if len & 0x8000 != 0 { p += 2 }
            guard p + len * 2 <= limit else { return nil }
            var units = [UInt16]()
            for i in 0..<len { units.append(le16(bytes, p + i * 2)) }
            return String(utf16CodeUnits: units, count: units.count)
        }
    }

    private static func le16(_ b: [UInt8], _ i: Int) -> UInt16 {
        UInt16(b[i]) | (UInt16(b[i + 1]) << 8)
    }
    private static func le32(_ b: [UInt8], _ i: Int) -> UInt32 {
        UInt32(b[i]) | (UInt32(b[i + 1]) << 8) | (UInt32(b[i + 2]) << 16) | (UInt32(b[i + 3]) << 24)
    }
}
