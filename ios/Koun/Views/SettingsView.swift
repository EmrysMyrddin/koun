import KounCore
import SwiftUI
import WatchConnectivity

let connectingHint = "Connexion… Si iOS demande l'accès au réseau local, touchez « Autoriser »."

struct SettingsView: View {
    @Environment(CaptureLibrary.self) private var library
    @State private var url = ServerConfigStore().savedURL ?? ""
    @State private var key = ""
    @State private var hasKey = ServerConfigStore().hasKey
    @State private var message: (text: String, ok: Bool)?
    @State private var testing = false
    @State private var scanning = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Button {
                        scanning = true
                    } label: {
                        Label("Scanner le code du tableau de bord", systemImage: "qrcode.viewfinder")
                    }
                    .disabled(testing)
                } footer: {
                    Text("Sur le tableau de bord, ouvrez « Connecter l'iPhone » et scannez le code. Ou entrez l'adresse et la clé ci-dessous.")
                }

                Section {
                    TextField("https://koun.example", text: $url)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    SecureField(hasKey ? "Clé API (enregistrée)" : "Clé API", text: $key)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    Button {
                        Task { await test() }
                    } label: {
                        HStack {
                            Text("Tester la connexion")
                            if testing { Spacer(); ProgressView() }
                        }
                    }
                    .disabled(testing)
                } header: {
                    Text("Serveur")
                } footer: {
                    if testing {
                        Text(connectingHint)
                    } else if let message {
                        Text(message.text).foregroundStyle(message.ok ? .green : .red)
                    }
                }

                Section("Envois") {
                    let pending = library.local.filter { $0.state == .pending }
                    LabeledContent("En attente d'envoi", value: "\(pending.count)")
                    if let error = pending.compactMap(\.lastError).first {
                        Text(error).font(.callout).foregroundStyle(.secondary)
                    }
                    Button("Tout renvoyer maintenant") {
                        Task { await Uploader.shared.sync(now: true) }
                    }
                    .disabled(pending.isEmpty)
                }

                Section {
                    LabeledContent("Apple Watch", value: watchStatus)
                } footer: {
                    Text("Pour capturer sans ouvrir l'app : Réglages > Bouton Action > Commandes > Koun, ou ajoutez la commande « Capturer » au Centre de contrôle ou à l'écran verrouillé.")
                }
            }
            .navigationTitle("Réglages")
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Enregistrer") {
                        guard let config = enteredConfig() else { return }
                        Task { await connect(config) }
                    }
                    .disabled(!hasChanges || testing)
                }
            }
            .sheet(isPresented: $scanning) {
                SetupScannerView { config in
                    Task { await connect(config) }
                }
            }
            // Also when the screen first appears: the settings may have been set from the QR code
            // before this tab was ever opened.
            .onChange(of: library.config, initial: true) {
                url = ServerConfigStore().savedURL ?? ""
                hasKey = ServerConfigStore().hasKey
            }
        }
    }

    private var watchStatus: String {
        guard WCSession.isSupported(), WCSession.default.activationState == .activated else { return "—" }
        if !WCSession.default.isPaired { return "Aucune montre" }
        return WCSession.default.isWatchAppInstalled ? "App installée" : "App non installée"
    }

    private func enteredConfig() -> ServerConfig? {
        guard let baseURL = ServerConfig.parseURL(url) else {
            message = ("Adresse invalide : elle doit commencer par https:// (ou http:// sur le réseau local).", false)
            return nil
        }
        let apiKey = key.trimmingCharacters(in: .whitespacesAndNewlines)
        if apiKey.isEmpty, let saved = ServerConfigStore().load() {
            return ServerConfig(baseURL: baseURL, apiKey: saved.apiKey)
        }
        guard !apiKey.isEmpty else {
            message = ("Entrez la clé API.", false)
            return nil
        }
        return ServerConfig(baseURL: baseURL, apiKey: apiKey)
    }

    /// The fields differ from what is saved.
    private var hasChanges: Bool {
        !key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            || ServerConfig.parseURL(url)?.absoluteString != library.config?.baseURL.absoluteString
    }

    /// Saves the server and the key, and checks them (typed in, or scanned).
    private func connect(_ config: ServerConfig) async {
        testing = true
        message = await ServerSetup.connect(config)
        testing = false
        key = ""
        hasKey = ServerConfigStore().hasKey
    }

    private func test() async {
        guard let config = enteredConfig() else { return }
        testing = true
        defer { testing = false }
        do {
            let captures = try await KounClient(config: config, session: .waitingForNetwork).captures()
            message = ("Connexion réussie (\(captures.count) captures sur le serveur).", true)
        } catch KounError.unauthorized {
            message = ("Le serveur répond, mais la clé API est refusée.", false)
        } catch {
            message = (error.localizedDescription, false)
        }
    }
}
