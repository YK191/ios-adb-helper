import Foundation

/// 纯 Swift 的 RAW DEFLATE (RFC 1951) 解码器。
/// 不依赖 Compression framework（其对缺 adler32 尾的流会判为不完整而失败）。
/// 用于解压 ZIP 里的 AndroidManifest.xml。
enum RawInflate {
    // MARK: - Bit reader

    private struct BitReader {
        let bytes: [UInt8]
        var bytePos = 0
        var bitPos = 0

        mutating func bits(_ n: Int) -> Int? {
            var value = 0
            for i in 0..<n {
                guard bytePos < bytes.count else { return nil }
                let bit = (Int(bytes[bytePos]) >> bitPos) & 1
                value |= bit << i
                bitPos += 1
                if bitPos == 8 { bitPos = 0; bytePos += 1 }
            }
            return value
        }

        mutating func alignToByte() {
            if bitPos != 0 { bitPos = 0; bytePos += 1 }
        }
    }

    // MARK: - Huffman

    private struct Huffman {
        let counts: [Int]   // counts[len] = 该长度的符号数
        let symbols: [Int]  // 按长度、码值排序的符号

        init(lengths: [Int]) {
            var counts = [Int](repeating: 0, count: 16)
            for len in lengths where len > 0 { counts[len] += 1 }
            var offsets = [Int](repeating: 0, count: 16)
            for len in 1..<15 { offsets[len + 1] = offsets[len] + counts[len] }
            var symbols = [Int](repeating: 0, count: lengths.count)
            for (sym, len) in lengths.enumerated() where len > 0 {
                symbols[offsets[len]] = sym
                offsets[len] += 1
            }
            self.counts = Array(counts[0...15])
            self.symbols = symbols
        }

        func decode(_ reader: inout BitReader) -> Int? {
            var code = 0
            var first = 0
            var index = 0
            for len in 1...15 {
                guard let bit = reader.bits(1) else { return nil }
                code |= bit
                let count = counts[len]
                if code - first < count {
                    return symbols[index + (code - first)]
                }
                index += count
                first = (first + count) << 1
                code <<= 1
            }
            return nil
        }
    }

    // MARK: - Tables

    private static let lengthBase = [3,4,5,6,7,8,9,10,11,13,15,17,19,23,27,31,35,43,51,59,67,83,99,115,131,163,195,227,258]
    private static let lengthExtra = [0,0,0,0,0,0,0,0,1,1,1,1,2,2,2,2,3,3,3,3,4,4,4,4,5,5,5,5,0]
    private static let distBase = [1,2,3,4,5,7,9,13,17,25,33,49,65,97,129,193,257,385,513,769,1025,1537,2049,3073,4097,6145,8193,12289,16385,24577]
    private static let distExtra = [0,0,0,0,1,1,2,2,3,3,4,4,5,5,6,6,7,7,8,8,9,9,10,10,11,11,12,12,13,13]
    private static let clcOrder = [16,17,18,0,8,7,9,6,10,5,11,4,12,3,13,2,14,1,15]

    private static func fixedTables() -> (Huffman, Huffman) {
        var lit = [Int](repeating: 0, count: 288)
        for i in 0..<144 { lit[i] = 8 }
        for i in 144..<256 { lit[i] = 9 }
        for i in 256..<280 { lit[i] = 7 }
        for i in 280..<288 { lit[i] = 8 }
        let dist = [Int](repeating: 5, count: 30)
        return (Huffman(lengths: lit), Huffman(lengths: dist))
    }

    private static func dynamicTables(_ reader: inout BitReader) -> (Huffman, Huffman)? {
        guard let hlitRaw = reader.bits(5), let hdistRaw = reader.bits(5), let hclenRaw = reader.bits(4) else { return nil }
        let hlit = hlitRaw + 257
        let hdist = hdistRaw + 1
        let hclen = hclenRaw + 4

        var clcLengths = [Int](repeating: 0, count: 19)
        for i in 0..<hclen {
            guard let v = reader.bits(3) else { return nil }
            clcLengths[clcOrder[i]] = v
        }
        let clcTable = Huffman(lengths: clcLengths)

        var allLengths = [Int]()
        allLengths.reserveCapacity(hlit + hdist)
        while allLengths.count < hlit + hdist {
            guard let sym = clcTable.decode(&reader) else { return nil }
            switch sym {
            case 0...15:
                allLengths.append(sym)
            case 16: // 复制前一个 3-6 次
                guard let prev = allLengths.last, let extra = reader.bits(2) else { return nil }
                for _ in 0..<(3 + extra) { allLengths.append(prev) }
            case 17: // 3-10 个 0
                guard let extra = reader.bits(3) else { return nil }
                for _ in 0..<(3 + extra) { allLengths.append(0) }
            case 18: // 11-138 个 0
                guard let extra = reader.bits(7) else { return nil }
                for _ in 0..<(11 + extra) { allLengths.append(0) }
            default:
                return nil
            }
        }
        guard allLengths.count == hlit + hdist else { return nil }
        let lit = Huffman(lengths: Array(allLengths[0..<hlit]))
        let dist = Huffman(lengths: Array(allLengths[hlit...]))
        return (lit, dist)
    }

    /// 解压一个块的内容（literal/length-distance 对）。
    private static func inflateCompressed(_ reader: inout BitReader, into out: inout [UInt8],
                                           lit: Huffman, dist: Huffman) -> Bool {
        while true {
            guard let sym = lit.decode(&reader) else { return false }
            if sym < 256 {
                out.append(UInt8(sym))
            } else if sym == 256 {
                return true
            } else {
                guard sym <= 285 else { return false }
                let li = sym - 257
                guard let lextra = reader.bits(lengthExtra[li]) else { return false }
                let length = lengthBase[li] + lextra
                guard let dsym = dist.decode(&reader), dsym < distBase.count else { return false }
                guard let dextra = reader.bits(distExtra[dsym]) else { return false }
                let distance = distBase[dsym] + dextra
                guard distance <= out.count else { return false }
                let start = out.count - distance
                for k in 0..<length {
                    out.append(out[start + k])
                }
            }
        }
    }

    /// RAW DEFLATE 解压（无 zlib 头尾）。
    static func inflate(_ data: Data) -> Data? {
        var reader = BitReader(bytes: [UInt8](data))
        var out = [UInt8]()
        out.reserveCapacity(16 * 1024)

        let fixed = fixedTables()
        while true {
            guard let bfinal = reader.bits(1), let btype = reader.bits(2) else { return nil }
            switch btype {
            case 0: // stored
                reader.alignToByte()
                guard let l0 = reader.bits(8), let l1 = reader.bits(8),
                      let n0 = reader.bits(8), let n1 = reader.bits(8) else { return nil }
                let length = l0 | (l1 << 8)
                let nlength = n0 | (n1 << 8)
                guard length == (~nlength & 0xFFFF) else { return nil }
                for _ in 0..<length {
                    guard let b = reader.bits(8) else { return nil }
                    out.append(UInt8(b))
                }
            case 1: // fixed Huffman
                guard inflateCompressed(&reader, into: &out, lit: fixed.0, dist: fixed.1) else { return nil }
            case 2: // dynamic Huffman
                guard let tables = dynamicTables(&reader),
                      inflateCompressed(&reader, into: &out, lit: tables.0, dist: tables.1) else { return nil }
            default:
                return nil
            }
            if bfinal == 1 { break }
        }
        return Data(out)
    }
}
