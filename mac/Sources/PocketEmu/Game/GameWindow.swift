import PocketEmuCore
import SwiftUI

struct GameWindow: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismissWindow) private var dismissWindow

    var body: some View {
        Group {
            if let s = model.session {
                GameScreen(session: s)
                    .navigationTitle(s.title)
                    .navigationSubtitle("\(s.identity.system.displayName) · \(s.descriptor.displayName)")
            } else {
                ContentUnavailableView("沒有執行中的遊戲", systemImage: "gamecontroller", description: Text("從遊戲庫雙擊一個遊戲開始"))
            }
        }
        .onDisappear { model.closeSession() }
        .onChange(of: model.session == nil) { _, isNil in if isNil { dismissWindow(id: "game") } }
    }
}

private enum GameSheet: String, Identifiable {
    case states, cheats, memory
    var id: String { rawValue }
}

struct GameScreen: View {
    @ObservedObject var session: GameSession
    @AppStorage("integerScaling") private var integerScaling = false
    @AppStorage("smoothing") private var smoothing = false
    @State private var sheet: GameSheet?
    @State private var gamepad: GamepadInput?

    var body: some View {
        GameDisplay(session: session, integerScaling: integerScaling, smoothing: smoothing)
            .frame(minWidth: 320, minHeight: 240)
            .background(.black)
            .overlay(alignment: .top) {
                if let t = session.toast {
                    Text(t)
                        .font(.callout)
                        .padding(.horizontal, 14).padding(.vertical, 8)
                        .background(.ultraThinMaterial, in: Capsule())
                        .padding(.top, 12)
                        .transition(.opacity)
                }
            }
            .overlay {
                if session.paused && sheet == nil {
                    Label("已暫停", systemImage: "pause.fill")
                        .font(.title2)
                        .padding(16)
                        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12))
                }
            }
            .overlay(alignment: .topTrailing) {
                if session.speed > 1 {
                    Text("\(session.speed)×")
                        .font(.headline.monospacedDigit())
                        .padding(8)
                        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 8))
                        .padding(10)
                }
            }
            .animation(.easeInOut(duration: 0.2), value: session.toast)
            .toolbar {
                ToolbarItemGroup {
                    Button { session.paused.toggle() } label: {
                        Label(session.paused ? "繼續" : "暫停", systemImage: session.paused ? "play.fill" : "pause.fill")
                    }
                    Button { open(.states) } label: { Label("即時存檔", systemImage: "square.stack.3d.up") }
                    Button { open(.cheats) } label: { Label("金手指", systemImage: "wand.and.stars") }
                    Button { open(.memory) } label: { Label("記憶體搜尋", systemImage: "magnifyingglass") }
                    Menu {
                        Toggle("整數倍縮放", isOn: $integerScaling)
                        Toggle("平滑", isOn: $smoothing)
                        if session.identity.system == .nds {
                            Picker("NDS 版面", selection: $session.ndsLayout) {
                                ForEach(NdsLayout.allCases) { Text($0.label).tag($0) }
                            }
                        }
                        if session.identity.system == .n3ds {
                            Picker("3DS 版面", selection: $session.n3dsLayout) {
                                ForEach(N3dsLayout.allCases) { Text($0.label).tag($0) }
                            }
                        }
                        Divider()
                        Button("截圖") { session.saveScreenshot() }
                        Button("立即寫入遊戲內存檔") { session.syncSaves(); session.show("已寫入存檔") }
                        Button("重新開始") { session.reset() }
                    } label: { Label("顯示", systemImage: "slider.horizontal.3") }
                }
            }
            .sheet(item: $sheet, onDismiss: { session.paused = false }) { s in
                switch s {
                case .states: StatesView(session: session) { sheet = nil }
                case .cheats: CheatsView(session: session) { sheet = nil }
                case .memory: MemorySearchView(session: session) { sheet = nil }
                }
            }
            .onAppear {
                if let input = session.input {
                    let g = GamepadInput(state: input)
                    g.onFastForward = { [weak session] on in
                        guard let session else { return }
                        let target = on ? 4 : 1
                        if session.speed != target && (on || session.speed == 4) { session.speed = target }
                    }
                    g.onMenu = { [weak session] in session?.paused.toggle() }
                    gamepad = g
                }
            }
            .onDisappear { gamepad?.detach() }
    }

    private func open(_ s: GameSheet) {
        session.paused = true
        sheet = s
    }
}

// MARK: 即時存檔

struct StatesView: View {
    @ObservedObject var session: GameSession
    let done: () -> Void
    @State private var states: [Int: SaveStateMeta] = [:]

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("即時存檔").font(.title2.bold())
            Text("槽 0 是結束遊戲時的自動存檔。換核心版本後即時存檔可能無法讀取，重要進度請以遊戲內存檔為準。")
                .font(.callout).foregroundStyle(.secondary)
            ScrollView {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 170), spacing: 12)], spacing: 12) {
                    ForEach(0...StorageLayout.maxSlot, id: \.self) { slot in
                        slotCard(slot)
                    }
                }
            }
            HStack {
                Spacer()
                Button("完成", action: done).keyboardShortcut(.defaultAction)
            }
        }
        .padding(20)
        .frame(width: 620, height: 520)
        .onAppear(perform: reload)
        .onChange(of: session.statesVersion) { reload() }
    }

    private func reload() {
        states = Dictionary(session.listStates().map { ($0.slot, $0) }, uniquingKeysWith: { a, _ in a })
    }

    @ViewBuilder private func slotCard(_ slot: Int) -> some View {
        let meta = states[slot]
        VStack(alignment: .leading, spacing: 6) {
            ZStack {
                Rectangle().fill(.black.opacity(0.85))
                if meta != nil, let img = session.thumbnail(slot: slot) {
                    Image(nsImage: img).interpolation(.none).resizable().scaledToFit()
                } else {
                    Image(systemName: "square.dashed").font(.largeTitle).foregroundStyle(.secondary)
                }
            }
            .frame(height: 110)
            .clipShape(RoundedRectangle(cornerRadius: 6))
            Text(slot == 0 ? "自動存檔" : "槽 \(slot)").font(.headline)
            if let meta {
                Text(meta.createdAt.formatted(date: .abbreviated, time: .shortened)).font(.caption).foregroundStyle(.secondary)
                if !session.isStateCompatible(meta) {
                    Label("不同版本建立", systemImage: "exclamationmark.triangle").font(.caption).foregroundStyle(.orange)
                }
            } else {
                Text("空的").font(.caption).foregroundStyle(.secondary)
            }
            HStack {
                if slot != 0 {
                    Button("存檔") { session.saveState(slot: slot) }
                }
                Button("讀取") { session.loadState(slot: slot); done() }
                    .disabled(meta == nil)
            }
            .controlSize(.small)
        }
        .padding(8)
        .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 10))
    }
}
