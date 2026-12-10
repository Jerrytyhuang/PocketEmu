import AppKit
import Carbon.HIToolbox
import GameController

/// 鍵盤對應（以實體按鍵位置，不受輸入法影響）。預設值與 RetroArch 相同。
struct KeyBinding: Codable, Hashable {
    var keyCode: UInt16
    var button: String

    var retroButton: RetroButton? { RetroButton.named(button) }
}

extension RetroButton {
    static func named(_ s: String) -> RetroButton? { allCases.first { $0.label == s } }

    var label: String {
        switch self {
        case .a: "A"
        case .b: "B"
        case .x: "X"
        case .y: "Y"
        case .l: "L"
        case .r: "R"
        case .l2: "L2"
        case .r2: "R2"
        case .l3: "L3"
        case .r3: "R3"
        case .start: "Start"
        case .select: "Select"
        case .up: "上"
        case .down: "下"
        case .left: "左"
        case .right: "右"
        }
    }

    /// 設定畫面顯示的按鈕（L2 / R2 是 3DS 的 ZL / ZR）
    static let configurable: [RetroButton] = [.up, .down, .left, .right, .a, .b, .x, .y, .l, .r, .l2, .r2, .start, .select]
}

enum KeyMap {
    static let defaults: [UInt16: RetroButton] = [
        UInt16(kVK_UpArrow): .up,
        UInt16(kVK_DownArrow): .down,
        UInt16(kVK_LeftArrow): .left,
        UInt16(kVK_RightArrow): .right,
        UInt16(kVK_ANSI_X): .a,
        UInt16(kVK_ANSI_Z): .b,
        UInt16(kVK_ANSI_S): .x,
        UInt16(kVK_ANSI_A): .y,
        UInt16(kVK_ANSI_Q): .l,
        UInt16(kVK_ANSI_W): .r,
        UInt16(kVK_ANSI_E): .l2,
        UInt16(kVK_ANSI_R): .r2,
        UInt16(kVK_Return): .start,
        UInt16(kVK_RightShift): .select,
        UInt16(kVK_Delete): .select,
    ]

    /// 按住快轉
    static let fastForward = UInt16(kVK_Tab)

    private static let storeKey = "keyBindings"

    static var current: [UInt16: RetroButton] {
        get {
            guard let data = UserDefaults.standard.data(forKey: storeKey),
                  let list = try? JSONDecoder().decode([KeyBinding].self, from: data) else { return defaults }
            return Dictionary(list.compactMap { b in b.retroButton.map { (b.keyCode, $0) } }, uniquingKeysWith: { a, _ in a })
        }
        set {
            let list = newValue.map { KeyBinding(keyCode: $0.key, button: $0.value.label) }
            UserDefaults.standard.set(try? JSONEncoder().encode(list), forKey: storeKey)
        }
    }

    static func reset() { UserDefaults.standard.removeObject(forKey: storeKey) }

    /// 按鍵名稱（設定畫面用）
    static func name(_ keyCode: UInt16) -> String {
        switch Int(keyCode) {
        case kVK_UpArrow: return "↑"
        case kVK_DownArrow: return "↓"
        case kVK_LeftArrow: return "←"
        case kVK_RightArrow: return "→"
        case kVK_Return: return "Return"
        case kVK_RightShift: return "右 Shift"
        case kVK_Shift: return "左 Shift"
        case kVK_Delete: return "Delete"
        case kVK_Space: return "空白鍵"
        case kVK_Tab: return "Tab"
        case kVK_Escape: return "Esc"
        case kVK_Control: return "Control"
        case kVK_Option: return "Option"
        case kVK_Command: return "Command"
        default:
            let src = TISCopyCurrentASCIICapableKeyboardLayoutInputSource().takeRetainedValue()
            guard let ptr = TISGetInputSourceProperty(src, kTISPropertyUnicodeKeyLayoutData) else { return "鍵 \(keyCode)" }
            let layout = unsafeBitCast(ptr, to: CFData.self)
            var dead: UInt32 = 0
            var chars = [UniChar](repeating: 0, count: 4)
            var len = 0
            let status = CFDataGetBytePtr(layout).withMemoryRebound(to: UCKeyboardLayout.self, capacity: 1) {
                UCKeyTranslate($0, keyCode, UInt16(kUCKeyActionDisplay), 0, UInt32(LMGetKbdType()), OptionBits(kUCKeyTranslateNoDeadKeysBit), &dead, 4, &len, &chars)
            }
            guard status == noErr, len > 0 else { return "鍵 \(keyCode)" }
            return String(utf16CodeUnits: chars, count: len).uppercased()
        }
    }
}

/// 遊戲手把（MFi、Xbox、PlayStation、Switch Pro…），依按鍵「位置」對應：
/// 下方鍵 = B、右方鍵 = A、左方鍵 = Y、上方鍵 = X（與任天堂主機的位置一致）
@MainActor
final class GamepadInput {
    private weak var state: InputState?
    private var observers: [NSObjectProtocol] = []
    var onFastForward: ((Bool) -> Void)?
    var onMenu: (() -> Void)?

    init(state: InputState) {
        self.state = state
        GCController.shouldMonitorBackgroundEvents = false
        GCController.controllers().forEach(attach)
        observers.append(NotificationCenter.default.addObserver(forName: .GCControllerDidConnect, object: nil, queue: .main) { [weak self] n in
            guard let c = n.object as? GCController else { return }
            MainActor.assumeIsolated { self?.attach(c) }
        })
        GCController.startWirelessControllerDiscovery {}
    }

    deinit {
        observers.forEach(NotificationCenter.default.removeObserver)
    }

    func detach() {
        for c in GCController.controllers() { c.extendedGamepad?.valueChangedHandler = nil }
    }

    private func attach(_ c: GCController) {
        guard let pad = c.extendedGamepad else { return }
        pad.valueChangedHandler = { [weak self] pad, _ in
            MainActor.assumeIsolated { self?.update(pad) }
        }
    }

    private func update(_ p: GCExtendedGamepad) {
        guard let s = state else { return }
        let stick = p.leftThumbstick
        s.set(.up, p.dpad.up.isPressed || stick.yAxis.value > 0.5)
        s.set(.down, p.dpad.down.isPressed || stick.yAxis.value < -0.5)
        s.set(.left, p.dpad.left.isPressed || stick.xAxis.value < -0.5)
        s.set(.right, p.dpad.right.isPressed || stick.xAxis.value > 0.5)
        s.set(.b, p.buttonA.isPressed)
        s.set(.a, p.buttonB.isPressed)
        s.set(.y, p.buttonX.isPressed)
        s.set(.x, p.buttonY.isPressed)
        s.set(.l, p.leftShoulder.isPressed)
        s.set(.r, p.rightShoulder.isPressed)
        s.set(.l2, p.leftTrigger.isPressed)
        s.set(.r2, p.rightTrigger.isPressed)
        s.set(.start, p.buttonMenu.isPressed)
        s.set(.select, p.buttonOptions?.isPressed ?? false)
        s.setAnalog(x: Int16(stick.xAxis.value * 32767), y: Int16(-stick.yAxis.value * 32767))
        onFastForward?(p.rightThumbstickButton?.isPressed ?? false)
        if p.buttonHome?.isPressed == true { onMenu?() }
    }
}
