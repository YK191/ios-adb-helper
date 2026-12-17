import Foundation
import Combine

struct AdbStream {
    let localId: UInt32
    let remoteId: UInt32
}

struct SyncMessage {
    let id: String
    let size: UInt32
    let fields: [UInt32]
    let data: Data
}

/// FileSync packets are [4-byte ASCII id][4-byte little-endian size][payload].
/// DENT and STAT carry three extra UInt32 fields inside the payload area.
private final class SyncChannel {
    unowned let device: AdbDevice
    let stream: AdbStream
    var buffer = Data()

    init(device: AdbDevice, stream: AdbStream) {
        self.device = device
        self.stream = stream
    }

    func send(id: String, data: Data = Data(), size: UInt32? = nil) throws {
        var payload = Data(id.utf8)
        adbAppendLE(size ?? UInt32(data.count), to: &payload)
        payload.append(data)
        try device.socket.sendPacket(
            command: AdbCommand.wrte,
            arg0: stream.localId,
            arg1: stream.remoteId,
            payload: payload
        )
        let reply = try device.takePacket(for: stream)
        guard reply.command == AdbCommand.okay else {
            throw AdbError.device(String(decoding: reply.payload, as: UTF8.self))
        }
    }

    func receive() throws -> SyncMessage {
        while true {
            if buffer.count >= 8 {
                let id = String(decoding: buffer.prefix(4), as: UTF8.self)
                let size = adbReadLE(buffer, at: 4)
                let requiredHeader = id == "DENT" ? 20 : (id == "STAT" ? 16 : 8)

                if buffer.count >= requiredHeader {
                    var headerLength = 8
                    var payloadLength = Int(size)
                    var fields: [UInt32] = []

                    if id == "DENT" || id == "STAT" {
                        headerLength = requiredHeader
                        fields = [adbReadLE(buffer, at: 4), adbReadLE(buffer, at: 8), adbReadLE(buffer, at: 12)]
                        payloadLength = id == "DENT" ? Int(adbReadLE(buffer, at: 16)) : 0
                    }

                    if buffer.count >= headerLength + payloadLength {
                        let data = Data(buffer.dropFirst(headerLength).prefix(payloadLength))
                        buffer.removeSubrange(0..<(headerLength + payloadLength))
                        return SyncMessage(id: id, size: size, fields: fields, data: data)
                    }
                }
            }

            let packet = try device.takePacket(for: stream)
            if packet.command == AdbCommand.wrte {
                try device.socket.sendPacket(
                    command: AdbCommand.okay,
                    arg0: stream.localId,
                    arg1: stream.remoteId
                )
                buffer.append(packet.payload)
            } else if packet.command == AdbCommand.clse {
                throw AdbError.protocolError("文件通道已关闭")
            } else if packet.command == AdbCommand.fail {
                throw AdbError.device(String(decoding: packet.payload, as: UTF8.self))
            }
        }
    }
}

final class AdbDevice: ObservableObject {
    @Published private(set) var isConnected = false
    @Published private(set) var status = "未连接"

    fileprivate let socket = AdbSocket()
    private let queue = DispatchQueue(label: "com.adbhelper.adb", qos: .userInitiated)
    private var nextLocalId: UInt32 = 1
    private var pendingPackets: [AdbPacket] = []
    /// 录像专用通道：必须一直开着，screenrecord 才不会因为 SIGHUP 被杀。
    private var recordingStream: AdbStream?
    /// 当前正在执行的前台命令（终端 Ctrl+C 用）。主队列被长命令阻塞时，
    /// 停止操作要从独立连接进行，所以这些状态用独立的锁保护。
    private let stateLock = NSLock()
    private var activeCommandText: String?
    private var lastHost: String = ""
    private var lastPort: UInt16 = 0
    /// 控制通道队列：跑独立的临时 ADB 连接，与主队列互不干扰。
    private let controlQueue = DispatchQueue(label: "com.adbhelper.control", qos: .userInitiated)

    // MARK: - Connection

    func connect(host: String, port: UInt16, completion: @escaping (Result<String, Error>) -> Void) {
        stateLock.lock()
        lastHost = host
        lastPort = port
        stateLock.unlock()
        queue.async {
            do {
                let banner = try self.connectSync(host: host, port: port)
                // 清理旧版本或异常退出可能遗留在设备上的录像临时文件。
                try? self.shellText("rm -rf /data/local/tmp/adbhelper-app-*.apk /data/local/tmp/adbhelper-*.dex "
                    + "/data/local/tmp/adbhelper-inspect-* /data/local/tmp/adbhelper-install-* "
                    + "/data/local/tmp/adbhelper-*.mp4 /data/local/tmp/Screenrecord_*.mp4 "
                    + "/data/local/tmp/adbhelper-shot-*.png /sdcard/adbhelper-*.mp4 "
                    + "/data/local/tmp/icons /data/local/tmp/adbassist*", timeout: 15)
                _ = try? self.shellText("run-as com.xp.xpad sh -c 'rm -f /data/data/com.xp.xpad/adbhelper-*.apk'", timeout: 15)
                DispatchQueue.main.async {
                    self.isConnected = true
                    self.status = "已连接 \(host):\(port)"
                    completion(.success(banner))
                }
            } catch {
                self.socket.close()
                DispatchQueue.main.async {
                    self.isConnected = false
                    self.status = "连接失败"
                    completion(.failure(error))
                }
            }
        }
    }

    func disconnect() {
        // 退出/断开前，若终端里还有前台命令在跑（如 logcat 抓取），
        // 用独立连接把它终止，避免设备端进程残留。
        stateLock.lock()
        let command = activeCommandText
        let host = lastHost
        let port = lastPort
        stateLock.unlock()
        if let command, !command.isEmpty, !host.isEmpty, port != 0,
           let kill = Self.killCommand(for: command) {
            controlQueue.async {
                let killer = AdbDevice()
                killer.connect(host: host, port: port) { result in
                    if case .success = result {
                        killer.shell(kill) { _ in killer.disconnect() }
                    }
                }
            }
        }
        queue.async {
            self.recordingStream = nil
            self.socket.close()
            self.pendingPackets.removeAll()
            DispatchQueue.main.async {
                self.isConnected = false
                self.status = "未连接"
            }
        }
    }

    private func connectSync(host: String, port: UInt16) throws -> String {
        try socket.connect(host: host, port: port)
        try socket.sendPacket(
            command: AdbCommand.cnxn,
            arg0: AdbCommand.version,
            arg1: AdbCommand.maxPayload,
            payload: Data("host::\0".utf8)
        )

        var packet = try socket.readPacket()
        if packet.command == AdbCommand.cnxn { return banner(from: packet.payload) }

        // Modern adbd requires an RSA signature before opening services.
        guard packet.command == AdbCommand.auth, packet.arg0 == AdbCommand.authToken else {
            throw AdbError.authentication("设备响应异常：\(adbName(packet.command))")
        }
        let signature = try AdbAuth.sign(packet.payload)
        try socket.sendPacket(
            command: AdbCommand.auth,
            arg0: AdbCommand.authSignature,
            payload: signature
        )

        packet = try socket.readPacket()
        if packet.command == AdbCommand.cnxn { return banner(from: packet.payload) }
        guard packet.command == AdbCommand.auth, packet.arg0 == AdbCommand.authToken else {
            throw AdbError.authentication("密钥签名未被接受")
        }

        try socket.sendPacket(
            command: AdbCommand.auth,
            arg0: AdbCommand.authPublicKey,
            payload: AdbAuth.publicKey
        )
        socket.setReadTimeout(120) // user must confirm the RSA dialog on the Android device
        packet = try socket.readPacket()
        socket.setReadTimeout(30)
        guard packet.command == AdbCommand.cnxn else {
            throw AdbError.authentication("请检查手机上的 USB/无线调试授权弹窗")
        }
        return banner(from: packet.payload)
    }

    private func banner(from data: Data) -> String {
        var bytes = Array(data)
        if bytes.last == 0 { bytes.removeLast() }
        return String(decoding: bytes, as: UTF8.self)
    }

    // MARK: - Async helpers

    private func perform<T>(_ work: @escaping () throws -> T, completion: @escaping (Result<T, Error>) -> Void) {
        queue.async {
            do {
                let value = try work()
                DispatchQueue.main.async { completion(.success(value)) }
            } catch {
                DispatchQueue.main.async { completion(.failure(error)) }
            }
        }
    }

    private func requireConnection() throws {
        guard socket.isOpen else { throw AdbError.connection("请先连接设备") }
    }

    /// Read the next packet belonging to `stream`.
    ///
    /// ADB packets identify a stream with TWO ids: arg0/arg1 are (remote,local)
    /// in one direction and (local,remote) in the other. Matching only one id
    /// is ambiguous — a stale packet from an earlier stream can share an id
    /// with a new stream, which used to surface as "无法打开服务" or a failed
    /// save when several operations were triggered quickly. Require both ids.
    fileprivate func takePacket(for stream: AdbStream) throws -> AdbPacket {
        let localId = stream.localId
        let remoteId = stream.remoteId
        let belongs: (AdbPacket) -> Bool = { p in
            // 正常情况两个 id 都要对上；个别 ROM 的 OKAY 只填一个 id，
            // 另一个为 0，这种情况也接受，但 0 不会和真实流 id 冲突。
            if (p.arg1 == localId && p.arg0 == remoteId) ||
               (p.arg0 == localId && p.arg1 == remoteId) { return true }
            return (p.arg1 == localId && p.arg0 == 0) ||
                   (p.arg0 == localId && p.arg1 == 0)
        }
        while true {
            if let index = pendingPackets.firstIndex(where: belongs) {
                return pendingPackets.remove(at: index)
            }
            let packet = try socket.readPacket()
            if belongs(packet) { return packet }
            // 不属于当前流：留着给它的读线程，绝不误当成当前流的响应。
            pendingPackets.append(packet)
        }
    }

    /// Read the reply to an OPEN request. At this point the remote id is not
    /// known yet, and replies are OKAY/FAIL — require the command to match so
    /// a stray WRTE/CLSE from an old stream can never be mistaken for a reply.
    private func takeOpenReply(localId: UInt32) throws -> AdbPacket {
        let isReply: (AdbPacket) -> Bool = { p in
            (p.command == AdbCommand.okay || p.command == AdbCommand.fail) &&
            (p.arg1 == localId || p.arg0 == localId)
        }
        while true {
            if let index = pendingPackets.firstIndex(where: isReply) {
                return pendingPackets.remove(at: index)
            }
            let packet = try socket.readPacket()
            if isReply(packet) { return packet }
            pendingPackets.append(packet)
        }
    }

    /// 丢弃某个通道残留的包（连接中断/超时后调用），防止旧包污染后续命令。
    private func discardPackets(for stream: AdbStream) {
        let localId = stream.localId
        let remoteId = stream.remoteId
        pendingPackets.removeAll { p in
            (p.arg1 == localId && p.arg0 == remoteId) ||
            (p.arg0 == localId && p.arg1 == remoteId) ||
            (p.arg1 == localId && p.arg0 == 0) ||
            (p.arg0 == localId && p.arg1 == 0)
        }
    }

    // MARK: - Low-level services

    private func openService(_ service: String) throws -> AdbStream {
        try requireConnection()
        let localId = nextLocalId
        nextLocalId = nextLocalId &+ 1
        if nextLocalId == 0 { nextLocalId = 1 }

        try socket.sendPacket(
            command: AdbCommand.open,
            arg0: localId,
            arg1: 0,
            payload: Data((service + "\0").utf8)
        )
        let reply = try takeOpenReply(localId: localId)
        if reply.command == AdbCommand.fail {
            throw AdbError.device(String(decoding: reply.payload, as: UTF8.self))
        }
        guard reply.command == AdbCommand.okay else {
            throw AdbError.protocolError("无法打开服务 \(service)（收到 \(adbName(reply.command))）")
        }
        // Standard adbd echoes our id in arg1 and its own id in arg0.
        // Some ROMs swap them; accept both so every service keeps working.
        let remoteId: UInt32
        if reply.arg1 == localId {
            remoteId = reply.arg0
        } else if reply.arg0 == localId {
            remoteId = reply.arg1
        } else {
            remoteId = reply.arg0 != 0 ? reply.arg0 : 1
        }
        return AdbStream(localId: localId, remoteId: remoteId)
    }

    private func closeStream(_ stream: AdbStream) {
        try? socket.sendPacket(command: AdbCommand.clse, arg0: stream.localId, arg1: stream.remoteId)
        socket.setReadTimeout(2)
        for _ in 0..<3 {
            guard let packet = try? takePacket(for: stream) else { break }
            if packet.command == AdbCommand.clse { break }
        }
        socket.setReadTimeout(30)
        // 通道已关闭，缓存里属于它的包一律丢弃。
        discardPackets(for: stream)
    }

    private func serviceData(_ service: String, command: String, timeout: Double = 30) throws -> Data {
        socket.setReadTimeout(timeout)
        defer { socket.setReadTimeout(30) }
        let stream = try openService("\(service):\(command)")
        var closed = false
        defer {
            if !closed {
                try? socket.sendPacket(command: AdbCommand.clse, arg0: stream.localId, arg1: stream.remoteId)
                // 异常/超时退出时，丢弃这条流的残留包，避免下一次命令读到旧数据。
                discardPackets(for: stream)
            }
        }

        var output = Data()
        while true {
            let packet = try takePacket(for: stream)
            if packet.command == AdbCommand.wrte {
                output.append(packet.payload)
                try socket.sendPacket(
                    command: AdbCommand.okay,
                    arg0: stream.localId,
                    arg1: stream.remoteId
                )
            } else if packet.command == AdbCommand.clse {
                try? socket.sendPacket(
                    command: AdbCommand.clse,
                    arg0: stream.localId,
                    arg1: stream.remoteId
                )
                closed = true
                break
            } else if packet.command == AdbCommand.fail {
                throw AdbError.device(String(decoding: packet.payload, as: UTF8.self))
            } else if packet.command == AdbCommand.auth {
                throw AdbError.authentication("认证状态丢失，请重新连接")
            }
        }
        return output
    }

    private func shellText(_ command: String, timeout: Double = 30) throws -> String {
        stateLock.lock()
        activeCommandText = command
        stateLock.unlock()
        defer {
            stateLock.lock()
            activeCommandText = nil
            stateLock.unlock()
        }
        let data = try serviceData("shell", command: command, timeout: timeout)
        return String(decoding: data, as: UTF8.self)
    }

    /// 终端的 Ctrl+C：主连接正被长命令占用，通过独立临时连接向设备发
    /// pkill（先精确进程名，再整条命令行正则）终止它。
    func stopActiveCommand(completion: @escaping (String) -> Void) {
        stateLock.lock()
        let command = activeCommandText
        let host = lastHost
        let port = lastPort
        stateLock.unlock()

        guard let command, !command.isEmpty, !host.isEmpty, port != 0 else {
            DispatchQueue.main.async { completion("当前没有正在执行的命令") }
            return
        }
        guard let kill = Self.killCommand(for: command) else {
            DispatchQueue.main.async { completion("无法识别要停止的命令进程") }
            return
        }

        controlQueue.async {
            let killer = AdbDevice()
            killer.connect(host: host, port: port) { result in
                switch result {
                case .failure(let error):
                    DispatchQueue.main.async { completion("停止失败：\(error.localizedDescription)") }
                case .success:
                    killer.shell(kill) { _ in
                        DispatchQueue.main.async {
                            killer.disconnect()
                            completion("已发送 Ctrl+C 停止信号，正在终止「\(command)」")
                        }
                    }
                }
            }
        }
    }

    /// 构造终止命令：pkill 精确匹配进程名 + 整条命令行（正则转义）。
    static func killCommand(for commandText: String) -> String? {
        var text = commandText
        if case .success(let s) = ShellCommandSanitizer.sanitize(commandText) { text = s }
        let tokens = text.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        guard let first = tokens.first else { return nil }
        let name = (first as NSString).lastPathComponent
        let allowed = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._-")
        guard !name.isEmpty, name.unicodeScalars.allSatisfy({ allowed.contains($0) }) else { return nil }
        var escaped = NSRegularExpression.escapedPattern(for: text)
        escaped = escaped.replacingOccurrences(of: "'", with: "'\\''")
        return "pkill -INT -x \(name); pkill -INT -f '\(escaped)'"
    }

    // MARK: - Public commands

    func deviceInfo(completion: @escaping (Result<[String: String], Error>) -> Void) {
        perform({ try self.readDeviceInfo() }, completion: completion)
    }

    private func readDeviceInfo() throws -> [String: String] {
        let text = try shellText("getprop")
        var result: [String: String] = [:]
        let pattern = #"^\[([^\]]+)\]: \[([^\]]*)\]"#
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return result }
        for line in text.split(whereSeparator: { $0.isNewline }) {
            let line = String(line)
            let range = NSRange(line.startIndex..., in: line)
            guard let match = regex.firstMatch(in: line, range: range),
                  let keyRange = Range(match.range(at: 1), in: line),
                  let valueRange = Range(match.range(at: 2), in: line) else { continue }
            result[String(line[keyRange])] = String(line[valueRange])
        }

        // Derived: verified boot state + bootloader lock flag
        if let state = result["ro.boot.verifiedbootstate"], !state.isEmpty {
            let flag = result["ro.boot.flash.locked"] ?? ""
            let lockText = flag == "1" ? "已锁" : (flag == "0" ? "已解锁" : "")
            result["adbhelper.bootstate"] = lockText.isEmpty ? state : "\(state) · \(lockText)"
        }

        // Extra read-only probes: kernel, SELinux, storage. Best effort so a
        // single unsupported command never breaks the whole info screen.
        let probe = "echo \"APH_KERNEL=$(uname -r 2>/dev/null)\"; "
            + "echo \"APH_SELINUX=$(getenforce 2>/dev/null)\"; "
            + "echo \"APH_STORAGE=$(df -h /data 2>/dev/null | tail -1)\""
        if let extra = try? shellText(probe, timeout: 20) {
            for raw in extra.split(whereSeparator: { $0.isNewline }) {
                let line = String(raw).trimmingCharacters(in: .whitespacesAndNewlines)
                guard let eq = line.firstIndex(of: "=") else { continue }
                let key = String(line[..<eq])
                let value = String(line[line.index(after: eq)...])
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                guard !value.isEmpty else { continue }
                switch key {
                case "APH_KERNEL":
                    result["adbhelper.kernel"] = value
                case "APH_SELINUX":
                    result["adbhelper.selinux"] = value
                case "APH_STORAGE":
                    let columns = value.split(whereSeparator: { $0.isWhitespace }).map(String.init)
                    if columns.count >= 4 {
                        // df: Filesystem Size Used Avail Use% Mounted
                        result["adbhelper.storage"] = "可用 \(columns[3]) · 已用 \(columns[2]) · 共 \(columns[1])"
                    } else {
                        result["adbhelper.storage"] = value
                    }
                default:
                    break
                }
            }
        }
        return result
    }

    func shell(_ command: String, timeout: Double = 30,
               completion: @escaping (Result<String, Error>) -> Void) {
        perform({ try self.shellText(command, timeout: timeout) }, completion: completion)
    }

    func logcat(lines: Int, completion: @escaping (Result<String, Error>) -> Void) {
        perform({ try self.shellText("logcat -d -t \(lines)", timeout: 45) }, completion: completion)
    }

    /// 记住这台设备验证可用的截图路径（UserDefaults），之后不再重复等待超时。
    private static let screenshotPathKey = "adb.screenshot.path"

    func screenshot(completion: @escaping (Result<Data, Error>) -> Void) {
        perform({
            let png = Data([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])
            let defaults = UserDefaults.standard
            var details: [String] = []

            let viaExecOut = { () throws -> Data in
                let raw = try self.serviceData("exec-out", command: "screencap -p", timeout: 12)
                guard raw.starts(with: png) else {
                    throw AdbError.device("返回 \(raw.count) 字节（首字节 \(Self.hexPrefix(raw))）")
                }
                return raw
            }
            let viaFile = { () throws -> Data in
                let remote = "/data/local/tmp/adbhelper-shot-\(Int(Date().timeIntervalSince1970)).png"
                defer { _ = try? self.shellText("rm -f \(remote)", timeout: 10) }
                let output = try self.shellText("screencap -p \(remote) && echo APH_SHOT_OK", timeout: 30)
                guard output.contains("APH_SHOT_OK") else {
                    throw AdbError.device("screencap 执行失败：\(AdbDevice.cleanMessage(output))")
                }
                let data = try self.pullFileSync(remote)
                guard data.starts(with: png) else {
                    throw AdbError.device("拉取 \(data.count) 字节（首字节 \(Self.hexPrefix(data))）")
                }
                return data
            }

            // 已探测过设备能力：直接走验证过的路径，秒级出图。
            if defaults.string(forKey: Self.screenshotPathKey) == "file" {
                do { return try viaFile() }
                catch {
                    details.append("落盘：\(error.localizedDescription)")
                    do {
                        let data = try viaExecOut()
                        defaults.set("exec-out", forKey: Self.screenshotPathKey)
                        return data
                    } catch { details.append("exec-out：\(error.localizedDescription)") }
                }
            } else {
                do {
                    let data = try viaExecOut()
                    defaults.set("exec-out", forKey: Self.screenshotPathKey)
                    return data
                } catch {
                    details.append("exec-out：\(error.localizedDescription)")
                    // exec-out 在这台设备不可用，记住走落盘，下次不再等超时。
                    defaults.set("file", forKey: Self.screenshotPathKey)
                }
                do { return try viaFile() }
                catch { details.append("落盘：\(error.localizedDescription)") }
            }

            throw AdbError.device("截图失败。" + details.joined(separator: "；"))
        }, completion: completion)
    }

    private static func hexPrefix(_ data: Data) -> String {
        data.prefix(8).map { String(format: "%02X", $0) }.joined()
    }

    // MARK: - Screen recording

    /// 录像方式与 atvTools 一致：`screenrecord` 跑在一个「常开」的 shell 通道里，
    /// 前景执行（不带 `&`）。旧实现用 `screenrecord ... &` 后台启动，adb shell
    /// 通道读到 EOF 关闭后 adbd 会给整个进程组发 SIGHUP，进程在几百毫秒内被杀，
    /// 所以永远返回「启动失败」。保持通道打开，进程就一直活着，随时可 SIGINT 停止。
    func startScreenRecording(completion: @escaping (Result<ScreenRecording, Error>) -> Void) {
        perform({
            self.closeRecordingStream()

            // atvTools 的做法：先按设备默认分辨率启动，失败再降级到 1280x720；
            // 若临时目录不可写，再退到 /sdcard。每次尝试都用新文件名，避免 File exists。
            let base = AdbDevice.recordBaseName()
            let attempts: [(option: String, directory: String)] = [
                ("", "/data/local/tmp"),
                ("--size 1280x720", "/data/local/tmp"),
                ("--size 1280x720", "/sdcard"),
            ]
            var lastError: Error?
            for attempt in attempts {
                let remote = "\(attempt.directory)/\(base).mp4"
                do {
                    return try self.launchScreenRecord(remote: remote, option: attempt.option)
                } catch {
                    lastError = error
                    self.closeRecordingStream()
                    // 清掉这次尝试可能在设备上留下的空文件
                    _ = try? self.shellText("rm -f \(remote)", timeout: 10)
                    Thread.sleep(forTimeInterval: 0.5)
                }
            }
            throw lastError ?? AdbError.device("设备不支持 screenrecord")
        }, completion: completion)
    }

    private static func recordBaseName() -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd_HH-mm-ss"
        return "Screenrecord_\(formatter.string(from: Date()))"
    }

    /// 在常开通道里前台启动 screenrecord，并把 pid 返回给上层。
    private func launchScreenRecord(remote: String, option: String) throws -> ScreenRecording {
        _ = try? self.shellText("rm -f \(remote)", timeout: 10)

        let args = option.isEmpty ? "" : "\(option) "
        // exec 让 screenrecord 直接接管这个 shell 进程的 pid，
        // 之后用 `kill -INT <pid>` 就能让它写完 moov 再退出。
        let command = "echo ADBH_PID:$$; exec screenrecord \(args)\(remote)"

        socket.setReadTimeout(4)
        defer { socket.setReadTimeout(30) }
        let stream = try openService("shell:\(command)")

        var text = ""
        var pid: Int?
        let deadline = Date().addingTimeInterval(2.5)
        while Date() < deadline {
            guard let chunk = try? readStreamChunk(stream) else { break }
            text += String(decoding: chunk, as: UTF8.self)
            if pid == nil, let range = text.range(of: "ADBH_PID:") {
                let digits = text[range.upperBound...].prefix(while: { $0.isNumber })
                if !digits.isEmpty {
                    pid = Int(digits)
                    break
                }
            }
        }

        guard let pid = pid else {
            let detail = AdbDevice.cleanMessage(text + drainStream(stream))
            throw AdbError.device(detail.isEmpty ? "screenrecord 没有响应" : detail)
        }

        // 编码器初始化需要一点时间：确认进程没有立刻退出，并且文件已经开始写入。
        var alive = true
        for _ in 0..<12 {
            Thread.sleep(forTimeInterval: 0.25)
            let state = (try? self.shellText("if kill -0 \(pid) 2>/dev/null; then echo alive; else echo gone; fi")) ?? ""
            if state.contains("gone") { alive = false; break }
            if AdbDevice.byteCount((try? self.shellText("wc -c < \(remote) 2>/dev/null")) ?? "") > 0 { break }
        }

        if !alive {
            let detail = AdbDevice.cleanMessage(text + drainStream(stream))
            closeStream(stream)
            throw AdbError.device(detail.isEmpty
                ? "screenrecord 进程退出，设备可能不支持录像或没有存储空间"
                : "screenrecord 启动失败：\(detail)")
        }

        recordingStream = stream
        return ScreenRecording(pid: pid, remotePath: remote, logPath: "", startedAt: Date())
    }

    /// Stop a recording gracefully, wait for the MP4 to be finalized, then
    /// pull it into the app's Documents directory (visible in Files).
    func stopScreenRecording(_ recording: ScreenRecording, completion: @escaping (Result<URL, Error>) -> Void) {
        perform({
            // 无论拉取或写入是否失败，都尽力删掉设备端临时文件。
            defer {
                self.closeRecordingStream()
                _ = try? self.shellText("rm -f \(recording.remotePath)", timeout: 10)
            }

            // SIGINT 是 screenrecord 的「正常停止」，它会把 moov 写完再退出。
            _ = try? self.shellText("kill -INT \(recording.pid) 2>/dev/null", timeout: 10)
            let deadline = Date().addingTimeInterval(10)
            var stopped = false
            while Date() < deadline {
                let state = (try? self.shellText("if kill -0 \(recording.pid) 2>/dev/null; then echo alive; else echo gone; fi")) ?? "gone"
                if state.contains("gone") { stopped = true; break }
                Thread.sleep(forTimeInterval: 0.2)
            }
            if !stopped {
                _ = try? self.shellText("kill -TERM \(recording.pid) 2>/dev/null", timeout: 10)
                Thread.sleep(forTimeInterval: 0.6)
            }

            // 等文件大小稳定，确保 moov 已经落盘再拉取。
            var lastSize = -1
            for _ in 0..<20 {
                let size = AdbDevice.byteCount((try? self.shellText("wc -c < \(recording.remotePath) 2>/dev/null")) ?? "")
                if size > 0 && size == lastSize { break }
                lastSize = size
                Thread.sleep(forTimeInterval: 0.3)
            }

            self.closeRecordingStream()

            let data = try self.pullFileSync(recording.remotePath)
            guard !data.isEmpty else {
                throw AdbError.device("录像文件为空，设备可能不支持录像")
            }
            let directory = try FileManager.default.url(
                for: .documentDirectory,
                in: .userDomainMask,
                appropriateFor: nil,
                create: true
            )
            let name = (recording.remotePath as NSString).lastPathComponent
            let destination = directory.appendingPathComponent(name)
            try data.write(to: destination, options: .atomic)
            return destination
        }, completion: completion)
    }

    // MARK: - Recording stream plumbing

    /// 从指定通道读一块数据；通道关闭或读超时会抛出，调用方据此判断。
    private func readStreamChunk(_ stream: AdbStream) throws -> Data {
        while true {
            let packet = try takePacket(for: stream)
            if packet.command == AdbCommand.wrte {
                try? socket.sendPacket(
                    command: AdbCommand.okay,
                    arg0: stream.localId,
                    arg1: stream.remoteId
                )
                return packet.payload
            } else if packet.command == AdbCommand.clse {
                throw AdbError.connection("通道已关闭")
            } else if packet.command == AdbCommand.fail {
                throw AdbError.device(String(decoding: packet.payload, as: UTF8.self))
            }
        }
    }

    /// 短超时地把通道里剩余的报错信息读出来（最多约 4KB）。
    private func drainStream(_ stream: AdbStream, timeout: Double = 0.5) -> String {
        socket.setReadTimeout(timeout)
        defer { socket.setReadTimeout(30) }
        var text = ""
        for _ in 0..<8 {
            guard let chunk = try? readStreamChunk(stream) else { break }
            text += String(decoding: chunk, as: UTF8.self)
            if text.count > 4000 { break }
        }
        return text
    }

    private func closeRecordingStream() {
        guard let stream = recordingStream else { return }
        recordingStream = nil
        try? socket.sendPacket(command: AdbCommand.clse, arg0: stream.localId, arg1: stream.remoteId)
        // 清掉这条通道上残留的包，避免污染后续命令的读取。
        socket.setReadTimeout(1)
        for _ in 0..<8 {
            guard let packet = try? takePacket(for: stream) else { break }
            if packet.command == AdbCommand.clse { break }
        }
        socket.setReadTimeout(30)
        discardPackets(for: stream)
    }

    private static func byteCount(_ text: String) -> Int {
        Int(text.trimmingCharacters(in: .whitespacesAndNewlines)) ?? 0
    }

    private static func cleanMessage(_ raw: String) -> String {
        clean(for: raw)
    }

    /// 提取设备输出里最后几行有效文本，用于错误提示。
    static func clean(for raw: String) -> String {
        let lines = raw.split(whereSeparator: { $0.isNewline })
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty && !$0.hasPrefix("ADBH_PID:") }
        return lines.suffix(3).joined(separator: " ")
    }

    func listPackages(system: Bool, completion: @escaping (Result<[AppInfo], Error>) -> Void) {
        perform({
            let flag = system ? "-s" : "-3"
            let text = try self.shellText("pm list packages \(flag)")
            return text.split(whereSeparator: { $0.isNewline }).compactMap { line -> AppInfo? in
                let value = String(line).trimmingCharacters(in: .whitespacesAndNewlines)
                guard value.hasPrefix("package:") else { return nil }
                return AppInfo(packageName: String(value.dropFirst("package:".count)))
            }
        }, completion: completion)
    }

    func appAction(_ action: String, package: String, completion: @escaping (Result<String, Error>) -> Void) {
        let commands: [String: String] = [
            "launch": "monkey -p \(package) -c android.intent.category.LAUNCHER 1",
            "stop": "am force-stop \(package)",
            "uninstall": "pm uninstall \(package)",
            "freeze": "pm disable-user --user 0 \(package)",
            "unfreeze": "pm enable \(package)",
            "clear": "pm clear \(package)",
        ]
        guard let command = commands[action] else {
            completion(.failure(AdbError.protocolError("未知操作")))
            return
        }
        perform({ try self.shellText(command) }, completion: completion)
    }

    func reboot(mode: String, completion: @escaping (Result<String, Error>) -> Void) {
        let command = mode == "normal" ? "reboot" : "reboot \(mode)"
        perform({ try self.shellText(command) }, completion: completion)
    }

    func listFiles(path: String, completion: @escaping (Result<[RemoteFile], Error>) -> Void) {
        perform({
            do {
                return try self.listFilesSync(path)
            } catch {
                // sync LIST is denied on many system paths (e.g. /data).
                // Fall back to `ls -la` over the shell service.
                return try self.listFilesShell(path)
            }
        }, completion: completion)
    }

    /// Fallback listing via `ls -la`, used when the sync protocol has no
    /// permission for the directory (common for /data and other root paths).
    private func listFilesShell(_ path: String) throws -> [RemoteFile] {
        let safe = path.replacingOccurrences(of: "\"", with: "\\\"")
        let text = try shellText("ls -la \"\(safe)\" 2>/dev/null", timeout: 30)
        var result: [RemoteFile] = []
        for raw in text.split(whereSeparator: { $0.isNewline }) {
            let line = String(raw)
            let columns = line.split(whereSeparator: { $0.isWhitespace }).map(String.init)
            guard columns.count >= 8 else { continue }
            let permissions = columns[0]
            guard permissions.count >= 10 else { continue }
            let name = columns[7...].joined(separator: " ")
            guard name != "." && name != ".." else { continue }
            var mode: UInt32 = permissions.hasPrefix("d") ? 0o40755 : 0o100644
            let chars = Array(permissions)
            let ownerRead = chars[1] != "-" ? UInt32(0o400) : 0
            let ownerWrite = chars[2] != "-" ? UInt32(0o200) : 0
            mode |= ownerRead | ownerWrite
            let size = UInt32(columns[4]) ?? 0
            let fullPath = path.hasSuffix("/") ? path + name : path + "/" + name
            result.append(RemoteFile(name: name, path: fullPath, mode: mode, size: size, mtime: 0))
        }
        return result.sorted { $0.name < $1.name }
    }

    private func listFilesSync(_ path: String) throws -> [RemoteFile] {
        let stream = try openService("sync:")
        defer { closeStream(stream) }
        let channel = SyncChannel(device: self, stream: stream)
        try channel.send(id: "LIST", data: Data(path.utf8))

        var result: [RemoteFile] = []
        while true {
            let message = try channel.receive()
            if message.id == "DENT" {
                guard message.fields.count >= 3 else { continue }
                let name = String(decoding: message.data, as: UTF8.self)
                guard name != "." && name != ".." else { continue }
                let fullPath = path.hasSuffix("/") ? path + name : path + "/" + name
                result.append(RemoteFile(
                    name: name,
                    path: fullPath,
                    mode: message.fields[0],
                    size: message.fields[1],
                    mtime: message.fields[2]
                ))
            } else if message.id == "DONE" {
                break
            } else if message.id == "FAIL" {
                throw AdbError.device(String(decoding: message.data, as: UTF8.self))
            }
        }
        return result.sorted { $0.name < $1.name }
    }

    func pushFile(from url: URL, to remotePath: String, progress: ((Double) -> Void)? = nil,
                  completion: @escaping (Result<String, Error>) -> Void) {
        perform({
            try self.pushFileSync(from: url, to: remotePath, progress: progress)
            return "已上传 \(remotePath)"
        }, completion: completion)
    }

    private func pushFileSync(from url: URL, to remotePath: String, progress: ((Double) -> Void)? = nil) throws {
        let stream = try openService("sync:")
        defer { closeStream(stream) }
        let channel = SyncChannel(device: self, stream: stream)
        let mode: UInt32 = 0o100644
        let fileInfo = "\(remotePath),\(mode)"
        try channel.send(id: "SEND", data: Data(fileInfo.utf8))

        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let total = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.doubleValue ?? 0
        var sent: Double = 0
        while true {
            let chunk = try handle.read(upToCount: 60 * 1024) ?? Data()
            if chunk.isEmpty { break }
            try channel.send(id: "DATA", data: chunk)
            sent += Double(chunk.count)
            if total > 0 { progress?(min(sent / total, 1)) }
        }
        progress?(1)
        let mtime = UInt32(Date().timeIntervalSince1970)
        try channel.send(id: "DONE", size: mtime)

        let reply = try channel.receive()
        guard reply.id == "OKAY" else {
            throw AdbError.device(String(decoding: reply.data, as: UTF8.self))
        }
    }

    func pullFile(from remotePath: String, completion: @escaping (Result<URL, Error>) -> Void) {
        perform({
            let data = try self.pullFileSync(remotePath)
            guard !data.isEmpty else {
                throw AdbError.device("文件为空或没有读取权限（\(remotePath)）")
            }
            let directory = try FileManager.default.url(
                for: .documentDirectory,
                in: .userDomainMask,
                appropriateFor: nil,
                create: true
            )
            var name = (remotePath as NSString).lastPathComponent
            if name.isEmpty || name == "/" || name == "." || name == ".." {
                name = "downloaded.file"
            }
            // iOS 文件名不允许冒号，Android 则允许，替换掉避免写入失败。
            name = name.replacingOccurrences(of: ":", with: "_")
            let destination = directory.appendingPathComponent(name)
            try data.write(to: destination, options: .atomic)
            guard FileManager.default.fileExists(atPath: destination.path) else {
                throw AdbError.protocolError("文件写入失败")
            }
            return destination
        }, completion: completion)
    }

    private func pullFileSync(_ remotePath: String) throws -> Data {
        let stream = try openService("sync:")
        defer { closeStream(stream) }
        let channel = SyncChannel(device: self, stream: stream)
        try channel.send(id: "RECV", data: Data(remotePath.utf8))

        var output = Data()
        while true {
            let message = try channel.receive()
            if message.id == "DATA" {
                output.append(message.data)
            } else if message.id == "DONE" {
                break
            } else if message.id == "FAIL" {
                throw AdbError.device(String(decoding: message.data, as: UTF8.self))
            }
        }
        return output
    }

    /// 从设备端读取 APK 包名：把 APK push 到设备，用 strings 提取 manifest 里的
    /// 字符串，取最短的合法包名（根包名一定比它的子组件短）。作为 iOS 侧解析失败的兜底。
    func readPackageName(from url: URL, completion: @escaping (Result<String, Error>) -> Void) {
        perform({
            let remote = "/data/local/tmp/adbhelper-inspect-\(UUID().uuidString).apk"
            defer { _ = try? self.shellText("rm -f \(remote)", timeout: 10) }
            try self.pushFileSync(from: url, to: remote)
            let script = "unzip -p \(remote) AndroidManifest.xml | tr -d '\\000' | "
                + "grep -oE '[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+' "
                + "| grep -vE '^(android|com\\.android|com\\.xiaopeng|vnd|schemas)\\.|android\\.com$' "
                + "| awk '{ print length, $0 }' | sort -n | head -1 | cut -d' ' -f2"
            let output = try self.shellText(script, timeout: 40)
            let name = output.trimmingCharacters(in: .whitespacesAndNewlines)
                .split(whereSeparator: { $0.isNewline }).first.map(String.init)?
                .trimmingCharacters(in: .whitespaces) ?? ""
            guard !name.isEmpty else { throw AdbError.device("设备端未能识别 APK 包名") }
            return name
        }, completion: completion)
    }

    /// 把 APK 一步 push 到 /sdcard/Download/ 并在设备端解析包名（只传一次）。
    /// 返回 (远程路径, 包名)。
    func prepareApkAndReadPackage(from url: URL,
                                  completion: @escaping (Result<(String, String), Error>) -> Void) {
        perform({
            let name = "adbhelper-\(UUID().uuidString).apk"
            let remote = "/sdcard/Download/\(name)"
            try self.pushFileSync(from: url, to: remote)
            let script = "unzip -p \(remote) AndroidManifest.xml | tr -d '\\000' | "
                + "grep -oE '[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+' "
                + "| grep -vE '^(android|com\\.android|com\\.xiaopeng|vnd|schemas)\\.|android\\.com$' "
                + "| awk '{ print length, $0 }' | sort -n | head -1 | cut -d' ' -f2"
            let output = try self.shellText(script, timeout: 40)
            let package = output.trimmingCharacters(in: .whitespacesAndNewlines)
                .split(whereSeparator: { $0.isNewline }).first.map(String.init)?
                .trimmingCharacters(in: .whitespaces) ?? ""
            guard !package.isEmpty else {
                throw AdbError.device("设备端未能识别 APK 包名")
            }
            return (remote, package)
        }, completion: completion)
    }

    /// 用系统安装器打开 APK（XPHelper 的方式），位置由已写入的 xpPackageInfo 决定。
    /// 用户需要在车机上确认安装。
    func openSystemInstaller(apkPath: String, completion: @escaping (Result<String, Error>) -> Void) {
        perform({
            let uri = "file://\(apkPath)"
            let cmd = "am start -n com.android.packageinstaller/.PackageInstallerActivity "
                + "-a android.intent.action.VIEW -d \(AdbDevice.shellQuote(uri)) "
                + "-t application/vnd.android.package-archive --user 0"
            let out = try self.shellText(cmd, timeout: 20)
            let lower = out.lowercased()
            guard !lower.contains("error") && !lower.contains("exception")
                    && (out.contains("Starting:") || lower.contains("brought to the front")) else {
                throw AdbError.device("无法打开车机安装器：\(AdbDevice.clean(for: out))")
            }
            return out
        }, completion: completion)
    }

    /// 轮询等待包出现在设备上（系统安装器由用户在车机确认）。
    func waitForPackageInstalled(_ package: String, timeout: Double = 180,
                                 completion: @escaping (Result<Bool, Error>) -> Void) {
        perform({
            let deadline = Date().addingTimeInterval(timeout)
            while Date() < deadline {
                let out = (try? self.shellText("pm list packages \(package)", timeout: 10)) ?? ""
                if out.contains("package://(package)") { return true }
                Thread.sleep(forTimeInterval: 1.5)
            }
            return false
        }, completion: completion)
    }

    static func shellQuote(_ s: String) -> String {
        "'" + s.replacingOccurrences(of: "'", with: "'\\''") + "'"
    }

    /// 安装设备上已有的 APK（跳过上传）。
    /// 安装设备上已有的 APK。installer 非 nil 时用 -i 指定安装来源
    /// （com.xp.xpad → 应用归入 X-Pad），shell 身份静默安装，不弹车机确认。
    func installApk(atRemote remote: String, installer: String? = nil,
                    completion: @escaping (Result<String, Error>) -> Void) {
        perform({
            defer { _ = try? self.shellText("rm -f \(remote)", timeout: 10) }
            let flag = installer.map { "-i \($0) " } ?? ""
            let output = try self.shellText("pm install -r \(flag)\(remote)", timeout: 300)
            if output.localizedCaseInsensitiveContains("success") { return output }
            throw AdbError.device(output.trimmingCharacters(in: .whitespacesAndNewlines))
        }, completion: completion)
    }

    func installApk(from url: URL, completion: @escaping (Result<String, Error>) -> Void) {
        installApk(from: url, progress: nil, completion: completion)
    }

    /// Install an APK, reporting progress: 0–0.9 while pushing the file,
    /// 0.9–1.0 while the package manager installs it.
    func installApk(from url: URL, progress: ((Double) -> Void)?, completion: @escaping (Result<String, Error>) -> Void) {
        perform({
            let name = "adbhelper-\(UUID().uuidString).apk"
            let remote = "/data/local/tmp/\(name)"
            defer { _ = try? self.shellText("rm -f \(remote)") }
            try self.pushFileSync(from: url, to: remote) { fraction in
                progress?(fraction * 0.9)
            }
            progress?(0.92)
            let output = try self.shellText("pm install -r \(remote)", timeout: 180)
            progress?(1)
            if output.localizedCaseInsensitiveContains("success") { return output }
            throw AdbError.device(output.trimmingCharacters(in: .whitespacesAndNewlines))
        }, completion: completion)
    }
}
