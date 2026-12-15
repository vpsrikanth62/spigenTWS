import AppKit
import SwiftUI

@main
struct SpudApp: App {
    @StateObject private var earbuds = Earbuds()

    var body: some Scene {
        Window("Spud", id: "main") {
            ContentView().environmentObject(earbuds).frame(minWidth: 560, minHeight: 480)
        }
        .defaultSize(width: 600, height: 780)

        MenuBarExtra("Spud", systemImage: "earbuds") {
            MenuBarView().environmentObject(earbuds)
        }
        .menuBarExtraStyle(.window)
    }
}

struct MenuBarView: View {
    @EnvironmentObject private var earbuds: Earbuds
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HeaderView()
            if earbuds.isReady {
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
