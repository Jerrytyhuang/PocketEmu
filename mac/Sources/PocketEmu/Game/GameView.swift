import AppKit
import SwiftUI

/// 顯示核心畫面並接收鍵盤 / 滑鼠（NDS 觸控）輸入的 NSView
final class GameDisplayView: NSView {
    weak var session: GameSession?
    var keyMap = KeyMap.current
    var integerScaling = false { didSet { needsLayout = true } }
    var smoothing = false { didSet { imageLayer.magnificationFilter = smoothing ? .linear : .nearest } }
    private let imageLayer = CALayer()
    private var frameSize = CGSize(width: 1, height: 1)
    private var touchActive = false

    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        layer?.backgroundColor = NSColor.black.cgColor
        imageLayer.magnificationFilter = .nearest
        imageLayer.minificationFilter = .linear
        imageLayer.contentsGravity = .resize
        imageLayer.actions = ["contents": NSNull(), "bounds": NSNull(), "position": NSNull()]
        layer?.addSublayer(imageLayer)
    }

    required init?(coder: NSCoder) { fatalError() }

    override var acceptsFirstResponder: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }

    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        window?.makeFirstResponder(self)
        imageLayer.contentsScale = window?.backingScaleFactor ?? 2
    }

    /// 由 GameSession 在主執行緒呼叫
    func presentLatestFrame() {
        guard let f = session?.frames.take(), let img = GameSession.cgImage(f) else { return }
        let size = CGSize(width: f.width, height: f.height)
        if size != frameSize {
            frameSize = size
            needsLayout = true
        }
        imageLayer.contents = img
    }

    /// 畫面在 view 中的位置：依核心的長寬比置中（可選整數倍縮放）
    private var imageRect: CGRect {
        let ratio = session?.aspectRatio ?? frameSize.width / frameSize.height
        let b = bounds
        var w = b.width, h = b.width / ratio
        if h > b.height { h = b.height; w = h * ratio }
        if integerScaling, frameSize.height > 0 {
            let scale = max(1, floor(h / frameSize.height))
            h = frameSize.height * scale
            w = h * ratio
        }
        return CGRect(x: (b.width - w) / 2, y: (b.height - h) / 2, width: w, height: h).integral
    }

    override func layout() {
        super.layout()
        imageLayer.frame = imageRect
    }

    // MARK: 鍵盤

    override func keyDown(with event: NSEvent) {
        if event.modifierFlags.contains(.command) { super.keyDown(with: event); return }
        if event.keyCode == KeyMap.fastForward {
            session?.speed = 4
            return
        }
        if let b = keyMap[event.keyCode] {
            session?.input?.set(b, true)
        }
    }

    override func keyUp(with event: NSEvent) {
        if event.keyCode == KeyMap.fastForward {
            session?.speed = 1
            return
        }
        if let b = keyMap[event.keyCode] {
            session?.input?.set(b, false)
        }
    }

    /// Shift 等修飾鍵沒有 keyDown，要從 flagsChanged 判斷
    override func flagsChanged(with event: NSEvent) {
        guard let b = keyMap[event.keyCode] else { return }
        let flag: NSEvent.ModifierFlags? = switch Int(event.keyCode) {
        case 0x38, 0x3C: .shift
        case 0x3B, 0x3E: .control
        case 0x3A, 0x3D: .option
        default: nil
        }
        if let flag { session?.input?.set(b, event.modifierFlags.contains(flag)) }
    }

    override func resignFirstResponder() -> Bool {
        session?.input?.releaseAll()
        return super.resignFirstResponder()
    }

    // MARK: 滑鼠 → libretro pointer（NDS 觸控螢幕）

    private func pointer(_ event: NSEvent, pressed: Bool) {
        let p = convert(event.locationInWindow, from: nil)
        let r = imageRect
        guard r.width > 0, r.height > 0 else { return }
        let nx = min(max((p.x - r.minX) / r.width, 0), 1)
        let ny = min(max(1 - (p.y - r.minY) / r.height, 0), 1) // NSView 的 y 軸朝上
        session?.input?.setPointer(
            x: Int16(nx * 65534 - 32767),
            y: Int16(ny * 65534 - 32767),
            pressed: pressed && r.contains(p)
        )
    }

    override func mouseDown(with event: NSEvent) {
        window?.makeFirstResponder(self)
        touchActive = true
        pointer(event, pressed: true)
    }

    override func mouseDragged(with event: NSEvent) {
        if touchActive { pointer(event, pressed: true) }
    }

    override func mouseUp(with event: NSEvent) {
        touchActive = false
        pointer(event, pressed: false)
    }

    override func mouseMoved(with event: NSEvent) {
        pointer(event, pressed: false)
    }

    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        trackingAreas.forEach(removeTrackingArea)
        addTrackingArea(NSTrackingArea(rect: bounds, options: [.mouseMoved, .activeInKeyWindow, .inVisibleRect], owner: self))
    }
}

struct GameDisplay: NSViewRepresentable {
    @ObservedObject var session: GameSession
    var integerScaling: Bool
    var smoothing: Bool

    func makeNSView(context: Context) -> GameDisplayView {
        let v = GameDisplayView()
        v.session = session
        session.onFrame = { [weak v] in v?.presentLatestFrame() }
        return v
    }

    func updateNSView(_ v: GameDisplayView, context: Context) {
        v.integerScaling = integerScaling
        v.smoothing = smoothing
        v.keyMap = KeyMap.current
        v.needsLayout = true
    }
}
