import Foundation

/// 支援的主機。`datName` 對應 libretro-database 裡 No-Intro DAT 與 cht 目錄的名稱。
public enum GameSystem: String, CaseIterable, Codable, Sendable {
    case gb = "GB"
    case gbc = "GBC"
    case gba = "GBA"
    case nds = "NDS"
    case n3ds = "N3DS"

    public var displayName: String {
        switch self {
        case .gb: "Game Boy"
        case .gbc: "Game Boy Color"
        case .gba: "Game Boy Advance"
        case .nds: "Nintendo DS"
        case .n3ds: "Nintendo 3DS"
        }
    }

    public var extensions: Set<String> {
        switch self {
        case .gb: ["gb"]
        case .gbc: ["gbc"]
        case .gba: ["gba"]
        case .nds: ["nds"]
        case .n3ds: ["3ds", "cci", "cxi", "app", "3dsx"]
        }
    }

    public var datName: String {
        switch self {
        case .gb: "Nintendo - Game Boy"
        case .gbc: "Nintendo - Game Boy Color"
        case .gba: "Nintendo - Game Boy Advance"
        case .nds: "Nintendo - Nintendo DS"
        case .n3ds: "Nintendo - Nintendo 3DS"
        }
    }

    /// 存檔資料夾名稱，例如 saves/gba/（與 Android 版相同）
    public var folderName: String { rawValue.lowercased() }

    public static let allExtensions: Set<String> = Set(allCases.flatMap(\.extensions))

    public static func fromExtension(_ ext: String) -> GameSystem? {
        var e = ext.lowercased()
        if e.hasPrefix(".") { e.removeFirst() }
        return allCases.first { $0.extensions.contains(e) }
    }

    public static func fromFileName(_ name: String) -> GameSystem? {
        guard let dot = name.lastIndex(of: "."), dot != name.index(before: name.endIndex) else { return nil }
        return fromExtension(String(name[name.index(after: dot)...]))
    }
}
