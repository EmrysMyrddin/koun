import AppIntents

// Compiled into the app and the widget extension: the widget needs the types for the control and the
// Live Activity's button, but `LiveActivityIntent` makes the system run `perform()` in the app's process,
// where the microphone and the recorder are. `CaptureIntentActions` is the real thing in the app and a
// stub in the extension.

/// "Capturer": starts recording, or stops it if a recording is running. One press to start, one to stop,
/// from the Action button, Control Center, the Lock Screen, Siri or Shortcuts.
struct ToggleCaptureIntent: AudioRecordingIntent, LiveActivityIntent {
    static let title: LocalizedStringResource = "Capturer"
    static let description = IntentDescription("Enregistre une pensée, ou arrête l'enregistrement en cours.")

    @available(iOS 26.0, *)
    static var supportedModes: IntentModes { [.background, .foreground(.dynamic)] }

    func perform() async throws -> some IntentResult {
        try await CaptureIntentActions.toggle(from: self)
        return .result()
    }
}

/// The Live Activity's stop button.
struct StopCaptureIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Arrêter la capture"
    static let isDiscoverable = false

    func perform() async throws -> some IntentResult {
        await CaptureIntentActions.stop()
        return .result()
    }
}
