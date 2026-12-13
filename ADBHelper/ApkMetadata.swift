import Foundation
import Compression

/// 从 APK 里读取包名：解析二进制 AndroidManifest.xml 的 START_ELEMENT 事件，
/// 精确定位 <manifest package="..."> 的 package 属性。
enum ApkMetadata {
    static func packageName(at url: URL) -> String? {
        guard let data = try? Data(contentsOf: url),
              let xml = extractManifest(from: data),
              let name = parsePackage(from: xml) else { return nil }
        return name
    }

    // MARK: - ZIP

    /// 通过 central directory 定位 AndroidManifest.xml（APK 里它常是 deflate）。
    private static func extractManifest(from zip: Data) -> Data? {
        let bytes = [UInt8](zip)
        guard let cd = findCentralDirectory(bytes) else { return nil }
        let count = Int(le16(bytes, cd + 10))
        var pos = Int(le32(bytes, cd + 16))
        guard pos + 4 <= bytes.count else { return nil }
        for _ in 0..<count {
            guard pos + 46 <= bytes.count, le32(bytes, pos) == 0x02014b50 else { return nil }
            let method = Int(le16(bytes, pos + 10))
            let compSize = Int(le32(bytes, pos + 20))
            let uncompSize = Int(le32(bytes, pos + 24))
            let nameLen = Int(le16(bytes, pos + 28))
            let extraLen = Int(le16(bytes, pos + 30))
            let commentLen = Int(le16(bytes, pos + 32))
            let localOffset = Int(le32(bytes, pos + 42))
            let nameStart = pos + 46
            guard nameStart + nameLen <= bytes.count else { return nil }
            let name = String(decoding: bytes[nameStart..<(nameStart + nameLen)], as: UTF8.self)

            if name == "AndroidManifest.xml" {
                guard localOffset + 30 <= bytes.count, le32(bytes, localOffset) == 0x04034b50 else { return nil }
                let lNameLen = Int(le16(bytes, localOffset + 26))
                let lExtraLen = Int(le16(bytes, localOffset + 28))
                let dataStart = localOffset + 30 + lNameLen + lExtraLen
                guard dataStart + compSize <= bytes.count else { return nil }
                let raw = Data(bytes[dataStart..<(dataStart + compSize)])
                if method == 0 { return raw }
                if method == 8 { return inflate(raw, expected: uncompSize) }
                return nil
            }
            pos = nameStart + nameLen + extraLen + commentLen
        }
        return nil
    }

    /// 从尾部找 EOCD (0x06054b50)。
    private static func findCentralDirectory(_ b: [UInt8]) -> Int? {
        guard b.count >= 22 else { return nil }
        let maxBack = min(66_000, b.count)
        var i = b.count - 22
        let lower = b.count - maxBack
        while i >= lower {
            if le32(b, i) == 0x06054b50 { return i }
            i -= 1
        }
        return nil
    }

    private static func inflate(_ data: Data, expected: Int) -> Data? {
        var wrapped = Data([0x78, 0x01]) // RAW deflate -> zlib wrapper
        wrapped.append(data)
        let bufferSize = max(expected, 1) + 128 * 1024
        var buffer = [UInt8](repeating: 0, count: bufferSize)
        let n = wrapped.withUnsafeBytes { raw -> Int in
            guard let base = raw.baseAddress else { return 0 }
            return buffer.withUnsafeMutableBytes { out in
                guard let outBase = out.baseAddress else { return 0 }
                return compression_decode_buffer(
                    outBase.assumingMemoryBound(to: UInt8.self), bufferSize,
                    base.assumingMemoryBound(to: UInt8.self), wrapped.count,
                    nil, COMPRESSION_ZLIB)
            }
        }
        guard n > 0 else { return nil }
        return Data(buffer.prefix(n))
    }

    // MARK: - Binary AXML

    static func parsePackage(from data: Data) -> String? {
        let b = [UInt8](data)
        guard b.count >= 8, le16(b, 0) == 0x0003 else { return nil }

        var strings: [String] = []
        var offset = 8
        while offset + 8 <= b.count {
            let type = le16(b, offset)
            let headerSize = Int(le16(b, offset + 2))
            let size = Int(le32(b, offset + 4))
            guard size >= 8, headerSize >= 8, offset + size <= b.count else { break }

            if type == 0x0001 { // string pool
                strings = readStringPool(b, offset, size, headerSize)
            } else if type == 0x0102 { // START_ELEMENT
                if let name = findPackageInStartElement(b, offset, size, strings) { return name }
            }
            offset += size
        }
        return nil
    }

    private static func readStringPool(_ b: [UInt8], _ start: Int, _ size: Int, _ headerSize: Int) -> [String] {
        let count = Int(le32(b, start + 8))
        let flags = le32(b, start + 16)
        let stringsStart = Int(le32(b, start + 20))
        let utf8 = (flags & 0x100) != 0
        let offsetsStart = start + headerSize
        var result: [String] = []
        for i in 0..<count {
            let e = offsetsStart + i * 4
            guard e + 4 <= start + size, e + 4 <= b.count else { break }
            let rel = Int(le32(b, e))
            let pos = start + stringsStart + rel
            guard pos < start + size else { continue }
            if let s = decodeString(b, pos, utf8: utf8, limit: start + size) { result.append(s) }
        }
        return result
    }

    /// START_ELEMENT: header(16) ns(4) name(4) attributeStart(2) attributeSize(2)
    /// attributeCount(2) id(2) class(2) style(2) => 属性从 +36 开始
    private static func findPackageInStartElement(_ b: [UInt8], _ start: Int, _ size: Int,
                                                   _ strings: [String]) -> String? {
        guard start + 36 <= b.count else { return nil }
        let nameIndex = Int(le32(b, start + 20))
        guard nameIndex < strings.count, strings[nameIndex] == "manifest" else { return nil }
        let attrStart = Int(le16(b, start + 24))
        let attrSize = Int(le16(b, start + 26))
        let attrCount = Int(le16(b, start + 28))
        guard attrSize >= 20 else { return nil }
        var p = start + 16 + attrStart // attributeStart 相对 header 结束位置
        for _ in 0..<attrCount {
            guard p + 20 <= b.count, p + 20 <= start + size else { return nil }
            let attrNameIndex = Int(le32(b, p + 4))
            let rawValue = le32(b, p + 8)
            if attrNameIndex < strings.count, strings[attrNameIndex] == "package" {
                let valueIndex = rawValue == 0xffff_ffff ? Int(le32(b, p + 16)) : Int(rawValue)
                if valueIndex < strings.count {
                    let value = strings[valueIndex]
                    if isValidPackage(value) { return value }
                }
            }
            p += attrSize
        }
        return nil
    }

    private static func isValidPackage(_ s: String) -> Bool {
        guard s.contains("."), s.count >= 4, s.count <= 200 else { return false }
        guard !s.hasPrefix("."), !s.hasSuffix("."), !s.contains("/"), !s.contains(" ") else { return false }
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "._"))
        return s.unicodeScalars.allSatisfy { allowed.contains($0) }
    }

    private static func decodeString(_ b: [UInt8], _ pos: Int, utf8: Bool, limit: Int) -> String? {
        if utf8 {
            guard pos + 1 < limit else { return nil }
            var len = Int(b[pos])
            var p = pos + 1
            if len & 0x80 != 0 {
                guard p < limit else { return nil }
                len = ((len & 0x7f) << 8) | Int(b[p])
                p += 1
            }
            guard p + len <= limit else { return nil }
            return String(decoding: b[p..<(p + len)], as: UTF8.self)
        } else {
            guard pos + 2 <= limit else { return nil }
            var len = Int(le16(b, pos))
            var p = pos + 2
            if len & 0x8000 != 0 {
                guard p + 2 <= limit else { return nil }
                len = ((len & 0x7fff) << 16) | Int(le16(b, p))
                p += 2
            }
            guard p + len * 2 <= limit else { return nil }
            var units: [UInt16] = []
            for i in 0..<len { units.append(le16(b, p + i * 2)) }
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
