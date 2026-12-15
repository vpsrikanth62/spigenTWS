import Charts
import P10Core
import SwiftUI

extension Color {
    /// Checked for contrast and colour-blind separation on each background.
    static let leftBud = dynamic(light: 0x5B4BC4, dark: 0x8F80EE)
    static let rightBud = dynamic(light: 0xE0483F, dark: 0xE8604A)

    private static func dynamic(light: UInt32, dark: UInt32) -> Color {
        Color(nsColor: NSColor(name: nil) { appearance in
            let hex = appearance.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua ? dark : light
            return NSColor(srgbRed: CGFloat(hex >> 16 & 255) / 255, green: CGFloat(hex >> 8 & 255) / 255, blue: CGFloat(hex & 255) / 255, alpha: 1)
        })
    }
}

// MARK: - Scenes

extension BudScene {
    var summary: String {
        let noiseText: String
        switch noiseMode {
        case .off: noiseText = "Noise off"
        case let .anc(scene, _): noiseText = "ANC \(scene.rawValue.lowercased())"
        case .transparency, .voiceEnhance: noiseText = "Transparency"
        }
        let eqText = eq.presetName ?? TunedEQ.matching(eq)?.name ?? "Custom EQ"
        return [noiseText, eqText, gaming ? "gaming" : nil, sleep ? "sleep" : nil].compactMap { $0 }.joined(separator: ", ")
    }
}

struct SceneSection: View {
    @EnvironmentObject private var scenes: SceneStore
    @ViewState private var naming = false
    @ViewState private var renaming: BudScene?
    @ViewState private var name = ""
    @ViewState private var taken = false

    var body: some View {
        GroupBox {
            VStack(alignment: .leading, spacing: 10) {
                if scenes.scenes.isEmpty { Text("Save the way your earbuds are set now, then switch back with one click.").foregroundStyle(.secondary) }
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 10)], spacing: 10) {
                    ForEach(scenes.scenes) { scene in
                        SceneButton(scene: scene, active: scenes.isActive(scene)) { scenes.apply(scene) }
                            .contextMenu { actions(scene) }
                    }
                }
            }
            .padding(8)
        } label: {
            HStack {
                Text("Scenes")
                Spacer()
                if scenes.previous != nil { Button("Undo") { scenes.undo() }.help("Goes back to your settings before the last scene.") }
                Menu("Edit") {
                    Button("Save current settings as a scene…") { name = ""; naming = true }
                    Divider()
                    ForEach(scenes.scenes) { scene in Menu(scene.name) { actions(scene) } }
                    if !BudScene.defaults.allSatisfy({ d in scenes.scenes.contains { $0.id == d.id } }) {
                        Divider()
                        Button("Bring back deleted default scenes") { scenes.restoreDefaults() }
                    }
                }
                .fixedSize()
            }
        }
        .alert("Save scene", isPresented: $naming) {
            TextField("Name", text: $name)
            Button("Save") { submit { scenes.addCurrent(named: $0) } }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Keeps your noise control, equalizer, gaming and sleep settings.") }
        .alert("Rename scene", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } }), presenting: renaming) { scene in
            TextField("Name", text: $name)
            Button("Rename") { submit(except: scene.id) { scenes.rename(scene, to: $0) } }
            Button("Cancel", role: .cancel) {}
        }
        .alert("That name can’t be used", isPresented: $taken) {} message: { Text("Choose a name that isn’t blank or already used by another scene.") }
    }

    @ViewBuilder private func actions(_ scene: BudScene) -> some View {
        Button("Rename…") { name = scene.name; renaming = scene }
        Button("Update to current settings") { scenes.updateToCurrent(scene) }
        Divider()
        Button("Delete", role: .destructive) { scenes.delete(scene) }
    }

    private func submit(except id: String? = nil, _ action: (String) -> Void) {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty || scenes.nameIsTaken(trimmed, except: id) { taken = true } else { action(trimmed) }
    }
}

private struct SceneButton: View {
    let scene: BudScene
    let active: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 3) {
                HStack {
                    Text(scene.name).fontWeight(.semibold).lineLimit(1)
                    Spacer(minLength: 0)
                    if active { Image(systemName: "checkmark.circle.fill").foregroundStyle(Color.accentColor) }
                }
                Text(scene.summary).font(.caption).foregroundStyle(.secondary).lineLimit(2, reservesSpace: true).multilineTextAlignment(.leading)
            }
            .padding(10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 10).fill(active ? Color.accentColor.opacity(0.15) : Color.primary.opacity(0.05)))
            .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(active ? Color.accentColor : .clear, lineWidth: 1.5))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

// MARK: - Find my EQ

struct FindEQBanner: View {
    @EnvironmentObject private var earbuds: Earbuds
    @ViewState private var open = {
        #if DEBUG
        if ProcessInfo.processInfo.environment["SPUD_EQ"] != nil { return true }
        #endif
        return false
    }()

    var body: some View {
        GroupBox {
            HStack(spacing: 14) {
                Image(systemName: "ear").font(.title2).foregroundStyle(Color.accentColor)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Find my EQ").fontWeight(.semibold)
                    Text("Compare sounds with your own music and get an equalizer made for your ears. Takes about 3 minutes.")
                        .foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                Spacer()
                Button("Start") { open = true }
            }
            .padding(8)
        }
        .sheet(isPresented: $open) { FindEQSheet().environmentObject(earbuds) }
    }
}

struct FindEQSheet: View {
    @EnvironmentObject private var earbuds: Earbuds
    @Environment(\.dismiss) private var dismiss
    private enum Choice { case a, b }

    @ViewState private var started = false
    @ViewState private var finder = EQFinder()
    @ViewState private var playing = Choice.a
    @ViewState private var heard: Set<Choice> = []
    @ViewState private var name = "My EQ"

    var body: some View {
        VStack(spacing: 20) {
            if !earbuds.isReady { lost }
            else if !started { intro }
            else if let pair = finder.pair { round(pair) }
            else { result }
        }
        .padding(28)
        .frame(width: 500)
        .onDisappear { earbuds.endAudition() }
        #if DEBUG
        .onAppear {
            guard let n = ProcessInfo.processInfo.environment["SPUD_EQ"].flatMap(Int.init), n >= 0 else { return }
            earbuds.beginAudition()
            for i in 0..<n { finder.answer(i % 3 == 0 ? .same : .a) }
            started = true
            play(.a)
        }
        #endif
        .onChange(of: earbuds.isReady) { if earbuds.isReady, started { play(playing) } }
    }

    private var lost: some View {
        VStack(spacing: 12) {
            ProgressView()
            Text("Earbuds disconnected").font(.title2.bold())
            Text("Your answers are kept. This continues when they reconnect.").foregroundStyle(.secondary)
            Button("Stop") { dismiss() }.keyboardShortcut(.cancelAction)
        }
    }

    private var intro: some View {
        VStack(spacing: 16) {
            Image(systemName: "ear").font(.system(size: 40)).foregroundStyle(Color.accentColor)
            Text("Find my EQ").font(.title2.bold())
            VStack(alignment: .leading, spacing: 10) {
                Label("Play a song you know well, and leave it playing.", systemImage: "music.note")
                Label("Set a comfortable volume, then leave it alone.", systemImage: "speaker.wave.2")
                Label("Compare A and B eight times. There are no wrong answers.", systemImage: "arrow.left.arrow.right")
            }
            HStack {
                Button("Cancel") { dismiss() }.keyboardShortcut(.cancelAction)
                Button("My music is playing") { earbuds.beginAudition(); started = true; newRound() }
                    .keyboardShortcut(.defaultAction).buttonStyle(.borderedProminent)
            }
            .controlSize(.large)
        }
    }

    private func round(_ pair: (a: [Int], b: [Int])) -> some View {
        VStack(spacing: 18) {
            ProgressView(value: Double(finder.round), total: Double(EQFinder.rounds)) { Text("Round \(finder.round + 1) of \(EQFinder.rounds)").foregroundStyle(.secondary) }
            Text("Which sounds better to you?").font(.title2.bold())
            HStack(spacing: 14) { listen(.a, "A", "a"); listen(.b, "B", "b") }
            Text(heard.count < 2 ? "Listen to both, then choose." : "Switch as often as you like.").foregroundStyle(.secondary)
            HStack {
                Button("A is better") { choose(.a) }
                Button("About the same") { choose(.same) }
                Button("B is better") { choose(.b) }
            }
            .controlSize(.large)
            .disabled(heard.count < 2)
            HStack {
                Button("Back") { finder.undo(); newRound() }.disabled(finder.round == 0)
                Spacer()
                Button("Stop and keep my old EQ") { dismiss() }.keyboardShortcut(.cancelAction)
            }
        }
    }

    private func listen(_ choice: Choice, _ label: String, _ key: KeyEquivalent) -> some View {
        listenButton(label, on: playing == choice) { play(choice) }.keyboardShortcut(key, modifiers: [])
    }

    private func listenButton(_ label: String, on: Bool, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 6) {
                Text(label).font(.system(size: label.count == 1 ? 40 : 20, weight: .bold))
                Label(on ? "Playing" : "Listen", systemImage: on ? "speaker.wave.2.fill" : "play.fill").font(.callout)
            }
            .frame(maxWidth: .infinity, minHeight: 96)
            .background(RoundedRectangle(cornerRadius: 14).fill(on ? Color.accentColor.opacity(0.18) : Color.primary.opacity(0.06)))
            .overlay(RoundedRectangle(cornerRadius: 14).strokeBorder(on ? Color.accentColor : .clear, lineWidth: 2))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    private var before: [Int] { earbuds.storedBeforeAudition?.bands ?? TunedEQ.all[0].bands }

    private var result: some View {
        VStack(spacing: 18) {
            Text("Here’s your EQ").font(.title2.bold())
            Text(finder.answers.allSatisfy { $0 == .same }
                ? "You didn’t have a clear preference, so this is the neutral Reference curve."
                : "Compare it with what you had. Both play at about the same loudness.")
                .foregroundStyle(.secondary).multilineTextAlignment(.center)
            CurveView(bands: finder.result).frame(height: 90)
            HStack(spacing: 14) {
                listenButton("Before", on: playing == .a) { play(.a) }
                listenButton("New", on: playing == .b) { play(.b) }
            }
            TextField("Name", text: $name).textFieldStyle(.roundedBorder).frame(maxWidth: 260)
            if nameTaken { Text("That name is already used.").font(.callout).foregroundStyle(.red) }
            HStack {
                Button("Back") { finder.undo(); newRound() }
                Spacer()
                Button("Discard") { dismiss() }.keyboardShortcut(.cancelAction)
                Button("Save and use") {
                    earbuds.saveEQ(named: name.trimmingCharacters(in: .whitespacesAndNewlines), bands: finder.result)
                    earbuds.endAudition(keep: EQSetting(id: EQSetting.customID, bands: finder.result))
                    dismiss()
                }
                .keyboardShortcut(.defaultAction).buttonStyle(.borderedProminent)
                .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || nameTaken)
            }
            .controlSize(.large)
        }
        .onAppear {
            var n = 2
            while nameTaken { name = "My EQ \(n)"; n += 1 }
            play(.b)
        }
    }

    private var nameTaken: Bool {
        let wanted = name.trimmingCharacters(in: .whitespacesAndNewlines)
        return (earbuds.savedEQs.map(\.name) + TunedEQ.all.map(\.name) + EQSetting.presets.map(\.name)).contains { $0.caseInsensitiveCompare(wanted) == .orderedSame }
    }

    private func newRound() { heard = []; play(.a) }

    private func choose(_ answer: EQFinder.Answer) {
        finder.answer(answer)
        if !finder.isDone { newRound() }
    }

    private func play(_ choice: Choice) {
        playing = choice
        heard.insert(choice)
        let pair: ([Int], [Int]) = finder.pair.map { ($0.a, $0.b) } ?? EQFinder.matched(before, finder.result)
        earbuds.audition(choice == .a ? pair.0 : pair.1)
    }
}

struct CurveView: View {
    let bands: [Int]

    var body: some View {
        Canvas { context, size in
            let points = bands.enumerated().map { i, v in
                CGPoint(x: 6 + CGFloat(i) * (size.width - 12) / CGFloat(bands.count - 1), y: size.height / 2 - CGFloat(v) / 8 * (size.height / 2 - 6))
            }
            var zero = Path(); zero.move(to: CGPoint(x: 0, y: size.height / 2)); zero.addLine(to: CGPoint(x: size.width, y: size.height / 2))
            context.stroke(zero, with: .color(.secondary.opacity(0.4)))
            var line = Path(); line.move(to: points[0])
            for (a, b) in zip(points, points.dropFirst()) {
                let mid = (a.x + b.x) / 2
                line.addCurve(to: b, control1: CGPoint(x: mid, y: a.y), control2: CGPoint(x: mid, y: b.y))
            }
            context.stroke(line, with: .color(.accentColor), style: StrokeStyle(lineWidth: 3, lineCap: .round))
        }
        .accessibilityElement()
        .accessibilityLabel("Equalizer curve")
        .accessibilityValue(zip(EQSetting.frequencies, bands).map { "\($0) hertz \($1)" }.joined(separator: ", "))
    }
}

// MARK: - Microphone

struct MicSection: View {
    @EnvironmentObject private var mic: MicGuard

    var body: some View {
        GroupBox("Microphone") {
            VStack(alignment: .leading, spacing: 12) {
                if mic.budsAreMic {
                    HStack(alignment: .firstTextBaseline) {
                        Label("Your earbuds are this Mac’s microphone. Music drops to call quality whenever an app uses it.", systemImage: "exclamationmark.triangle")
                            .fixedSize(horizontal: false, vertical: true)
                        Spacer()
                        if let other = mic.alternative { Button("Use \(other.name)") { mic.switchAway() } }
                    }
                } else if let current = mic.current {
                    Label("Using \(current.name). Your earbuds keep full sound quality.", systemImage: "checkmark.circle")
                }
                Toggle(isOn: Binding(get: { mic.isOn }, set: mic.set)) {
                    Text("Mic guard")
                    Text("Switches to another microphone each time your earbuds connect. For a call with the earbuds’ microphone, choose it in Sound settings; Spud leaves it alone until they next connect.")
                        .foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                .disabled(mic.alternative == nil && !mic.isOn)
                if mic.alternative == nil { Text("This Mac has no other microphone to switch to.").foregroundStyle(.secondary) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(8)
        }
    }
}

// MARK: - Battery

struct BatteryPane: View {
    @EnvironmentObject private var power: PowerMonitor
    @EnvironmentObject private var earbuds: Earbuds
    @ViewState private var days = 1
    @ViewState private var showReadings = false
    @ViewState private var erasing = false

    var body: some View {
        GroupBox {
            VStack(alignment: .leading, spacing: 4) {
                Text(headline).font(.title.bold())
                Text(detail).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(8)
        }
        GroupBox {
            VStack(alignment: .leading, spacing: 12) {
                BatteryChart(samples: power.samples, days: days, threshold: power.alertsOn ? power.threshold : nil)
                if !power.samples.isEmpty {
                    HStack {
                        Button(showReadings ? "Hide readings" : "Show readings") { showReadings.toggle() }
                        Spacer()
                        Button("Erase history…") { erasing = true }
                    }
                    if showReadings { readings }
                }
            }
            .padding(8)
        } label: {
            HStack {
                Text("History")
                Spacer()
                Picker("Range", selection: $days) { Text("24 hours").tag(1); Text("7 days").tag(7); Text("30 days").tag(30) }
                    .pickerStyle(.segmented).labelsHidden().fixedSize()
            }
        }
        GroupBox("Alerts") {
            VStack(alignment: .leading, spacing: 12) {
                Toggle(isOn: Binding(get: { power.alertsOn }, set: power.setAlerts)) {
                    Text("Low battery alert")
                    Text("Also tells you when one earbud runs down much faster than the other.").foregroundStyle(.secondary)
                }
                if power.alertsOn {
                    Picker("Warn at", selection: $power.threshold) { ForEach(BatteryAlerts.thresholds, id: \.self) { Text("\($0)%").tag($0) } }.fixedSize()
                    if power.alertsBlocked {
                        HStack {
                            Label("Notifications for Spud are off, so alerts can’t appear.", systemImage: "exclamationmark.triangle")
                            Button("Open settings") { NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:com.apple.Notifications-Settings.extension")!) }
                        }
                    }
                    Text("Works while Spud is in the menu bar, even with this window closed.").font(.callout).foregroundStyle(.secondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(8)
        }
        .task { await power.refreshPermission() }
        .confirmationDialog("Erase battery history?", isPresented: $erasing) {
            Button("Erase", role: .destructive) { power.eraseHistory() }
        } message: { Text("Estimates start over. Your earbuds’ settings stay the same.") }
    }

    private var headline: String {
        if earbuds.isReady, let h = power.summary.hoursLeft { return "About \(BatteryHistory.duration(h)) left" }
        if let full = power.summary.fullCharge { return "Lasts about \(BatteryHistory.duration(full))" }
        return "Learning your battery"
    }

    private var detail: String {
        let s = power.summary
        guard let full = s.fullCharge else {
            return s.hoursLeft != nil ? "Based on this session. Estimates improve as you listen." : "Keep listening with Spud running. An estimate appears after about 20 minutes."
        }
        var parts: [String] = []
        if s.hoursLeft != nil, earbuds.isReady { parts.append("A full charge lasts about \(BatteryHistory.duration(full)).") } else { parts.append("On a full charge, from the last 30 days.") }
        if let side = s.faster, let by = s.fasterBy { parts.append("The \(side.rawValue.lowercased()) earbud drains \(by)% faster.") }
        if let was = s.fullChargeBefore { parts.append("Earlier it lasted about \(BatteryHistory.duration(was)).") }
        return parts.joined(separator: " ")
    }

    private var readings: some View {
        let since = Date().timeIntervalSince1970 - Double(days) * 86_400
        return Table(power.samples.filter { $0.time >= since }.reversed().prefix(500).map(Reading.init)) {
            TableColumn("Time", value: \.time)
            TableColumn("Left", value: \.left)
            TableColumn("Right", value: \.right)
        }
        .frame(height: 220)
    }

    private struct Reading: Identifiable {
        let id: Double
        let time, left, right: String
        init(_ s: BatterySample) {
            id = s.time
            time = Date(timeIntervalSince1970: s.time).formatted(date: .abbreviated, time: .shortened)
            left = Self.text(s.left, s.leftCharging)
            right = Self.text(s.right, s.rightCharging)
        }
        static func text(_ v: Int?, _ charging: Bool) -> String { v.map { "\($0)%" + (charging ? ", charging" : "") } ?? "–" }
    }
}

struct BatteryChart: View {
    let samples: [BatterySample]
    let days: Int
    let threshold: Int?
    @ViewState private var hovered: BatterySample?

    private struct Line: Identifiable { let id: String; let side: Side; let points: [(time: Double, percent: Int)] }

    var body: some View {
        let now = Date().timeIntervalSince1970, since = now - Double(days) * 86_400
        let lines = Side.allCases.flatMap { side in
            BatteryHistory.segments(samples, side, since: since).enumerated().map { Line(id: "\(side.rawValue)\($0.offset)", side: side, points: $0.element) }
        }
        if lines.isEmpty {
            Text(samples.isEmpty ? "Battery levels appear here as you use your earbuds." : "No readings in this period.")
                .foregroundStyle(.secondary).frame(maxWidth: .infinity, minHeight: 180)
        } else {
            Chart {
                if let threshold {
                    RuleMark(y: .value("Alert", threshold)).lineStyle(StrokeStyle(lineWidth: 1.5, dash: [6, 4])).foregroundStyle(.secondary)
                        .annotation(position: .top, alignment: .leading) { Text("Alert at \(threshold)%").font(.caption).foregroundStyle(.secondary) }
                }
                ForEach(lines) { line in
                    ForEach(line.points, id: \.time) { p in
                        LineMark(x: .value("Time", Date(timeIntervalSince1970: p.time)), y: .value("Battery", p.percent), series: .value("Line", line.id))
                            .foregroundStyle(by: .value("Earbud", line.side.rawValue)).lineStyle(StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
                    }
                    // A lone reading has no line to draw.
                    if line.points.count == 1, let p = line.points.first {
                        PointMark(x: .value("Time", Date(timeIntervalSince1970: p.time)), y: .value("Battery", p.percent)).foregroundStyle(by: .value("Earbud", line.side.rawValue))
                    }
                }
                if let hovered {
                    RuleMark(x: .value("Time", Date(timeIntervalSince1970: hovered.time))).lineStyle(StrokeStyle(lineWidth: 1)).foregroundStyle(.secondary)
                        .annotation(position: .top, overflowResolution: .init(x: .fit(to: .chart), y: .fit(to: .chart))) { tooltip(hovered) }
                }
            }
            .chartForegroundStyleScale(["Left": Color.leftBud, "Right": Color.rightBud])
            .chartYScale(domain: 0...100)
            .chartXScale(domain: Date(timeIntervalSince1970: since)...Date(timeIntervalSince1970: now))
            .chartYAxis { AxisMarks(values: [0, 25, 50, 75, 100]) { v in AxisGridLine(); AxisValueLabel("\(v.as(Int.self) ?? 0)%") } }
            .chartOverlay { proxy in
                GeometryReader { geometry in
                    Rectangle().fill(.clear).contentShape(Rectangle()).onContinuousHover { phase in
                        guard case let .active(at) = phase, let plot = proxy.plotFrame,
                              let date: Date = proxy.value(atX: at.x - geometry[plot].minX) else { hovered = nil; return }
                        let t = date.timeIntervalSince1970
                        hovered = samples.filter { $0.time >= since }.min { abs($0.time - t) < abs($1.time - t) }
                    }
                }
            }
            .frame(height: 230)
        }
    }

    private func tooltip(_ s: BatterySample) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(Date(timeIntervalSince1970: s.time).formatted(date: days > 1 ? .abbreviated : .omitted, time: .shortened)).foregroundStyle(.secondary)
            row("Left", s.left, s.leftCharging, .leftBud)
            row("Right", s.right, s.rightCharging, .rightBud)
        }
        .font(.caption)
        .padding(8)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 8))
    }

    private func row(_ name: String, _ value: Int?, _ charging: Bool, _ color: Color) -> some View {
        HStack(spacing: 5) {
            Capsule().fill(color).frame(width: 12, height: 3)
            Text(value.map { "\($0)%" } ?? "–").bold().monospacedDigit()
            Text(name + (charging ? ", charging" : ""))
        }
    }
}

// MARK: - Find my buds

struct FindPane: View {
    @EnvironmentObject private var earbuds: Earbuds
    @EnvironmentObject private var finder: BudFinder
    @ViewState private var ear = BudFinder.Ear.both
    @ViewState private var confirming = false

    var body: some View {
        Group {
            GroupBox("How close") {
                VStack(alignment: .leading, spacing: 8) {
                    if let signal = earbuds.signal {
                        Text(Proximity(rssi: signal).rawValue).font(.title.bold())
                        ProgressView(value: Proximity.strength(signal)).animation(.easeOut, value: signal)
                        Text("Walk around slowly. The bar fills as you get closer; walls and furniture weaken it.").foregroundStyle(.secondary)
                    } else {
                        Text(earbuds.isReady ? "Measuring…" : "Out of range").font(.title.bold())
                        if !earbuds.isReady { Text("They may be in a closed case, out of battery or too far away.").foregroundStyle(.secondary) }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(8)
            }
            GroupBox("Play a sound") {
                VStack(alignment: .leading, spacing: 12) {
                    if finder.playing != nil {
                        Label("Playing. It starts quiet and gets loud.", systemImage: "speaker.wave.3.fill")
                    } else {
                        Text(finder.canPlay ? "Take the earbuds out of your ears first. The sound gets loud." : "The earbuds’ audio must be connected to this Mac. Use the button at the top if they’re nearby.")
                            .foregroundStyle(.secondary)
                    }
                    if let problem = finder.problem { Label(problem, systemImage: "exclamationmark.triangle") }
                    HStack {
                        Picker("Earbud", selection: $ear) { ForEach(BudFinder.Ear.allCases, id: \.self) { Text($0.rawValue).tag($0) } }
                            .pickerStyle(.segmented).labelsHidden().fixedSize()
                        Spacer()
                        if finder.playing != nil { Button("Stop") { finder.stop() }.keyboardShortcut(.cancelAction).buttonStyle(.borderedProminent) }
                        else { Button("Play sound") { confirming = true }.buttonStyle(.borderedProminent).disabled(!finder.canPlay) }
                    }
                    .controlSize(.large)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(8)
            }
            GroupBox("Last seen") {
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        if let seen = finder.lastSeen {
                            Text(earbuds.isReady ? "Connected now" : "\(seen.time.formatted(date: .abbreviated, time: .shortened)) (\(seen.time.formatted(.relative(presentation: .numeric))))")
                            Spacer()
                            if let lat = seen.latitude, let lon = seen.longitude {
                                Button("Open in Maps") { NSWorkspace.shared.open(URL(string: "https://maps.apple.com/?ll=\(lat),\(lon)&q=Earbuds")!) }
                            }
                        } else { Text("Not seen yet by this Mac.") }
                    }
                    Toggle(isOn: Binding(get: { finder.remembersPlace }, set: finder.setRemembersPlace)) {
                        Text("Remember where they were")
                        Text("Saves this Mac’s location while the earbuds are connected. It stays on this Mac.").foregroundStyle(.secondary)
                    }
                    if finder.remembersPlace, finder.placeBlocked {
                        HStack {
                            Label("Location access is off for Spud.", systemImage: "exclamationmark.triangle")
                            Button("Open settings") { NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_LocationServices")!) }
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(8)
            }
        }
        .onAppear { earbuds.trackSignal(true) }
        .onDisappear { earbuds.trackSignal(false); finder.stop() }
        .onChange(of: ear) { if finder.playing != nil { finder.play(ear) } }
        .confirmationDialog("Are the earbuds out of your ears?", isPresented: $confirming) {
            Button("Yes, play the sound") { finder.play(ear) }
        } message: { Text("The sound gets loud enough to hear across a room and could hurt your hearing.") }
    }
}
