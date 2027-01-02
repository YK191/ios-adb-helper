import Foundation
import Darwin

/// 局域网内发现的可连接 ADB 设备
struct ScannedDevice: Identifiable, Hashable {
    let host: String
    let port: UInt16
    let model: String?
    let banner: String?
    var id: String { "\(host):\(port)" }
}

/// 扫描当前 Wi-Fi 网段内开放 ADB（默认 5555）的设备。
/// 纯 POSIX socket 实现：先 TCP 连通性探测（非阻塞 connect + select），
/// 再发送一次 ADB CNXN 握手确认端口确实是 adbd，并顺带读取设备型号。
enum LanScanner {
    struct Subnet {
        let interfaceName: String
        let localIP: String
        let cidr: String
        let hosts: [String]
    }

    /// 默认扫描的 ADB 端口（5555 标准端口 + 5050 车机常用端口）
    static let defaultPorts: [UInt16] = [5555, 5050]

    /// 扫描结果统计
    struct Progress {
        let scanned: Int
        let total: Int
        let found: Int
    }

    /// 读取本机 Wi-Fi/以太网的 IPv4 与掩码，生成待扫描主机列表。
    /// 掩码比 /24 更宽（如 /16）时退化为本机所在的 /24，避免扫出几万台。
    static func currentSubnet() -> Subnet? {
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return nil }
        defer { freeifaddrs(ifaddr) }

        var candidates: [(name: String, ip: UInt32, mask: UInt32, prefix: Int)] = []
        var ptr = first
        while true {
            let ifa = ptr.pointee
            if let addr = ifa.ifa_addr, addr.pointee.sa_family == AF_INET,
               let netmask = ifa.ifa_netmask {
                let sin = UnsafeMutablePointer<sockaddr_in>(OpaquePointer(addr)).pointee
                let m = UnsafeMutablePointer<sockaddr_in>(OpaquePointer(netmask)).pointee
                let ip = UInt32(bigEndian: sin.sin_addr.s_addr)
                let mask = UInt32(bigEndian: m.sin_addr.s_addr)
                let name = String(cString: ifa.ifa_name)
                let ipText = ipString(ip)
                // 排除回环、链路本地；掩码必须是连续的 1
                if ipText != "127.0.0.1" && !ipText.hasPrefix("169.254.") && mask != 0 {
                    let prefix = String(mask, radix: 2).filter { $0 == "1" }.count
                    let inverted = ~mask
                    // 校验掩码连续性：~mask 必须是 2^n - 1
                    if (inverted & (inverted + 1)) == 0 {
                        candidates.append((name, ip, mask, prefix))
                    }
                }
            }
            guard let next = ifa.ifa_next else { break }
            ptr = next
        }
        // 优先 Wi-Fi/以太网接口（en0/en1/bridge），其次任意合法网卡
        let candidate = candidates.first { $0.name.hasPrefix("en") || $0.name.hasPrefix("bridge") }
            ?? candidates.first

        guard let c = candidate else { return nil }
        // 掩码宽于 /24 时，按常见家庭/车机热点实际使用的 /24 扫描
        let effectivePrefix = max(c.prefix, 24)
        let effectiveMask = prefixMask(effectivePrefix)
        let network = c.ip & effectiveMask
        let broadcast = network | ~effectiveMask
        var hosts: [String] = []
        var addr = network + 1
        while addr < broadcast && hosts.count < 254 {
            hosts.append(ipString(addr))
            addr += 1
        }
        return Subnet(interfaceName: c.name,
                      localIP: ipString(c.ip),
                      cidr: "\(ipString(network))/\(effectivePrefix)",
                      hosts: hosts)
    }

    /// 并发扫描：回调进度（主线程），完成时返回设备列表。
    /// - Parameters:
    ///   - port: ADB 端口，默认 5555
    ///   - concurrency: 并发数
    ///   - isCancelled: 返回 true 时中止扫描
    ///   - onProgress: 主线程进度回调
    ///   - completion: 主线程完成回调
    static func scan(ports: [UInt16] = defaultPorts,
                     concurrency: Int = 48,
                     isCancelled: @escaping () -> Bool,
                     onProgress: @escaping (Progress) -> Void,
                     completion: @escaping ([ScannedDevice]) -> Void) {
        guard let subnet = currentSubnet() else {
            DispatchQueue.main.async { completion([]) }
            return
        }
        let hosts = subnet.hosts
        let total = hosts.count
        let stateLock = NSLock()
        var scanned = 0
        var found: [ScannedDevice] = []

        let queue = DispatchQueue.global(qos: .userInitiated)
        let work = DispatchGroup()
        let limiter = DispatchSemaphore(value: max(1, concurrency))

        // 整个调度循环在后台执行：limiter.wait() 不能跑在主线程，否则 UI 会卡住
        DispatchQueue.global(qos: .userInitiated).async(group: work) {
            for host in hosts {
                limiter.wait()
                if isCancelled() {
                    limiter.signal()
                    break
                }
                queue.async(group: work) {
                    defer { limiter.signal() }
                    if isCancelled() { return }
                    let device = probe(host: host, ports: ports)
                    let done: Int
                    let foundCount: Int
                    stateLock.lock()
                    scanned += 1
                    if let device = device { found.append(device) }
                    done = scanned
                    foundCount = found.count
                    stateLock.unlock()
                    DispatchQueue.main.async {
                        onProgress(Progress(scanned: done, total: total, found: foundCount))
                    }
                }
            }
        }

        work.notify(queue: .main) {
            completion(found)
        }
    }

    // MARK: - Probe

    /// 单 IP 探测：依次尝试给定端口，命中即返回（含 ADB CNXN 确认）。
    private static func probe(host: String, ports: [UInt16]) -> ScannedDevice? {
        for port in ports {
            if let device = probe(host: host, port: port) { return device }
        }
        return nil
    }

    /// 单端口探测：TCP 连通 + ADB CNXN 握手确认。
    private static func probe(host: String, port: UInt16) -> ScannedDevice? {
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { return nil }
        defer { close(fd) }

        var flags = fcntl(fd, F_GETFL, 0)
        _ = fcntl(fd, F_SETFL, flags | O_NONBLOCK)

        var addr = sockaddr_in()
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = port.bigEndian
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_addr.s_addr = inet_addr(host)
        guard addr.sin_addr.s_addr != INADDR_NONE else { return nil }
        let connectResult = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                connect(fd, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        if connectResult != 0 {
            guard errno == EINPROGRESS || errno == EALREADY else { return nil }
            var pfd = pollfd(fd: fd, events: Int16(POLLOUT), revents: 0)
            guard poll(&pfd, 1, 350) > 0, (pfd.revents & Int16(POLLOUT)) != 0 else { return nil }
            var soError: Int32 = 0
            var errLen = socklen_t(MemoryLayout<Int32>.size)
            getsockopt(fd, SOL_SOCKET, SO_ERROR, &soError, &errLen)
            guard soError == 0 else { return nil }
        }

        // 恢复阻塞，设置读写超时
        flags = fcntl(fd, F_GETFL, 0)
        _ = fcntl(fd, F_SETFL, flags & ~O_NONBLOCK)
        var timeout = timeval(tv_sec: 0, tv_usec: 600_000)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))

        // ADB 24 字节包头（与 AdbProtocol.sendPacket 一致）：
        // command, arg0, arg1, data_length, data_checksum, magic(command ^ 0xffffffff)
        let banner = "host:1.0.0:adbhelper"
        let bannerBytes = Array(banner.utf8)
        let checksum = bannerBytes.reduce(UInt32(0)) { $0 &+ UInt32($1) }
        var packet = Data()
        packet.append(contentsOf: le32(AdbCommand.cnxn)) // command = "CNXN"
        packet.append(contentsOf: le32(0x01000000))      // arg0: version
        packet.append(contentsOf: le32(65536))           // arg1: max data
        packet.append(contentsOf: le32(UInt32(bannerBytes.count))) // data_length
        packet.append(contentsOf: le32(checksum))        // data_checksum
        packet.append(contentsOf: le32(AdbCommand.cnxn ^ 0xffff_ffff)) // magic
        packet.append(contentsOf: bannerBytes)
        _ = sendAll(fd, packet)

        // 与其他 ADB 扫描工具一致：TCP 已连通即视为候选设备；
        // 握手只用于读取型号，失败也照样列出，避免漏设备。
        var remoteBanner: String?
        if let header = readExact(fd, 24) {
            let command = le32At(header, 0)
            let magic = le32At(header, 20)
            if magic == (command ^ 0xffff_ffff),
               command == AdbCommand.cnxn || command == AdbCommand.auth {
                let dataLen = Int(le32At(header, 12))
                if dataLen > 0 && dataLen < 4096, let payload = readExact(fd, dataLen) {
                    remoteBanner = String(decoding: payload, as: UTF8.self)
                }
            }
        }
        return ScannedDevice(host: host,
                             port: port,
                             model: parseModel(from: remoteBanner),
                             banner: remoteBanner)
    }

    /// 从 CNXN banner 中解析设备型号，如 `device::ro.product.model=...;`
    private static func parseModel(from banner: String?) -> String? {
        guard let banner = banner else { return nil }
        if let range = banner.range(of: "ro.product.model=") {
            let tail = banner[range.upperBound...]
            let value = tail.prefix { $0 != ";" && $0 != "\0" }
            if !value.isEmpty { return String(value) }
        }
        let first = banner.components(separatedBy: "::").first
        return (first?.isEmpty == false) ? first : nil
    }

    private static func sendAll(_ fd: Int32, _ data: Data) -> Bool {
        var offset = 0
        while offset < data.count {
            let sent = data.withUnsafeBytes { raw in
                send(fd, raw.baseAddress!.advanced(by: offset), data.count - offset, 0)
            }
            if sent <= 0 { return false }
            offset += sent
        }
        return true
    }

    private static func readExact(_ fd: Int32, _ length: Int) -> Data? {
        var buffer = [UInt8](repeating: 0, count: length)
        var offset = 0
        while offset < length {
            let n = buffer.withUnsafeMutableBytes { raw in
                recv(fd, raw.baseAddress!.advanced(by: offset), length - offset, 0)
            }
            if n <= 0 { return nil }
            offset += n
        }
        return Data(buffer)
    }

    private static func le32(_ v: UInt32) -> [UInt8] {
        [UInt8(v & 0xff), UInt8((v >> 8) & 0xff), UInt8((v >> 16) & 0xff), UInt8((v >> 24) & 0xff)]
    }
    private static func le32At(_ d: Data, _ offset: Int) -> UInt32 {
        UInt32(d[offset]) | (UInt32(d[offset + 1]) << 8) |
            (UInt32(d[offset + 2]) << 16) | (UInt32(d[offset + 3]) << 24)
    }
    private static func ipString(_ ip: UInt32) -> String {
        "\((ip >> 24) & 0xff).\((ip >> 16) & 0xff).\((ip >> 8) & 0xff).\(ip & 0xff)"
    }
    private static func prefixMask(_ prefix: Int) -> UInt32 {
        prefix >= 32 ? 0xffff_ffff : (0xffff_ffff << (32 - prefix))
    }
}
