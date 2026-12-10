#!/bin/bash
# 建置 PocketEmu.app（release），輸出到 mac/dist/PocketEmu.app
# 用法：scripts/build-app.sh [--native] [--install]
#   預設建置 Universal（arm64 + x86_64，需要完整的 Xcode）；--native 只建本機架構
#   --install 會複製到 /Applications
set -euo pipefail
cd "$(dirname "$0")/.."
VERSION="$(git describe --tags --always 2>/dev/null || echo dev)"

UNIVERSAL=1; INSTALL=0
for a in "$@"; do
    case "$a" in
        --native) UNIVERSAL=0 ;;
        --install) INSTALL=1 ;;
        *) echo "未知參數：$a"; exit 2 ;;
    esac
done
if [ $UNIVERSAL = 1 ] && ! xcodebuild -version >/dev/null 2>&1; then
    echo "找不到完整的 Xcode，改建本機架構（Universal 需要 Xcode）"
    UNIVERSAL=0
fi
if [ $UNIVERSAL = 1 ]; then ARCHS=(arm64 x86_64); else ARCHS=("$(uname -m)"); fi

for A in "${ARCHS[@]}"; do
    [ -f "Cores/$A/mgba_libretro.dylib" ] && [ -f "Cores/$A/azahar_libretro.dylib" ] || scripts/fetch-cores.sh "$A"
done

echo "編譯（release，${ARCHS[*]}）…"
ARCH_FLAGS=(); for A in "${ARCHS[@]}"; do ARCH_FLAGS+=(--arch "$A"); done
swift build -c release --product PocketEmu "${ARCH_FLAGS[@]}"
BIN="$(swift build -c release "${ARCH_FLAGS[@]}" --show-bin-path)/PocketEmu"

APP="dist/PocketEmu.app"
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Frameworks" "$APP/Contents/Resources"
cp "$BIN" "$APP/Contents/MacOS/PocketEmu"
for f in Cores/"${ARCHS[0]}"/*.dylib; do
    name="$(basename "$f")"
    srcs=(); for A in "${ARCHS[@]}"; do srcs+=("Cores/$A/$name"); done
    lipo -create "${srcs[@]}" -output "$APP/Contents/Frameworks/$name"
done
cp ../LICENSE "$APP/Contents/Resources/LICENSE.txt"
cp CORES.txt "$APP/Contents/Resources/CORES.txt"
[ -f Resources/AppIcon.icns ] && cp Resources/AppIcon.icns "$APP/Contents/Resources/"

cat > "$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleName</key><string>PocketEmu</string>
    <key>CFBundleDisplayName</key><string>PocketEmu</string>
    <key>CFBundleIdentifier</key><string>app.pocketemu.mac</string>
    <key>CFBundleExecutable</key><string>PocketEmu</string>
    <key>CFBundlePackageType</key><string>APPL</string>
    <key>CFBundleShortVersionString</key><string>0.1.0</string>
    <key>CFBundleVersion</key><string>${VERSION}</string>
    <key>CFBundleIconFile</key><string>AppIcon</string>
    <key>CFBundleDevelopmentRegion</key><string>zh_TW</string>
    <key>LSMinimumSystemVersion</key><string>14.0</string>
    <key>LSApplicationCategoryType</key><string>public.app-category.games</string>
    <key>NSHighResolutionCapable</key><true/>
    <key>NSSupportsAutomaticGraphicsSwitching</key><true/>
    <key>CFBundleDocumentTypes</key>
    <array>
        <dict>
            <key>CFBundleTypeName</key><string>Game ROM</string>
            <key>CFBundleTypeRole</key><string>Viewer</string>
            <key>LSHandlerRank</key><string>Alternate</string>
            <key>CFBundleTypeExtensions</key>
            <array>
                <string>gb</string><string>gbc</string><string>gba</string><string>nds</string>
                <string>3ds</string><string>cci</string><string>cxi</string><string>3dsx</string>
            </array>
        </dict>
    </array>
</dict>
</plist>
PLIST

echo "簽章（ad-hoc）…"
codesign --force --sign - "$APP"/Contents/Frameworks/*.dylib
codesign --force --sign - "$APP"
codesign --verify --verbose=1 "$APP"
lipo -info "$APP/Contents/MacOS/PocketEmu" "$APP"/Contents/Frameworks/*.dylib
echo "完成：$PWD/$APP"

if [ $INSTALL = 1 ]; then
    rm -rf /Applications/PocketEmu.app
    cp -R "$APP" /Applications/
    echo "已安裝到 /Applications/PocketEmu.app"
fi
