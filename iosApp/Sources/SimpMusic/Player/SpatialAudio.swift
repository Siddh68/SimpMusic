import AVFoundation
import MediaToolbox
import QuartzCore

/// 8D audio for the engine's players: an `MTAudioProcessingTap` on each audio item's mix runs a
/// `SpatialProcessor` on the decoded PCM, after AVPlayer's own processing.
///
/// - One shared clock (`CACurrentMediaTime`) drives every tap's rotation, so a DJ switch from the
///   song to its pre-rendered transition (another item) carries on at the same angle.
/// - The tap is attached only once 8D has been switched on (no cost, no risk otherwise) and then
///   stays: switching 8D off just fades the processor to dry.
/// - Only progressive files get a tap (songs, DJ mixes, downloads); HLS (live, some videos) has
///   no audio track to attach to and plays unchanged.
enum SpatialAudio {
    /// 0 or 1, read by every tap on the audio thread.
    nonisolated(unsafe) static var target: Float = 0

    /// The path (live config can change it): seconds per turn, seconds per rise-and-dip, degrees.
    nonisolated(unsafe) static var period: Double = 8
    nonisolated(unsafe) static var elevationPeriod: Double = 11
    nonisolated(unsafe) static var elevationRange: Double = 50

    static func setPath(period: Double, elevationPeriod: Double, elevationRange: Double) {
        Self.period = min(max(period, 2), 60)
        Self.elevationPeriod = min(max(elevationPeriod, 2), 120)
        Self.elevationRange = min(max(elevationRange, 0), 80)
    }

    static var isOn: Bool { target > 0 }

    /// Adds the 8D tap to `item` once its audio track is known. Main actor, idempotent.
    @MainActor
    static func attach(to item: AVPlayerItem) {
        guard item.audioMix == nil else { return }
        let asset = item.asset
        Task { @MainActor in
            guard let track = try? await asset.loadTracks(withMediaType: .audio).first else { return }
            guard item.audioMix == nil, let mix = makeMix(for: track) else { return }
            item.audioMix = mix
        }
    }

    private static func makeMix(for track: AVAssetTrack) -> AVAudioMix? {
        var callbacks = MTAudioProcessingTapCallbacks(
            version: kMTAudioProcessingTapCallbacksVersion_0,
            clientInfo: nil,
            init: { _, _, storageOut in
                storageOut.pointee = Unmanaged.passRetained(TapBox()).toOpaque()
            },
            finalize: { tap in
                Unmanaged<TapBox>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).release()
            },
            prepare: { tap, _, format in
                let box = Unmanaged<TapBox>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue()
                let asbd = format.pointee
                let isFloat = asbd.mFormatFlags & kAudioFormatFlagIsFloat != 0 && asbd.mBitsPerChannel == 32
                box.planar = asbd.mFormatFlags & kAudioFormatFlagIsNonInterleaved != 0
                box.usable = isFloat && asbd.mChannelsPerFrame == 2
                box.processor = box.usable ? SpatialProcessor(sampleRate: asbd.mSampleRate) : nil
            },
            unprepare: { tap in
                let box = Unmanaged<TapBox>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue()
                box.processor = nil
            },
            process: { tap, frames, _, bufferList, framesOut, flagsOut in
                let status = MTAudioProcessingTapGetSourceAudio(tap, frames, bufferList, flagsOut, nil, framesOut)
                guard status == noErr else { return }
                let box = Unmanaged<TapBox>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue()
                guard box.usable, let processor = box.processor else { return }
                processor.target = SpatialAudio.target
                processor.period = SpatialAudio.period
                processor.elevationPeriod = SpatialAudio.elevationPeriod
                processor.elevationRange = SpatialAudio.elevationRange
                let buffers = UnsafeMutableAudioBufferListPointer(bufferList)
                let count = Int(framesOut.pointee)
                let clock = CACurrentMediaTime()
                if box.planar, buffers.count >= 2,
                   let l = buffers[0].mData?.assumingMemoryBound(to: Float.self),
                   let r = buffers[1].mData?.assumingMemoryBound(to: Float.self)
                {
                    processor.process(left: l, right: r, frames: count, stride: 1, clockSeconds: clock)
                } else if !box.planar, buffers.count >= 1,
                          let lr = buffers[0].mData?.assumingMemoryBound(to: Float.self)
                {
                    processor.process(left: lr, right: lr + 1, frames: count, stride: 2, clockSeconds: clock)
                }
            }
        )
        var tap: MTAudioProcessingTap?
        let status = MTAudioProcessingTapCreate(kCFAllocatorDefault, &callbacks, kMTAudioProcessingTapCreationFlag_PostEffects, &tap)
        guard status == noErr, let tap else { return nil }
        let params = AVMutableAudioMixInputParameters(track: track)
        params.audioTapProcessor = tap
        let mix = AVMutableAudioMix()
        mix.inputParameters = [params]
        return mix
    }
}

/// Per-tap state, owned by the tap (retained in init, released in finalize).
private final class TapBox: @unchecked Sendable {
    var processor: SpatialProcessor?
    var usable = false
    var planar = true
}
