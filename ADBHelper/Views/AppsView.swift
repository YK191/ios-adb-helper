import SwiftUI
import UniformTypeIdentifiers

struct AppsView: View {
    @EnvironmentObject var model: DeviceViewModel
    @State private var apps: [AppInfo] = []
    @State private var filter = ""
    @State private var showSystem = false
    @State private var selected: AppInfo?
    @State private var showImporter = false
    @State private var showInstallTip = false
    @State private var isLoading = false
    @State private var hasLoaded = false
    @State private var loadToken = 0
    @State private var installProgress: Double? = nil
    /// 待安装的 APK 与解析出的包名（小鹏首次安装时才需要选位置）
    @State private var pendingInstall: (remote: String, package: String, scoped: Bool)?
    @State private var showLocationPicker = false
    @State private var needsScoped = false

    private var filtered: [AppInfo] {
        let query = filter.trimmingCharacters(in: .whitespaces).lowercased()
        guard !query.isEmpty else { return apps }
        return apps.filter { $0.packageName.lowercased().contains(query) }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 12) {
                Picker("类型", selection: $showSystem) {
                    Text("用户应用").tag(false)
                    Text("系统应用").tag(true)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .onChange(of: showSystem) { _ in load() }

                ZStack {
                    AppTheme.canvas.ignoresSafeArea()
                    if filtered.isEmpty {
                        EmptyStateView(
                            systemImage: isLoading ? "hourglass" : "square.stack.3d.down.right",
                            title: isLoading ? "正在读取应用…" : (filter.isEmpty ? "暂无应用列表" : "没有匹配的应用"),
                            message: isLoading ? "正在通过 ADB 获取已安装包" : "点击右上角刷新按钮重新读取"
                        )
                    } else {
                        List(filtered) { app in
                            Button { selected = app } label: {
                                appRow(app)
                            }
                            .buttonStyle(.plain)
                            .listRowBackground(AppTheme.card)
                            .listRowSeparatorTint(AppTheme.border)
                        }
                        .listStyle(.insetGrouped)
                        .scrollContentBackground(.hidden)
                    }
                }
            }
            .navigationTitle("应用管理")
            .navigationBarTitleDisplayMode(.large)
            .searchable(text: $filter, prompt: "搜索包名")
            .tint(AppTheme.mint)
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button {
                        load() // 手动刷新：即使已加载过也重新读取
                    } label: {
                        Label("刷新", systemImage: "arrow.clockwise")
                    }
                    .disabled(isLoading)
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button {
                        showInstallTip = true
                    } label: {
                        Label("安装", systemImage: "square.and.arrow.down")
                    }
                    .disabled(installProgress != nil)
                }
            }
            // 只在首次出现时加载；切换 tab 回来用缓存，不再重跑 ADB 命令。
            .task {
                guard !hasLoaded else { return }
                hasLoaded = true
                load()
            }
            .confirmationDialog(
                Text(selected?.packageName ?? ""),
                isPresented: Binding(
                    get: { selected != nil },
                    set: { if !$0 { selected = nil } }
                )
            ) {
                Button("启动", systemImage: "play.fill") { act("launch") }
                Button("强行停止", systemImage: "stop.fill") { act("stop") }
                Button("冻结 / 停用", systemImage: "snowflake") { act("freeze") }
                Button("解冻 / 启用", systemImage: "sun.max") { act("unfreeze") }
                Button("清除数据", systemImage: "trash") { act("clear") }
                Button("卸载", systemImage: "square.and.arrow.up", role: .destructive) { act("uninstall") }
                Button("取消", role: .cancel) {}
            }
            .alert("安装 APK", isPresented: $showInstallTip) {
                Button("取消", role: .cancel) {}
                Button("选择文件") { showImporter = true }
            } message: {
                Text("会打开系统文件选择器，点一下 .apk 文件就会自动选中返回，然后开始安装（不需要先连接设备）。如果列表里没有文件，请先在「文件」App 里把 APK 存到「我的 iPhone」中。")
            }
            .sheet(isPresented: $showImporter) {
                DocumentPicker { url in
                    showImporter = false
                    model.notify("已选择 \(url.lastPathComponent)")
                    // 文件 App 选来的 URL 必须先取得安全访问权限，否则读不到 APK 内容
                    let scoped = url.startAccessingSecurityScopedResource()
                    DispatchQueue.main.async {
                        handlePickedAPK(url, scoped: scoped)
                    }
                }
            }
            .confirmationDialog("选择安装位置", isPresented: $showLocationPicker) {
                Button("X-Pad（默认位置）") { startInstall(appType: 8) }
                Button("车机桌面") { startInstall(appType: 0) }
                Button("取消", role: .cancel) { pendingInstall = nil }
            } message: {
                Text("首次安装「\(pendingInstall?.package ?? "")」选择位置。选好后需在车机上确认安装。覆盖安装不会改变已有位置。")
            }
            .overlay {
                if let progress = installProgress {
                    ZStack {
                        Color.black.opacity(0.45).ignoresSafeArea()
                        VStack(spacing: 14) {
                            ProgressView(value: progress)
                                .progressViewStyle(.linear)
                                .frame(width: 220)
                            Text(progress < 0.9 ? "正在传输安装文件… \(Int(progress / 0.9 * 100))%" : "正在安装应用…")
                                .font(.caption)
                                .foregroundStyle(.white)
                        }
                        .padding(24)
                        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    }
                }
            }
        }
    }

    private static let iconPalettes: [(UInt32, UInt32)] = [
        (0x4F8DF7, 0x36C9C0), (0xF2994A, 0xF2C94C), (0x9B6BEA, 0xE76DD0),
        (0x2FBF71, 0x8BD450), (0xE5534B, 0xF28B5D), (0x3AA7F2, 0x5B6EE8),
        (0x00A8A8, 0x3FD0C9), (0xB6794E, 0xE0A76B), (0x706FD3, 0x9799EE),
        (0xEB5757, 0xF7696B), (0x27A0A6, 0x6FD3C7), (0xC2569D, 0xF08BBE),
    ]

    /// Stable hash (djb2) so the same package always gets the same colors.
    private func appColors(for package: String) -> (Color, Color) {
        var hash: UInt64 = 5381
        for byte in package.utf8 {
            hash = ((hash << 5) &+ hash) &+ UInt64(byte)
        }
        let pair = Self.iconPalettes[Int(hash % UInt64(Self.iconPalettes.count))]
        return (Color(pair.0), Color(pair.1))
    }

    private func appInitial(for package: String) -> String {
        let segments = package.split(separator: ".")
        let last = segments.last.map(String.init) ?? package
        let character = last.first ?? package.first ?? "A"
        return String(character).uppercased()
    }

    private func appRow(_ app: AppInfo) -> some View {
        let colors = appColors(for: app.packageName)
        let initial = appInitial(for: app.packageName)
        return HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 11, style: .continuous)
                    .fill(LinearGradient(
                        colors: [colors.0, colors.1],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    ))
                Text(initial)
                    .font(.headline.weight(.bold))
                    .foregroundStyle(.white)
                    .shadow(color: .black.opacity(0.18), radius: 2, y: 1)
            }
            .frame(width: 38, height: 38)

            Text(app.packageName)
                .font(.footlineWeight())
                .textSelection(.enabled)
                .lineLimit(1)
            Spacer(minLength: 0)
            Image(systemName: "chevron.right")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.tertiary)
        }
        .padding(.vertical, 4)
    }

    private func load() {
        guard model.ensureConnected() else { return }
        // 上一次请求还没回来时不重复发起，避免多条 shell 命令挤在一起。
        guard !isLoading else { return }
        isLoading = true
        loadToken += 1
        let token = loadToken
        model.device.listPackages(system: showSystem) { result in
            DispatchQueue.main.async {
                guard token == self.loadToken else { return } // 丢弃过期结果
                isLoading = false
                switch result {
                case .success(let list):
                    apps = list
                case .failure(let error): model.notify(error.localizedDescription)
                }
            }
        }
    }

    /// 选中 APK：一步 push 到设备并解析包名（只传一次），再决定是否弹位置选择。
    private func handlePickedAPK(_ url: URL, scoped: Bool) {
        guard model.ensureConnected() else {
            if scoped { url.stopAccessingSecurityScopedResource() }
            return
        }
        model.notify("正在准备安装包并识别包名…")
        model.device.prepareApkAndReadPackage(from: url) { [self] result in
            DispatchQueue.main.async {
                switch result {
                case .failure(let error):
                    model.notify("无法识别 APK 包名：\(error.localizedDescription)")
                    if scoped { url.stopAccessingSecurityScopedResource() }
                case .success(let (remote, package)):
                    let brand = self.model.deviceInfo["ro.product.brand"]
                    let isXPeng = InstallPlacement.isXPeng(brand: brand)
                    let alreadyInstalled = self.apps.contains { $0.packageName == package }
                    if isXPeng, !alreadyInstalled, InstallPlacement.canChooseLocation(package) {
                        needsScoped = true
                        pendingInstall = (remote, package, scoped)
                        showLocationPicker = true
                    } else {
                        // 覆盖安装 / 非小鹏：也用车机安装器，但不设置位置
                        performSystemInstall(remote: remote, package: package, snapshot: nil, scoped: scoped)
                    }
                }
            }
        }
    }

    /// 位置选好后：apply 设置位置 → 打开车机安装器 → 等待用户在车机确认 → finish 核验。
    private func startInstall(appType: Int) {
        guard let pending = pendingInstall else { return }
        pendingInstall = nil
        model.notify("正在设置安装位置…")
        InstallPlacement.apply(model.device, package: pending.package, type: appType) { [self] result in
            DispatchQueue.main.async {
                switch result {
                case .failure(let error):
                    model.notify("安装位置设置失败，已取消：\(error.localizedDescription)")
                    self.needsScoped = false
                case .success(let snapshot):
                    self.performSystemInstall(remote: pending.remote, package: pending.package,
                                              snapshot: snapshot, scoped: pending.scoped)
                }
            }
        }
    }

    /// 打开车机系统安装器（XPHelper 方式），轮询安装完成，再 finish 核验位置。
    private func performSystemInstall(remote: String, package: String,
                                      snapshot: InstallPlacement.Snapshot?, scoped: Bool) {
        installProgress = 0
        model.notify("已打开车机安装器，请在车机上确认安装…")
        model.device.openSystemInstaller(apkPath: remote) { [self] result in
            DispatchQueue.main.async {
                switch result {
                case .failure(let error):
                    installProgress = nil
                    model.notify("打开安装器失败：\(error.localizedDescription)")
                    needsScoped = false
                    if let snap = snapshot { InstallPlacement.finish(model.device, snapshot: snap) { _ in } }
                case .success:
                    // 轮询等待用户在车机确认安装完成
                    model.device.waitForPackageInstalled(package) { waitResult in
                        DispatchQueue.main.async {
                            installProgress = nil
                            needsScoped = false
                            switch waitResult {
                            case .failure(let e):
                                model.notify("等待安装结果失败：\(e.localizedDescription)")
                            case .success(let installed):
                                if !installed {
                                    model.notify("未在车机上完成安装，已取消")
                                    if let snap = snapshot {
                                        InstallPlacement.finish(model.device, snapshot: snap) { _ in }
                                    }
                                    return
                                }
                                if let snap = snapshot {
                                    InstallPlacement.finish(model.device, snapshot: snap) { finishResult in
                                        DispatchQueue.main.async {
                                            switch finishResult {
                                            case .success(let msg):
                                                model.notify("安装完成 · \(msg)")
                                            case .failure(let e):
                                                model.notify("安装完成，但位置核验异常：\(e.localizedDescription)")
                                            }
                                            self.load()
                                        }
                                    }
                                } else {
                                    model.notify("安装完成")
                                    self.load()
                                }
                            }
                            _ = scoped // scope 生命周期到此结束
                        }
                    }
                }
            }
        }
    }

    private func act(_ action: String) {
        guard let app = selected else { return }
        selected = nil
        let messages = [
            "launch": "已发送启动命令", "stop": "已强行停止", "uninstall": "已卸载",
            "freeze": "已冻结", "unfreeze": "已解冻", "clear": "已清除数据",
        ]
        model.device.appAction(action, package: app.packageName) { result in
            DispatchQueue.main.async {
                switch result {
                case .success:
                    model.notify(messages[action] ?? "操作完成")
                    if action == "uninstall" { load() }
                case .failure(let error):
                    model.notify(error.localizedDescription)
                }
            }
        }
    }
}

private extension Font {
    static func footlineWeight() -> Font {
        .footnote.weight(.medium)
    }
}
