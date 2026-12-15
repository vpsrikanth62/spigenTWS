import Foundation
import P10Core

// Byte strings below were captured from a real SA-TW P10 (firmware 2.0.1).
func bytes(_ s: String) -> Data { Data(s.split(separator: " ").map { UInt8($0, radix: 16)! }) }
var failures = 0
func check(_ name: String, _ ok: Bool) { print(ok ? "ok   " : "FAIL ", name); if !ok { failures += 1 } }

let status = P10.parseStatus(bytes("ff 14 06 01 01 08 03 37 37 0f 09 01 02 0c 01 a4 10 01 00 16 01 32"))
check("status gaming", status?[0x09] == [2])
check("status noise", status?[0x0C].flatMap { NoiseMode(code: $0[0]) } == .transparency(level: 4))
check("status balance", status?[0x16] == [50])
check("truncated status rejected", P10.parseStatus(bytes("ff 14 06 01")) == nil)
check("overlong item rejected", P10.parseStatus(bytes("ff 03 0c 09 01")) == nil)
check("odd trailing byte rejected", P10.parseStatus(bytes("ff 04 0c 01 01 09")) == nil)

check("noise packet", P10.setNoise(.anc(.noisy, level: 3)) == bytes("ff 03 0c 01 63"))
check("gaming packet", P10.setGaming(true) == bytes("ff 03 09 01 01") && P10.setGaming(false) == bytes("ff 03 09 01 02"))
check("sleep packet", P10.setSleep(true) == bytes("ff 03 10 01 01"))
check("balance packet clamps", P10.setBalance(40) == bytes("ff 03 16 01 28") && P10.setBalance(900) == bytes("ff 03 16 01 64"))
check("name query packet", P10.queryName() == bytes("ff 03 fe 01 18"))
check("reset packet", P10.resetToDefaults() == bytes("ff 02 01 00"))
check("rename packet", P10.setName(" ab ") == bytes("ff 04 18 02 61 62"))
check("rename limits", P10.setName("  ") == nil && P10.setName(String(repeating: "é", count: 17)) == nil)

let name = P10.parseStatus(bytes("ff 22 18 20 70 6f 74 61 74 6f 20 62 75 64 73" + String(repeating: " 00", count: 21)))
check("name reply", name?[0x18].flatMap(P10.parseName) == "potato buds")

for code in [2, 160] + Array(65...67) + Array(81...83) + Array(97...99) + [113] + Array(161...166) {
    check("noise code \(code) round-trips", NoiseMode(code: UInt8(code))?.code == UInt8(code))
}
check("unknown noise codes rejected", [0, 68, 114, 167].allSatisfy { NoiseMode(code: UInt8($0)) == nil })

let eq = bytes("ff 01 00 fe fe 01 01 ff 00 01 02")
check("eq parse", EQSetting(data: eq)?.bands == [1, 0, -2, -2, 1, 1, -1, 0, 1, 2])
check("eq round-trips", EQSetting(data: eq)?.data == eq)
check("eq bass preset", EQSetting.presets[2].setting.data == bytes("03 06 05 04 03 00 00 00 00 00 00"))

for t in TunedEQ.all {
    check("tuned \(t.name) is valid and cannot clip", t.bands.count == 10 && t.bands.allSatisfy(EQSetting.range.contains)
        && t.bands.prefix(9).allSatisfy { $0 <= 0 } && t.bands[9] <= 3)
}
check("tuned presets are unique", Set(TunedEQ.all.map(\.bands)).count == TunedEQ.all.count && Set(TunedEQ.all.map(\.name)).count == TunedEQ.all.count)
check("tuned match", TunedEQ.matching(EQSetting(id: 0xFF, bands: TunedEQ.all[0].bands))?.name == "Reference")

let battery = Battery(data: bytes("cc 50 00"))
check("battery", battery?.left?.percent == 76 && battery?.left?.charging == true && battery?.right?.charging == false && battery?.box == nil)

let keys = TouchKey.parse(bytes("01 00 02 00 03 0b 04 01 05 02 06 03 07 00 08 00 00 00 00 00"))
check("touch keys", keys.count == 6 && keys[.doubleLeft] == .noise && keys[.tripleRight] == .next)
check("touch key packet", TouchKey.data(.tripleRight, .playPause) == bytes("06 01"))

check("version", P10.parseVersion(bytes("02 00 01 02 00 01"))?.left == "2.0.1")
// Synthetic addresses: 02:11:22:33:44:55 and 02:11:22:66:77:88.
let adv = "2c 52 4d 4d 2d 00 6e 4c 50 00 d1 ce 84 11 02 22 55 44 33 03 11 02 22 88 77 66"
check("advertised addresses", P10.advertisedAddresses(bytes(adv)) == ["02:11:22:33:44:55", "02:11:22:66:77:88"])
check("other devices ignored", P10.advertisedAddresses(bytes("4c 00 4d 4d")) == nil)

// MARK: Features

func walk(_ f: EQFinder, _ visit: (EQFinder) -> Void) {
    visit(f)
    if !f.isDone { for a in [EQFinder.Answer.a, .b, .same] { var g = f; g.answer(a); walk(g, visit) } }
}
var pairsDiffer = true, valid = true, worstMatch = 0.0
func fine(_ b: [Int]) -> Bool { b.count == 10 && b.prefix(9).allSatisfy { (-8...0).contains($0) } && (-8...3).contains(b[9]) }
walk(EQFinder(aIsMore: [true, false, true, false, true, false, true, false])) { f in
    if let p = f.pair {
        pairsDiffer = pairsDiffer && p.a != p.b
        valid = valid && fine(p.a) && fine(p.b)
        worstMatch = max(worstMatch, abs(EQFinder.loudness(p.a) - EQFinder.loudness(p.b)))
    } else { valid = valid && fine(f.result) }
}
check("finder: every path has two different, valid curves", pairsDiffer && valid)
check("finder: pairs match in loudness (worst \(String(format: "%.2f", worstMatch)) dB)", worstMatch <= 0.75)
var bass = EQFinder(aIsMore: Array(repeating: true, count: 8)); bass.answer(.a)
for _ in 0..<7 { bass.answer(.same) }
check("finder: choosing more bass gives more bass", bass.result[0] - bass.result[5] > TunedEQ.all[0].bands[0] - TunedEQ.all[0].bands[5])
var flat = EQFinder(); for _ in 0..<8 { flat.answer(.same) }
check("finder: no preference gives Reference", flat.result == TunedEQ.all[0].bands)
var flip = EQFinder(aIsMore: Array(repeating: false, count: 8)); flip.answer(.b); for _ in 0..<7 { flip.answer(.same) }
check("finder: order does not matter", flip.result == bass.result)
var back = EQFinder(aIsMore: Array(repeating: true, count: 8)); back.answer(.a); back.undo()
check("finder: undo", back.round == 0)

func drain(_ start: Double, hours: Double, from: Int, left: Double, right: Double) -> [BatterySample] {
    stride(from: 0.0, through: hours * 60, by: 10).map { m in
        BatterySample(time: start + m * 60, left: from - Int((left * m / 60).rounded()), right: from - Int((right * m / 60).rounded()))
    }
}
let now = 1_800_000_000.0
let today = drain(now - 2 * 3600, hours: 2, from: 100, left: 20, right: 15)
let sum = BatteryHistory.summary(today, now: now)
check("history: time left follows the weaker bud", abs(sum.hoursLeft! - 3) < 0.05)
check("history: full charge", abs(sum.fullCharge! - 5) < 0.05)
check("history: faster side", sum.faster == .left && sum.fasterBy == 33)
check("history: no guess from little data", BatteryHistory.summary(Array(today.prefix(2)), now: now - 6600).hoursLeft == nil)
check("history: stale data gives no time left", BatteryHistory.summary(today, now: now + 7200).hoursLeft == nil)
let old = drain(now - 60 * 86_400, hours: 4, from: 100, left: 14, right: 14)
check("history: wear", abs(BatteryHistory.summary(old + today, now: now).fullChargeBefore! - 100 / 14) < 0.1)
var log: [BatterySample] = []
for s in [BatterySample(time: 0, left: 50, right: 50), .init(time: 60, left: 50, right: 50), .init(time: 120, left: 49, right: 50), .init(time: 1100, left: 49, right: 50), .init(time: 1200, left: nil, right: nil)] { log = BatteryHistory.adding(s, to: log) }
check("history: skips repeats, keeps changes", log.map(\.time) == [0, 120, 1100])
check("history: forgets after 90 days", BatteryHistory.adding(.init(time: 91 * 86_400, left: 1, right: 1), to: log).count == 1)
check("history: gaps split the line", BatteryHistory.segments(today + [.init(time: now + 9000, left: 40, right: nil)], .left, since: 0).count == 2)
check("history: durations", [0.02, 0.5, 1, 2.1, 3.36].map(BatteryHistory.duration) == ["5 min", "30 min", "1 h", "2 h 5 min", "3 h 15 min"])

var alerts = BatteryAlerts()
func level(_ l: Int?, _ r: Int?, _ c: Bool = false) -> String? { alerts.check(.init(time: 0, left: l, right: r, leftCharging: c, rightCharging: c), threshold: 20)?.title }
check("alerts: quiet when healthy", level(60, 60) == nil)
check("alerts: warns once", level(20, 40) == "Left earbud is at 20%" && level(19, 39) == nil && level(22, 38) == nil && level(20, 37) == nil)
check("alerts: other bud still warns", level(15, 20) == "Right earbud is at 20%")
check("alerts: charging resets", level(15, 20, true) == nil && level(18, 18) == "Earbuds are low")
alerts = BatteryAlerts()
check("alerts: uneven drain once", level(80, 50) == "Right earbud is running down faster" && level(78, 47) == nil)
check("alerts: missing bud ignored", level(nil, 60) == nil)

check("scenes: valid and unique", Set(BudScene.defaults.map(\.id)).count == 5 && BudScene.defaults.allSatisfy { NoiseMode(code: $0.noise) != nil })
let commute = BudScene.defaults[0]
check("scenes: match", commute.matches(noise: commute.noiseMode, eq: commute.eq, gaming: false, sleep: false) && !commute.matches(noise: .off, eq: commute.eq, gaming: false, sleep: false))
check("proximity", Proximity(rssi: -50) == .here && Proximity(rssi: -60) == .close && Proximity(rssi: -80) == .nearby && Proximity(rssi: -95) == .far)
let tone = (0..<480_000).map { FindTone.sample($0, rate: 48_000) }
check("tone: starts quiet, grows, never clips", tone.prefix(48_000).map(abs).max()! < 0.06 && (0.85...0.9001).contains(tone.map(abs).max()!))

print(failures == 0 ? "All checks passed" : "\(failures) FAILED")
exit(failures == 0 ? 0 : 1)
