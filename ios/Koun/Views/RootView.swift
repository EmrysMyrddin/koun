import KounCore
import SwiftUI

enum AppTab: Hashable {
    case now, agenda, captures, settings
}

@MainActor @Observable
final class AppRouter {
    static let shared = AppRouter()
    var tab: AppTab = .now

    private init() {
        #if DEBUG
        // For the simulator: `-KounTab agenda`.
        switch UserDefaults.standard.string(forKey: "KounTab") {
        case "agenda": tab = .agenda
        case "captures": tab = .captures
        case "settings": tab = .settings
        default: break
        }
        #endif
    }
}

struct RootView: View {
    @Environment(AppRouter.self) private var router
    @Environment(PlanStore.self) private var plan
    @Environment(\.scenePhase) private var scenePhase
    @State private var setupMessage: String?

    var body: some View {
        @Bindable var router = router
        @Bindable var plan = plan
        TabView(selection: $router.tab) {
            Tab("Maintenant", systemImage: "sun.max", value: AppTab.now) {
                NowView()
            }
            .badge(plan.now?.questions.count ?? 0)
            Tab("Agenda", systemImage: "calendar", value: AppTab.agenda) {
                AgendaView()
            }
            Tab("Captures", systemImage: "waveform", value: AppTab.captures) {
                CapturesView()
            }
            Tab("Réglages", systemImage: "gearshape", value: AppTab.settings) {
                SettingsView()
            }
        }
        .recordControls()
        .celebrations(.main)
        // Live updates while the app is in front.
        .task(id: scenePhase == .active) {
            guard scenePhase == .active else { return }
            Haptics.shared.prepare()
            Celebrations.main.warmUp()
            await plan.listen()
        }
        .onOpenURL { url in
            Task { await setUp(from: url) }
        }
        #if DEBUG
        // For the simulator, which asks before opening a link: `-KounSetup koun://setup?…`.
        .task {
            if let link = UserDefaults.standard.string(forKey: "KounSetup").flatMap(URL.init(string:)),
               let config = ServerConfig(setupLink: link) {
                _ = await ServerSetup.connect(config)
            }
        }
        #endif
        .alert("Koun", isPresented: .constant(setupMessage != nil)) {
            Button("OK") { setupMessage = nil }
        } message: {
            Text(setupMessage ?? "")
        }
        .alert("Action impossible", isPresented: .constant(plan.actionError != nil)) {
            Button("OK") { plan.actionError = nil }
        } message: {
            Text(plan.actionError ?? "")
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
