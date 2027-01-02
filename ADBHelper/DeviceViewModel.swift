import Foundation
import SwiftUI

/// 把从电脑教程复制来的 `adb ...` 命令转换成设备端可执行的 shell 命令。
/// - `adb shell input keyevent 3` → `input keyevent 3`
/// - `adb -s XXX shell ls`        → `ls`
/// - `adb logcat -d`              → `logcat -d`（本质就是设备端命令）
/// - `adb push / install / devices` 等电脑端命令 → 给出明确提示，不执行
enum ShellCommandSanitizer {
    /// 转换失败时的用户提示（遵循 Error 以配合 Result）。
    struct Hint: Error { let message: String }

    static func sanitize(_ raw: String) -> Result<String, Hint> {
        var text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        // 整条命令被一对引号包裹时先剥掉：adbd 收到 shell:'...' 会把
        // 带引号的整串当成一个可执行文件路径，报 "inaccessible or not found"。
        text = stripOuterQuotes(text)
        let tokens = text.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        guard let first = tokens.first, first.lowercased() == "adb" else {
            return .success(text)
        }

        // 跳过 adb 的全局选项：-s <serial> -t <id> -H <host> -P <port> -L <socket>
        // 以及不带参数的 -d -e。
        var rest = Array(tokens.dropFirst())
        let flagsWithArg: Set<String> = ["-s", "-t", "-h", "-p", "-l"]
        while let flag = rest.first?.lowercased(), flag.hasPrefix("-") {
            if flagsWithArg.contains(flag) {
                guard rest.count >= 2 else {
                    return .failure(Hint(message: "「\(text)」缺少 adb 选项的参数"))
                }
                rest.removeFirst(2)
            } else {
                rest.removeFirst()
            }
        }

        guard let sub = rest.first?.lowercased() else {
            return .failure(Hint(message: "「\(text)」没有子命令，请直接输入设备端命令"))
        }
        let remainder = rest.dropFirst().joined(separator: " ")

        if sub == "shell" {
            var cmd = remainder.trimmingCharacters(in: .whitespaces)
            guard !cmd.isEmpty else {
                return .failure(Hint(message: "「\(text)」只有 adb shell，没有具体命令"))
            }
            return .success(stripOuterQuotes(cmd))
        }
        // 这些子命令在 adb 里就是转发到设备执行的，直接透传。
        if ["logcat", "bugreport"].contains(sub) {
            return .success(sub + (remainder.isEmpty ? "" : " ") + remainder)
        }
        return .failure(Hint(message: "「adb \(sub)」是电脑端的 adb 工具命令，无法在设备 shell 里执行。设备端命令请去掉「adb shell 」前缀后输入，例如「input keyevent 3」。"))
    }

    /// 剥掉整条命令外层的配对引号（'...' 或 "..."），保留内部引号不变。
    private static func stripOuterQuotes(_ text: String) -> String {
        guard text.count >= 2 else { return text }
        let chars = Array(text)
        if (chars.first == "'" && chars.last == "'") ||
            (chars.first == "\"" && chars.last == "\"") {
            return String(chars.dropFirst().dropLast())
                .trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return text
    }
}

final class DeviceViewModel: ObservableObject {
    let device = AdbDevice()

    @Published var host = ""
    @Published var port = "5555"
    @Published var isConnected = false
    @Published var isConnecting = false
    @Published var status = "未连接"
    @Published var toast = ""
    @Published var banner = ""
    @Published var deviceInfo: [String: String] = [:]
    @Published var history: [ConnectionRecord] = []
    @Published var quickCommands: [QuickCommand] = []

    // 局域网扫描
    @Published var scannedDevices: [ScannedDevice] = []
    @Published var isScanning = false
    @Published var scanProgress: LanScanner.Progress?
    @Published var scanSubnet = ""
    @Published var localIP = ""
    @Published var hasScanned = false
    private let scanLock = NSLock()
    private var scanCancelled = false

    private let defaults = UserDefaults.standard

    init() {
        if let data = defaults.data(forKey: "adb.history"),
           let list = try? JSONDecoder().decode([ConnectionRecord].self, from: data) {
            history = list
        }
        // 旧版本曾预置 9 条快捷命令；升级后只清空一次，之后完全由用户决定。
        if !defaults.bool(forKey: "adb.quick.reset.v2") {
            defaults.removeObject(forKey: "adb.quick")
            defaults.set(true, forKey: "adb.quick.reset.v2")
        }
        if let data = defaults.data(forKey: "adb.quick"),
           let list = try? JSONDecoder().decode([QuickCommand].self, from: data) {
            quickCommands = list
        } else {
            quickCommands = []
        }
    }

    static let defaultQuickCommands: [QuickCommand] = [
        QuickCommand(name: "点亮屏幕", command: "input keyevent 224"),
        QuickCommand(name: "熄灭屏幕", command: "input keyevent 223"),
        QuickCommand(name: "Home", command: "input keyevent 3"),
        QuickCommand(name: "返回", command: "input keyevent 4"),
        QuickCommand(name: "最近任务", command: "input keyevent 187"),
        QuickCommand(name: "音量+", command: "input keyevent 24"),
        QuickCommand(name: "音量-", command: "input keyevent 25"),
        QuickCommand(name: "打开设置", command: "am start -a android.settings.SETTINGS"),
        QuickCommand(name: "重启 SystemUI", command: "killall com.android.systemui"),
    ]

    func ensureConnected() -> Bool {
        if isConnecting {
            notify("正在连接设备，请稍候再操作")
            return false
        }
        if isConnected { return true }
        notify("请先连接设备")
        return false
    }

    func notify(_ text: String) {
        toast = text
        DispatchQueue.main.asyncAfter(deadline: .now() + 4) { [weak self] in
            if self?.toast == text { self?.toast = "" }
        }
    }

    func connect() {
        let address = host.trimmingCharacters(in: .whitespacesAndNewlines)
        let portText = port.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !address.isEmpty, let portNumber = UInt16(portText) else {
            notify("请填写设备 IP 和端口（默认 5555）")
            return
        }
        connect(host: address, port: portNumber)
    }

    /// Connect directly using explicit host/port (used by connection history).
    func connect(host: String, port portNumber: UInt16) {
        let address = host.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !address.isEmpty else {
            notify("设备地址无效")
            return
        }
        // Keep the form fields in sync with what we actually connect to.
        self.host = address
        self.port = String(portNumber)
        status = "正在连接…"
        isConnecting = true
        device.connect(host: address, port: portNumber) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                self.isConnecting = false
                switch result {
                case .success(let deviceBanner):
                    self.isConnected = true
                    self.banner = deviceBanner
                    self.status = "已连接 \(address):\(portNumber)"
                    self.addHistory(ConnectionRecord(host: address, port: Int(portNumber)))
                    self.notify("连接成功")
                    self.refreshInfo()
                case .failure(let error):
                    self.isConnected = false
                    self.status = "未连接"
                    self.notify(error.localizedDescription)
                }
            }
        }
    }

    // MARK: - 局域网扫描

    /// 扫描当前 Wi-Fi 网段内可连接的 ADB 设备（默认使用端口输入框的端口）。
    func startScan() {
        guard !isScanning else { return }
        scanLock.lock(); scanCancelled = false; scanLock.unlock()
        guard let subnet = LanScanner.currentSubnet() else {
            notify("未获取到 Wi-Fi 局域网地址，请确认已连接 Wi-Fi")
            return
        }
        var ports = LanScanner.defaultPorts
        if let custom = UInt16(port.trimmingCharacters(in: .whitespacesAndNewlines)), !ports.contains(custom) {
            ports.append(custom)
        }
        scanSubnet = subnet.cidr
        localIP = subnet.localIP
        scannedDevices = []
        scanProgress = LanScanner.Progress(scanned: 0, total: subnet.hosts.count, found: 0)
        hasScanned = true
        isScanning = true
        LanScanner.scan(ports: ports, isCancelled: { [weak self] in
            guard let self = self else { return true }
            self.scanLock.lock()
            let cancelled = self.scanCancelled
            self.scanLock.unlock()
            return cancelled
        }, onProgress: { [weak self] progress in
            self?.scanProgress = progress
        }, completion: { [weak self] devices in
            guard let self = self else { return }
            self.isScanning = false
            self.scannedDevices = devices.sorted { $0.host.compare($1.host, options: .numeric) == .orderedAscending }
            if devices.isEmpty {
                self.notify("未发现设备（\(subnet.cidr)），请确认设备已开启无线 ADB")
            } else {
                self.notify("发现 \(devices.count) 台可连接设备")
            }
        })
    }

    func stopScan() {
        scanLock.lock(); scanCancelled = true; scanLock.unlock()
        isScanning = false
    }

    func clearScan() {
        stopScan()
        scannedDevices = []
        scanProgress = nil
        hasScanned = false
    }

    func disconnect() {
        device.disconnect()
        isConnecting = false
        isConnected = false
        status = "未连接"
        banner = ""
        deviceInfo = [:]
        notify("已断开连接")
    }

    func refreshInfo() {
        guard ensureConnected() else { return }
        device.deviceInfo { [weak self] result in
            DispatchQueue.main.async {
                switch result {
                case .success(let info): self?.deviceInfo = info
                case .failure(let error): self?.notify(error.localizedDescription)
                }
            }
        }
    }

    func run(_ command: String, success: String = "命令已执行") {
        guard ensureConnected() else { return }
        let sanitized: String
        switch ShellCommandSanitizer.sanitize(command) {
        case .success(let cmd): sanitized = cmd
        case .failure(let hint):
            notify(hint.message)
            return
        }
        device.shell(sanitized) { [weak self] result in
            DispatchQueue.main.async {
                switch result {
                case .success: self?.notify(success)
                case .failure(let error): self?.notify(error.localizedDescription)
                }
            }
        }
    }

    /// 终端的 Ctrl+C：通过独立连接终止设备上正在运行的前台命令。
    func stopActiveCommand(completion: @escaping (String) -> Void) {
        device.stopActiveCommand(completion: completion)
    }

    func saveQuickCommands() {
        if let data = try? JSONEncoder().encode(quickCommands) {
            defaults.set(data, forKey: "adb.quick")
        }
    }

    private func addHistory(_ record: ConnectionRecord) {
        history.removeAll { $0.id == record.id }
        history.insert(record, at: 0)
        if history.count > 20 { history = Array(history.prefix(20)) }
        if let data = try? JSONEncoder().encode(history) {
            defaults.set(data, forKey: "adb.history")
        }
    }

    func clearHistory() {
        history = []
        defaults.removeObject(forKey: "adb.history")
    }
}
