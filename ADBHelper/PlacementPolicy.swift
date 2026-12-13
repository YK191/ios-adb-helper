import Foundation

/// 小鹏车机安装位置设置 + X-Pad 静默安装（完整移植 XpCarCrate）。
///
/// 流程：placement snapshot → apply（appType）→ X-Pad 身份 session 安装 →
/// placement finish（装上则保留，取消则恢复）→ verify 核验分类。
/// - appType 8 = X-Pad（默认安装位置）
/// - appType 0 = 桌面
/// snapshot 输出为裸 JSON（XpCarCrate 协议，无前缀）。
enum InstallPlacement {
    static let placementDex = "/data/local/tmp/adbhelper-placement.dex"
    static let installerDex = "/data/local/tmp/adbhelper-installer.dex"

    struct Snapshot {
        let packageName: String
        let type: Int
        let original: String
        let prepared: String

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

    /// 仅当品牌精确为 XPENG 时触发
    static func isXPeng(brand: String?) -> Bool {
        guard let brand = brand?.trimmingCharacters(in: .whitespacesAndNewlines) else { return false }
        return brand.uppercased() == "XPENG"
    }

    static func canChooseLocation(_ package: String) -> Bool {
        let pattern = #"^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+$"#
        guard NSPredicate(format: "SELF MATCHES %@", pattern).evaluate(with: package) else { return false }
        if package.hasPrefix("com.xiaopeng.") || package.hasPrefix("com.android.") { return false }
        return package != "com.xp.xpad" && package != "android"
    }

    // MARK: - Commands

    static func shellQuote(_ s: String) -> String {
        "'" + s.replacingOccurrences(of: "'", with: "'\\''") + "'"
    }

    private static func placementCommand(_ action: String, snapshot: Snapshot? = nil) -> String {
        var cmd = "CLASSPATH=\(shellQuote(placementDex)) app_process /system/bin PlacementPolicy "
            + "\(action) \(shellQuote(snapshot?.packageName ?? "")) \(snapshot?.type ?? 0)"
        if let s = snapshot, action == "apply" || action == "finish" {
            cmd += " \(shellQuote(s.original)) \(shellQuote(s.prepared))"
        }
        return cmd
    }

    /// push 两个 dex 并授权（installer.dex 需要 X-Pad 身份可读）。
    static func stage(_ device: AdbDevice, completion: @escaping (Result<Void, Error>) -> Void) {
        guard let pdex = Data(base64Encoded: PlacementDexData.base64),
              let idex = Data(base64Encoded: InstallerDexData.base64) else {
            completion(.failure(AdbError.protocolError("内置安装组件损坏")))
            return
        }
        let tmp = FileManager.default.temporaryDirectory
        let ptmp = tmp.appendingPathComponent("p-\(UUID().uuidString).dex")
        let itmp = tmp.appendingPathComponent("i-\(UUID().uuidString).dex")
        do {
            try pdex.write(to: ptmp)
            try idex.write(to: itmp)
        } catch { completion(.failure(error)); return }

        device.pushFile(from: ptmp, to: placementDex) { r1 in
            try? FileManager.default.removeItem(at: ptmp)
            switch r1 {
            case .failure(let e):
                completion(.failure(e)); return
            case .success: break
            }
            device.pushFile(from: itmp, to: installerDex) { r2 in
                try? FileManager.default.removeItem(at: itmp)
                switch r2 {
                case .failure(let e):
                    completion(.failure(e)); return
                case .success: break
                }
                device.shell("chmod 644 \(placementDex) \(installerDex)") { _ in
                    // 检测 run-as com.xp.xpad 是否可用（X-Pad 可调试才行）
                    device.shell("run-as com.xp.xpad id") { runas in
                        switch runas {
                        case .success(let out) where out.contains("uid="):
                            completion(.success(()))
                        case .success(let out):
                            completion(.failure(AdbError.device(
                                "run-as com.xp.xpad 不可用（X-Pad 非调试模式）：\(AdbDevice.clean(for: out))")))
                        case .failure(let e):
                            completion(.failure(AdbError.device(
                                "run-as com.xp.xpad 不可用（X-Pad 非调试模式）：\(e.localizedDescription)")))
                        }
                    }
                }
            }
        }
    }

    /// 安装前：快照当前配置 → 应用目标位置。
    static func apply(_ device: AdbDevice, package: String, type: Int,
                      completion: @escaping (Result<Snapshot, Error>) -> Void) {
        stage(device) { result in
            switch result {
            case .failure(let e): completion(.failure(e)); return
            case .success: break
            }
            device.shell(placementCommand("snapshot", snapshot: Snapshot(
                packageName: package, type: type, original: "", prepared: ""))) { result in
                switch result {
                case .failure(let e): completion(.failure(e)); return
                case .success(let text):
                    // XpCarCrate 协议：snapshot 输出为裸 JSON
                    let line = text.split(whereSeparator: { $0.isNewline })
                        .reversed().first { $0.contains("\"prepared\"") }
                        .map(String.init) ?? ""
                    guard let snap = Snapshot(json: line) else {
                        completion(.failure(AdbError.device("读取安装位置快照失败：\(AdbDevice.clean(for: text))")))
                        return
                    }
                    device.shell(placementCommand("apply", snapshot: snap)) { applyResult in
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

    /// 安装后：finish（装上则保留，取消则恢复）。
    static func finish(_ device: AdbDevice, snapshot: Snapshot,
                       completion: @escaping (Result<String, Error>) -> Void) {
        device.shell(placementCommand("finish", snapshot: snapshot)) { finishResult in
            switch finishResult {
            case .failure(let e): completion(.failure(e)); return
            case .success(let out):
                let installed = out.contains("PLACEMENT_RETAINED_INSTALLED")
                let restored = out.contains("PLACEMENT_RESTORED")
                    || out.contains("PLACEMENT_NEUTRALIZED_RECORD_REMAINS")
                guard installed || restored else {
                    completion(.failure(AdbError.device("安装位置收尾失败：\(AdbDevice.clean(for: out))")))
                    return
                }
                if installed {
                    device.shell(placementCommand("verify", snapshot: snapshot)) { verifyResult in
                        switch verifyResult {
                        case .success(let v) where v.contains("PLACEMENT_VERIFIED"):
                            completion(.success("已安装到\(snapshot.type == 0 ? "桌面" : "X-Pad")"))
                        case .success(let v):
                            completion(.success("安装完成（分类核验：\(AdbDevice.clean(for: v))）"))
                        case .failure(let e): completion(.failure(e))
                        }
                    }
                } else {
                    completion(.failure(AdbError.device("应用未在 X-Pad 空间安装成功，位置已恢复原配置")))
                }
            }
        }
    }
}
