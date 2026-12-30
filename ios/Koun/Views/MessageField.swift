import KounCore
import SwiftUI

/// The field to write to the reviewer about a capture: an answer to its question, a correction, a request.
/// It reads it right away. The keyboard's microphone dictates.
struct MessageField: View {
    let capture: UUID
    var placeholder = "Votre réponse…"
    var action = "Répondre"
    @Environment(PlanStore.self) private var plan
    @State private var text = ""
    @State private var sending = false

    private var message: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        HStack(alignment: .bottom, spacing: 8) {
            TextField(placeholder, text: $text, axis: .vertical)
                .lineLimit(1...5)
                .textFieldStyle(.roundedBorder)
                .accessibilityLabel(placeholder)
            Button {
                send()
            } label: {
                if sending {
                    ProgressView()
                } else {
                    Text(action)
                }
            }
            .buttonStyle(.borderedProminent)
            .disabled(message.isEmpty || sending)
        }
    }

    private func send() {
        sending = true
        Task {
            if await plan.send(message, about: capture) { text = "" }
            sending = false
        }
    }
}
