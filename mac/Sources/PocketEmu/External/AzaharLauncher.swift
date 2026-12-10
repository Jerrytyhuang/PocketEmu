import AppKit
import Combine
import os
import PocketEmuCore

private let log = Logger(subsystem: "app.pocketemu.mac", category: "azahar")

/// 3DS 交給 macOS 版 Azahar（與 Android 版的雙軌做法相同）：
/// 偵測已安裝的 Azahar、從 GitHub Releases 下載官方版、帶 ROM 開啟、同步金手指。
@MainActor
final class AzaharLauncher: ObservableObject {
    @Published private(set) var downloading = false
    @Published private(set) var progress = ""

    private static let bundleId = "org.azahar-emu.azahar"
    private static let releasesAPI = "https://api.github.com/repos/azahar-emu/azahar/releases/latest"

    /// Azahar 在 macOS 的使用者資料夾
    static var userDirectory: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Azahar")
    }

    var installedURL: URL? {
        if let u = NSWorkspace.shared.urlForApplication(withBundleIdentifier: Self.bundleId) { return u }
        let candidates = [
            URL(fileURLWithPath: "/Applications/Azahar.app"),
            FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Applications/Azahar.app"),
        ]
        return candidates.first { FileManager.default.fileExists(atPath: $0.path) }
    }

    var isInstalled: Bool { installedURL != nil }

    func launch(rom: URL, identity: GameIdentity, tree: StorageTree, onError: @escaping (String?) -> Void) {
        guard let app = installedURL else {
            let alert = NSAlert()
            alert.messageText = "3DS 遊戲需要 Azahar"
            alert.informativeText = "PocketEmu 會用 Azahar（開源 3DS 模擬器，macOS 原生版）來執行 3DS 遊戲。要從 GitHub 下載官方最新版並安裝到「應用程式」嗎？"
            alert.addButton(withTitle: "下載並安裝")
            alert.addButton(withTitle: "取消")
            if alert.runModal() == .alertFirstButtonReturn {
                Task {
                    do {
                        _ = try await install()
                        launch(rom: rom, identity: identity, tree: tree, onError: onError)
                    } catch {
                        onError("Azahar 安裝失敗：\(error.localizedDescription)")
                    }
                }
            }
            return
        }
        syncCheats(identity: identity, tree: tree)
        let config = NSWorkspace.OpenConfiguration()
        config.arguments = [rom.path]
        config.activates = true
        NSWorkspace.shared.openApplication(at: app, configuration: config) { _, error in
            DispatchQueue.main.async { onError(error.map { "無法開啟 Azahar：\($0.localizedDescription)" }) }
        }
    }

    /// PocketEmu 的 3ds/cheats/<TitleID>.txt → Azahar 的 cheats/（格式相同，都是 Gateway）
    private func syncCheats(identity: GameIdentity, tree: StorageTree) {
        let path = StorageLayout.cheatFile(identity)
        guard let titleId = identity.titleId, let data = try? tree.readBytes(path) else { return }
        let dir = Self.userDirectory.appendingPathComponent("cheats")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try? Data(data).write(to: dir.appendingPathComponent("\(titleId).txt"))
    }

    private struct Release: Decodable {
        let tag_name: String
        let assets: [Asset]
        struct Asset: Decodable { let name: String; let browser_download_url: String }
    }

    /// 下載官方 macOS 版並安裝到 /Applications（沒權限時改用 ~/Applications）
    func install() async throws -> URL {
        downloading = true
        defer { downloading = false; progress = "" }
        progress = "查詢最新版本…"
        var req = URLRequest(url: URL(string: Self.releasesAPI)!)
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        req.setValue("PocketEmu", forHTTPHeaderField: "User-Agent")
        let (data, _) = try await URLSession.shared.data(for: req)
        let release = try JSONDecoder().decode(Release.self, from: data)
        let arch = CoreDescriptor.arch
        // 優先下載本機架構，其次 universal；不要 libretro 版
        let asset = release.assets.first { $0.name.hasPrefix("azahar-macos-\(arch)") && $0.name.hasSuffix(".zip") }
            ?? release.assets.first { $0.name.hasPrefix("azahar-macos-universal") && $0.name.hasSuffix(".zip") }
        guard let asset, let url = URL(string: asset.browser_download_url) else {
            throw NSError(domain: "Azahar", code: 1, userInfo: [NSLocalizedDescriptionKey: "最新版（\(release.tag_name)）沒有 macOS 版本"])
        }
        progress = "下載 Azahar \(release.tag_name)…"
        log.info("下載 \(asset.name, privacy: .public)")
        let (zip, _) = try await URLSession.shared.download(from: url)

        progress = "安裝中…"
        let work = FileManager.default.temporaryDirectory.appendingPathComponent("azahar-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: work) }
        try FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)
        try run("/usr/bin/ditto", ["-x", "-k", zip.path, work.path])
        guard let app = findApp(in: work) else {
            throw NSError(domain: "Azahar", code: 2, userInfo: [NSLocalizedDescriptionKey: "壓縮檔裡找不到 Azahar.app"])
        }
        let fm = FileManager.default
        var targets = [URL(fileURLWithPath: "/Applications")]
        targets.append(fm.homeDirectoryForCurrentUser.appendingPathComponent("Applications"))
        for dir in targets {
            let dest = dir.appendingPathComponent(app.lastPathComponent)
            do {
                try fm.createDirectory(at: dir, withIntermediateDirectories: true)
                if fm.fileExists(atPath: dest.path) { try fm.removeItem(at: dest) }
                try fm.moveItem(at: app, to: dest)
                log.info("Azahar 已安裝到 \(dest.path, privacy: .public)")
                return dest
            } catch {
                continue
            }
        }
        throw NSError(domain: "Azahar", code: 3, userInfo: [NSLocalizedDescriptionKey: "無法寫入「應用程式」資料夾"])
    }

    private func findApp(in dir: URL) -> URL? {
        let e = FileManager.default.enumerator(at: dir, includingPropertiesForKeys: nil)
        while let u = e?.nextObject() as? URL {
            if u.pathExtension == "app" && u.lastPathComponent.lowercased().contains("azahar") { return u }
        }
        return nil
    }

    private func run(_ tool: String, _ args: [String]) throws {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: tool)
        p.arguments = args
        try p.run()
        p.waitUntilExit()
        if p.terminationStatus != 0 {
            throw NSError(domain: "Azahar", code: Int(p.terminationStatus), userInfo: [NSLocalizedDescriptionKey: "解壓縮失敗"])
        }
    }
}
