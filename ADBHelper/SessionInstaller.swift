import Foundation

/// X-Pad 静默安装（XpCarCrate 方案）：
///   CLASSPATH=<installer.dex> run-as com.xp.xpad app_process /system/bin CarSessionInstaller ...
/// 以 com.xp.xpad 应用身份创建 PackageInstaller session，setRequireUserAction 关闭确认。
/// 前提：com.xp.xpad 可调试（run-as 可用）。
enum SessionInstaller {
    static let dexRemote = InstallPlacement.installerDex

    struct State: Decodable {
        let phase: String?
        let packageName: String?
        let versionName: String?
        let versionCode: Int?
        let sessionID: Int?
        let status: Int?
        let message: String?
    }

    /// push installer.dex（幂等，一次会话只推一次）并授权。
    static func ensureDex(_ device: AdbDevice, completion: @escaping (Result<Void, Error>) -> Void) {
        guard let dex = Data(base64Encoded: InstallerDexData.base64) else {
            completion(.failure(AdbError.protocolError("内置安装组件损坏")))
            return
        }
        let temp = FileManager.default.temporaryDirectory
            .appendingPathComponent("i-\(UUID().uuidString).dex")
        do { try dex.write(to: temp) } catch {
            completion(.failure(error)); return
        }
        device.pushFile(from: temp, to: dexRemote) { result in
            try? FileManager.default.removeItem(at: temp)
            switch result {
            case .failure(let e): completion(.failure(e)); return
            case .success:
                device.shell("chmod 644 \(dexRemote)") { _ in
                    device.shell("run-as com.xp.xpad appops set com.xp.xpad REQUEST_INSTALL_PACKAGES allow") { _ in
                        completion(.success(()))
                    }
                }
            }
        }
    }

    /// 检测 run-as com.xp.xpad 是否可用。
    static func runAsAvailable(_ device: AdbDevice, completion: @escaping (Result<Void, Error>) -> Void) {
        device.shell("run-as com.xp.xpad id", timeout: 10) { result in
            switch result {
            case .success(let out) where out.contains("uid="):
                completion(.success(()))
            case .success(let out):
                completion(.failure(AdbError.device("run-as 不可用（X-Pad 非调试模式）：\(AdbDevice.clean(for: out))")))
            case .failure(let e):
                completion(.failure(AdbError.device("run-as 不可用（X-Pad 非调试模式）：\(e.localizedDescription)")))
            }
        }
    }

    /// 读 state.json（短时间内重试，app_process 返回后即应存在）。
    private static func readState(_ device: AdbDevice, dir: String,
                                  completion: @escaping (Result<State, AdbError>) -> Void) {
        var attempts = 0
        func tick() {
            device.shell("cat \(dir)/state.json 2>/dev/null || echo __NONE__", timeout: 10) { result in
                var text = ""
                if case .success(let out) = result { text = out }
                if !text.contains("__NONE__"), text.contains("{"),
                   let data = text.data(using: .utf8),
                   let state = try? JSONDecoder().decode(State.self, from: data) {
                    completion(.success(state))
                    return
                }
                attempts += 1
                if attempts >= 4 { // 约 2 秒
                    let detail = text.contains("__NONE__") ? "未产生状态文件" : AdbDevice.clean(for: text)
                    completion(.failure(.protocolError(detail)))
                } else {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { tick() }
                }
            }
        }
        tick()
    }

    /// 以 X-Pad 身份运行 installer.dex。
    private static func runInstaller(_ device: AdbDevice, action: String, dir: String,
                                     apk: String?, mode: String?,
                                     timeout: Double,
                                     completion: @escaping (Result<State, AdbError>) -> Void) {
        var cmd = "CLASSPATH=\(AdbDevice.shellQuote(dexRemote)) run-as com.xp.xpad "
            + "/system/bin/app_process /system/bin CarSessionInstaller "
            + action + " " + AdbDevice.shellQuote(dir)
        if let apk = apk {
            cmd += " " + AdbDevice.shellQuote(apk) + " " + (mode ?? "update")
        }
        device.shell(cmd, timeout: timeout) { runResult in
            switch runResult {
            case .failure(let e):
                completion(.failure(.device("命令执行失败：\(e.localizedDescription)")))
            case .success(let out):
                // inspect/install 失败时 stderr 会混入输出；先读 state，没有再判输出
                readState(device, dir: dir) { stateResult in
                    switch stateResult {
                    case .success(let state):
                        completion(.success(state))
                    case .failure(let detail):
                        let cleaned = AdbDevice.clean(for: out)
                        if cleaned.isEmpty {
                            completion(.failure(.protocolError(detail.localizedDescription)))
                        } else if cleaned.contains("run-as:") || cleaned.contains("not debuggable")
                                    || cleaned.contains("ClassNotFound") || cleaned.contains("Error") {
                            completion(.failure(.device(cleaned)))
                        } else {
                            completion(.failure(.device("\(detail.localizedDescription)；输出：\(cleaned)")))
                        }
                    }
                }
            }
        }
    }

    /// 设备端解析 APK 包名（PackageParser.parseApkLite）。
    static func inspect(_ device: AdbDevice, apkPath: String,
                        completion: @escaping (Result<String, Error>) -> Void) {
        ensureDex(device) { dexResult in
            switch dexResult {
            case .failure(let e): completion(.failure(e)); return
            case .success: break
            }
            let dir = "/data/local/tmp/adbhelper-inspect-\(UUID().uuidString)"
            device.shell("mkdir -p \(dir) && chmod 700 \(dir)") { _ in
                runInstaller(device, action: "inspect", dir: dir, apk: apkPath, mode: "new",
                             timeout: 60) { result in
                    device.shell("rm -rf \(dir)") { _ in
                        switch result {
                        case .failure(let e): completion(.failure(e))
                        case .success(let state):
                            guard let name = state.packageName, !name.isEmpty else {
                                completion(.failure(AdbError.device(
                                    "设备端未能解析包名：\(state.message ?? "无信息")")))
                                return
                            }
                            completion(.success(name))
                        }
                    }
                }
            }
        }
    }

    /// 静默安装到 X-Pad 空间。isNew=true 要求包未安装。
    static func install(_ device: AdbDevice, apkPath: String, isNew: Bool,
                        progress: ((Double) -> Void)? = nil,
                        completion: @escaping (Result<String, Error>) -> Void) {
        ensureDex(device) { dexResult in
            switch dexResult {
            case .failure(let e): completion(.failure(e)); return
            case .success: break
            }
            let dir = "/data/local/tmp/adbhelper-install-\(UUID().uuidString)"
            device.shell("mkdir -p \(dir) && chmod 700 \(dir)") { _ in
                progress?(0.15)
                runInstaller(device, action: "install", dir: dir, apk: apkPath,
                             mode: isNew ? "new" : "update", timeout: 600) { result in
                    progress?(0.9)
                    device.shell("rm -rf \(dir)") { _ in
                        switch result {
                        case .failure(let e): completion(.failure(e))
                        case .success(let state):
                            // PackageInstaller 约定 status -1 = SUCCESS
                            if let status = state.status, status == -1 {
                                progress?(1)
                                completion(.success(state.message?.isEmpty == false ? state.message! : "安装成功"))
                            } else {
                                let code = state.status ?? -999
                                completion(.failure(AdbError.device(
                                    "安装失败（\(code)）：\(state.message ?? "未知错误")")))
                            }
                        }
                    }
                }
            }
        }
    }
}
