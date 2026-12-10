import Foundation
import os

/// 專用的模擬執行緒：所有對 libretro 核心的呼叫都在這裡執行。
/// 其他執行緒透過 `async` / `sync` 把工作排進來，在兩幀之間執行。
final class EmulationThread: Thread, @unchecked Sendable {
    private let core: LibretroCore
    private let audio: AudioOutput?
    private var lock = os_unfair_lock()
    private var queue: [() -> Void] = []
    private var _paused = false
    private var _speed = 1
    private var _stop = false

    /// 每幀之後在模擬執行緒上呼叫（記憶體鎖定等）
    var afterFrame: (() -> Void)?

    init(core: LibretroCore, audio: AudioOutput?) {
        self.core = core
        self.audio = audio
        super.init()
        name = "PocketEmu.emulation"
        qualityOfService = .userInteractive
    }

    var paused: Bool {
        get { os_unfair_lock_lock(&lock); defer { os_unfair_lock_unlock(&lock) }; return _paused }
        set { os_unfair_lock_lock(&lock); _paused = newValue; os_unfair_lock_unlock(&lock) }
    }

    /// 1 = 正常速度；2、4 = 快轉
    var speed: Int {
        get { os_unfair_lock_lock(&lock); defer { os_unfair_lock_unlock(&lock) }; return _speed }
        set { os_unfair_lock_lock(&lock); _speed = max(1, newValue); os_unfair_lock_unlock(&lock) }
    }

    func async(_ block: @escaping () -> Void) {
        os_unfair_lock_lock(&lock); queue.append(block); os_unfair_lock_unlock(&lock)
    }

    /// 在模擬執行緒上執行並等待結果（不可在模擬執行緒上呼叫）
    func sync<T>(_ block: @escaping () -> T) -> T {
        precondition(Thread.current !== self)
        var result: T?
        let done = DispatchSemaphore(value: 0)
        async { result = block(); done.signal() }
        done.wait()
        return result!
    }

    /// 結束迴圈；`block` 會在最後於模擬執行緒上執行（存檔、卸載核心）
    func stop(then block: @escaping () -> Void) {
        os_unfair_lock_lock(&lock)
        queue.append(block)
        _stop = true
        os_unfair_lock_unlock(&lock)
    }

    private func drain() -> Bool {
        os_unfair_lock_lock(&lock)
        let jobs = queue
        queue.removeAll()
        let stop = _stop
        os_unfair_lock_unlock(&lock)
        jobs.forEach { $0() }
        return stop
    }

    override func main() {
        let fps = core.avInfo.timing.fps > 0 ? core.avInfo.timing.fps : 60
        let sampleRate = audio?.sampleRate ?? 0
        // 音訊緩衝目標約 3 幀（約 50ms）：低於就繼續跑，高於就等
        let targetFrames = Int(sampleRate / fps * 3)
        var deadline = DispatchTime.now().uptimeNanoseconds

        while true {
            if drain() { break }
            if paused {
                Thread.sleep(forTimeInterval: 0.008)
                deadline = DispatchTime.now().uptimeNanoseconds
                continue
            }
            let speed = self.speed
            core.runFrame()
            afterFrame?()

            if speed == 1, let audio, audio.running {
                // 以音訊時脈同步：等到緩衝消耗到目標以下
                var waited = 0
                while audio.bufferedFrames > targetFrames && waited < 100 {
                    usleep(1000)
                    waited += 1
                }
                deadline = DispatchTime.now().uptimeNanoseconds
            } else {
                // 沒有音訊或快轉：依時間同步
                let interval = UInt64(1_000_000_000 / (fps * Double(speed)))
                deadline += interval
                let now = DispatchTime.now().uptimeNanoseconds
                if deadline > now {
                    usleep(UInt32((deadline - now) / 1000))
                } else if now - deadline > interval * 4 {
                    deadline = now // 落後太多就不追了
                }
            }
        }
    }
}
