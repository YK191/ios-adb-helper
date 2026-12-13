import Foundation

/// X-Pad 静默安装（XpCarCrate 方案）：
///   CLASSPATH=<dex> run-as com.xp.xpad app_process /system/bin CarSessionInstaller ...
///
/// SELinux 要点：X-Pad 应用身份（untrusted_app 域）读 /data/local/tmp（shell_data_file）
/// 会被拒。因此 dex、APK、工作目录、state.json 全部放在
/// /data/user/0/com.xp.xpad/code_cache（X-Pad 私有目录），
/// 文件通过 `cat <远程> | run-as com.xp.xpad sh -c 'cat > <私有路径>'` 管道复制
/// （左侧 cat 以 shell 身份读，右侧以 X-Pad 身份写自己的目录）。
enum SessionInstaller {
    /// X-Pad 私有缓存目录
    static let privateDir = "/data/user/0/com.xp.xpad/code_cache"
    static let privateDex = privateDir + "/adbhelper-installer.dex"

    struct State: Decodable {
        let phase: String?
        let packageName: String?
        let versionName: String?
        let versionCode: Int?
        let sessionID: Int?
        let status: Int?
        let message: String?
    }

    /// 把 /data/local/tmp 的文件通过管道复制进 X-Pad 私有目录。
    static func pipeIntoPrivate(_ device: AdbDevice, remote: String, privatePath: String,
                                completion: @escaping (Result<Void, Error>) -> Void) {
        let cmd = "cat \(AdbDevice.shellQuote(remote)) | run-as com.xp.xpad sh -c "
            + AdbDevice.shellQuote("cat > \(privatePath) && chmod 600 \(privatePath)")
            + " && run-as com.xp.xpad ls -l \(AdbDevice.shellQuote(privatePath))"
        device.shell(cmd, timeout: 120) { result in
            switch result {
            case .failure(let e): completion(.failure(e)); return
            case .success(let out):
                // 校验文件确实出现在 X-Pad 目录里
                guard out.contains(privatePath.components(separatedBy: "/").last ?? "") else {
                    completion(.failure(AdbError.device("复制到 X-Pad 私有目录失败：\(AdbDevice.clean(for: out))")))
                    return
                }
                completion(.success(()))
            }
        }
    }

    /// 准备 dex（推到 /data/local/tmp 再管道进私有目录）+ appops 授权。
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
        device.pushFile(from: temp, to: "/data/local/tmp/adbhelper-installer.dex") { result in
            try? FileManager.default.removeItem(at: temp)
            switch result {
            case .failure(let e): completion(.failure(e)); return
            case .success:
                pipeIntoPrivate(device, remote: "/data/local/tmp/adbhelper-installer.dex",
                                privatePath: privateDex) { pipeResult in
                    switch pipeResult {
                    case .failure(let e): completion(.failure(e)); return
                    case .success:
                        device.shell("run-as com.xp.xpad appops set com.xp.xpad REQUEST_INSTALL_PACKAGES allow") { _ in
                            completion(.success(()))
                        }
                    }
                }
            }
        }
    }

    /// run-as 可用性检测。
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

    /// 读 state.json（X-Pad 身份读自己的文件）。
    private static func readState(_ device: AdbDevice, dir: String,
                                  completion: @escaping (Result<State, AdbError>) -> Void) {
        var attempts = 0
        func tick() {
            device.shell("run-as com.xp.xpad cat \(dir)/state.json 2>/dev/null || echo __NONE__", timeout: 10) { result in
                var text = ""
                if case .success(let out) = result { text = out }
                if !text.contains("__NONE__"), text.contains("{"),
                   let data = text.data(using: .utf8),
                   let state = try? JSONDecoder().decode(State.self, from: data) {
                    completion(.success(state))
                    return
                }
                attempts += 1
                if attempts >= 6 { // 约 3 秒
                    completion(.failure(.protocolError("未产生状态文件")))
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
        var cmd = "CLASSPATH=\(AdbDevice.shellQuote(privateDex)) run-as com.xp.xpad "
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
            // APK 管道复制进 X-Pad 私有目录
            let privateApk = privateDir + "/adbhelper-inspect.apk"
            pipeIntoPrivate(device, remote: apkPath, privatePath: privateApk) { pipeResult in
                switch pipeResult {
                case .failure(let e):
                    completion(.failure(AdbError.device("无法把 APK 复制到 X-Pad 私有目录：\(e.localizedDescription)")))
                    return
                case .success: break
                }
                let dir = privateDir + "/adbhelper-inspect"
                device.shell("run-as com.xp.xpad mkdir -p \(dir)") { _ in
                    runInstaller(device, action: "inspect", dir: dir, apk: privateApk, mode: "new",
                                 timeout: 60) { result in
                        device.shell("run-as com.xp.xpad rm -rf \(dir) \(privateApk)") { _ in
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
            let privateApk = privateDir + "/adbhelper-pending.apk"
            pipeIntoPrivate(device, remote: apkPath, privatePath: privateApk) { pipeResult in
                switch pipeResult {
                case .failure(let e): completion(.failure(e)); return
                case .success:
                    progress?(0.15)
                    let dir = privateDir + "/adbhelper-install"
                    device.shell("run-as com.xp.xpad mkdir -p \(dir)") { _ in
                        runInstaller(device, action: "install", dir: dir, apk: privateApk,
                                     mode: isNew ? "new" : "update", timeout: 600) { result in
                            progress?(0.9)
                            device.shell("run-as com.xp.xpad rm -rf \(dir) \(privateApk)") { _ in
                                switch result {
                                case .failure(let e): completion(.failure(e))
                                case .success(let state):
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
    }
}
