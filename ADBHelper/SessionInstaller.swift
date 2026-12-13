import Foundation

/// X-Pad 静默安装（XpCarCrate 方案）：run-as com.xp.xpad + PackageInstaller session，
/// setRequireUserAction 关闭用户确认，全程 ADB 完成。
/// 安装归属由 com.xp.xpad 身份决定（装进 X-Pad 空间）。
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

    /// 前置：dex 已由 InstallPlacement.stage 推好，这里只做 appops 授权。
    static func prepare(_ device: AdbDevice, completion: @escaping (Result<Void, Error>) -> Void) {
        device.shell("run-as com.xp.xpad appops set com.xp.xpad REQUEST_INSTALL_PACKAGES allow") { result in
            switch result {
            case .failure(let e): completion(.failure(e))
            case .success: completion(.success(()))
            }
        }
    }

    /// 轮询 state.json（installer.dex 写出，含最终 status/message）。
    private static func pollState(_ device: AdbDevice, dir: String,
                                  timeout: Double,
                                  progress: ((Double) -> Void)?,
                                  completion: @escaping (Result<State, Error>) -> Void) {
        let deadline = Date().addingTimeInterval(timeout)
        func tick(_ attempts: Int) {
            device.shell("cat \(dir)/state.json 2>/dev/null || echo __NONE__") { result in
                var text = ""
                if case .success(let out) = result { text = out }
                if text.contains("__NONE__") || !text.contains("{") {
                    if Date() > deadline {
                        completion(.failure(AdbError.device("安装超时，未收到安装器状态")))
                    } else if attempts < 200 {
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) { tick(attempts + 1) }
                    } else {
                        completion(.failure(AdbError.device("安装超时")))
                    }
                    return
                }
                guard let data = text.data(using: .utf8),
                      let state = try? JSONDecoder().decode(State.self, from: data) else {
                    completion(.failure(AdbError.device("安装器状态异常：\(AdbDevice.clean(for: text))")))
                    return
                }
                if let phase = state.phase {
                    if phase == "created" { progress?(0.4) }
                    else if phase == "waiting" { progress?(0.7) }
                }
                if state.status != nil {
                    completion(.success(state))
                    return
                }
                if Date() > deadline {
                    completion(.failure(AdbError.device("安装超时，停在阶段 \(state.phase ?? "?")")))
                } else {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) { tick(attempts + 1) }
                }
            }
        }
        tick(0)
    }

    private static func runInstaller(_ device: AdbDevice, action: String, dir: String,
                                     apk: String?, mode: String?, timeout: Double,
                                     progress: ((Double) -> Void)?,
                                     completion: @escaping (Result<State, Error>) -> Void) {
        var cmd = "run-as com.xp.xpad /system/bin/app_process /system/bin CarSessionInstaller "
            + action + " " + AdbDevice.shellQuote(dir)
        if let apk = apk {
            cmd += " " + AdbDevice.shellQuote(apk) + " " + (mode ?? "update")
        }
        prepare(device) { prepResult in
            switch prepResult {
            case .failure(let e): completion(.failure(e)); return
            case .success: break
            }
            // installer.dex 的 commit 是异步的，回调线程写完 state.json 才退出；
            // shell 等待它执行完毕即可，超时则交由 pollState 兜底。
            device.shell(cmd, timeout: timeout) { runResult in
                pollState(device, dir: dir, timeout: 30, progress: progress) { state in
                    device.shell("rm -rf \(dir)") { _ in completion(state) }
                }
            }
        }
    }

    /// 设备端解析 APK 包名（PackageParser.parseApkLite，可靠）。
    static func inspect(_ device: AdbDevice, apkPath: String,
                        completion: @escaping (Result<String, Error>) -> Void) {
        let dir = "/data/local/tmp/adbhelper-inspect-\(UUID().uuidString)"
        device.shell("mkdir -p \(dir) && chmod 700 \(dir)") { _ in
            runInstaller(device, action: "inspect", dir: dir, apk: apkPath, mode: "new",
                         timeout: 60, progress: nil) { result in
                switch result {
                case .failure(let e): completion(.failure(e)); return
                case .success(let state):
                    guard let name = state.packageName, !name.isEmpty else {
                        completion(.failure(AdbError.device("设备端未能解析包名：\(state.message ?? "无信息")")))
                        return
                    }
                    completion(.success(name))
                }
            }
        }
    }

    /// 静默安装到 X-Pad 空间。isNew=true 要求包未安装（XpCarCrate 的 new 语义）。
    static func install(_ device: AdbDevice, apkPath: String, isNew: Bool,
                        progress: ((Double) -> Void)? = nil,
                        completion: @escaping (Result<String, Error>) -> Void) {
        let dir = "/data/local/tmp/adbhelper-install-\(UUID().uuidString)"
        device.shell("mkdir -p \(dir) && chmod 700 \(dir)") { _ in
            runInstaller(device, action: "install", dir: dir, apk: apkPath,
                         mode: isNew ? "new" : "update", timeout: 600,
                         progress: progress) { result in
                switch result {
                case .failure(let e): completion(.failure(e)); return
                case .success(let state):
                    // PackageInstaller 约定：status -1 = SUCCESS
                    if let status = state.status, status == -1 {
                        completion(.success(state.message?.isEmpty == false ? state.message! : "安装成功"))
                    } else {
                        let code = state.status ?? -999
                        completion(.failure(AdbError.device("安装失败（\(code)）：\(state.message ?? "未知错误")")))
                    }
                }
            }
        }
    }
}
