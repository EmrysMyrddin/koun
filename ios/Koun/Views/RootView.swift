import KounCore
import SwiftUI

/// Tabs: a "Maintenant" tab (reminders due) will come first, in phase 2.
struct RootView: View {
    @State private var setupMessage: String?

    var body: some View {
        TabView {
            Tab("Captures", systemImage: "waveform") {
                CapturesView()
            }
            Tab("Réglages", systemImage: "gearshape") {
                SettingsView()
            }
        }
        .onOpenURL { url in
            Task { await setUp(from: url) }
        }
        .alert("Koun", isPresented: .constant(setupMessage != nil)) {
            Button("OK") { setupMessage = nil }
        } message: {
            Text(setupMessage ?? "")
        }
    }

    /// The dashboard's QR code: saves the server and the key, then checks them.
    private func setUp(from url: URL) async {
        guard url.host() == "setup" else { return }
        guard let config = ServerConfig(setupLink: url) else {
            setupMessage = "Ce code de connexion est illisible."
            return
        }
        setupMessage = await ServerSetup.connect(config).text
    }
}
