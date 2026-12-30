import AppIntents
import SwiftUI
import WidgetKit

@main
struct KounWidgets: WidgetBundle {
    var body: some Widget {
        CaptureControl()
        RecordingLiveActivity()
    }
}

/// "Capturer", for Control Center, the Lock Screen and the Action button.
struct CaptureControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "koun.capture") {
            ControlWidgetButton(action: ToggleCaptureIntent()) {
                Label("Capturer", systemImage: "mic.fill")
            }
        }
        .displayName("Capturer")
        .description("Enregistre une pensée. Appuyez à nouveau pour arrêter.")
    }
}

/// Never runs: `LiveActivityIntent` makes the system perform these intents in the app's process.
enum CaptureIntentActions {
    static func toggle(from intent: some AppIntent) async throws {}
    static func stop() async {}
}
