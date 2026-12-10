import PocketEmuCore
import SwiftUI

/// 記憶體搜尋：找出「生命值、金錢」的位址，鎖定或轉成金手指（對應 Android 版的遊戲內選單）
struct MemorySearchView: View {
    @ObservedObject var session: GameSession
    let done: () -> Void

    @State private var width: ValueWidth = .u16
    @State private var search: MemorySearch?
    @State private var value = ""
    @State private var hits: [SearchHit] = []
    @State private var status = "先在遊戲中記下目前的數值（例如生命 100），輸入後按「搜尋」。"
    @State private var lockValue: [Int: String] = [:]

    private var region: MemoryRegion { MemoryRegion.systemRam(for: session.identity.system) }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("記憶體搜尋").font(.title2.bold())
            Text("\(region.name)（主機位址 \(String(format: "0x%08llX", region.consoleBase)) 起）").font(.callout).foregroundStyle(.secondary)

            HStack {
                Picker("寬度", selection: $width) {
                    Text("8 位元（0–255）").tag(ValueWidth.u8)
                    Text("16 位元（0–65535）").tag(ValueWidth.u16)
                    Text("32 位元").tag(ValueWidth.u32)
                }
                .frame(width: 240)
                .disabled(search != nil)
                TextField("數值", text: $value)
                    .frame(width: 100)
                    .onSubmit(searchValue)
                Button(search == nil ? "搜尋" : "再次篩選", action: searchValue)
                    .keyboardShortcut(.defaultAction)
                    .disabled(Int64(value) == nil)
            }

            if search != nil {
                HStack {
                    Text("不知道數值時：").foregroundStyle(.secondary)
                    Button("變大了") { filter(.increased) }
                    Button("變小了") { filter(.decreased) }
                    Button("沒變") { filter(.unchanged) }
                    Button("變了") { filter(.changed) }
                    Spacer()
                    Button("重新開始") { search = nil; hits = []; status = "已重設" }
                }
                .controlSize(.small)
            } else {
                Button("不知道數值，先拍快照") { startUnknown() }.controlSize(.small)
            }

            Text(status).font(.callout)

            Table(hits) {
                TableColumn("位址") { h in Text(String(format: "%08llX", h.consoleAddress)).monospaced() }
                    .width(100)
                TableColumn("目前值") { h in Text("\(h.value)").monospacedDigit() }
                    .width(80)
                TableColumn("鎖定為") { h in
                    HStack {
                        TextField("值", text: Binding(get: { lockValue[h.offset] ?? "\(h.value)" }, set: { lockValue[h.offset] = $0 }))
                            .frame(width: 70)
                        Button("寫入") { write(h) }
                        Button("鎖定") { lock(h) }
                        Button("存成金手指") { saveCheat(h) }
                    }
                    .controlSize(.small)
                }
            }
            .frame(minHeight: 180)

            if !session.locks.isEmpty {
                GroupBox("鎖定中（每幀寫回）") {
                    ForEach(session.locks) { l in
                        HStack {
                            Text(String(format: "%08llX = %lld", l.address, l.value)).monospaced()
                            Spacer()
                            Button("解除") { session.locks.removeAll { $0.id == l.id } }.controlSize(.small)
                        }
                    }
                }
            }

            HStack {
                Spacer()
                Button("完成", action: done)
            }
        }
        .padding(20)
        .frame(width: 640, height: 600)
    }

    private func snapshot() -> [UInt8]? {
        guard let ram = session.snapshotRam() else {
            status = "這個核心沒有公開系統記憶體"
            return nil
        }
        return ram
    }

    private func searchValue() {
        guard let v = Int64(value), let ram = snapshot() else { return }
        if search == nil {
            let s = MemorySearch(region: MemoryRegion(name: region.name, consoleBase: region.consoleBase, size: ram.count), width: width)
            s.start(ram)
            search = s
        }
        search?.filter(ram, .equalTo(v))
        refresh()
    }

    private func startUnknown() {
        guard let ram = snapshot() else { return }
        let s = MemorySearch(region: MemoryRegion(name: region.name, consoleBase: region.consoleBase, size: ram.count), width: width)
        s.start(ram)
        search = s
        refresh()
        status = "已拍快照（\(s.candidateCount) 個候選）。回到遊戲讓數值改變後，再按「變大了 / 變小了」。"
    }

    private func filter(_ f: SearchFilter) {
        guard let ram = snapshot() else { return }
        search?.filter(ram, f)
        refresh()
    }

    private func refresh() {
        guard let s = search else { return }
        hits = s.results()
        status = switch s.candidateCount {
        case 0: "沒有符合的位址，按「重新開始」再試一次。"
        case 1...20: "剩下 \(s.candidateCount) 個位址，可以鎖定或存成金手指。"
        default: "剩下 \(s.candidateCount) 個候選。回到遊戲讓數值改變，再輸入新數值篩選。"
        }
    }

    private func target(_ h: SearchHit) -> Int64 { Int64(lockValue[h.offset] ?? "") ?? h.value }

    private func write(_ h: SearchHit) {
        session.writeRam(offset: h.offset, width: width, value: target(h))
        status = String(format: "已寫入 %08llX = %lld", h.consoleAddress, target(h))
    }

    private func lock(_ h: SearchHit) {
        session.locks.append(MemoryLock(offset: h.offset, address: h.consoleAddress, width: width, value: target(h)))
    }

    private func saveCheat(_ h: SearchHit) {
        let desc = String(format: "鎖定 %08llX = %lld", h.consoleAddress, target(h))
        // 優先存成原生格式（可分享到其他模擬器），不支援時用前端的記憶體直寫
        let cheat = CheatCodeEncoder.native(session.identity.system, desc, address: h.consoleAddress, width: width, value: target(h))
            ?? CheatCodeEncoder.memoryPatch(desc, hit: h, width: width, value: target(h))
        session.saveCheats(session.cheats + [cheat])
        status = "已存成金手指：\(cheat.codeLines.joined(separator: " "))"
    }
}
