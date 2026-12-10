#!/bin/bash
# 下載 macOS 版 libretro 核心到 mac/Cores/<arch>/（不放進 git，建置 .app 時會複製進去）
# 用法：scripts/fetch-cores.sh [x86_64|arm64]（預設為本機架構）
set -euo pipefail
cd "$(dirname "$0")/.."
ARCH="${1:-$(uname -m)}"
DEST="Cores/$ARCH"
mkdir -p "$DEST"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

fetch() { # <名稱> <網址>
    echo "下載 $1 ($ARCH)…"
    curl -fL --progress-bar -o "$TMP/$1.zip" "$2"
    mkdir -p "$TMP/$1"
    unzip -qq -o "$TMP/$1.zip" -d "$TMP/$1"
    find "$TMP/$1" -name '*.dylib' -exec cp {} "$DEST/" \;
}

BUILDBOT="https://buildbot.libretro.com/nightly/apple/osx/$ARCH/latest"
fetch mgba      "$BUILDBOT/mgba_libretro.dylib.zip"
fetch melondsds "$BUILDBOT/melondsds_libretro.dylib.zip"

date "+%Y-%m-%d" > "$DEST/FETCHED"
ls -la "$DEST"
