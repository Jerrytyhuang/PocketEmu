import Foundation
import zlib

/// 可隨機讀取的 ROM 來源。
public protocol RomSource: AnyObject {
    var fileName: String { get }
    var size: Int64 { get }
    /// 讀取 `offset` 起最多 `length` bytes；超出檔尾時回傳較短的陣列。
    func read(offset: Int64, length: Int) -> [UInt8]
    /// 整個檔案的 CRC32（串流計算，不整個讀進記憶體）
    func crc32() -> UInt32
}

public final class FileRomSource: RomSource {
    public let url: URL
    private let handle: FileHandle
    public let size: Int64

    public init(url: URL) throws {
        self.url = url
        handle = try FileHandle(forReadingFrom: url)
        size = Int64(try handle.seekToEnd())
    }

    deinit { try? handle.close() }

    public var fileName: String { url.lastPathComponent }

    public func read(offset: Int64, length: Int) -> [UInt8] {
        guard offset >= 0, offset < size, length > 0 else { return [] }
        let n = Int(min(Int64(length), size - offset))
        do {
            try handle.seek(toOffset: UInt64(offset))
            return [UInt8](try handle.read(upToCount: n) ?? Data())
        } catch { return [] }
    }

    public func crc32() -> UInt32 {
        var crc: uLong = zlib.crc32(0, nil, 0)
        do {
            try handle.seek(toOffset: 0)
            while let chunk = try handle.read(upToCount: 1 << 20), !chunk.isEmpty {
                chunk.withUnsafeBytes { p in
                    crc = zlib.crc32(crc, p.bindMemory(to: Bytef.self).baseAddress, uInt(chunk.count))
                }
            }
        } catch {}
        return UInt32(truncatingIfNeeded: crc)
    }
}

public final class ByteArrayRomSource: RomSource {
    public let fileName: String
    private let data: [UInt8]

    public init(fileName: String, data: [UInt8]) {
        self.fileName = fileName
        self.data = data
    }

    public var size: Int64 { Int64(data.count) }

    public func read(offset: Int64, length: Int) -> [UInt8] {
        guard offset >= 0, offset < Int64(data.count) else { return [] }
        let start = Int(offset)
        return Array(data[start..<min(data.count, start + length)])
    }

    public func crc32() -> UInt32 { Checksums.crc32(data) }
}

public enum Checksums {
    public static func crc32(_ data: [UInt8]) -> UInt32 {
        data.withUnsafeBufferPointer { p in
            UInt32(truncatingIfNeeded: zlib.crc32(zlib.crc32(0, nil, 0), p.baseAddress, uInt(p.count)))
        }
    }

    /// NDS header 使用的 CRC-16（多項式 0xA001 反射、初值 0xFFFF，即 CRC-16/MODBUS）
    public static func crc16Modbus(_ data: [UInt8], from: Int = 0, to: Int? = nil) -> Int {
        var crc = 0xFFFF
        for i in from..<(to ?? data.count) {
            crc ^= Int(data[i])
            for _ in 0..<8 {
                crc = (crc & 1) != 0 ? (crc >> 1) ^ 0xA001 : crc >> 1
            }
        }
        return crc & 0xFFFF
    }
}

extension Array where Element == UInt8 {
    func u8(_ i: Int) -> Int { Int(self[i]) }
    func u16le(_ i: Int) -> Int { u8(i) | (u8(i + 1) << 8) }
    func u32le(_ i: Int) -> Int64 {
        Int64(u8(i)) | (Int64(u8(i + 1)) << 8) | (Int64(u8(i + 2)) << 16) | (Int64(u8(i + 3)) << 24)
    }
    func u64le(_ i: Int) -> UInt64 { UInt64(u32le(i)) | (UInt64(u32le(i + 4)) << 32) }

    /// 讀取 ASCII 欄位，去掉結尾的 0x00 與空白，非可列印字元以 '?' 取代
    func ascii(_ from: Int, _ len: Int) -> String {
        guard from + len <= count else { return "" }
        var s = ""
        for i in from..<(from + len) {
            let c = self[i]
            if c == 0 { break }
            s.append((0x20...0x7E).contains(c) ? Character(UnicodeScalar(c)) : "?")
        }
        return s.trimmingCharacters(in: .whitespaces)
    }
}
