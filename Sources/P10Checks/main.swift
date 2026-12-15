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

print(failures == 0 ? "All checks passed" : "\(failures) FAILED")
exit(failures == 0 ? 0 : 1)
