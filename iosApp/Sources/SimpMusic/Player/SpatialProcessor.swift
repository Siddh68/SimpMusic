import Foundation

/// The 8D effect, one stereo stream at a time, real-time safe (no allocation, no locks after init).
///
/// The music travels a full 3D path around the listener's head: once around every `period`
/// seconds (front, right, behind, left) while it also rises above and dips below the ears on a
/// slower `elevationPeriod`, so over a minute it passes front-up, back-down, behind-left, above-
/// right and so on. The bass stays centred, so the beat never wobbles.
///
/// Headphone 3D cues, after Brown & Duda's structural HRTF model (1998):
/// - interaural time difference per ear (the far ear hears it up to ~0.7 ms later);
/// - a head-shadow shelf per ear: highs boosted at the near ear, cut at the far one;
/// - pinna reflections whose delays depend on elevation and front/back (the notches the brain
///   reads as "above", "below", "behind");
/// - behind the head: a little duller, quieter and further away (more room);
/// - a small, decorrelated room (Schroeder: 4 combs + 2 allpasses per ear) for space.
/// The path comes from a clock the caller passes in, so every player shares one rotation and a
/// DJ switch from one file to the next does not jump. `target` 0/1 fades in or out over ~1 s.
final class SpatialProcessor: @unchecked Sendable {
    let sampleRate: Double
    var period: Double = 8.0
    var elevationPeriod: Double = 11.0
    /// Highest elevation above / below the ears, degrees.
    var elevationRange: Double = 50.0
    /// 0 = dry, 1 = full 8D; the processor glides toward it.
    var target: Float = 0
    private(set) var amount: Float = 0
    private let amountStep: Float

    // Head model.
    private static let headRadius = 0.0875 // m
    private static let soundSpeed = 343.0 // m/s
    private let headDelay: Double // a / c in samples
    private let shadowW: Double // 2 * w0
    private let shadowK: Double // bilinear 2 * fs

    // Filters.
    private var bassA = OnePole(), bassB = OnePole()
    private var backL = OnePole(), backR = OnePole()
    private var roomHP = OnePole()
    private let cBass: Float, cBack: Float, cRoomHP: Float
    private var shadowL = Shelf(), shadowR = Shelf()

    // History lines: the top band (for the pinna) and the pinna output (for the per-ear delays).
    private static let lineLen = 256
    private var topLine = [Float](repeating: 0, count: SpatialProcessor.lineLen)
    private var earLine = [Float](repeating: 0, count: SpatialProcessor.lineLen)
    private var pos = 0
    private let pinnaScale: Double

    // Brown & Duda pinna reflections: gain, A (samples), B (samples), D.
    private static let pinnaRho: SIMD8<Float> = [0.5, -1.0, 0.5, -0.25, 0.25, 0, 0, 0]
    private static let pinnaA: [Double] = [1, 5, 5, 5, 5]
    private static let pinnaB: [Double] = [2, 4, 7, 11, 13]
    private static let pinnaD: [Double] = [1, 0.5, 0.5, 0.5, 0.5]

    // Room.
    private var roomL: Room
    private var roomR: Room

    /// Overall level so 8D on is as loud as 8D off (measured with the listening harness).
    static let makeup: Float = 1.5
    static let roomSend: Float = 0.08

    init(sampleRate: Double) {
        self.sampleRate = sampleRate
        amountStep = Float(1.0 / sampleRate) // 1 s from 0 to 1
        headDelay = SpatialProcessor.headRadius / SpatialProcessor.soundSpeed * sampleRate
        shadowW = 2 * SpatialProcessor.soundSpeed / SpatialProcessor.headRadius
        shadowK = 2 * sampleRate
        pinnaScale = sampleRate / 44_100
        cBass = OnePole.coefficient(hz: 150, sampleRate: sampleRate)
        cBack = OnePole.coefficient(hz: 4500, sampleRate: sampleRate)
        cRoomHP = OnePole.coefficient(hz: 300, sampleRate: sampleRate)
        let scale = sampleRate / 44_100
        roomL = Room(combs: [1116, 1188, 1277, 1356], allpasses: [556, 441], scale: scale)
        roomR = Room(combs: [1139, 1211, 1300, 1379], allpasses: [579, 464], scale: scale)
    }

    /// Processes `frames` samples in place; `stride` 1 for planar buffers, 2 for interleaved.
    /// `clockSeconds` is the shared clock at the first sample.
    func process(
        left: UnsafeMutablePointer<Float>,
        right: UnsafeMutablePointer<Float>,
        frames: Int,
        stride: Int,
        clockSeconds: Double
    ) {
        if amount == 0 && target == 0 {
            // Fully off: pass the audio through untouched.
            return
        }
        let sr = sampleRate
        let mask = SpatialProcessor.lineLen - 1
        // The path moves slowly: work out the geometry every 32 samples and hold it in between.
        var geo = Geometry()
        for n in 0 ..< frames {
            let i = n * stride
            let dryL = left[i], dryR = right[i]
            if amount < target { amount = min(target, amount + amountStep) } else if amount > target { amount = max(target, amount - amountStep) }
            if amount == 0 { continue }

            if n % 32 == 0 {
                geo = geometry(t: clockSeconds + Double(n) / sr)
            }

            let mono = 0.5 * (dryL + dryR)
            let bass = bassB.low(bassA.low(mono, cBass), cBass)
            let top = mono - bass

            // Pinna: the direct sound plus five short reflections whose delays encode elevation
            // and front/back.
            topLine[pos] = top
            var pinna = top
            for k in 0 ..< 5 {
                pinna += SpatialProcessor.pinnaRho[k] * Self.read(topLine, pos, geo.pinnaDelay[k], mask)
            }
            pinna *= 0.5
            earLine[pos] = pinna

            // Each ear: its own arrival time, head shadow and level.
            var l = Self.read(earLine, pos, geo.delayL, mask)
            var r = Self.read(earLine, pos, geo.delayR, mask)
            l = shadowL.process(l, geo.shadowL)
            r = shadowR.process(r, geo.shadowR)
            l *= geo.gainL
            r *= geo.gainR
            pos = (pos + 1) & mask

            // Behind the head: duller and a little quieter.
            let back = geo.back
            l = (1 - 0.45 * back) * l + 0.45 * back * backL.low(l, cBack)
            r = (1 - 0.45 * back) * r + 0.45 * back * backR.low(r, cBack)
            l *= 1 - 0.15 * back
            r *= 1 - 0.15 * back

            // Room on the top band, decorrelated per ear; a bit more when the sound is behind.
            let send = (top - roomHP.low(top, cRoomHP)) * SpatialProcessor.roomSend * (1 + 0.8 * back)
            let wetL = roomL.process(send)
            let wetR = roomR.process(send)

            let outL = (l + bass + wetL) * SpatialProcessor.makeup
            let outR = (r + bass + wetR) * SpatialProcessor.makeup
            let a = amount
            left[i] = Self.soft(dryL + (outL - dryL) * a)
            right[i] = Self.soft(dryR + (outR - dryR) * a)
        }
    }

    /// Where the sound is at time `t`, and every per-ear parameter that follows from it.
    func geometry(t: Double) -> Geometry {
        let degToRad = Double.pi / 180
        var g = Geometry()
        let az = 2 * Double.pi * t / period // 0 = front, +90 deg = right
        let el = elevationRange * degToRad * sin(2 * Double.pi * t / elevationPeriod + 0.7)
        // Unit vector: x right, y front, z up.
        let x = cos(el) * sin(az)
        let y = cos(el) * cos(az)
        let z = sin(el)
        g.back = Float(max(0, -y))

        // Angle between the source and each ear's axis (0 = straight at that ear).
        let thetaR = acos(max(-1, min(1, x)))
        let thetaL = acos(max(-1, min(1, -x)))
        g.delayR = Float(Self.itd(thetaR) * headDelay)
        g.delayL = Float(Self.itd(thetaL) * headDelay)
        g.shadowR = shelf(theta: thetaR)
        g.shadowL = shelf(theta: thetaL)
        // A gentle broadband level difference on top (the far ear keeps ~45 %).
        g.gainR = Float(0.45 + 0.55 * sqrt((1 + x) / 2))
        g.gainL = Float(0.45 + 0.55 * sqrt((1 - x) / 2))

        // Interaural-polar coordinates for the pinna: lateral angle and polar angle
        // (0 front, 90 up, 180 behind, 270 below).
        let lateral = asin(max(-1, min(1, x))) / degToRad
        var polar = atan2(z, y) / degToRad
        if polar < -90 { polar += 360 }
        for k in 0 ..< 5 {
            let tau = SpatialProcessor.pinnaA[k] * cos(lateral / 2 * degToRad) * sin(SpatialProcessor.pinnaD[k] * (90 - polar) * degToRad)
                + SpatialProcessor.pinnaB[k]
            g.pinnaDelay[k] = Float(max(1, tau) * pinnaScale)
        }
        return g
    }

    /// Brown & Duda ITD, in units of a/c: (1 - cos θ) in front of the ear axis, then the arc.
    private static func itd(_ theta: Double) -> Double {
        let half = Double.pi / 2
        return theta < half ? 1 - cos(theta) : 1 + (theta - half)
    }

    /// Brown & Duda head-shadow shelf for an ear at angle `theta` from the source:
    /// H(s) = (w + αs) / (w + s), w = 2c/a, bilinear-transformed.
    private func shelf(theta: Double) -> ShelfCoefficients {
        let alphaMin = 0.1, thetaMin = 150.0
        let deg = theta * 180 / Double.pi
        let alpha = (1 + alphaMin / 2) + (1 - alphaMin / 2) * cos(deg / thetaMin * Double.pi)
        let w = shadowW, k = shadowK
        return ShelfCoefficients(
            b0: Float((w + alpha * k) / (w + k)),
            b1: Float((w - alpha * k) / (w + k)),
            a1: Float((w - k) / (w + k))
        )
    }

    @inline(__always)
    private static func read(_ line: [Float], _ pos: Int, _ delay: Float, _ mask: Int) -> Float {
        let whole = Int(delay)
        let frac = delay - Float(whole)
        let a = line[(pos - whole) & mask]
        let b = line[(pos - whole - 1) & mask]
        return a + (b - a) * frac
    }

    /// Gentle safety clip: transparent below 0.9, never past 1.
    @inline(__always)
    private static func soft(_ x: Float) -> Float {
        let ax = abs(x)
        if ax <= 0.9 { return x }
        let over = (ax - 0.9) / 0.1
        let y = 0.9 + 0.1 * over / (1 + over)
        return x < 0 ? -y : y
    }
}

/// The per-ear parameters for one position on the path.
struct Geometry {
    var delayL: Float = 0, delayR: Float = 0
    var gainL: Float = 1, gainR: Float = 1
    var shadowL = ShelfCoefficients(), shadowR = ShelfCoefficients()
    var back: Float = 0
    /// The five pinna reflection delays in samples (lanes 5-7 unused).
    var pinnaDelay: SIMD8<Float> = [2, 4, 7, 11, 13, 0, 0, 0]
}

struct ShelfCoefficients {
    var b0: Float = 1, b1: Float = 0, a1: Float = 0
}

/// First-order shelf: y = b0 x + b1 x[n-1] - a1 y[n-1].
struct Shelf {
    private var x1: Float = 0, y1: Float = 0

    @inline(__always)
    mutating func process(_ x: Float, _ c: ShelfCoefficients) -> Float {
        let y = c.b0 * x + c.b1 * x1 - c.a1 * y1
        x1 = x
        y1 = y
        return y
    }
}

struct OnePole {
    var state: Float = 0

    static func coefficient(hz: Double, sampleRate: Double) -> Float {
        Float(1 - exp(-2 * Double.pi * hz / sampleRate))
    }

    @inline(__always)
    mutating func low(_ x: Float, _ c: Float) -> Float {
        state += c * (x - state)
        return state
    }
}

/// Freeverb-style mono-in reverb: parallel damped combs into series allpasses.
struct Room {
    private var combs: [[Float]]
    private var combPos: [Int]
    private var combStore: [Float]
    private var aps: [[Float]]
    private var apPos: [Int]
    private let feedback: Float = 0.78
    private let damp: Float = 0.3

    init(combs lengths: [Int], allpasses apLengths: [Int], scale: Double) {
        combs = lengths.map { [Float](repeating: 0, count: max(1, Int(Double($0) * scale))) }
        combPos = Array(repeating: 0, count: lengths.count)
        combStore = Array(repeating: 0, count: lengths.count)
        aps = apLengths.map { [Float](repeating: 0, count: max(1, Int(Double($0) * scale))) }
        apPos = Array(repeating: 0, count: apLengths.count)
    }

    @inline(__always)
    mutating func process(_ x: Float) -> Float {
        var out: Float = 0
        for k in 0 ..< combs.count {
            let y = combs[k][combPos[k]]
            combStore[k] = y * (1 - damp) + combStore[k] * damp
            combs[k][combPos[k]] = x + combStore[k] * feedback
            combPos[k] += 1
            if combPos[k] == combs[k].count { combPos[k] = 0 }
            out += y
        }
        out *= 0.25
        for k in 0 ..< aps.count {
            let b = aps[k][apPos[k]]
            aps[k][apPos[k]] = out + b * 0.5
            out = b - out
            apPos[k] += 1
            if apPos[k] == aps[k].count { apPos[k] = 0 }
        }
        return out
    }
}
