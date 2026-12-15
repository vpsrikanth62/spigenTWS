import AudioToolbox
import CoreAudio
import Foundation

/// Thin wrapper over the Core Audio calls Spud needs.
struct AudioDevice: Equatable {
    let id: AudioDeviceID
    let uid: String
    let name: String
    let isBuiltIn: Bool

    /// macOS names Bluetooth audio devices after their address, such as "84-AC-…:input".
    func belongs(to address: String) -> Bool { uid.uppercased().hasPrefix(address.replacingOccurrences(of: ":", with: "-").uppercased()) }

    static func all(input: Bool) -> [AudioDevice] {
        let ids: [AudioDeviceID] = array(system, kAudioHardwarePropertyDevices)
        return ids.filter { streams($0, input: input) > 0 }.compactMap(AudioDevice.init(id:))
    }

    static var defaultInput: AudioDevice? {
        get { value(system, kAudioHardwarePropertyDefaultInputDevice, AudioDeviceID(0)).flatMap(AudioDevice.init(id:)) }
        set { if let newValue { set(system, kAudioHardwarePropertyDefaultInputDevice, newValue.id) } }
    }

    init?(id: AudioDeviceID) {
        guard let uid = Self.string(id, kAudioDevicePropertyDeviceUID) else { return nil }
        self.id = id
        self.uid = uid
        name = Self.string(id, kAudioObjectPropertyName) ?? uid
        isBuiltIn = Self.value(id, kAudioDevicePropertyTransportType, UInt32(0)) == kAudioDeviceTransportTypeBuiltIn
    }

    /// 0 to 1. Nil when the device has no software volume.
    var volume: Float? {
        get { Self.value(id, kAudioHardwareServiceDeviceProperty_VirtualMainVolume, Float(0), scope: kAudioDevicePropertyScopeOutput) }
        nonmutating set { if let newValue { Self.set(id, kAudioHardwareServiceDeviceProperty_VirtualMainVolume, newValue, scope: kAudioDevicePropertyScopeOutput) } }
    }

    static func onChange(_ selector: AudioObjectPropertySelector, _ action: @escaping @Sendable () -> Void) {
        var address = property(selector)
        AudioObjectAddPropertyListenerBlock(system, &address, .main) { _, _ in action() }
    }

    // MARK: Property access

    private static let system = AudioObjectID(kAudioObjectSystemObject)

    private static func property(_ selector: AudioObjectPropertySelector, _ scope: AudioObjectPropertyScope = kAudioObjectPropertyScopeGlobal) -> AudioObjectPropertyAddress {
        AudioObjectPropertyAddress(mSelector: selector, mScope: scope, mElement: kAudioObjectPropertyElementMain)
    }

    private static func value<T: BitwiseCopyable>(_ id: AudioObjectID, _ selector: AudioObjectPropertySelector, _ initial: T, scope: AudioObjectPropertyScope = kAudioObjectPropertyScopeGlobal) -> T? {
        var address = property(selector, scope), size = UInt32(MemoryLayout<T>.size), out = initial
        return AudioObjectGetPropertyData(id, &address, 0, nil, &size, &out) == noErr ? out : nil
    }

    private static func set<T: BitwiseCopyable>(_ id: AudioObjectID, _ selector: AudioObjectPropertySelector, _ new: T, scope: AudioObjectPropertyScope = kAudioObjectPropertyScopeGlobal) {
        var address = property(selector, scope), new = new
        AudioObjectSetPropertyData(id, &address, 0, nil, UInt32(MemoryLayout<T>.size), &new)
    }

    private static func array(_ id: AudioObjectID, _ selector: AudioObjectPropertySelector) -> [AudioDeviceID] {
        var address = property(selector), size = UInt32(0)
        guard AudioObjectGetPropertyDataSize(id, &address, 0, nil, &size) == noErr else { return [] }
        var out = [AudioDeviceID](repeating: 0, count: Int(size) / MemoryLayout<AudioDeviceID>.size)
        return AudioObjectGetPropertyData(id, &address, 0, nil, &size, &out) == noErr ? out : []
    }

    private static func streams(_ id: AudioDeviceID, input: Bool) -> Int {
        var address = property(kAudioDevicePropertyStreams, input ? kAudioDevicePropertyScopeInput : kAudioDevicePropertyScopeOutput), size = UInt32(0)
        return AudioObjectGetPropertyDataSize(id, &address, 0, nil, &size) == noErr ? Int(size) : 0
    }

    private static func string(_ id: AudioObjectID, _ selector: AudioObjectPropertySelector) -> String? {
        var address = property(selector), size = UInt32(MemoryLayout<Unmanaged<CFString>?>.size), out: Unmanaged<CFString>?
        guard AudioObjectGetPropertyData(id, &address, 0, nil, &size, &out) == noErr else { return nil }
        return out?.takeRetainedValue() as String?
    }
}
