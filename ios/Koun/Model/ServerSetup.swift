import KounCore

/// Connects the app to a server from the dashboard's QR code (`koun://setup?…`), whether it was
/// scanned in the app or opened from the Camera.
@MainActor
enum ServerSetup {
    /// Saves the server and the key, then checks them. Returns the message to show, and whether it worked.
    ///
    /// The first request to a server on the local network makes iOS ask for local network access, so
    /// the check waits for the answer before anything else talks to the server.
    static func connect(_ config: ServerConfig) async -> (text: String, ok: Bool) {
        do {
            try ServerConfigStore().save(url: config.baseURL, apiKey: config.apiKey)
        } catch {
            return ("Impossible d'enregistrer la clé : \(error.localizedDescription)", false)
        }
        let library = CaptureLibrary.shared
        library.reloadConfig()
        let result: (text: String, ok: Bool)
        do {
            _ = try await KounClient(config: config, session: .waitingForNetwork).captures()
            result = ("Connecté à \(config.baseURL.host() ?? config.baseURL.absoluteString).", true)
        } catch KounError.unauthorized {
            result = ("Le serveur répond, mais la clé API est refusée.", false)
        } catch {
            result = ("Réglages enregistrés, mais le serveur ne répond pas : \(error.localizedDescription)", false)
        }
        await Uploader.shared.restart()
        await PlanStore.shared.refreshAll()
        return result
    }
}
