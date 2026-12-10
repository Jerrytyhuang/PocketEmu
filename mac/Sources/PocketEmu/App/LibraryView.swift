import PocketEmuCore
import SwiftUI

struct LibraryView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.openWindow) private var openWindow
    @State private var filter: GameSystem?
    @State private var search = ""
    @State private var selection: GameEntry.ID?

    private var visible: [GameEntry] {
        model.games.filter { g in
            (filter == nil || g.identity.system == filter || (filter == .gb && g.identity.system == .gbc))
                && (search.isEmpty || g.title.localizedCaseInsensitiveContains(search) || g.identity.internalTitle.localizedCaseInsensitiveContains(search))
        }
    }

    var body: some View {
        NavigationSplitView {
            List(selection: $filter) {
                Section("主機") {
                    Label("全部（\(model.games.count)）", systemImage: "square.grid.2x2").tag(GameSystem?.none)
                    ForEach([GameSystem.gb, .gba, .nds, .n3ds], id: \.self) { s in
                        let n = model.games.filter { $0.identity.system == s || (s == .gb && $0.identity.system == .gbc) }.count
                        Label("\(s == .gb ? "Game Boy / Color" : s.displayName)（\(n)）", systemImage: icon(s)).tag(GameSystem?.some(s))
                    }
                }
                Section("遊戲資料夾") {
                    ForEach(model.romFolders, id: \.self) { f in
                        Label(f.lastPathComponent, systemImage: "folder")
                            .help(f.path)
                            .contextMenu {
                                Button("在 Finder 中顯示") { NSWorkspace.shared.activateFileViewerSelecting([f]) }
                                Button("移除") { model.removeFolder(f) }
                            }
                    }
                    Button { model.addFolder() } label: { Label("加入資料夾…", systemImage: "plus") }
                        .buttonStyle(.plain)
                        .foregroundStyle(.secondary)
                }
            }
            .navigationSplitViewColumnWidth(min: 200, ideal: 230)
        } detail: {
            content
                .searchable(text: $search, prompt: "搜尋遊戲")
                .toolbar {
                    ToolbarItemGroup {
                        if model.scanning {
                            ProgressView().controlSize(.small)
                            Text(model.scanProgress).font(.caption).foregroundStyle(.secondary)
                        }
                        Button { model.rescan() } label: { Label("重新掃描", systemImage: "arrow.clockwise") }
                            .disabled(model.scanning)
                        Button {
                            model.openFile()
                            if model.session != nil { openWindow(id: "game") }
                        } label: { Label("開啟 ROM", systemImage: "doc.badge.plus") }
                    }
                }
        }
        .onAppear { if model.games.isEmpty && !model.romFolders.isEmpty { model.rescan() } }
        .onReceive(NotificationCenter.default.publisher(for: .openGameWindow)) { _ in openWindow(id: "game") }
        .alert("PocketEmu", isPresented: Binding(get: { model.alert != nil }, set: { if !$0 { model.alert = nil } })) {
            Button("好") { model.alert = nil }
        } message: {
            Text(model.alert ?? "")
        }
        .overlay(alignment: .bottom) {
            if model.azahar.downloading {
                Label(model.azahar.progress, systemImage: "arrow.down.circle")
                    .padding(10)
                    .background(.regularMaterial, in: Capsule())
                    .padding()
            }
        }
    }

    @ViewBuilder private var content: some View {
        if model.romFolders.isEmpty {
            ContentUnavailableView {
                Label("還沒有遊戲", systemImage: "gamecontroller")
            } description: {
                Text("加入放 ROM 的資料夾，PocketEmu 會自動辨識 GB / GBC / GBA / NDS / 3DS 遊戲。\n存檔放在 \(model.storageRoot.path)，資料夾結構與 Android 版相同。")
            } actions: {
                Button("加入遊戲資料夾…") { model.addFolder() }
                    .buttonStyle(.borderedProminent)
            }
        } else if visible.isEmpty && !model.scanning {
            ContentUnavailableView.search(text: search)
        } else {
            Table(visible, selection: $selection) {
                TableColumn("遊戲") { g in
                    HStack {
                        Image(systemName: icon(g.identity.system)).foregroundStyle(color(g.identity.system))
                        VStack(alignment: .leading) {
                            Text(g.title)
                            if !g.identity.internalTitle.isEmpty {
                                Text(g.identity.internalTitle).font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
                TableColumn("主機") { g in Text(g.identity.system.displayName) }
                    .width(140)
                TableColumn("代碼") { g in Text(g.identity.gameCode ?? g.identity.crc32Hex ?? "").monospaced().foregroundStyle(.secondary) }
                    .width(110)
            }
            .contextMenu(forSelectionType: GameEntry.ID.self) { ids in
                if let id = ids.first, let g = model.games.first(where: { $0.id == id }) {
                    Button("開始遊戲") { start(g) }
                    Button("在 Finder 中顯示") { NSWorkspace.shared.activateFileViewerSelecting([g.url]) }
                    Button("顯示存檔") {
                        let p = StorageLayout.batterySave(g.identity)
                        if let u = try? model.tree.url(p), FileManager.default.fileExists(atPath: u.path) {
                            NSWorkspace.shared.activateFileViewerSelecting([u])
                        } else if let u = try? model.tree.url((p as NSString).deletingLastPathComponent) {
                            NSWorkspace.shared.open(u)
                        }
                    }
                }
            } primaryAction: { ids in
                if let id = ids.first, let g = model.games.first(where: { $0.id == id }) { start(g) }
            }
        }
    }

    private func start(_ g: GameEntry) {
        if model.play(g) { openWindow(id: "game") }
    }

    private func icon(_ s: GameSystem) -> String {
        switch s {
        case .gb, .gbc: "rectangle.portrait"
        case .gba: "rectangle"
        case .nds: "rectangle.split.1x2"
        case .n3ds: "cube"
        }
    }

    private func color(_ s: GameSystem) -> Color {
        switch s {
        case .gb: .green
        case .gbc: .teal
        case .gba: .indigo
        case .nds: .gray
        case .n3ds: .red
        }
    }
}
