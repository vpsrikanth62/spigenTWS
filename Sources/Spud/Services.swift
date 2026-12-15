import AVFoundation
import Combine
import CoreLocation
import P10Core
import SwiftUI
import UserNotifications

/// Creates and connects everything that runs for the life of the app.
@MainActor
final class AppModel: ObservableObject {
    let earbuds = Earbuds()
    let scenes: SceneStore
    let power: PowerMonitor
    let mic: MicGuard
    let finder: BudFinder

    init() {
        scenes = SceneStore(earbuds)
        power = PowerMonitor(earbuds)
        mic = MicGuard(earbuds)
        finder = BudFinder(earbuds)
        #if DEBUG
        if ProcessInfo.processInfo.environment["SPUD_DEMO"] != nil { earbuds.startDemo(); power.startDemo() }
        #endif
    }
}

// MARK: - Scenes

@MainActor
final class SceneStore: ObservableObject {
    @Published private(set) var scenes: [BudScene]
    /// What was active before the last scene, so it can be undone.
    @Published private(set) var previous: BudScene?
    private let earbuds: Earbuds
    private let defaults = UserDefaults.standard

    init(_ earbuds: Earbuds) {
        self.earbuds = earbuds
        scenes = defaults.data(forKey: "scenes").flatMap { try? JSONDecoder().decode([BudScene].self, from: $0) }?
            .filter { $0.bands.count == EQSetting.frequencies.count } ?? BudScene.defaults
    }

    /// The current settings as a scene, or nil until they are known.
    func current(named name: String) -> BudScene? {
        guard let noise = earbuds.noise, let eq = earbuds.equalizer, let gaming = earbuds.gaming, let sleep = earbuds.sleep else { return nil }
        return BudScene(name: name, noise: noise, eq: eq, gaming: gaming, sleep: sleep)
    }

    func isActive(_ scene: BudScene) -> Bool {
        scene.matches(noise: earbuds.noise, eq: earbuds.equalizer, gaming: earbuds.gaming, sleep: earbuds.sleep)
    }

    func apply(_ scene: BudScene) {
        guard !isActive(scene) else { return }
        previous = current(named: "Previous")
        send(scene)
    }

    func undo() {
        if let previous { send(previous) }
        previous = nil
    }

    private func send(_ s: BudScene) { earbuds.apply(noise: s.noiseMode, eq: s.eq, gaming: s.gaming, sleep: s.sleep) }

    func nameIsTaken(_ name: String, except id: String? = nil) -> Bool {
        scenes.contains { $0.id != id && $0.name.caseInsensitiveCompare(name.trimmingCharacters(in: .whitespaces)) == .orderedSame }
    }

    func addCurrent(named name: String) { if let s = current(named: name) { scenes.append(s); save() } }
    func rename(_ scene: BudScene, to name: String) { edit(scene) { $0.name = name } }
    func updateToCurrent(_ scene: BudScene) {
        guard let now = current(named: scene.name) else { return }
        edit(scene) { let id = $0.id; $0 = now; $0.id = id }
    }
    func delete(_ scene: BudScene) { scenes.removeAll { $0.id == scene.id }; save() }
    func restoreDefaults() { scenes += BudScene.defaults.filter { d in !scenes.contains { $0.id == d.id } }; save() }

    private func edit(_ scene: BudScene, _ change: (inout BudScene) -> Void) {
        guard let i = scenes.firstIndex(where: { $0.id == scene.id }) else { return }
        change(&scenes[i])
        save()
    }
    private func save() { defaults.set(try? JSONEncoder().encode(scenes), forKey: "scenes") }
}

// MARK: - Battery history and alerts

@MainActor
final class PowerMonitor: NSObject, ObservableObject, UNUserNotificationCenterDelegate {
    @Published private(set) var samples: [BatterySample] = []
    @Published private(set) var summary = BatteryHistory.Summary()
    @Published private(set) var alertsOn: Bool
    /// macOS refused notifications, so the switch alone cannot work.
    @Published private(set) var alertsBlocked = false
    @Published var threshold: Int { didSet { defaults.set(threshold, forKey: "alertThreshold"); check(earbuds?.battery) } }

    private let defaults = UserDefaults.standard
    private var alerts: BatteryAlerts
    private var subscriptions: Set<AnyCancellable> = []
    private weak var earbuds: Earbuds?
    private let file: URL = {
        #if DEBUG
        // Demo readings must never reach the real history.
        if ProcessInfo.processInfo.environment["SPUD_DEMO"] != nil { return FileManager.default.temporaryDirectory.appendingPathComponent("spud-demo-battery.json") }
        #endif
        let folder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Spud")
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder.appendingPathComponent("battery.json")
    }()

    init(_ earbuds: Earbuds) {
        self.earbuds = earbuds
        alertsOn = defaults.bool(forKey: "alertsOn")
        threshold = BatteryAlerts.thresholds.contains(defaults.integer(forKey: "alertThreshold")) ? defaults.integer(forKey: "alertThreshold") : 20
        alerts = defaults.data(forKey: "alertState").flatMap { try? JSONDecoder().decode(BatteryAlerts.self, from: $0) } ?? BatteryAlerts()
        super.init()
        if let data = try? Data(contentsOf: file), let list = try? JSONDecoder().decode([BatterySample].self, from: data) { samples = list }
        UNUserNotificationCenter.current().delegate = self
        if alertsOn { Task { await refreshPermission() } }
        // Levels can stay put for a while, so a timer also records that time has passed.
        earbuds.$battery.compactMap { $0 }.sink { [weak self] in self?.record($0) }.store(in: &subscriptions)
        Timer.publish(every: 5 * 60, on: .main, in: .common).autoconnect().sink { [weak self] _ in
            guard let self else { return }
            if self.earbuds?.isReady == true, let battery = self.earbuds?.battery { self.record(battery) } else { self.refreshSummary() }
        }.store(in: &subscriptions)
        refreshSummary()
    }

    #if DEBUG
    func startDemo() {
        let now = Date().timeIntervalSince1970
        var list: [BatterySample] = []
        for (start, hours, l, r) in [(22.0, 3.5, 100.0, 100.0), (14, 2, 96, 98), (2.6, 2.6, 100, 100)] {
            for m in stride(from: 0.0, through: hours * 60, by: 8) {
                list.append(BatterySample(time: now - start * 3600 + m * 60, left: Int(l - m * 0.21), right: Int(r - m * 0.16)))
            }
        }
        samples = list
        refreshSummary()
    }
    #endif

    private func record(_ battery: Battery) {
        let updated = BatteryHistory.adding(BatterySample(time: Date().timeIntervalSince1970, battery: battery), to: samples)
        if updated != samples {
            samples = updated
            try? JSONEncoder().encode(samples).write(to: file, options: .atomic)
        }
        refreshSummary()
        check(battery)
    }

    private func refreshSummary() { summary = BatteryHistory.summary(samples, now: Date().timeIntervalSince1970) }

    func eraseHistory() { samples = []; try? FileManager.default.removeItem(at: file); refreshSummary() }

    private func check(_ battery: Battery?) {
        guard alertsOn, let battery else { return }
        let message = alerts.check(BatterySample(time: 0, battery: battery), threshold: threshold)
        defaults.set(try? JSONEncoder().encode(alerts), forKey: "alertState")
        guard let message else { return }
        let content = UNMutableNotificationContent()
        content.title = message.title
        content.body = message.body
        content.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "battery", content: content, trigger: nil))
    }

    func setAlerts(_ on: Bool) {
        alertsOn = on
        defaults.set(on, forKey: "alertsOn")
        guard on else { return }
        Task {
            _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])
            await refreshPermission()
            check(earbuds?.battery)
        }
    }

    func refreshPermission() async {
        let status = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
        alertsBlocked = status != .authorized && status != .provisional
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions { [.banner, .sound] }
}

// MARK: - Mic guard

/// When the earbuds' microphone is in use, Bluetooth drops them to call quality. This moves the
/// Mac to another microphone when they connect. Choosing the earbuds' microphone by hand
/// afterwards is respected until the next connection.
@MainActor
final class MicGuard: ObservableObject {
    @Published private(set) var isOn: Bool
    @Published private(set) var current: AudioDevice?
    @Published private(set) var budsAreMic = false
    private let earbuds: Earbuds
    private let defaults = UserDefaults.standard
    private var budsWerePresent = false
    private var guardUntil = Date.distantPast
    private var subscription: AnyCancellable?

    init(_ earbuds: Earbuds) {
        self.earbuds = earbuds
        isOn = defaults.bool(forKey: "micGuard")
        AudioDevice.onChange(kAudioHardwarePropertyDefaultInputDevice) { [weak self] in Task { @MainActor in self?.refresh() } }
        AudioDevice.onChange(kAudioHardwarePropertyDevices) { [weak self] in Task { @MainActor in self?.refresh() } }
        subscription = earbuds.$audio.removeDuplicates().sink { [weak self] _ in Task { @MainActor in self?.refresh() } }
        refresh()
    }

    /// The microphone used before the earbuds took over, else the built-in one, else any other.
    var alternative: AudioDevice? {
        let others = AudioDevice.all(input: true).filter { !isBuds($0) }
        return others.first { $0.uid == defaults.string(forKey: "lastMic") } ?? others.first(where: \.isBuiltIn) ?? others.first
    }

    func set(_ on: Bool) {
        isOn = on
        defaults.set(on, forKey: "micGuard")
        if on { switchAway() }
    }

    func switchAway() {
        if budsAreMic, let alternative { AudioDevice.defaultInput = alternative }
        refresh()
    }

    private func isBuds(_ device: AudioDevice) -> Bool { earbuds.classicAddress.map(device.belongs) ?? false }

    private func refresh() {
        let present = AudioDevice.all(input: true).contains(where: isBuds)
        // macOS may pick the earbuds' microphone a few seconds after they connect.
        if present, !budsWerePresent { guardUntil = Date() + 10 }
        budsWerePresent = present
        current = AudioDevice.defaultInput
        budsAreMic = current.map(isBuds) ?? false
        if let current, !budsAreMic { defaults.set(current.uid, forKey: "lastMic") }
        if isOn, budsAreMic, Date() < guardUntil, let alternative { AudioDevice.defaultInput = alternative }
    }
}

// MARK: - Find my buds

@MainActor
final class BudFinder: NSObject, ObservableObject, CLLocationManagerDelegate {
    enum Ear: String, CaseIterable { case both = "Both", left = "Left", right = "Right" }
    struct Place: Codable { var time: Date; var latitude, longitude: Double? }

    @Published private(set) var playing: Ear?
    @Published private(set) var problem: String?
    @Published private(set) var lastSeen: Place?
    @Published private(set) var remembersPlace: Bool
    @Published private(set) var placeBlocked = false

    private let earbuds: Earbuds
    private let defaults = UserDefaults.standard
    private let location = CLLocationManager()
    private var engine: AVAudioEngine?
    private var restoreVolume: (() -> Void)?
    private var stopTask: Task<Void, Never>?
    private var subscriptions: Set<AnyCancellable> = []

    init(_ earbuds: Earbuds) {
        self.earbuds = earbuds
        remembersPlace = defaults.bool(forKey: "remembersPlace")
        lastSeen = defaults.data(forKey: "lastSeen").flatMap { try? JSONDecoder().decode(Place.self, from: $0) }
        super.init()
        location.delegate = self
        location.desiredAccuracy = kCLLocationAccuracyHundredMeters
        // Never let the tone move to the Mac's speakers if the earbuds leave.
        earbuds.$audio.sink { [weak self] in if $0 != .thisMac { self?.stop() } }.store(in: &subscriptions)
        earbuds.$link.removeDuplicates().sink { [weak self] _ in Task { @MainActor in self?.saw() } }.store(in: &subscriptions)
        Timer.publish(every: 10 * 60, on: .main, in: .common).autoconnect().sink { [weak self] _ in self?.saw() }.store(in: &subscriptions)
    }

    private var output: AudioDevice? { earbuds.classicAddress.flatMap { a in AudioDevice.all(input: false).first { $0.belongs(to: a) } } }
    var canPlay: Bool { earbuds.audio == .thisMac }

    func play(_ ear: Ear) {
        stop()
        guard let output else { problem = "The earbuds’ audio isn’t connected to this Mac."; return }
        let engine = AVAudioEngine()
        var id = output.id
        guard let unit = engine.outputNode.audioUnit,
              AudioUnitSetProperty(unit, kAudioOutputUnitProperty_CurrentDevice, kAudioUnitScope_Global, 0, &id, UInt32(MemoryLayout<AudioDeviceID>.size)) == noErr else {
            problem = "Couldn’t play through the earbuds."
            return
        }
        let rate = engine.outputNode.outputFormat(forBus: 0).sampleRate
        guard rate > 0, let format = AVAudioFormat(standardFormatWithSampleRate: rate, channels: 2) else { problem = "Couldn’t play through the earbuds."; return }
        var n = 0
        let source = AVAudioSourceNode(format: format) { _, _, frames, list in
            let channels = UnsafeMutableAudioBufferListPointer(list)
            for i in 0..<Int(frames) {
                let v = FindTone.sample(n, rate: rate)
                n += 1
                for (c, buffer) in channels.enumerated() {
                    let on = ear == .both || (ear == .left) == (c == 0)
                    buffer.mData!.assumingMemoryBound(to: Float.self)[i] = on ? v : 0
                }
            }
            return noErr
        }
        engine.attach(source)
        engine.connect(source, to: engine.mainMixerNode, format: format)
        do { try engine.start() } catch { problem = "Couldn’t play through the earbuds."; return }
        if let before = output.volume { output.volume = max(before, 0.85); restoreVolume = { output.volume = before } }
        self.engine = engine
        problem = nil
        playing = ear
        stopTask = Task { [weak self] in try? await Task.sleep(for: .seconds(60)); if !Task.isCancelled { self?.stop() } }
    }

    func stop() {
        stopTask?.cancel()
        engine?.stop()
        engine = nil
        restoreVolume?()
        restoreVolume = nil
        if playing != nil { playing = nil }
    }

    // MARK: Last place

    private func saw() {
        guard earbuds.isReady || earbuds.audio == .thisMac else { return }
        // Keep the old place until a new one arrives.
        store(Place(time: Date(), latitude: lastSeen?.latitude, longitude: lastSeen?.longitude))
        if remembersPlace { location.requestLocation() }
    }

    private func store(_ place: Place) { lastSeen = place; defaults.set(try? JSONEncoder().encode(place), forKey: "lastSeen") }

    func setRemembersPlace(_ on: Bool) {
        remembersPlace = on
        defaults.set(on, forKey: "remembersPlace")
        if on {
            location.requestWhenInUseAuthorization()
            updatePermission()
            saw()
        } else if let seen = lastSeen { store(Place(time: seen.time)) } // Forget where, keep when.
    }

    private func updatePermission() {
        placeBlocked = [.denied, .restricted].contains(location.authorizationStatus)
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        MainActor.assumeIsolated { updatePermission(); if remembersPlace { saw() } }
    }
    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let c = locations.last?.coordinate else { return }
        MainActor.assumeIsolated { if remembersPlace, let seen = lastSeen { store(Place(time: seen.time, latitude: c.latitude, longitude: c.longitude)) } }
    }
    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}
}
