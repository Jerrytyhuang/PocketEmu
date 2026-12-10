import Foundation
import PocketEmuCore

enum CoreBackend { case libretro, externalApp }

/// 3DS 的執行方式：App 內建（軟體渲染，較慢）或外部 Azahar App（Metal / MoltenVK，較快）
enum N3dsMode: String, CaseIterable, Identifiable {
    case builtin, external
    var id: String { rawValue }
    var label: String {
        switch self {
        case .builtin: "App 內建（實驗性：軟體渲染，很慢）"
        case .external: "外部 Azahar App（建議）"
        }
    }
    static var current: N3dsMode {
        get { N3dsMode(rawValue: UserDefaults.standard.string(forKey: "n3dsMode") ?? "") ?? .external }
        set { UserDefaults.standard.set(newValue.rawValue, forKey: "n3dsMode") }
    }
}

/// 對應 Android 版的 CoreRegistry；Mac 用 buildbot 的 macOS 核心（.dylib）
struct CoreDescriptor: Hashable {
    let id: String
    let displayName: String
    let backend: CoreBackend
    let systems: Set<GameSystem>
    /// libretro 核心檔名（放在 PocketEmu.app/Contents/Frameworks）
    let libraryName: String?
    let license: String
    let upstream: String

    static let mgba = CoreDescriptor(
        id: "mgba", displayName: "mGBA", backend: .libretro, systems: [.gb, .gbc, .gba],
        libraryName: "mgba_libretro.dylib", license: "MPL-2.0", upstream: "https://github.com/libretro/mgba"
    )
    static let melondsDS = CoreDescriptor(
        id: "melondsds", displayName: "melonDS DS", backend: .libretro, systems: [.nds],
        libraryName: "melondsds_libretro.dylib", license: "GPL-3.0", upstream: "https://github.com/JesseTG/melonds-ds"
    )
    /// 3DS：外部 Azahar App（macOS 原生版，Metal / MoltenVK）
    static let azahar = CoreDescriptor(
        id: "azahar", displayName: "Azahar（外部）", backend: .externalApp, systems: [.n3ds],
        libraryName: nil, license: "GPL-2.0-or-later", upstream: "https://github.com/azahar-emu/azahar"
    )

    /// 3DS：內建 Azahar libretro 核心（軟體渲染；macOS 的 OpenGL 只到 4.1，Azahar 需要 4.3）
    static let azaharBuiltin = CoreDescriptor(
        id: "azahar-libretro", displayName: "Azahar（內建）", backend: .libretro, systems: [.n3ds],
        libraryName: "azahar_libretro.dylib", license: "GPL-2.0-or-later", upstream: "https://github.com/azahar-emu/azahar"
    )

    static let all = [mgba, melondsDS, azaharBuiltin, azahar]

    static func core(for system: GameSystem) -> CoreDescriptor {
        if system == .n3ds {
            return N3dsMode.current == .builtin && azaharBuiltin.libraryURL != nil ? azaharBuiltin : azahar
        }
        return all.first { $0.systems.contains(system) }!
    }

    /// 找核心檔案：App 內的 Frameworks → 開發時的 mac/Cores/<arch>
    var libraryURL: URL? {
        guard let name = libraryName else { return nil }
        let fm = FileManager.default
        var candidates: [URL] = []
        if let fw = Bundle.main.privateFrameworksURL { candidates.append(fw.appendingPathComponent(name)) }
        if let env = ProcessInfo.processInfo.environment["POCKETEMU_CORES"] {
            candidates.append(URL(fileURLWithPath: env).appendingPathComponent(name))
        }
        // swift run：執行檔在 mac/.build/<config>/，往上找 Cores/<arch>
        var dir = URL(fileURLWithPath: CommandLine.arguments[0]).resolvingSymlinksInPath().deletingLastPathComponent()
        for _ in 0..<5 {
            candidates.append(dir.appendingPathComponent("Cores/\(Self.arch)/\(name)"))
            dir.deleteLastPathComponent()
        }
        return candidates.first { fm.fileExists(atPath: $0.path) }
    }

    static var arch: String {
        #if arch(arm64)
        "arm64"
        #else
        "x86_64"
        #endif
    }
}
