import SwiftUI

@main
struct KounWatchApp: App {
    init() {
        PhoneLink.shared.activate()
        Task { await WatchRecorder.shared.recoverInterrupted() }
    }

    var body: some Scene {
        WindowGroup {
            WatchContentView()
                // From the complication: start recording right away.
                .onOpenURL { url in
                    guard url.host() == "record" else { return }
                    Task { await WatchRecorder.shared.start() }
                }
        }
    }
}

struct WatchContentView: View {
    @State private var recorder = WatchRecorder.shared

    var body: some View {
        VStack(spacing: 8) {
            Button {
                Task { await recorder.toggle() }
            } label: {
                ZStack {
                    Circle().fill(.red)
                    Image(systemName: recorder.isRecording ? "stop.fill" : "mic.fill")
                        .font(.system(size: 40, weight: .semibold))
                        .foregroundStyle(.white)
                }
            }
            .buttonStyle(.plain)
            .accessibilityLabel(recorder.isRecording ? "Arrêter" : "Enregistrer")

            Group {
                if let capture = recorder.capture {
                    Text(capture.recordedAt, style: .timer).monospacedDigit()
                } else if let error = recorder.error {
                    Text(error).foregroundStyle(.red)
                } else if recorder.waiting > 0 {
                    Text("\(recorder.waiting) en attente de l'iPhone")
                } else {
                    Text("Touchez et parlez")
                }
            }
            .font(.footnote)
            .multilineTextAlignment(.center)
        }
        .padding(.horizontal)
    }
}
