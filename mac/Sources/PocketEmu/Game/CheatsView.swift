import PocketEmuCore
import SwiftUI

struct CheatsView: View {
    @ObservedObject var session: GameSession
    let done: () -> Void

    @State private var cheats: [Cheat] = []
    @State private var candidates: [CheatCandidate] = []
    @State private var searching = false
    @State private var status = ""
    @State private var showAdd = false
    @State private var newDesc = ""
    @State private var newCode = ""

    private static let finder = CheatFinder(cache: DiskCheatIndexCache(dir: AppPaths.caches.appendingPathComponent("cheat-index")))

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("金手指").font(.title2.bold())
                Spacer()
                Button { Task { await search() } } label: {
                    Label("自動搜尋", systemImage: "network")
                }
                .disabled(searching)
                Button { showAdd = true } label: { Label("手動新增", systemImage: "plus") }
            }
            Text(formatHint).font(.callout).foregroundStyle(.secondary)

            if searching || !status.isEmpty {
                HStack {
                    if searching { ProgressView().controlSize(.small) }
                    Text(status).font(.callout)
                }
            }

            if !candidates.isEmpty {
                GroupBox("找到的金手指檔（依符合程度排序）") {
                    List(candidates) { c in
                        HStack {
                            Text(c.displayName)
                            Spacer()
                            Text("\(c.score)%").monospacedDigit().foregroundStyle(c.score == 100 ? .green : .secondary)
                            Button("下載") { Task { await download(c) } }
                        }
                    }
                    .frame(height: 130)
                }
            }

            List {
                if cheats.isEmpty {
                    Text("還沒有金手指。按「自動搜尋」從 libretro-database / CTRPF 下載，或手動新增代碼。")
                        .foregroundStyle(.secondary)
                }
                ForEach($cheats) { $c in
                    HStack(alignment: .top) {
                        Toggle("", isOn: $c.enabled).labelsHidden()
                        VStack(alignment: .leading, spacing: 2) {
                            Text(c.description)
                            Text(c.codeLines.joined(separator: " · "))
                                .font(.caption.monospaced())
                                .foregroundStyle(.secondary)
                                .lineLimit(2)
                        }
                        Spacer()
                        if c.format == .memoryPatch {
                            Text("記憶體鎖定").font(.caption2).padding(3).background(.blue.opacity(0.2), in: RoundedRectangle(cornerRadius: 4))
                        }
                    }
                    .contextMenu {
                        Button("刪除", role: .destructive) { cheats.removeAll { $0.id == c.id } }
                    }
                }
                .onDelete { cheats.remove(atOffsets: $0) }
            }
            .frame(minHeight: 200)

            HStack {
                Button("全部關閉") { for i in cheats.indices { cheats[i].enabled = false } }
                    .disabled(cheats.isEmpty)
                Spacer()
                Button("取消", action: done).keyboardShortcut(.cancelAction)
                Button("套用") {
                    session.saveCheats(cheats)
                    done()
                }
                .keyboardShortcut(.defaultAction)
            }
        }
        .padding(20)
        .frame(width: 640, height: 600)
        .onAppear { cheats = session.cheats }
        .sheet(isPresented: $showAdd) {
            VStack(alignment: .leading, spacing: 10) {
                Text("手動新增金手指").font(.headline)
                TextField("說明（例如：無限金錢）", text: $newDesc)
                Text("代碼（一行一個）").font(.caption).foregroundStyle(.secondary)
                TextEditor(text: $newCode)
                    .font(.body.monospaced())
                    .frame(height: 120)
                    .border(.quaternary)
                HStack {
                    Spacer()
                    Button("取消") { showAdd = false }
                    Button("新增") {
                        let fmt: CheatFormat = session.identity.system == .n3ds ? .gatewayAr : .libretroCht
                        cheats.append(Cheat(description: newDesc.isEmpty ? "金手指 \(cheats.count + 1)" : newDesc, code: newCode, enabled: true, format: fmt))
                        newDesc = ""; newCode = ""; showAdd = false
                    }
                    .disabled(newCode.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .keyboardShortcut(.defaultAction)
                }
            }
            .padding(20)
            .frame(width: 420)
        }
    }

    private var formatHint: String {
        switch session.identity.system {
        case .gb, .gbc: "支援 GameShark / Game Genie（mGBA 處理）。"
        case .gba: "支援 GameShark / Action Replay / CodeBreaker（mGBA 處理）。"
        case .nds: "支援 Action Replay DS（melonDS 處理）。啟用後需重新開啟遊戲（會關閉 JIT 改用直譯器）。"
        case .n3ds: "Gateway 格式，開啟遊戲時同步到 Azahar。"
        }
    }

    private func search() async {
        searching = true
        status = "搜尋中…（第一次會下載索引，之後 7 天內用快取）"
        defer { searching = false }
        do {
            candidates = try await Self.finder.findCandidates(session.identity)
            status = candidates.isEmpty ? "資料庫裡找不到這個遊戲的金手指" : "找到 \(candidates.count) 個金手指檔"
        } catch {
            status = "搜尋失敗：\(error.localizedDescription)"
        }
    }

    private func download(_ c: CheatCandidate) async {
        searching = true
        status = "下載 \(c.displayName)…"
        defer { searching = false }
        do {
            let list = try await Self.finder.download(c)
            let existing = Set(cheats.map(\.code))
            let added = list.filter { !existing.contains($0.code) }
            cheats += added
            status = "加入 \(added.count) 個金手指（預設關閉，勾選後按「套用」）"
            candidates = []
        } catch {
            status = "下載失敗：\(error.localizedDescription)"
        }
    }
}
