import Foundation

/// 小鹏车机「首次安装选择位置」支持（移植自 XPHelper 2.7）。
///
/// 通过 ADB 把 placement.dex 推到设备，再用 app_process 以 system 身份
/// 反射调用小鹏隐藏 API：
///   - appType 0  = X-Pad（默认安装位置）
///   - appType 8  = 桌面
/// 安装前 snapshot + apply，安装完成后 finish（安装成功则保留，取消则恢复）。
enum InstallPlacement {
    static let remoteDex = "/data/local/tmp/adbhelper-placement.dex"
    static let pkg = "adbhelper"

    struct Snapshot {
        let packageName: String
        let type: Int
        let original: String
        let prepared: String

        var json: String {
            func q(_ s: String) -> String {
                let escaped = s.replacingOccurrences(of: "\\", with: "\\\\")
                    .replacingOccurrences(of: "\"", with: "\\\"")
                    .replacingOccurrences(of: "\n", with: "\\n")
                    .replacingOccurrences(of: "\r", with: "\\r")
                return "\"\(escaped)\""
            }
            return "{\"packageName\":\(q(packageName)),\"type\":\(type),\"original\":\(q(original)),\"prepared\":\(q(prepared))}"
        }

        init(packageName: String, type: Int, original: String, prepared: String) {
            self.packageName = packageName
            self.type = type
            self.original = original
            self.prepared = prepared
        }

        init?(json text: String) {
            guard let d = text.data(using: .utf8),
                  let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
                  let name = obj["packageName"] as? String,
                  let type = obj["type"] as? Int,
                  let original = obj["original"] as? String,
                  let prepared = obj["prepared"] as? String else { return nil }
            self.packageName = name
            self.type = type
            self.original = original
            self.prepared = prepared
        }
    }

    /// 品牌/制造商是否为小鹏（xiaopeng / xpeng / 小鹏，任意一个）
    static func isXPeng(brand: String?, manufacturer: String?) -> Bool {
        let fields = [brand ?? "", manufacturer ?? ""].map {
            $0.lowercased().folding(options: .diacriticInsensitive, locale: nil)
        }
        return fields.contains { $0.contains("xiaopeng") || $0.contains("xpeng") || $0.contains("小鹏") }
    }

    /// 包名是否允许选择安装位置（与小鹏规则一致，排除系统/受保护包）
    static func canChooseLocation(_ package: String) -> Bool {
        let pattern = #"^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+$"#
        guard NSPredicate(format: "SELF MATCHES %@", pattern).evaluate(with: package) else { return false }
        if package.hasPrefix("com.xiaopeng.") || package.hasPrefix("com.android.") { return false }
        return package != "com.xp.xpad" && package != "android"
    }

    // MARK: - Commands

    private static func shellQuote(_ s: String) -> String {
        "'" + s.replacingOccurrences(of: "'", with: "'\\''") + "'"
    }

    private static func runCommand(_ action: String, snapshot: Snapshot? = nil) -> String {
        var cmd = "CLASSPATH=\(shellQuote(remoteDex)) app_process /system/bin PlacementPolicy \(action) \(shellQuote(snapshot?.packageName ?? "")) \(snapshot?.type ?? 0)"
        if let s = snapshot, action == "apply" || action == "finish" {
            cmd += " \(shellQuote(s.original)) \(shellQuote(s.prepared))"
        }
        return cmd
    }

    /// 把 dex 推到设备并 chmod 600。
    static func stage(_ device: AdbDevice, completion: @escaping (Result<Void, Error>) -> Void) {
        guard let dex = Data(base64Encoded: PlacementDexData.base64) else {
            completion(.failure(AdbError.protocolError("内置安装位置组件损坏")))
            return
        }
        let temp = FileManager.default.temporaryDirectory
            .appendingPathComponent("adbhelper-placement-\(UUID().uuidString).dex")
        do {
            try dex.write(to: temp)
        } catch {
            completion(.failure(error))
            return
        }
        device.pushFile(from: temp, to: remoteDex) { result in
            try? FileManager.default.removeItem(at: temp)
            switch result {
            case .failure(let e): completion(.failure(e))
            case .success:
                device.shell("chmod 600 \(remoteDex)") { r in
                    switch r {
                    case .success: completion(.success(()))
                    case .failure(let e): completion(.failure(e))
                    }
                }
            }
        }
    }

    /// 安装前：快照当前配置 → 应用目标位置。返回 snapshot 供安装后 finish。
    static func apply(_ device: AdbDevice, package: String, type: Int,
                      completion: @escaping (Result<Snapshot, Error>) -> Void) {
        stage(device) { result in
            switch result {
            case .failure(let e): completion(.failure(e)); return
            case .success: break
            }
            let cmd = runCommand("snapshot", snapshot: Snapshot(
                packageName: package, type: type, original: "", prepared: ""))
            device.shell(cmd) { result in
                switch result {
                case .failure(let e): completion(.failure(e)); return
                case .success(let text):
                    guard let marker = text.range(of: "PLACEMENT_SNAPSHOT=") else {
                        completion(.failure(AdbError.device("读取安装位置快照失败：\(AdbDevice.clean(for: text))")))
                        return
                    }
                    let tail = String(text[marker.upperBound...])
                    let line = tail.split(whereSeparator: { $0.isNewline }).first.map(String.init) ?? ""
                    guard let snap = Snapshot(json: line) else {
                        completion(.failure(AdbError.device("安装位置快照无效：\(line)")))
                        return
                    }
                    device.shell(runCommand("apply", snapshot: snap)) { applyResult in
                        switch applyResult {
                        case .success(let out) where out.contains("PLACEMENT_APPLIED"):
                            completion(.success(snap))
                        case .success(let out):
                            completion(.failure(AdbError.device("设置安装位置失败：\(AdbDevice.clean(for: out))")))
                        case .failure(let e):
                            completion(.failure(e))
                        }
                    }
                }
            }
        }
    }

    /// 安装后：finish（成功保留位置，取消则恢复），再 verify。
    static func finish(_ device: AdbDevice, snapshot: Snapshot,
                       completion: @escaping (Result<String, Error>) -> Void) {
        stage(device) { result in
            switch result {
            case .failure(let e): completion(.failure(e)); return
            case .success: break
            }
            device.shell(runCommand("finish", snapshot: snapshot)) { finishResult in
                switch finishResult {
                case .failure(let e): completion(.failure(e)); return
                case .success(let out):
                    let ok = out.contains("PLACEMENT_RETAINED_INSTALLED")
                        || out.contains("PLACEMENT_RESTORED")
                        || out.contains("PLACEMENT_NEUTRALIZED_RECORD_REMAINS")
                    guard ok else {
                        completion(.failure(AdbError.device("安装位置收尾失败：\(AdbDevice.clean(for: out))")))
                        return
                    }
                    if out.contains("PLACEMENT_RETAINED_INSTALLED") {
                        device.shell(runCommand("verify", snapshot: snapshot)) { verifyResult in
                            switch verifyResult {
                            case .success(let v) where v.contains("PLACEMENT_VERIFIED"):
                                completion(.success("已安装到\(snapshot.type == 8 ? "桌面" : "X-Pad")"))
                            case .success(let v):
                                completion(.success("安装完成，位置核验：\(AdbDevice.clean(for: v))"))
                            case .failure(let e): completion(.failure(e))
                            }
                        }
                    } else {
                        completion(.success("安装已取消，原安装位置已恢复"))
                    }
                }
            }
        }
    }
}
