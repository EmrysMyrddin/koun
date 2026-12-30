import AppIntents

/// What the capture intents do, in the app's process (see `Shared/CaptureIntents.swift`).
@MainActor
enum CaptureIntentActions {
    static func toggle(from intent: some AppIntent) async throws {
        let recorder = Recorder.shared
        if recorder.isRecording {
            await recorder.stop()
            return
        }
        do {
            // Started before `perform()` returns: the permission to record from the background only
            // lasts while the intent runs.
            try await recorder.start(fromIntent: true)
        } catch RecorderError.needsForeground {
            guard #available(iOS 26.0, *) else { throw RecorderError.needsForeground }
            try await intent.continueInForeground(nil, alwaysConfirm: false)
            try await recorder.start(fromIntent: true)
        }
    }

    static func stop() async {
        await Recorder.shared.stop()
    }
}

struct KounShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: ToggleCaptureIntent(),
            phrases: [
                "Capturer avec \(.applicationName)",
                "Note dans \(.applicationName)",
                "\(.applicationName)",
            ],
            shortTitle: "Capturer",
            systemImageName: "mic.fill"
        )
    }
}
