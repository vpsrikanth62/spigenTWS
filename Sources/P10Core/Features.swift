import Foundation

// Platform-neutral logic for the features above the protocol. Mirrored by Features.kt in the
// Android app; change both together.

// MARK: - Find my EQ

/// Builds an equalizer from blind comparisons. Each round plays two curves that differ in one
/// trait. The first pass takes big steps, the second refines. Pairs are matched in loudness,
/// because people reliably prefer whichever is louder.
public struct EQFinder: Equatable {
    public enum Answer: Equatable { case a, b, same }

    public static let rounds = 8
    static let traits: [[Double]] = [
        [1, 1, 0.5, 0, 0, 0, 0, 0, 0, 0],      // bass
        [0, 0, 0.5, 1, 0.7, 0, 0, 0, 0, 0],    // body
        [0, 0, 0, 0, 0, 0.3, 1, 0.7, 0, 0],    // presence
        [0, 0, 0, 0, 0, 0, 0, 0.5, 1, 1],      // treble
    ]
    /// Rough share of perceived loudness per band in typical music.
    static let weights = [0.02, 0.08, 0.12, 0.14, 0.16, 0.16, 0.14, 0.10, 0.06, 0.02]

    public private(set) var answers: [Answer] = []
    /// Whether A is the stronger version in each round. Random, so position gives nothing away.
    let aIsMore: [Bool]

    public init(aIsMore: [Bool] = (0..<rounds).map { _ in Bool.random() }) {
        precondition(aIsMore.count == Self.rounds)
        self.aIsMore = aIsMore
    }

    public var round: Int { answers.count }
    public var isDone: Bool { answers.count >= Self.rounds }
    public mutating func answer(_ answer: Answer) { if !isDone { answers.append(answer) } }
    public mutating func undo() { _ = answers.popLast() }

    private static func step(_ round: Int) -> Double { round < traits.count ? 2.5 : 1.25 }

    private var amounts: [Double] {
        var p = [Double](repeating: 0, count: Self.traits.count)
        for (i, answer) in answers.enumerated() where answer != .same {
            p[i % p.count] += (answer == .a) == aIsMore[i] ? Self.step(i) : -Self.step(i)
        }
        return p
    }

    /// The two curves to compare now, or nil when finished.
    public var pair: (a: [Int], b: [Int])? {
        guard !isDone else { return nil }
        var more = amounts, less = amounts
        more[round % more.count] += Self.step(round)
        less[round % less.count] -= Self.step(round)
        let (m, l) = Self.matched(Self.curve(more), Self.curve(less))
        return aIsMore[round] ? (m, l) : (l, m)
    }

    public var result: [Int] { Self.curve(amounts) }

    /// Adds traits to the Reference curve, then lowers it so nothing up to 8 kHz is boosted.
    static func curve(_ amounts: [Double]) -> [Int] {
        var bands = TunedEQ.all[0].bands.map(Double.init)
        for (trait, amount) in zip(traits, amounts) { for i in bands.indices { bands[i] += trait[i] * amount } }
        let top = bands.prefix(9).max()!
        return bands.enumerated().map { i, v in min(max(Int((v - top).rounded()), -8), i == 9 ? 3 : 0) }
    }

    public static func loudness(_ bands: [Int]) -> Double {
        10 * log10(zip(bands, weights).map { pow(10, Double($0) / 10) * $1 }.reduce(0, +))
    }

    /// Lowers the louder curve until the two are within about half a decibel.
    public static func matched(_ a: [Int], _ b: [Int]) -> ([Int], [Int]) {
        func lower(_ x: [Int], to target: Double) -> [Int] {
            var best = x
            for shift in 0...8 {
                let y = x.map { max($0 - shift, -8) }
                if abs(loudness(y) - target) < abs(loudness(best) - target) { best = y }
            }
            return best
        }
        let la = loudness(a), lb = loudness(b)
        return la > lb ? (lower(a, to: lb), b) : (a, lower(b, to: la))
    }
}

// MARK: - Scenes

/// A named set of settings applied together.
public struct BudScene: Codable, Equatable, Identifiable {
    public var id: String
    public var name: String
    public var noise: UInt8
    public var eqID: UInt8
    public var bands: [Int]
    public var gaming: Bool
    public var sleep: Bool

    public init(id: String = UUID().uuidString, name: String, noise: NoiseMode, eq: EQSetting, gaming: Bool = false, sleep: Bool = false) {
        self.id = id; self.name = name; self.noise = noise.code
        eqID = eq.id; bands = eq.bands
        self.gaming = gaming; self.sleep = sleep
    }

    public var noiseMode: NoiseMode { NoiseMode(code: noise) ?? .off }
    public var eq: EQSetting { EQSetting(id: eqID, bands: bands) }

    public func matches(noise: NoiseMode?, eq: EQSetting?, gaming: Bool?, sleep: Bool?) -> Bool {
        noise == noiseMode && eq == self.eq && gaming == self.gaming && sleep == self.sleep
    }

    public static let defaults: [BudScene] = {
        func tuned(_ name: String) -> EQSetting { EQSetting(id: EQSetting.customID, bands: TunedEQ.all.first { $0.name == name }!.bands) }
        return [
            BudScene(id: "commute", name: "Commute", noise: .anc(.commuting, level: 3), eq: tuned("Deep Reference")),
            BudScene(id: "focus", name: "Focus", noise: .anc(.indoor, level: 2), eq: tuned("Reference")),
            BudScene(id: "outdoors", name: "Outdoors", noise: .transparency(level: 4), eq: tuned("Reference")),
            BudScene(id: "gaming", name: "Gaming", noise: .anc(.indoor, level: 3), eq: tuned("Fine Detail"), gaming: true),
            BudScene(id: "bedtime", name: "Bedtime", noise: .anc(.indoor, level: 1), eq: tuned("Warm Analog"), sleep: true),
        ]
    }()
}

// MARK: - Battery history

public struct BatterySample: Codable, Equatable {
    /// Seconds since 1970.
    public var time: Double
    public var left: Int?
    public var right: Int?
    public var leftCharging = false
    public var rightCharging = false

    public init(time: Double, left: Int?, right: Int?, leftCharging: Bool = false, rightCharging: Bool = false) {
        self.time = time; self.left = left; self.right = right
        self.leftCharging = leftCharging; self.rightCharging = rightCharging
    }
    public init(time: Double, battery: Battery) {
        self.init(time: time, left: battery.left?.percent, right: battery.right?.percent,
                  leftCharging: battery.left?.charging ?? false, rightCharging: battery.right?.charging ?? false)
    }
}

public enum Side: String, CaseIterable, Codable {
    case left = "Left", right = "Right"
    func level(_ s: BatterySample) -> Int? { self == .left ? s.left : s.right }
    func charging(_ s: BatterySample) -> Bool { self == .left ? s.leftCharging : s.rightCharging }
}

public enum BatteryHistory {
    /// Readings further apart than this are treated as separate listening sessions.
    public static let maxGap = 45.0 * 60
    public static let keep = 90.0 * 86_400

    public static func adding(_ sample: BatterySample, to list: [BatterySample]) -> [BatterySample] {
        guard sample.left != nil || sample.right != nil else { return list }
        if let last = list.last {
            var same = sample; same.time = last.time
            if sample.time < last.time || (same == last && sample.time - last.time < 15 * 60) { return list }
        }
        return list.filter { $0.time > sample.time - keep } + [sample]
    }

    public struct Run: Equatable { public var start, end: Double; public var drop: Int; var hours: Double { (end - start) / 3600 } }

    /// Stretches where an earbud was in use: not charging, no long gap, level not rising.
    static func runs(_ list: [BatterySample], _ side: Side) -> [Run] {
        var out: [Run] = [], first: BatterySample?, last: BatterySample?
        func close() {
            if let f = first, let l = last, l.time > f.time { out.append(Run(start: f.time, end: l.time, drop: side.level(f)! - side.level(l)!)) }
            first = nil; last = nil
        }
        for s in list {
            guard let level = side.level(s), !side.charging(s) else { close(); continue }
            if let l = last, s.time - l.time > maxGap || level > side.level(l)! { close() }
            if first == nil { first = s }
            last = s
        }
        close()
        return out
    }

    /// Percent per hour, or nil without enough listening to judge.
    static func rate(_ runs: [Run], minHours: Double) -> Double? {
        let hours = runs.map(\.hours).reduce(0, +), drop = runs.map(\.drop).reduce(0, +)
        return hours >= minHours && drop >= 3 ? Double(drop) / hours : nil
    }

    public struct Summary: Equatable {
        /// Listening time left for the earbud that will run out first.
        public var hoursLeft: Double?
        /// Hours a full charge lasts, from the last 30 days.
        public var fullCharge: Double?
        /// The same from more than 30 days ago, for spotting wear.
        public var fullChargeBefore: Double?
        /// The earbud that drains clearly faster, and by what percentage.
        public var faster: Side?
        public var fasterBy: Int?
        public init() {}
    }

    public static func summary(_ list: [BatterySample], now: Double) -> Summary {
        var out = Summary(), recent: [Side: Double] = [:], before: [Double] = [], left: [Double] = []
        for side in Side.allCases {
            let all = runs(list, side), split = now - 30 * 86_400
            recent[side] = rate(all.filter { $0.end >= split }, minHours: 1)
            if let r = rate(all.filter { $0.end < split }, minHours: 3) { before.append(r) }
            guard let last = list.last, let level = side.level(last), !side.charging(last), now - last.time <= maxGap else { continue }
            let current = all.last.flatMap { $0.end == last.time ? rate([$0], minHours: 1.0 / 3) : nil }
            if let r = current ?? recent[side] { left.append(Double(level) / r) }
        }
        out.hoursLeft = left.min()
        out.fullCharge = recent.values.max().map { 100 / $0 }
        out.fullChargeBefore = before.max().map { 100 / $0 }
        if let l = recent[.left], let r = recent[.right], max(l, r) / min(l, r) >= 1.25 {
            out.faster = l > r ? .left : .right
            out.fasterBy = Int(((max(l, r) / min(l, r) - 1) * 100).rounded())
        }
        return out
    }

    /// Points for a chart line, split where there is no data so gaps are not drawn over.
    public static func segments(_ list: [BatterySample], _ side: Side, since: Double) -> [[(time: Double, percent: Int)]] {
        var out: [[(time: Double, percent: Int)]] = [], lastTime = -Double.infinity
        for s in list where s.time >= since {
            guard let level = side.level(s) else { lastTime = -.infinity; continue }
            if s.time - lastTime > maxGap { out.append([]) }
            out[out.count - 1].append((s.time, level))
            lastTime = s.time
        }
        return out
    }

    /// "3 h 20 min", rounded to what the estimate can support.
    public static func duration(_ hours: Double) -> String {
        let minutes = max(5, Int((hours * 60 / 5).rounded()) * 5)
        if minutes < 60 { return "\(minutes) min" }
        let rounded = minutes >= 180 ? Int((Double(minutes) / 15).rounded()) * 15 : minutes
        return rounded % 60 == 0 ? "\(rounded / 60) h" : "\(rounded / 60) h \(rounded % 60) min"
    }
}

// MARK: - Battery alerts

/// Decides when to warn, once per discharge, so a level hovering at the limit stays quiet.
public struct BatteryAlerts: Codable, Equatable {
    public struct Message: Equatable { public let title, body: String }
    public static let thresholds = [10, 20, 30]

    private var warned: Set<Side> = []
    private var warnedUneven = false
    public init() {}

    public mutating func check(_ s: BatterySample, threshold: Int) -> Message? {
        var low: [(Side, Int)] = []
        for side in Side.allCases {
            guard let level = side.level(s) else { continue }
            if side.charging(s) || level >= threshold + 5 { warned.remove(side) }
            else if level <= threshold, warned.insert(side).inserted { low.append((side, level)) }
        }
        let both = s.left.flatMap { l in s.right.map { (l, $0) } }
        let uneven = both.map { abs($0.0 - $0.1) >= 25 && !s.leftCharging && !s.rightCharging } ?? false
        if let both, abs(both.0 - both.1) <= 10 { warnedUneven = false }
        if low.count == 2 { return Message(title: "Earbuds are low", body: "Left \(low[0].1)%, right \(low[1].1)%. Put them in the case to charge.") }
        if let (side, level) = low.first {
            if uneven { warnedUneven = true }
            return Message(title: "\(side.rawValue) earbud is at \(level)%", body: "Put it in the case to charge.")
        }
        if uneven, !warnedUneven, let both {
            warnedUneven = true
            let side: Side = both.0 < both.1 ? .left : .right
            return Message(title: "\(side.rawValue) earbud is running down faster", body: "Left \(both.0)%, right \(both.1)%.")
        }
        return nil
    }
}

// MARK: - Find my buds

public enum Proximity: String, CaseIterable {
    case here = "Right here", close = "Close", nearby = "Nearby", far = "Far away"

    /// Bluetooth signal strength only hints at distance; walls and bodies weaken it.
    public init(rssi: Double) {
        switch rssi {
        case (-55)...: self = .here
        case (-68)...: self = .close
        case (-82)...: self = .nearby
        default: self = .far
        }
    }
    public static func smooth(_ old: Double?, _ new: Double) -> Double { old.map { $0 * 0.6 + new * 0.4 } ?? new }
    /// 0 (far) to 1 (here), for a meter.
    public static func strength(_ rssi: Double) -> Double { min(max((rssi + 95) / 45, 0), 1) }
}

/// Two rising chirps, then a pause. Starts quiet and grows, in case the earbuds are being worn.
public enum FindTone {
    public static let rampSeconds = 8.0
    public static func sample(_ n: Int, rate: Double) -> Float {
        let t = Double(n) / rate, inCycle = t.truncatingRemainder(dividingBy: 1.3)
        let chirp = inCycle < 0.35 ? inCycle : (inCycle >= 0.45 && inCycle < 0.8 ? inCycle - 0.45 : -1)
        guard chirp >= 0 else { return 0 }
        let phase = 2 * Double.pi * (900 * chirp + (2800 - 900) / (2 * 0.35) * chirp * chirp)
        let edge = min(1, min(chirp, 0.35 - chirp) / 0.01)
        let volume = 0.03 + 0.87 * pow(min(t / rampSeconds, 1), 2)
        return Float(sin(phase) * edge * volume)
    }
}
