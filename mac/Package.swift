// swift-tools-version:6.0
import PackageDescription

let package = Package(
    name: "PocketEmu",
    platforms: [.macOS(.v14)],
    products: [
        .executable(name: "PocketEmu", targets: ["PocketEmu"]),
    ],
    targets: [
        // libretro.h 與變長參數 log callback 的 C 墊片
        .target(name: "CLibretro"),
        // 純 Swift 邏輯（不依賴 AppKit），對應 Android 版的 core/ 模組
        .target(name: "PocketEmuCore"),
        // macOS App（SwiftUI + AppKit）
        .executableTarget(name: "PocketEmu", dependencies: ["PocketEmuCore", "CLibretro"]),
        .testTarget(name: "PocketEmuCoreTests", dependencies: ["PocketEmuCore"]),
    ],
    swiftLanguageModes: [.v5]
)
