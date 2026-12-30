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

/// Recording from any tab: a bar above the tabs on iOS 26, the big button at the bottom of the main
/// screens before that. And the confirmation once a recording is saved.
private struct RecordControls: ViewModifier {
    @Environment(Recorder.self) private var recorder
    @State private var toastVisible = false

    func body(content: Content) -> some View {
        Group {
            if #available(iOS 26, *) {
                content.tabViewBottomAccessory { RecordBar() }
            } else {
                content
            }
        }
        .overlay(alignment: .top) {
            if toastVisible {
                Label(recorder.stopMessage, systemImage: "checkmark.circle.fill")
                    .font(.headline)
                    .padding(.horizontal, 20)
                    .padding(.vertical, 12)
                    .background(.regularMaterial, in: Capsule())
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .onChange(of: recorder.stopCount) {
            withAnimation { toastVisible = true }
            Task {
                try? await Task.sleep(for: .seconds(2))
                withAnimation { toastVisible = false }
            }
        }
    }
}

/// The record bar above the tabs: tap to start, tap to stop.
private struct RecordBar: View {
    @Environment(Recorder.self) private var recorder
    @State private var error: String?

    var body: some View {
        Button {
            Task {
                do {
                    try await recorder.toggle()
                } catch {
                    self.error = error.localizedDescription
                }
            }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: recorder.isRecording ? "stop.fill" : "mic.fill")
                    .font(.body.weight(.semibold))
                    .foregroundStyle(.white)
                    .frame(width: 34, height: 34)
                    .background(.red, in: Circle())
                if let capture = recorder.capture {
                    Text(capture.recordedAt, style: .timer)
                        .font(.body.monospacedDigit())
                    TimelineView(.periodic(from: .now, by: 0.1)) { _ in
                        LevelBar(level: recorder.level())
                    }
                    .frame(height: 6)
                } else {
                    Text("Enregistrer un message").font(.body.weight(.medium))
                    Spacer()
                }
            }
            .padding(.horizontal, 8)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(recorder.isRecording ? "Arrêter" : "Enregistrer")
        .sensoryFeedback(.impact(weight: .medium), trigger: recorder.isRecording) { _, recording in recording }
        .sensoryFeedback(.success, trigger: recorder.stopCount)
        .alert("Enregistrement impossible", isPresented: .constant(error != nil)) {
            Button("OK") { error = nil }
        } message: {
            Text(error ?? "")
        }
    }
}

extension View {
    /// On the tabs: recording from any of them.
    func recordControls() -> some View {
        modifier(RecordControls())
    }

    /// On a main screen: the big record button, before iOS 26.
    @ViewBuilder
    func recordDock() -> some View {
        if #available(iOS 26, *) {
            self
        } else {
            safeAreaInset(edge: .bottom) { RecordPanel() }
        }
    }
}
