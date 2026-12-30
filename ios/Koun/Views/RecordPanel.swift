import SwiftUI

/// The big button: tap to start, tap to stop.
struct RecordPanel: View {
    @Environment(Recorder.self) private var recorder
    @State private var error: String?

    var body: some View {
        VStack(spacing: 10) {
            if let capture = recorder.capture {
                HStack(spacing: 12) {
                    Text(capture.recordedAt, style: .timer)
                        .font(.title3.monospacedDigit())
                    TimelineView(.periodic(from: .now, by: 0.1)) { _ in
                        LevelBar(level: recorder.level())
                    }
                    .frame(width: 120, height: 8)
                }
            }
            Button {
                Task {
                    do {
                        try await recorder.toggle()
                    } catch {
                        self.error = error.localizedDescription
                    }
                }
            } label: {
                ZStack {
                    Circle()
                        .fill(.red)
                        .frame(width: 96, height: 96)
                        .shadow(color: .red.opacity(recorder.isRecording ? 0.5 : 0.2), radius: recorder.isRecording ? 16 : 6)
                    Image(systemName: recorder.isRecording ? "stop.fill" : "mic.fill")
                        .font(.system(size: 38, weight: .semibold))
                        .foregroundStyle(.white)
                }
            }
            .buttonStyle(.plain)
            .accessibilityLabel(recorder.isRecording ? "Arrêter" : "Enregistrer")
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 14)
        .background(.bar)
        .animation(.default, value: recorder.isRecording)
        .sensoryFeedback(.impact(weight: .medium), trigger: recorder.isRecording) { _, recording in recording }
        .sensoryFeedback(.success, trigger: recorder.stopCount)
        .alert("Enregistrement impossible", isPresented: .constant(error != nil)) {
            Button("OK") { error = nil }
        } message: {
            Text(error ?? "")
        }
    }
}

private struct LevelBar: View {
    let level: Float

    var body: some View {
        GeometryReader { geometry in
            Capsule()
                .fill(.quaternary)
                .overlay(alignment: .leading) {
                    Capsule()
                        .fill(.red)
                        .frame(width: geometry.size.width * CGFloat(level))
                }
        }
    }
}
