import Foundation

/// 抽象化網路存取，讓金手指搜尋的邏輯可以離線測試
public protocol HttpClient: Sendable {
    func getText(_ url: String) async throws -> String
}

public struct HttpError: Error, LocalizedError {
    public let status: Int
    public let url: String
    public var errorDescription: String? { "HTTP \(status)：\(url)" }
}

public struct URLSessionHttpClient: HttpClient {
    public init() {}

    public func getText(_ url: String) async throws -> String {
        var req = URLRequest(url: URL(string: url)!, timeoutInterval: 20)
        req.setValue("PocketEmu", forHTTPHeaderField: "User-Agent")
        if url.hasPrefix("https://api.github.com/") { req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept") }
        let (data, resp) = try await URLSession.shared.data(for: req)
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else { throw HttpError(status: status, url: url) }
        return String(decoding: data, as: UTF8.self)
    }
}

/// 給 GitHub raw / API 用的路徑編碼（空白、括號、逗號等）
public func encodePath(_ path: String) -> String {
    var allowed = CharacterSet.alphanumerics
    allowed.insert(charactersIn: "-._~")
    return path.split(separator: "/", omittingEmptySubsequences: false)
        .map { $0.addingPercentEncoding(withAllowedCharacters: allowed) ?? String($0) }
        .joined(separator: "/")
}

/// 一個可下載的金手指檔候選
public struct CheatCandidate: Hashable, Sendable, Identifiable {
    public var id: String { url }
    public let displayName: String
    public let url: String
    public let format: CheatFormat
    /// 0–100，越高越可能是同一遊戲同一版本
    public let score: Int
}

/// 索引快取（Mac 上存到 ~/Library/Caches/PocketEmu，7 天更新一次）
public protocol CheatIndexCache: AnyObject, Sendable {
    func dat(_ system: GameSystem) -> DatIndex?
    func putDat(_ system: GameSystem, text: String)
    func fileList(_ key: String) -> [String]?
    func putFileList(_ key: String, _ list: [String])
}

public final class InMemoryCheatIndexCache: CheatIndexCache, @unchecked Sendable {
    private var dats: [GameSystem: DatIndex] = [:]
    private var lists: [String: [String]] = [:]
    private let lock = NSLock()
    public init() {}
    public func dat(_ system: GameSystem) -> DatIndex? { lock.withLock { dats[system] } }
    public func putDat(_ system: GameSystem, text: String) { let d = DatIndex.parse(text); lock.withLock { dats[system] = d } }
    public func fileList(_ key: String) -> [String]? { lock.withLock { lists[key] } }
    public func putFileList(_ key: String, _ list: [String]) { lock.withLock { lists[key] = list } }
}

/// 存在磁碟的快取：DAT 原文與檔案清單，超過 `maxAge` 視為過期
public final class DiskCheatIndexCache: CheatIndexCache, @unchecked Sendable {
    private let dir: URL
    private let maxAge: TimeInterval
    private let memory = InMemoryCheatIndexCache()

    public init(dir: URL, maxAge: TimeInterval = 7 * 24 * 3600) {
        self.dir = dir
        self.maxAge = maxAge
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    private func file(_ key: String) -> URL { dir.appendingPathComponent(GameIdentity.sanitize(key)) }

    private func fresh(_ u: URL) -> Data? {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: u.path),
              let date = attrs[.modificationDate] as? Date, Date().timeIntervalSince(date) < maxAge else { return nil }
        return try? Data(contentsOf: u)
    }

    public func dat(_ system: GameSystem) -> DatIndex? {
        if let d = memory.dat(system) { return d }
        guard let data = fresh(file("dat-\(system.rawValue).dat")) else { return nil }
        memory.putDat(system, text: String(decoding: data, as: UTF8.self))
        return memory.dat(system)
    }

    public func putDat(_ system: GameSystem, text: String) {
        try? Data(text.utf8).write(to: file("dat-\(system.rawValue).dat"))
        memory.putDat(system, text: text)
    }

    public func fileList(_ key: String) -> [String]? {
        if let l = memory.fileList(key) { return l }
        guard let data = fresh(file("list-\(key).json")), let l = try? JSONDecoder().decode([String].self, from: data) else { return nil }
        memory.putFileList(key, l)
        return l
    }

    public func putFileList(_ key: String, _ list: [String]) {
        try? JSONEncoder().encode(list).write(to: file("list-\(key).json"))
        memory.putFileList(key, list)
    }
}

/// 金手指自動搜尋：
///  - GB/GBC/GBA/NDS：ROM CRC32 → No-Intro DAT 名稱 → libretro-database/cht 目錄模糊比對
///  - 3DS：Title ID → CTRPF-AR-CHEAT-CODES 樹狀索引（Cheats/<遊戲名>/<TitleID>.txt）
/// GitHub 的 contents API 每個目錄最多回傳 1000 筆，cht 目錄會超過，所以改用 git trees API。
public final class CheatFinder: Sendable {
    public static let libretroDb = "libretro/libretro-database"
    public static let ctrpfDb = "iSharingan/CTRPF-AR-CHEAT-CODES"
    private static let raw = "https://raw.githubusercontent.com"

    private let http: HttpClient
    private let cache: CheatIndexCache

    public init(http: HttpClient = URLSessionHttpClient(), cache: CheatIndexCache = InMemoryCheatIndexCache()) {
        self.http = http
        self.cache = cache
    }

    public static func datUrl(_ system: GameSystem) -> String {
        "\(raw)/\(libretroDb)/master/" + encodePath("metadat/no-intro/\(system.datName).dat")
    }

    /// 去掉括號標籤後的主標題，並正規化大小寫與標點
    public static func baseTitle(_ name: String) -> String {
        var s = name
        if let r = s.range(of: " (") { s = String(s[..<r.lowerBound]) }
        if let r = s.range(of: " [") { s = String(s[..<r.lowerBound]) }
        return s.lowercased()
            .replacingOccurrences(of: "[^a-z0-9]+", with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespaces)
    }

    private static func tags(_ name: String) -> Set<String> {
        let re = try! NSRegularExpression(pattern: #"\(([^)]*)\)"#)
        let ns = name as NSString
        var out = Set<String>()
        for m in re.matches(in: name, range: NSRange(location: 0, length: ns.length)) {
            for t in ns.substring(with: m.range(at: 1)).split(separator: ",") {
                out.insert(t.trimmingCharacters(in: .whitespaces).lowercased())
            }
        }
        return out
    }

    private static func before(_ s: String, _ sep: String) -> String {
        s.range(of: sep).map { String(s[..<$0.lowerBound]) } ?? s
    }

    /// 對 libretro cht 檔名打分。檔名形如 "Game (USA, Europe) (Code Breaker).cht"
    public static func score(gameName: String, chtFile: String) -> Int {
        let chtName = chtFile.hasSuffix(".cht") ? String(chtFile.dropLast(4)) : chtFile
        guard baseTitle(gameName) == baseTitle(chtName) else { return 0 }
        let gameTags = tags(gameName)
        let chtTags = tags(chtName).subtracting(["code breaker", "action replay", "gameshark", "gameshark sp", "codebreaker"])
        if before(before(before(chtName, " (Code Breaker)"), " (Action Replay)"), " (GameShark)") == gameName { return 100 }
        var s = 60
        s += min(30, gameTags.intersection(chtTags).count * 10)
        if chtTags.contains("world") { s += 5 }
        return min(s, 99)
    }

    /// 主要入口：依遊戲身分回傳排序後的候選清單
    public func findCandidates(_ id: GameIdentity) async throws -> [CheatCandidate] {
        id.system == .n3ds ? try await find3ds(id) : try await findLibretro(id)
    }

    public func download(_ candidate: CheatCandidate) async throws -> [Cheat] {
        let text = try await http.getText(candidate.url)
        return candidate.format == .gatewayAr ? GatewayFormat.parse(text) : ChtFormat.parse(text)
    }

    // MARK: GB / GBC / GBA / NDS

    public func resolveGameNames(_ id: GameIdentity) async throws -> [String] {
        var dat = cache.dat(id.system)
        if dat == nil {
            cache.putDat(id.system, text: try await http.getText(Self.datUrl(id.system)))
            dat = cache.dat(id.system)
        }
        if let crc = id.crc32Hex, let n = dat?.name(forCrc: crc) { return [n] }
        // CRC 對不到（改過的 ROM / 修正檔）→ 以遊戲代碼找所有版本
        if let code = id.gameCode, let names = dat?.names(forSerial: code), !names.isEmpty { return names }
        return id.internalTitle.trimmingCharacters(in: .whitespaces).isEmpty ? [] : [id.internalTitle]
    }

    private func findLibretro(_ id: GameIdentity) async throws -> [CheatCandidate] {
        let names = try await resolveGameNames(id)
        let files = try await libretroChtFiles(id.system)
        var best: [String: Int] = [:]
        for name in names {
            for f in files {
                let s = Self.score(gameName: name, chtFile: f)
                if s > 0 { best[f] = max(best[f] ?? 0, s) }
            }
        }
        return best.map { file, s in
            CheatCandidate(
                displayName: String(file.dropLast(4)),
                url: "\(Self.raw)/\(Self.libretroDb)/master/" + encodePath("cht/\(id.system.datName)/\(file)"),
                format: .libretroCht,
                score: s
            )
        }
        .sorted { ($0.score, $1.displayName) > ($1.score, $0.displayName) }
    }

    private struct Tree: Decodable {
        var tree: [Entry] = []
        struct Entry: Decodable { let path: String; let type: String; let sha: String }
    }

    private func tree(_ url: String) async throws -> Tree {
        try JSONDecoder().decode(Tree.self, from: Data(try await http.getText(url).utf8))
    }

    private func libretroChtFiles(_ system: GameSystem) async throws -> [String] {
        let key = "cht/\(system.datName)"
        if let l = cache.fileList(key) { return l }
        let api = "https://api.github.com/repos/\(Self.libretroDb)/git/trees"
        let root = try await tree("\(api)/master")
        guard let chtSha = root.tree.first(where: { $0.path == "cht" && $0.type == "tree" })?.sha else { return [] }
        let cht = try await tree("\(api)/\(chtSha)")
        guard let sysSha = cht.tree.first(where: { $0.path == system.datName && $0.type == "tree" })?.sha else {
            cache.putFileList(key, [])
            return []
        }
        let list = try await tree("\(api)/\(sysSha)").tree
            .filter { $0.type == "blob" && $0.path.hasSuffix(".cht") }
            .map(\.path)
        cache.putFileList(key, list)
        return list
    }

    // MARK: 3DS

    private func find3ds(_ id: GameIdentity) async throws -> [CheatCandidate] {
        guard let titleId = id.titleId?.uppercased() else { return [] }
        var paths = cache.fileList("ctrpf")
        if paths == nil {
            let t = try await tree("https://api.github.com/repos/\(Self.ctrpfDb)/git/trees/master?recursive=1")
            let list = t.tree.filter { $0.type == "blob" && $0.path.hasPrefix("Cheats/") && $0.path.hasSuffix(".txt") }.map(\.path)
            cache.putFileList("ctrpf", list)
            paths = list
        }
        return (paths ?? [])
            .filter { (($0 as NSString).lastPathComponent as NSString).deletingPathExtension.uppercased() == titleId }
            .map { p in
                let parts = p.split(separator: "/")
                return CheatCandidate(
                    displayName: parts.count > 1 ? String(parts[1]) : titleId,
                    url: "\(Self.raw)/\(Self.ctrpfDb)/master/" + encodePath(p),
                    format: .gatewayAr,
                    score: 100
                )
            }
    }
}
