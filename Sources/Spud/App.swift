import AppKit
import P10Core
import SwiftUI

@main
struct SpudApp: App {
    @StateObject private var model = AppModel()

    var body: some Scene {
        Window("Spud", id: "main") {
            ContentView().services(model).frame(minWidth: 720, minHeight: 520)
        }
        .defaultSize(width: 820, height: 740)

        MenuBarExtra("Spud", systemImage: "earbuds") {
            MenuBarView().services(model)
        }
        .menuBarExtraStyle(.window)
    }
}

private extension View {
    func services(_ m: AppModel) -> some View {
        environmentObject(m.earbuds).environmentObject(m.scenes).environmentObject(m.power).environmentObject(m.mic).environmentObject(m.finder)
    }
}

struct MenuBarView: View {
    @EnvironmentObject private var earbuds: Earbuds
    @EnvironmentObject private var scenes: SceneStore
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HeaderView()
            if earbuds.isReady {
                Picker("Scene", selection: Binding(
                    get: { scenes.scenes.first(where: scenes.isActive)?.id },
                    set: { id in if let s = scenes.scenes.first(where: { $0.id == id }) { scenes.apply(s) } }
                )) {
                    if !scenes.scenes.contains(where: scenes.isActive) { Text("None").tag(String?.none) }
                    ForEach(scenes.scenes) { Text($0.name).tag(Optional($0.id)) }
                }
                NoiseSection()
                Toggle("Gaming mode", isOn: Binding(get: { earbuds.gaming ?? false }, set: earbuds.setGaming))
                    .toggleStyle(.switch)
                EQPresetPicker()
            }
            Divider()
            HStack {
                Button("All settings…") {
                    openWindow(id: "main")
                    NSApp.activate()
                }
                Spacer()
                Button("Quit") { NSApp.terminate(nil) }
            }
        }
        .padding(16)
        .frame(width: 340)
    }
}
