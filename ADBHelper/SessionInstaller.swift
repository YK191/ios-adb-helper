import Foundation

/// 小鹏 X-Pad 静默安装（移植自 XpCarCrate）。
///
/// 与 `pm install` 不同，这种方式以 com.xp.xpad 应用身份运行 PackageInstaller
/// session，setRequireUserAction=false，全程 ADB 完成、不需要在车机点确认。
/// 安装位置由先前的 xpPackageInfo.appType 决定。
enum SessionInstaller {
    static let dexRemote = "/data/local/tmp/adbhelper-installer.dex"

    /// installer.dex 写出的状态文件
    struct State: Decodable {
        let phase: String?
        let packageName: String?
        let versionName: String?
        let versionCode: Int?
        let sessionID: Int?
        let status: Int?
        let message: String?
    }

    /// 准备 dex 与授权：push installer.dex、chmod、appops 授予安装权限。
    static func prepare(_ device: AdbDevice, completion: @escaping (Result<Void, Error>) -> Void) {
        guard let dex = Data(base64Encoded: InstallerDexData.base64) else {
            completion(.failure(AdbError.protocolError("内置安装组件损坏")))
            return
        }
        let temp = FileManager.default.temporaryDirectory
            .appendingPathComponent("adbhelper-installer-\(UUID().uuidString).dex")
        do { try dex.write(to: temp) } catch {
            completion(.failure(error)); return
        }
        device.pushFile(from: temp, to: dexRemote) { result in
            try? FileManager.default.removeItem(at: temp)
            switch result {
            case .failure(let e): completion(.failure(e)); return
            case .success:
                // 以 X-Pad 身份授予「安装未知应用」权限（等价 XpCarCrate 的 appops 步骤）
                let cmd = "run-as com.xp.xpad appops set com.xp.xpad REQUEST_INSTALL_PACKAGES allow"
                device.shell(cmd) { auth in
                    switch auth {
                    case .failure(let e): completion(.failure(e))
                    case .success:
                        device.shell("chmod 644 \(dexRemote)") { _ in completion(.success(())) }
                    }
                }
            }
        }
    }

    /// 用 installer.dex 的 inspect 动作在设备端解析 APK 包名（PackageParser，最可靠）。
    static func inspect(_ device: AdbDevice, apkPath: String,
                        completion: @escaping (Result<String, Error>) -> Void) {
        prepare(device) { result in
            switch result {
            case .failure(let e): completion(.failure(e)); return
            case .success: break
            }
            let dir = "/data/local/tmp/adbhelper-inspect-\(UUID().uuidString)"
            device.shell("mkdir -p \(dir) && chmod 700 \(dir)") { _ in
                let cmd = "run-as com.xp.xpad /system/bin/app_process /system/bin "
                    + "CarSessionInstaller inspect \(AdbDevice.shellQuote(dir)) "
                    + "\(AdbDevice.shellQuote(apkPath)) new"
                device.shell(cmd) { _ in
                    // app_process 返回时 state.json 已写好，但轮询几次更稳
                    var attempts = 0
                    func readState() {
                        device.shell("cat \(dir)/state.json 2>/dev/null") { stateResult in
                            var parsed: String?
                            if case .success(let text) = stateResult,
                               let data = text.data(using: .utf8),
                               let state = try? JSONDecoder().decode(State.self, from: data),
                               let name = state.packageName, !name.isEmpty {
                                parsed = name
                            }
                            if let name = parsed {
                                device.shell("rm -rf \(dir)") { _ in completion(.success(name)) }
                                return
                            }
                            attempts += 1
                            if attempts >= 8 {
                                let detail: String
                                if case .success(let t) = stateResult { detail = AdbDevice.clean(for: t) }
                                else { detail = "无状态输出" }
                                device.shell("rm -rf \(dir)") { _ in
                                    completion(.failure(AdbError.device("设备端解析包名失败：\(detail)")))
                                }
                                return
                            }
                            DispatchQueue.main.asyncAfter(deadline: .now() + 0.4, execute: readState)
                        }
                    }
                    readState()
                }
            }
        }
    }

    /// 静默安装：app_process 以 X-Pad 身份运行 installer.dex，轮询 state.json 直到完成。
    /// - Parameters:
    ///   - apkPath: 车机上的 APK 路径
    ///   - isNew: true=首次安装（要求包名未安装），false=覆盖更新
    static func install(_ device: AdbDevice, apkPath: String, isNew: Bool,
                        progress: ((Double) -> Void)? = nil,
                        completion: @escaping (Result<String, Error>) -> Void) {
        prepare(device) { result in
            switch result {
            case .failure(let e): completion(.failure(e)); return
            case .success: break
            }

            let dir = "/data/local/tmp/adbhelper-install-\(UUID().uuidString)"
            // 让 X-Pad 应用身份能读到 APK：run-as 下复制到它自己的私有目录
            let staged = "/data/data/com.xp.xpad/adbhelper-\(UUID().uuidString).apk"
            let copyCmd = "run-as com.xp.xpad sh -c 'cat \(AdbDevice.shellQuote(apkPath)) > \(AdbDevice.shellQuote(staged)) && chmod 600 \(AdbDevice.shellQuote(staged))' && echo COPIED"
            device.shell(copyCmd) { copyResult in
                let effectiveApk: String
                if case .success(let out) = copyResult, out.contains("COPIED") {
                    effectiveApk = staged
                } else {
                    effectiveApk = apkPath // 回退：尝试直接读
                }
                let setup = "mkdir -p \(dir) && chmod 700 \(dir) && echo OK"
            device.shell(setup) { setupResult in
                switch setupResult {
                case .failure(let e): completion(.failure(e)); return
                case .success(let out) where !out.contains("OK"):
                    completion(.failure(AdbError.device("无法创建安装工作目录"))); return
                case .success: break
                }

                let action = "install"
                let mode = isNew ? "new" : "update"
                let cmd = "run-as com.xp.xpad /system/bin/app_process /system/bin "
                    + "CarSessionInstaller \(action) \(AdbDevice.shellQuote(dir)) "
                    + "\(AdbDevice.shellQuote(effectiveApk)) \(mode)"

                device.shell(cmd) { _ in
                    // installer.dex 写 state.json 后进程返回；轮询它获取最终状态
                    pollState(device, dir: dir, progress: progress) { result in
                        device.shell("rm -rf \(dir); rm -f \(staged)") { _ in completion(result) }
                    }
                }
                }
            }
        }
    }

    /// 轮询 state.json：phase=created/waiting/done，status=-1 表示成功
    private static func pollState(_ device: AdbDevice, dir: String,
                                  progress: ((Double) -> Void)?,
                                  completion: @escaping (Result<String, Error>) -> Void) {
        let deadline = Date().addingTimeInterval(180)
        var lastPhase = ""
        func tick() {
            let cmd = "cat \(dir)/state.json 2>/dev/null || echo __NO_STATE__"
            device.shell(cmd) { result in
                var text = ""
                if case .success(let out) = result { text = out }
                if text.contains("__NO_STATE__") || text.isEmpty {
                    if Date() > deadline {
                        completion(.failure(AdbError.device("安装超时，未收到安装器状态")))
                    } else {
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.8, execute: tick)
                    }
                    return
                }
                guard let data = text.data(using: .utf8),
                      let state = try? JSONDecoder().decode(State.self, from: data) else {
                    completion(.failure(AdbError.device("安装器状态解析失败：\(AdbDevice.clean(for: text))")))
                    return
                }
                let phase = state.phase ?? ""
                if phase != lastPhase {
                    lastPhase = phase
                    if phase == "created" { progress?(0.5) }
                    else if phase == "waiting" { progress?(0.75) }
                }
                // status: -1 = SUCCESS（Android PackageInstaller 标准值），>=0 为失败码
                if let status = state.status {
                    if status == -1 {
                        progress?(1)
                        completion(.success(state.message?.isEmpty == false ? state.message! : "安装完成"))
                    } else {
                        let msg = state.message ?? "未知错误"
                        completion(.failure(AdbError.device("安装失败（\(status)）：\(msg)")))
                    }
                    return
                }
                if Date() > deadline {
                    completion(.failure(AdbError.device("安装超时，最后状态：\(phase)")))
                } else {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.8, execute: tick)
                }
            }
        }
        tick()
    }
}
