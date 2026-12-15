import P10Core
import SwiftUI

/// In recent SDKs `@State` is a macro whose plugin ships only with full Xcode. Naming the
/// property wrapper type directly keeps the app buildable with just the Command Line Tools.
typealias ViewState = SwiftUI.State

enum Pane: String, CaseIterable, Identifiable {
    case home = "Home", sound = "Sound", controls = "Controls", battery = "Battery", find = "Find my buds"
    var id: String { rawValue }
    var icon: String {
        switch self {
        case .home: return "house"
        case .sound: return "slider.vertical.3"
        case .controls: return "hand.tap"
        case .battery: return "battery.75percent"
        case .find: return "location.magnifyingglass"
        }
    }
    /// These show useful information even when the earbuds are away.
    var worksOffline: Bool { self == .battery || self == .find }
}

struct ContentView: View {
    @EnvironmentObject private var earbuds: Earbuds
    @ViewState private var pane: Pane? = {
        #if DEBUG
        if let name = ProcessInfo.processInfo.environment["SPUD_PANE"] { return Pane(rawValue: name) }
        #endif
        return .home
    }()

    var body: some View {
        NavigationSplitView {
            List(Pane.allCases, selection: $pane) { Label($0.rawValue, systemImage: $0.icon).tag($0) }
                .navigationSplitViewColumnWidth(min: 170, ideal: 185, max: 240)
        } detail: {
            let pane = pane ?? .home
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    HeaderView()
                    if earbuds.isReady || pane.worksOffline {
                        switch pane {
                        case .home:
                            SceneSection()
                            GroupBox("Noise control") { NoiseSection().padding(8) }
                            GroupBox("Modes") { ModesSection().padding(8) }
                        case .sound:
                            FindEQBanner()
                            GroupBox("Equalizer") { EqualizerSection().padding(8) }
                            GroupBox("Balance") { BalanceSection().padding(8) }
                        case .controls:
                            GroupBox("Touch controls") { TouchSection().padding(8) }
                            MicSection()
                            GroupBox("Device") { DeviceSection().padding(8) }
                        case .battery: BatteryPane()
                        case .find: FindPane()
                        }
                    }
                }
                .padding(20)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
            .id(pane)
            .navigationTitle(pane.rawValue)
        }
    }
}

// MARK: - Header

struct HeaderView: View {
    @EnvironmentObject private var earbuds: Earbuds

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(earbuds.name).font(.title2.bold())
                Spacer()
                if earbuds.isReady {
                    BatteryLabel(title: "L", level: earbuds.battery?.left)
                    BatteryLabel(title: "R", level: earbuds.battery?.right)
                    BatteryLabel(title: "Case", level: earbuds.battery?.box)
                }
            }
            if !earbuds.isReady { status }
            AudioLinkRow()
        }
    }

    @ViewBuilder private var status: some View {
        switch earbuds.link {
        case .searching, .connecting:
            HStack(spacing: 8) {
                ProgressView().controlSize(.small)
                Text(earbuds.link == .searching ? "Looking for your earbuds…" : "Connecting…").foregroundStyle(.secondary)
            }
        case .notFound:
            Text("Earbuds not found. Take them out of the case, check they are connected to this Mac, and close Spud or the Spigen app on your phone.")
                .foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            Button("Search again") { earbuds.search() }
        case .bluetoothOff:
            Text("Bluetooth is off. Turn it on to control your earbuds.").foregroundStyle(.secondary)
        case .unauthorized:
            Text("Spud needs Bluetooth access. Allow it in System Settings › Privacy & Security › Bluetooth.")
                .foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
        case .ready: EmptyView()
        }
    }
}

/// Moves audio between this Mac and another device.
private struct AudioLinkRow: View {
    @EnvironmentObject private var earbuds: Earbuds

    var body: some View {
        switch earbuds.audio {
        case .unknown: EmptyView()
        case .thisMac:
            HStack {
                Label("Playing from this Mac", systemImage: "laptopcomputer").foregroundStyle(.secondary)
                Spacer()
                Button("Release") { earbuds.releaseAudio() }
                    .help("Disconnects audio from this Mac so your phone can connect.")
            }
        case .elsewhere:
            HStack {
                Label("Not playing from this Mac", systemImage: "iphone").foregroundStyle(.secondary)
                Spacer()
                Button("Use on this Mac") { earbuds.takeAudio() }
            }
        case .connecting, .releasing:
            HStack(spacing: 8) {
                ProgressView().controlSize(.small)
                Text(earbuds.audio == .connecting ? "Connecting audio…" : "Releasing…").foregroundStyle(.secondary)
            }
        case .failed:
            HStack {
                Text("Couldn’t connect. Disconnect the earbuds on your phone, then try again.")
                    .foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                Spacer()
                Button("Try again") { earbuds.takeAudio() }
            }
        }
    }
}

private struct BatteryLabel: View {
    let title: String
    let level: Battery.Level?

    var body: some View {
        HStack(spacing: 3) {
            Text(title).foregroundStyle(.secondary)
            if let level {
                Text("\(level.percent)%").monospacedDigit().foregroundStyle(level.percent <= 20 ? .red : .primary)
                if level.charging { Image(systemName: "bolt.fill").foregroundStyle(.green).accessibilityLabel("charging") }
            } else {
                Text("–").accessibilityLabel("not reporting")
            }
        }
        .font(.callout)
        .padding(.leading, 6)
    }
}

// MARK: - Noise control

struct NoiseSection: View {
    @EnvironmentObject private var earbuds: Earbuds
    private enum Kind: String, CaseIterable { case anc = "ANC", off = "Off", transparency = "Transparency" }

    private var kind: Kind? {
        switch earbuds.noise {
        case .anc: return .anc
        case .off: return .off
        case .transparency, .voiceEnhance: return .transparency
        case nil: return nil
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Picker("Mode", selection: Binding(get: { kind }, set: select)) {
                ForEach(Kind.allCases, id: \.self) { Text($0.rawValue).tag(Optional($0)) }
            }
            .pickerStyle(.segmented).labelsHidden()

            switch earbuds.noise {
            case let .anc(scene, level):
                Picker("Place", selection: Binding(get: { scene }, set: { earbuds.setNoise(.anc($0, level: level)) })) {
                    ForEach(ANCScene.allCases) { Text($0.rawValue).tag($0) }
                }
                if scene.levels.count > 1 {
                    Picker("Strength", selection: Binding(get: { level }, set: { earbuds.setNoise(.anc(scene, level: $0)) })) {
                        ForEach(Array(scene.levels), id: \.self) { Text("\($0)").tag($0) }
                    }
                    .pickerStyle(.segmented)
                }
            case .transparency, .voiceEnhance:
                if case let .transparency(level) = earbuds.noise {
                    Picker("Level", selection: Binding(get: { level }, set: { earbuds.setNoise(.transparency(level: $0)) })) {
                        ForEach(Array(NoiseMode.transparencyLevels), id: \.self) { Text("\($0)").tag($0) }
                    }
                    .pickerStyle(.segmented)
                }
                Toggle("Enhance voices", isOn: Binding(
                    get: { earbuds.noise == .voiceEnhance },
                    set: { earbuds.setNoise($0 ? .voiceEnhance : .defaultTransparency) }))
            case .off, nil: EmptyView()
            }
        }
    }

    private func select(_ new: Kind?) {
        guard new != kind else { return }
        switch new {
        case .anc: earbuds.setNoise(earbuds.lastANC)
        case .transparency: earbuds.setNoise(earbuds.lastTransparency)
        case .off: earbuds.setNoise(.off)
        case nil: break
        }
    }
}

// MARK: - Equalizer

struct EQPresetPicker: View {
    @EnvironmentObject private var earbuds: Earbuds
    private enum Choice: Hashable { case builtIn(UInt8), tuned(String), saved(UUID), custom }

    private var current: Choice? {
        guard let eq = earbuds.equalizer else { return nil }
        if eq.presetName != nil { return .builtIn(eq.id) }
        if let match = earbuds.savedEQs.first(where: { $0.bands == eq.bands }) { return .saved(match.id) }
        if let match = TunedEQ.matching(eq) { return .tuned(match.name) }
        return .custom
    }

    var body: some View {
        Picker("Equalizer", selection: Binding(get: { current }, set: apply)) {
            Section("Audiophile") {
                ForEach(TunedEQ.all) { Text($0.name).tag(Optional(Choice.tuned($0.name))) }
            }
            Section("Built in") {
                ForEach(EQSetting.presets, id: \.setting.id) { Text($0.name).tag(Optional(Choice.builtIn($0.setting.id))) }
            }
            if !earbuds.savedEQs.isEmpty {
                Section("Yours") {
                    ForEach(earbuds.savedEQs) { Text($0.name).tag(Optional(Choice.saved($0.id))) }
                }
            }
            Divider()
            Text("Custom").tag(Optional(Choice.custom))
        }
    }

    private func apply(_ choice: Choice?) {
        switch choice {
        case let .builtIn(id): if let p = EQSetting.presets.first(where: { $0.setting.id == id }) { earbuds.setEQ(p.setting) }
        case let .tuned(name): if let t = TunedEQ.all.first(where: { $0.name == name }) { earbuds.setCustomEQ(t.bands) }
        case let .saved(id): if let s = earbuds.savedEQs.first(where: { $0.id == id }) { earbuds.setCustomEQ(s.bands) }
        case .custom: earbuds.setCustomEQ(earbuds.lastCustomBands)
        case nil: break
        }
    }
}

struct EqualizerSection: View {
    @EnvironmentObject private var earbuds: Earbuds
    @ViewState private var bands = [Int](repeating: 0, count: EQSetting.frequencies.count)
    @ViewState private var dragging = false
    @ViewState private var naming = false
    @ViewState private var newName = ""

    private var savedMatch: Earbuds.SavedEQ? {
        guard earbuds.equalizer?.id == EQSetting.customID else { return nil }
        return earbuds.savedEQs.first { $0.bands == earbuds.equalizer?.bands }
    }

    var body: some View {
        VStack(spacing: 14) {
            HStack {
                EQPresetPicker()
                if let savedMatch {
                    Button("Delete") { earbuds.deleteEQ(savedMatch) }
                } else {
                    Button("Save as…") { newName = ""; naming = true }
                        .disabled(earbuds.equalizer?.id != EQSetting.customID)
                }
            }
            if savedMatch == nil, let tuned = TunedEQ.matching(earbuds.equalizer) {
                Text(tuned.note).font(.callout).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
            }
            HStack(alignment: .bottom, spacing: 0) {
                ForEach(bands.indices, id: \.self) { i in
                    BandSlider(value: $bands[i], label: EQSetting.frequencies[i], onDrag: { dragging = true }) {
                        dragging = false
                        earbuds.setCustomEQ(bands)
                    }
                    .frame(maxWidth: .infinity)
                }
            }
        }
        .onAppear { sync() }
        .onChange(of: earbuds.equalizer) { sync() }
        .alert("Save equalizer", isPresented: $naming) {
            TextField("Name", text: $newName)
            Button("Save") {
                let name = newName.trimmingCharacters(in: .whitespacesAndNewlines)
                if !name.isEmpty { earbuds.saveEQ(named: name, bands: bands) }
            }
            Button("Cancel", role: .cancel) {}
        }
    }

    private func sync() { if !dragging, let b = earbuds.equalizer?.bands { bands = b } }
}

/// Vertical slider, -8…+8 dB. Sends only when released so the earbuds are not flooded.
private struct BandSlider: View {
    @Binding var value: Int
    let label: String
    let onDrag: () -> Void
    let onCommit: () -> Void
    private let height: CGFloat = 130
    private let knob: CGFloat = 16

    private var offset: CGFloat {
        let r = EQSetting.range
        return CGFloat(r.upperBound - value) / CGFloat(r.upperBound - r.lowerBound) * (height - knob)
    }

    var body: some View {
        VStack(spacing: 6) {
            Text(value > 0 ? "+\(value)" : "\(value)").font(.caption).monospacedDigit()
            ZStack(alignment: .top) {
                Capsule().fill(.quaternary).frame(width: 4, height: height)
                Rectangle().fill(.tertiary).frame(width: 14, height: 1).offset(y: height / 2)
                Circle().fill(Color.accentColor).frame(width: knob, height: knob).offset(y: offset)
            }
            .frame(width: 32, height: height)
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0)
                .onChanged { g in
                    onDrag()
                    let r = EQSetting.range
                    let fraction = min(max((g.location.y - knob / 2) / (height - knob), 0), 1)
                    value = r.upperBound - Int((fraction * CGFloat(r.upperBound - r.lowerBound)).rounded())
                }
                .onEnded { _ in onCommit() })
            Text(label).font(.caption2).foregroundStyle(.secondary)
        }
        .accessibilityElement()
        .accessibilityLabel("\(label) hertz")
        .accessibilityValue("\(value) decibels")
        .accessibilityAdjustableAction { direction in
            let next = value + (direction == .increment ? 1 : -1)
            guard EQSetting.range.contains(next) else { return }
            value = next
            onCommit()
        }
    }
}

// MARK: - Modes

private struct BalanceSection: View {
    @EnvironmentObject private var earbuds: Earbuds
    @ViewState private var balance = 50.0
    @ViewState private var editing = false

    private var balanceText: String {
        let v = Int(balance) - 50
        return v == 0 ? "Centered" : "\(v < 0 ? "Left" : "Right") \(abs(v) * 2)%"
    }

    var body: some View {
        HStack {
            Slider(value: $balance, in: 0...100) { Text("Balance") } minimumValueLabel: { Text("L") } maximumValueLabel: { Text("R") }
                onEditingChanged: { active in
                    editing = active
                    if !active { earbuds.setBalance(Int(balance.rounded())) }
                }
                .labelsHidden()
            Text(balanceText).monospacedDigit().frame(width: 80, alignment: .trailing)
            Button("Center") { balance = 50; earbuds.setBalance(50) }.disabled(earbuds.balance == 50)
        }
        .onAppear { sync() }
        .onChange(of: earbuds.balance) { sync() }
    }

    private func sync() { if !editing, let b = earbuds.balance { balance = Double(b) } }
}

private struct ModesSection: View {
    @EnvironmentObject private var earbuds: Earbuds

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Toggle(isOn: Binding(get: { earbuds.gaming ?? false }, set: earbuds.setGaming)) {
                Text("Gaming mode")
                Text("Lower audio delay for games and video.").foregroundStyle(.secondary)
            }
            Toggle(isOn: Binding(get: { earbuds.sleep ?? false }, set: earbuds.setSleep)) {
                Text("Sleep mode")
                Text("Turns touch controls off while active.").foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

// MARK: - Touch controls

private struct TouchSection: View {
    @EnvironmentObject private var earbuds: Earbuds

    var body: some View {
        Grid(alignment: .leading, horizontalSpacing: 16, verticalSpacing: 10) {
            GridRow {
                Text("")
                Text("Left").foregroundStyle(.secondary)
                Text("Right").foregroundStyle(.secondary)
            }
            ForEach(TouchKey.gestures, id: \.title) { gesture in
                GridRow {
                    Text(gesture.title)
                    picker(gesture.left, "\(gesture.title) left")
                    picker(gesture.right, "\(gesture.title) right")
                }
            }
        }
    }

    private func picker(_ key: TouchKey, _ label: String) -> some View {
        Picker(label, selection: Binding(get: { earbuds.touch[key] }, set: { if let a = $0 { earbuds.setTouch(key, a) } })) {
            ForEach(TouchAction.allCases) { Text($0.title).tag(Optional($0)) }
        }
        .labelsHidden()
    }
}

// MARK: - Device

private struct DeviceSection: View {
    @EnvironmentObject private var earbuds: Earbuds
    @ViewState private var renaming = false
    @ViewState private var newName = ""
    @ViewState private var nameRejected = false
    @ViewState private var confirmingReset = false

    var body: some View {
        HStack {
            Text("Firmware \(earbuds.firmware ?? "–")").foregroundStyle(.secondary)
            Spacer()
            Button("Rename…") { newName = earbuds.name; renaming = true }
            Button("Reset to default…", role: .destructive) { confirmingReset = true }
        }
        .alert("Rename earbuds", isPresented: $renaming) {
            TextField("Name", text: $newName)
            Button("Rename") { nameRejected = !earbuds.rename(newName) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Other devices may show the old name until they reconnect.")
        }
        .alert("That name can’t be used", isPresented: $nameRejected) {} message: {
            Text("Enter 1 to \(P10.maxNameBytes) characters. Emoji and accented letters count as more than one.")
        }
        .confirmationDialog("Reset earbuds to default?", isPresented: $confirmingReset) {
            Button("Reset", role: .destructive) { earbuds.resetToDefaults() }
        } message: {
            Text("This clears your equalizer, touch controls and other settings on the earbuds. You may need to pair them again.")
        }
    }
}
