import AppKit
import CoreBluetooth
import Foundation
import IOBluetooth
import P10Core
import os

/// Owns the BLE link to the earbuds and mirrors their state.
/// Every change is written, then read back, so the UI shows what the earbuds report.
@MainActor
final class Earbuds: NSObject, ObservableObject {
    enum Link: Equatable { case bluetoothOff, unauthorized, searching, notFound, connecting, ready }

    struct SavedEQ: Codable, Identifiable, Equatable {
        var id = UUID()
        var name: String
        var bands: [Int]
    }

    @Published private(set) var link: Link = .searching
    @Published private(set) var name = "SA-TW P10"
    @Published private(set) var firmware: String?
    @Published private(set) var battery: Battery?
    @Published private(set) var noise: NoiseMode?
    @Published private(set) var equalizer: EQSetting?
    @Published private(set) var gaming: Bool?
    @Published private(set) var sleep: Bool?
    @Published private(set) var balance: Int?
    @Published private(set) var touch: [TouchKey: TouchAction] = [:]
    @Published private(set) var savedEQs: [SavedEQ] = []

    /// Where the earbuds' audio link (Bluetooth Classic) stands. Settings use BLE, which is
    /// separate, so they can stay available while another device plays audio.
    enum AudioLink: Equatable { case unknown, thisMac, elsewhere, connecting, releasing, failed }
    @Published private(set) var audio: AudioLink = .unknown

    /// Smoothed signal strength in dBm while `trackSignal` is on.
    @Published private(set) var signal: Double?
    private var signalTask: Task<Void, Never>?

    /// Bluetooth Classic address, which also names the earbuds' audio devices on the Mac.
    var classicAddress: String? { classic?.addressString?.normalizedAddress ?? defaults.string(forKey: Key.address) }

    private(set) var lastANC = NoiseMode.defaultANC
    private(set) var lastTransparency = NoiseMode.defaultTransparency
    private(set) var lastCustomBands = [Int](repeating: 0, count: EQSetting.frequencies.count)

    private let log = Logger(subsystem: "local.spud", category: "bluetooth")
    private let defaults = UserDefaults.standard
    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var characteristics: [P10.Characteristic: CBCharacteristic] = [:]
    private var searchTimeout: Task<Void, Never>?
    private var refreshTasks: [P10.Characteristic: Task<Void, Never>] = [:]

    private var classic: IOBluetoothDevice?
    private var connectNotification: IOBluetoothUserNotification?
    private var disconnectNotification: IOBluetoothUserNotification?
    private var audioTask: Task<Void, Never>?

    private enum Key { static let address = "classicAddress", peripheral = "peripheralID", savedEQs = "savedEQs", customBands = "customBands", audition = "eqBeforeAudition" }

    override init() {
        super.init()
        if let data = defaults.data(forKey: Key.savedEQs), let list = try? JSONDecoder().decode([SavedEQ].self, from: data) {
            savedEQs = list.filter { $0.bands.count == EQSetting.frequencies.count }
        }
        if let bands = defaults.array(forKey: Key.customBands) as? [Int], bands.count == EQSetting.frequencies.count {
            lastCustomBands = bands
        }
        central = CBCentralManager(delegate: self, queue: .main)
    }

    // MARK: Audio handoff

    /// The earbuds hold one audio connection at a time, so moving them means letting go here
    /// before another device connects, and the reverse to bring them back.
    func releaseAudio() {
        guard let classic, classic.isConnected() else { return refreshAudio() }
        runAudio(.releasing, until: { !classic.isConnected() }, onTimeout: .thisMac) { _ = classic.closeConnection() }
    }

    func takeAudio() {
        guard let classic, !classic.isConnected() else { return refreshAudio() }
        runAudio(.connecting, until: { classic.isConnected() }, onTimeout: .failed) { _ = classic.openConnection(self) }
    }

    private func runAudio(_ state: AudioLink, until done: @escaping () -> Bool, onTimeout: AudioLink, start: () -> Void) {
        audioTask?.cancel()
        audio = state
        start()
        audioTask = Task { [weak self] in
            for _ in 0..<60 where !done() {
                try? await Task.sleep(for: .milliseconds(250))
                if Task.isCancelled { return }
            }
            guard let self else { return }
            self.audioTask = nil
            self.audio = done() ? (self.classic?.isConnected() == true ? .thisMac : .elsewhere) : onTimeout
            self.log.info("audio link \(String(describing: self.audio), privacy: .public)")
        }
    }

    private func useClassicDevice(_ address: String) {
        guard classic?.addressString?.normalizedAddress != address, let device = IOBluetoothDevice(addressString: address) else { return }
        classic = device
        defaults.set(address, forKey: Key.address)
        if connectNotification == nil {
            connectNotification = IOBluetoothDevice.register(forConnectNotifications: self, selector: #selector(classicChanged))
        }
        refreshAudio()
    }

    private func refreshAudio() {
        guard let classic else { return audio = .unknown }
        let connected = classic.isConnected()
        if connected {
            disconnectNotification?.unregister()
            disconnectNotification = classic.register(forDisconnectNotification: self, selector: #selector(classicChanged))
        }
        if audioTask == nil { audio = connected ? .thisMac : .elsewhere }
    }

    @objc private nonisolated func classicChanged(_ note: IOBluetoothUserNotification, device: IOBluetoothDevice) {
        Task { @MainActor in self.refreshAudio() }
    }

    /// Delegate callback required by the asynchronous form of `openConnection`.
    @objc private nonisolated func connectionComplete(_ device: IOBluetoothDevice, status: IOReturn) {
        Task { @MainActor in self.log.info("audio connect status \(status, privacy: .public)") }
    }

    var isReady: Bool { link == .ready }

    // MARK: Connecting

    func search() {
        guard central.state == .poweredOn, !isReady else { return }
        link = .searching
        // A pending connection to known earbuds completes whenever they come into range.
        // The address is checked too: without it we could not tell whose audio link to manage.
        let address = defaults.string(forKey: Key.address)
        if let address { useClassicDevice(address) }
        if peripheral == nil, address != nil, let saved = defaults.string(forKey: Key.peripheral).flatMap(UUID.init),
           let known = central.retrievePeripherals(withIdentifiers: [saved]).first {
            attach(known)
        }
        central.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
        searchTimeout?.cancel()
        searchTimeout = Task { [weak self] in
            try? await Task.sleep(for: .seconds(60))
            guard !Task.isCancelled, let self, !self.isReady else { return }
            self.central.stopScan()
            self.link = .notFound
        }
    }

    private func attach(_ candidate: CBPeripheral) {
        if let current = peripheral, current.identifier != candidate.identifier { central.cancelPeripheralConnection(current) }
        peripheral = candidate
        candidate.delegate = self
        central.connect(candidate)
    }

    /// Only earbuds already paired with this Mac are accepted, never someone else's nearby.
    private func pairedAddress(among addresses: [String]) -> String? {
        let paired = (IOBluetoothDevice.pairedDevices() as? [IOBluetoothDevice] ?? [])
            .compactMap { $0.addressString?.normalizedAddress }
        return addresses.first(where: paired.contains)
    }

    private func clearState() {
        characteristics = [:]
        refreshTasks.values.forEach { $0.cancel() }
        refreshTasks = [:]
        battery = nil; noise = nil; equalizer = nil; gaming = nil; sleep = nil; balance = nil; touch = [:]
    }

    // MARK: Settings

    func setNoise(_ mode: NoiseMode) { write(P10.setNoise(mode)) }
    func setGaming(_ on: Bool) { write(P10.setGaming(on)) }
    func setSleep(_ on: Bool) { write(P10.setSleep(on)) }
    func setBalance(_ value: Int) { write(P10.setBalance(value)) }
    func setTouch(_ key: TouchKey, _ action: TouchAction) { write(TouchKey.data(key, action), to: .touchKeys) }
    func setEQ(_ setting: EQSetting) { write(setting.data, to: .equalizer) }
    func setCustomEQ(_ bands: [Int]) { setEQ(EQSetting(id: EQSetting.customID, bands: bands)) }

    // MARK: Auditioning

    /// Trying out curves must never lose the user's own equalizer, even if the app quits or the
    /// earbuds drop out halfway, so it is stored first and put back on the next connection.
    private(set) var auditioning = false

    func beginAudition() {
        guard !auditioning, let equalizer else { return }
        auditioning = true
        defaults.set(equalizer.data, forKey: Key.audition)
    }

    func audition(_ bands: [Int]) { if auditioning { setCustomEQ(bands) } }

    /// Ends with `keep`, or with the equalizer that was active before.
    func endAudition(keep: EQSetting? = nil) {
        guard auditioning else { return }
        auditioning = false
        guard isReady else { if let keep { defaults.set(keep.data, forKey: Key.audition) }; return }
        if let setting = keep ?? storedBeforeAudition { setEQ(setting) }
        defaults.removeObject(forKey: Key.audition)
    }

    var storedBeforeAudition: EQSetting? { defaults.data(forKey: Key.audition).flatMap(EQSetting.init(data:)) }

    /// Applies several settings, spaced out because the earbuds take one at a time.
    func apply(noise: NoiseMode, eq: EQSetting, gaming: Bool, sleep: Bool) {
        let steps: [() -> Void] = [{ self.setNoise(noise) }, { self.setEQ(eq) }, { self.setGaming(gaming) }, { self.setSleep(sleep) }]
        Task { for step in steps { step(); try? await Task.sleep(for: .milliseconds(150)) } }
    }

    func trackSignal(_ on: Bool) {
        signalTask?.cancel()
        signal = nil
        guard on else { return }
        signalTask = Task { [weak self] in
            while !Task.isCancelled {
                if self?.isReady == true { self?.peripheral?.readRSSI() } else { self?.signal = nil }
                try? await Task.sleep(for: .milliseconds(800))
            }
        }
    }

    func rename(_ newName: String) -> Bool {
        guard let data = P10.setName(newName),
              let limit = peripheral?.maximumWriteValueLength(for: .withoutResponse), data.count <= limit else { return false }
        write(data)
        queryNameSoon()
        return true
    }

    func resetToDefaults() {
        write(P10.resetToDefaults())
        Task { try? await Task.sleep(for: .seconds(2)); readAll() }
    }

    func saveEQ(named name: String, bands: [Int]) {
        savedEQs.append(SavedEQ(name: name, bands: bands))
        persistEQs()
    }

    func deleteEQ(_ item: SavedEQ) {
        savedEQs.removeAll { $0.id == item.id }
        persistEQs()
    }

    private func persistEQs() { defaults.set(try? JSONEncoder().encode(savedEQs), forKey: Key.savedEQs) }

    #if DEBUG
    /// Shows the interface without earbuds. Settings change on screen only.
    func startDemo() {
        central.delegate = nil
        if ProcessInfo.processInfo.environment["SPUD_DEMO"] == "lost" {
            link = .searching; audio = .elsewhere
            Task {
                let hide = ProcessInfo.processInfo.environment["SPUD_HIDE"] != nil
                try? await Task.sleep(for: .seconds(3)); if hide { NSApp.hide(nil) }
                try? await Task.sleep(for: .seconds(1)); link = .notFound
                try? await Task.sleep(for: .seconds(4)); if hide { NSApp.unhide(nil) }
            }
            return
        }
        link = .ready; audio = .thisMac; name = "potato buds"; firmware = "2.0.1"
        battery = Battery(data: Data([0x43, 0x4B, 0]))
        noise = .anc(.commuting, level: 3); equalizer = BudScene.defaults[0].eq
        gaming = false; sleep = false; balance = 50; signal = -62
        touch = [.singleLeft: .none, .singleRight: .none, .doubleLeft: .noise, .doubleRight: .playPause, .tripleLeft: .previous, .tripleRight: .next]
    }
    #endif

    // MARK: Reading and writing

    private func write(_ data: Data, to target: P10.Characteristic = .command) {
        guard let peripheral, let characteristic = characteristics[target] else { return }
        log.info("write \(target.rawValue, privacy: .public) \(data.hex, privacy: .public)")
        peripheral.writeValue(data, for: characteristic, type: .withoutResponse)
        refreshSoon(target == .command ? .status : target)
    }

    /// Reads back after a short settle time; rapid changes collapse into one read.
    private func refreshSoon(_ target: P10.Characteristic) {
        refreshTasks[target]?.cancel()
        refreshTasks[target] = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(400))
            guard !Task.isCancelled else { return }
            self?.read(target)
        }
    }

    private func read(_ target: P10.Characteristic) {
        guard let peripheral, let characteristic = characteristics[target] else { return }
        peripheral.readValue(for: characteristic)
    }

    private func readAll() {
        for target in [P10.Characteristic.status, .battery, .equalizer, .touchKeys, .version] { read(target) }
        queryNameSoon()
    }

    private func queryNameSoon() {
        Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(600))
            guard let self, let peripheral = self.peripheral, let command = self.characteristics[.command] else { return }
            peripheral.writeValue(P10.queryName(), for: command, type: .withoutResponse)
        }
    }

    private func handle(_ source: P10.Characteristic, _ data: Data) {
        log.info("read \(source.rawValue, privacy: .public) \(source == .status ? "(\(data.count) bytes)" : data.hex, privacy: .public)")
        switch source {
        case .battery: battery = Battery(data: data)
        case .version: firmware = P10.parseVersion(data).map { $0.left == $0.right ? $0.left : "L \($0.left) / R \($0.right)" }
        case .touchKeys: touch = TouchKey.parse(data)
        case .equalizer:
            guard let setting = EQSetting(data: data) else { return }
            equalizer = setting
            // Remember only hand-made curves, so "Custom" returns to them after trying a preset.
            if !auditioning, defaults.object(forKey: Key.audition) == nil, setting.id == EQSetting.customID, TunedEQ.matching(setting) == nil,
               !savedEQs.contains(where: { $0.bands == setting.bands }) {
                lastCustomBands = setting.bands
                defaults.set(setting.bands, forKey: Key.customBands)
            }
        case .status:
            guard let items = P10.parseStatus(data) else { return }
            func value(_ f: P10.Feature) -> UInt8? { items[f.rawValue]?.first }
            if let code = value(.noise) {
                noise = NoiseMode(code: code)
                switch noise {
                case .anc: lastANC = noise!
                case .transparency, .voiceEnhance: lastTransparency = noise!
                default: break
                }
            }
            if let v = value(.gaming) { gaming = v == 1 }
            if let v = value(.sleep) { sleep = v == 1 }
            if let v = value(.balance) { balance = Int(v) }
            if let payload = items[P10.Feature.name.rawValue], let text = P10.parseName(payload) { name = text }
        case .command: break
        }
    }
}

private extension String {
    var normalizedAddress: String { replacingOccurrences(of: "-", with: ":").uppercased() }
}

private extension Data {
    var hex: String { map { String(format: "%02x", $0) }.joined(separator: " ") }
}

// MARK: - CoreBluetooth (delivered on the main queue)

extension Earbuds: CBCentralManagerDelegate, CBPeripheralDelegate {
    nonisolated func centralManagerDidUpdateState(_ central: CBCentralManager) {
        MainActor.assumeIsolated {
            switch central.state {
            case .poweredOn: search()
            case .unauthorized: link = .unauthorized
            case .poweredOff: peripheral = nil; clearState(); link = .bluetoothOff
            default: break
            }
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDiscover found: CBPeripheral,
                                    advertisementData: [String: Any], rssi: NSNumber) {
        guard let data = advertisementData[CBAdvertisementDataManufacturerDataKey] as? Data,
              let addresses = P10.advertisedAddresses(data) else { return }
        MainActor.assumeIsolated {
            guard link == .searching, let address = pairedAddress(among: addresses) else { return }
            useClassicDevice(address)
            central.stopScan()
            link = .connecting
            attach(found)
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        MainActor.assumeIsolated {
            central.stopScan()
            link = .connecting
            defaults.set(peripheral.identifier.uuidString, forKey: Key.peripheral)
            peripheral.discoverServices([CBUUID(string: P10.service)])
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        MainActor.assumeIsolated {
            log.error("connect failed: \(String(describing: error), privacy: .public)")
            self.peripheral = nil
            link = .notFound
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        MainActor.assumeIsolated {
            log.info("disconnected")
            guard peripheral.identifier == self.peripheral?.identifier else { return }
            self.peripheral = nil
            clearState()
            link = .notFound
            search()
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didReadRSSI RSSI: NSNumber, error: Error?) {
        guard error == nil else { return }
        MainActor.assumeIsolated { signal = Proximity.smooth(signal, RSSI.doubleValue) }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        MainActor.assumeIsolated {
            guard let service = peripheral.services?.first else { central.cancelPeripheralConnection(peripheral); return }
            peripheral.discoverCharacteristics(nil, for: service)
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        MainActor.assumeIsolated {
            for c in service.characteristics ?? [] {
                guard let known = P10.Characteristic(rawValue: c.uuid.uuidString) else { continue }
                characteristics[known] = c
                if c.properties.contains(.notify) { peripheral.setNotifyValue(true, for: c) }
            }
            guard characteristics[.command] != nil, characteristics[.status] != nil else {
                central.cancelPeripheralConnection(peripheral)
                return
            }
            searchTimeout?.cancel()
            link = .ready
            if !auditioning, let setting = storedBeforeAudition {
                setEQ(setting)
                defaults.removeObject(forKey: Key.audition)
            }
            readAll()
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard error == nil, let source = P10.Characteristic(rawValue: characteristic.uuid.uuidString),
              let data = characteristic.value else { return }
        MainActor.assumeIsolated { handle(source, data) }
    }
}
