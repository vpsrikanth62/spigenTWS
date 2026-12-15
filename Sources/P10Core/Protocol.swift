import Foundation

/// Wire format of the Spigen SA-TW P10 (a rebadged QCY HT07), service A001.
///
/// Commands go to characteristic 1001 as `FF <len> <id> <n> <n bytes>`.
/// State arrives on 1002 as `FF <len> (<id> <n> <n bytes>)*`.
public enum P10 {
    public static let service = "A001"

    public enum Characteristic: String, CaseIterable {
        case version = "0007"
        case battery = "0008"
        case equalizer = "000B"
        case touchKeys = "000D"
        case command = "1001"
        case status = "1002"
    }

    public enum Feature: UInt8 {
        case reset = 0x01
        case gaming = 0x09
        case noise = 0x0C
        case sleep = 0x10
        case balance = 0x16
        case name = 0x18
        case query = 0xFE
    }

    public static let maxNameBytes = 32

    // MARK: Commands

    public static func command(_ feature: Feature, _ payload: [UInt8]) -> Data {
        Data([0xFF, UInt8(payload.count + 2), feature.rawValue, UInt8(payload.count)] + payload)
    }

    public static func setNoise(_ mode: NoiseMode) -> Data { command(.noise, [mode.code]) }
    public static func setGaming(_ on: Bool) -> Data { command(.gaming, [on ? 1 : 2]) }
    public static func setSleep(_ on: Bool) -> Data { command(.sleep, [on ? 1 : 2]) }
    /// 0 is fully left, 50 is centred, 100 is fully right.
    public static func setBalance(_ value: Int) -> Data { command(.balance, [UInt8(min(max(value, 0), 100))]) }
    public static func queryName() -> Data { command(.query, [Feature.name.rawValue]) }
    public static func resetToDefaults() -> Data { command(.reset, []) }

    /// Returns nil when the name is blank or longer than the earbuds can store.
    public static func setName(_ name: String) -> Data? {
        let bytes = [UInt8](name.trimmingCharacters(in: .whitespacesAndNewlines).utf8)
        guard !bytes.isEmpty, bytes.count <= maxNameBytes else { return nil }
        return command(.name, bytes)
    }

    // MARK: Parsing

    /// Splits a status packet into feature id -> payload. Malformed packets yield nil.
    public static func parseStatus(_ data: Data) -> [UInt8: [UInt8]]? {
        let b = [UInt8](data)
        guard b.count > 2, b[0] == 0xFF, b.count == Int(b[1]) + 2 else { return nil }
        var result: [UInt8: [UInt8]] = [:]
        var i = 2
        while i < b.count {
            guard i + 1 < b.count else { return nil }
            let end = i + 2 + Int(b[i + 1])
            guard end <= b.count else { return nil }
            result[b[i]] = Array(b[(i + 2)..<end])
            i = end
        }
        return result
    }

    public static func parseName(_ payload: [UInt8]) -> String? {
        let text = String(decoding: payload.prefix { $0 != 0 }, as: UTF8.self)
        return text.isEmpty ? nil : text
    }

    /// Six bytes: left x.y.z then right x.y.z.
    public static func parseVersion(_ data: Data) -> (left: String, right: String)? {
        guard data.count == 6 else { return nil }
        let b = data.map(String.init)
        return (b[0...2].joined(separator: "."), b[3...5].joined(separator: "."))
    }

    /// Bluetooth Classic addresses of the (primary, secondary) earbuds carried in the
    /// BLE advertisement, or nil if the advertisement is not from a P10.
    public static func advertisedAddresses(_ manufacturerData: Data) -> [String]? {
        let b = [UInt8](manufacturerData)
        guard b.count >= 26, b[0] == 0x2C, b[1] == 0x52, b[2] == 0x4D, b[3] == 0x4D else { return nil }
        // Each address is stored with its bytes shuffled in this order.
        let order = [1, 0, 2, 5, 4, 3]
        func address(at start: Int) -> String {
            let octets: [String] = order.map { String(format: "%02X", b[start + $0]) }
            return octets.joined(separator: ":")
        }
        return [address(at: 13), address(at: 20)]
    }
}

// MARK: - Noise control

public enum NoiseMode: Equatable, Hashable {
    case off
    case anc(ANCScene, level: Int)
    case transparency(level: Int)
    case voiceEnhance

    public static let transparencyLevels = 1...6
    public static let defaultANC = NoiseMode.anc(.noisy, level: 3)
    public static let defaultTransparency = NoiseMode.transparency(level: 4)

    public var code: UInt8 {
        switch self {
        case .off: return 2
        case let .anc(scene, level):
            let r = scene.levels
            return scene.baseCode + UInt8(min(max(level, r.lowerBound), r.upperBound) - 1)
        case let .transparency(level): return 160 + UInt8(min(max(level, 1), 6))
        case .voiceEnhance: return 160
        }
    }

    public init?(code: UInt8) {
        switch code {
        case 2: self = .off
        case 160: self = .voiceEnhance
        case 161...166: self = .transparency(level: Int(code) - 160)
        default:
            for scene in ANCScene.allCases {
                let level = Int(code) - Int(scene.baseCode) + 1
                if scene.levels.contains(level) { self = .anc(scene, level: level); return }
            }
            return nil
        }
    }
}

public enum ANCScene: String, CaseIterable, Identifiable {
    case indoor = "Indoor", commuting = "Commuting", noisy = "Noisy", wind = "Anti-wind"
    public var id: String { rawValue }
    public var baseCode: UInt8 {
        switch self {
        case .indoor: return 65
        case .commuting: return 81
        case .noisy: return 97
        case .wind: return 113
        }
    }
    public var levels: ClosedRange<Int> { self == .wind ? 1...1 : 1...3 }
}

// MARK: - Equalizer

public struct EQSetting: Equatable {
    public static let frequencies = ["31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"]
    public static let range = -8...8
    public static let customID: UInt8 = 0xFF
    public static let presets: [(name: String, setting: EQSetting)] = [
        ("Default", EQSetting(id: 1, bands: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0])),
        ("Pop", EQSetting(id: 2, bands: [-6, 5, -3, -2, 5, 4, -4, -3, 6, 4])),
        ("Bass", EQSetting(id: 3, bands: [6, 5, 4, 3, 0, 0, 0, 0, 0, 0])),
        ("Rock", EQSetting(id: 4, bands: [5, 4, 2, 1, -3, -4, 2, 1, 4, 5])),
        ("Soft", EQSetting(id: 5, bands: [5, -5, -4, -4, 3, 2, 4, 4, 0, 0])),
        ("Classic", EQSetting(id: 6, bands: [5, 5, 1, 2, -1, 1, -4, -6, -7, -8])),
    ]

    public var id: UInt8
    public var bands: [Int]

    public init(id: UInt8, bands: [Int]) {
        precondition(bands.count == Self.frequencies.count)
        self.id = id
        self.bands = bands.map { min(max($0, Self.range.lowerBound), Self.range.upperBound) }
    }

    public init?(data: Data) {
        guard data.count == Self.frequencies.count + 1, let first = data.first else { return nil }
        self.init(id: first, bands: data.dropFirst().map { Int(Int8(bitPattern: $0)) })
    }

    public var data: Data { Data([id] + bands.map { UInt8(bitPattern: Int8($0)) }) }
    public var presetName: String? { Self.presets.first { $0.setting.id == id }?.name }
}

/// Tuned presets, stored on the earbuds as custom curves.
///
/// No measured response of these earbuds is published, so the curves start from what
/// reviews of the same hardware (QCY HT07) agree on: thick mid-bass, recessed centre mids,
/// lifted 3-9 kHz and roll-off above 10 kHz. "Reference" counters that; the rest build on it.
/// The equalizer has no preamp, so bands up to 8 kHz are only ever cut, which rules out
/// clipping. 16 kHz may rise by up to 3 dB because music has little energy there.
public struct TunedEQ: Identifiable {
    public let name: String
    public let note: String
    public let bands: [Int]
    public var id: String { name }

    public static let all = [
        TunedEQ(name: "Reference", note: "Most neutral. Tightens mid-bass and eases sharp treble.",
                bands: [-1, -2, -4, -3, -1, 0, -1, -3, -2, 1]),
        TunedEQ(name: "Deep Reference", note: "Reference with fuller sub-bass that stays out of the vocals.",
                bands: [0, -3, -7, -6, -4, -3, -4, -6, -5, -2]),
        TunedEQ(name: "Warm Analog", note: "Rich and relaxed, with soft treble for long sessions.",
                bands: [0, 0, -1, -1, 0, 0, -2, -5, -5, -2]),
        TunedEQ(name: "Clear Vocals", note: "Brings singers and acoustic instruments forward.",
                bands: [-6, -6, -7, -5, -2, 0, -1, -5, -5, -2]),
        TunedEQ(name: "Fine Detail", note: "Bright and airy. Can sound sharp on harsh recordings.",
                bands: [-2, -3, -5, -4, -2, 0, 0, 0, 0, 3]),
        TunedEQ(name: "Club", note: "Strong sub-bass and punch for electronic and hip-hop.",
                bands: [0, -1, -6, -8, -7, -6, -5, -6, -5, -2]),
        TunedEQ(name: "ANC Balance", note: "Leaner bass, for when ANC makes the low end heavy.",
                bands: [-5, -5, -5, -3, -1, 0, -1, -3, -2, 2]),
        TunedEQ(name: "Spoken Word", note: "Podcasts, audiobooks and calls. Not for music.",
                bands: [-8, -8, -8, -6, -3, 0, -1, -4, -6, -6]),
    ]

    public static func matching(_ setting: EQSetting?) -> TunedEQ? {
        guard let setting, setting.id == EQSetting.customID else { return nil }
        return all.first { $0.bands == setting.bands }
    }
}

// MARK: - Battery

public struct Battery: Equatable {
    public struct Level: Equatable {
        public let percent: Int
        public let charging: Bool
        init(_ byte: UInt8) { percent = Int(byte & 0x7F); charging = byte & 0x80 != 0 }
    }
    /// nil means that part is not reporting (for example the case while it is shut).
    public let left, right, box: Level?

    public init?(data: Data) {
        let b = [UInt8](data)
        guard b.count == 3 else { return nil }
        func level(_ x: UInt8) -> Level? { x & 0x7F == 0 ? nil : Level(x) }
        left = level(b[0]); right = level(b[1]); box = level(b[2])
    }
}

// MARK: - Touch controls

public enum TouchAction: UInt8, CaseIterable, Identifiable {
    case none = 0, playPause = 1, previous = 2, next = 3, assistant = 4
    case volumeUp = 5, volumeDown = 6, gaming = 7, noise = 11
    public var id: UInt8 { rawValue }
    public var title: String {
        switch self {
        case .none: return "None"
        case .playPause: return "Play / pause"
        case .previous: return "Previous track"
        case .next: return "Next track"
        case .assistant: return "Voice assistant"
        case .volumeUp: return "Volume up"
        case .volumeDown: return "Volume down"
        case .gaming: return "Gaming mode"
        case .noise: return "Noise control"
        }
    }
}

public enum TouchKey: UInt8, CaseIterable {
    case singleLeft = 1, singleRight, doubleLeft, doubleRight, tripleLeft, tripleRight

    public static let gestures: [(title: String, left: TouchKey, right: TouchKey)] = [
        ("Single tap", .singleLeft, .singleRight),
        ("Double tap", .doubleLeft, .doubleRight),
        ("Triple tap", .tripleLeft, .tripleRight),
    ]

    public static func data(_ key: TouchKey, _ action: TouchAction) -> Data { Data([key.rawValue, action.rawValue]) }

    public static func parse(_ data: Data) -> [TouchKey: TouchAction] {
        let b = [UInt8](data)
        var result: [TouchKey: TouchAction] = [:]
        for i in stride(from: 0, to: b.count - 1, by: 2) {
            if let key = TouchKey(rawValue: b[i]), let action = TouchAction(rawValue: b[i + 1]) { result[key] = action }
        }
        return result
    }
}
