import AVFoundation
import os

/// 核心音訊 → AVAudioEngine。來源節點用核心的取樣率，交給系統的混音器轉換。
/// 環形緩衝區的填充量也是模擬速度的時脈（音訊驅動同步，聲音不會斷斷續續）。
final class AudioOutput: @unchecked Sendable {
    let sampleRate: Double
    private let engine = AVAudioEngine()
    private var source: AVAudioSourceNode!

    private var lock = os_unfair_lock()
    private var ring: [Float]
    private var readIndex = 0
    private var writeIndex = 0
    private var count = 0 // 以「樣本」計（左右各算一個）
    private(set) var running = false

    /// 音量 0...1
    var volume: Float {
        get { engine.mainMixerNode.outputVolume }
        set { engine.mainMixerNode.outputVolume = newValue }
    }

    init(sampleRate: Double) {
        self.sampleRate = sampleRate
        ring = [Float](repeating: 0, count: Int(sampleRate * 0.5) * 2) // 0.5 秒
        let format = AVAudioFormat(standardFormatWithSampleRate: sampleRate, channels: 2)!
        source = AVAudioSourceNode(format: format) { [unowned self] _, _, frameCount, abl in
            self.render(Int(frameCount), UnsafeMutableAudioBufferListPointer(abl))
            return noErr
        }
        engine.attach(source)
        engine.connect(source, to: engine.mainMixerNode, format: format)
    }

    func start() {
        do {
            try engine.start()
            running = true
        } catch {
            running = false
        }
    }

    func stop() {
        engine.stop()
        running = false
    }

    /// 已緩衝的立體聲 frame 數
    var bufferedFrames: Int {
        os_unfair_lock_lock(&lock); defer { os_unfair_lock_unlock(&lock) }
        return count / 2
    }

    func clear() {
        os_unfair_lock_lock(&lock); readIndex = 0; writeIndex = 0; count = 0; os_unfair_lock_unlock(&lock)
    }

    /// 寫入交錯的 16-bit 立體聲樣本；緩衝區滿時丟掉新樣本（快轉時）
    func push(_ samples: UnsafeBufferPointer<Int16>) {
        os_unfair_lock_lock(&lock)
        let cap = ring.count
        let n = min(samples.count, cap - count) & ~1
        for i in 0..<n {
            ring[writeIndex] = Float(samples[i]) / 32768
            writeIndex += 1
            if writeIndex == cap { writeIndex = 0 }
        }
        count += n
        os_unfair_lock_unlock(&lock)
    }

    private func render(_ frames: Int, _ abl: UnsafeMutableAudioBufferListPointer) {
        guard abl.count >= 2,
              let l = abl[0].mData?.assumingMemoryBound(to: Float.self),
              let r = abl[1].mData?.assumingMemoryBound(to: Float.self) else { return }
        os_unfair_lock_lock(&lock)
        let cap = ring.count
        let avail = min(frames, count / 2)
        for i in 0..<avail {
            l[i] = ring[readIndex]
            r[i] = ring[readIndex + 1]
            readIndex += 2
            if readIndex >= cap { readIndex = 0 }
        }
        count -= avail * 2
        os_unfair_lock_unlock(&lock)
        // 不足的部分補靜音
        for i in avail..<frames { l[i] = 0; r[i] = 0 }
    }
}
