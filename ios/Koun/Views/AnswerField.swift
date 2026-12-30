import KounCore
import SwiftUI

/// The field to answer the reviewer's question on a capture. The keyboard's microphone dictates.
struct AnswerField: View {
    let capture: UUID
    var placeholder = "Votre réponse…"
    @Environment(PlanStore.self) private var plan
    @State private var text = ""
    @State private var sending = false

    private var answer: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        HStack(alignment: .bottom, spacing: 8) {
            TextField(placeholder, text: $text, axis: .vertical)
                .lineLimit(1...5)
                .textFieldStyle(.roundedBorder)
                .accessibilityLabel("Votre réponse")
            Button {
                send()
            } label: {
                if sending {
                    ProgressView()
                } else {
                    Text("Répondre")
                }
            }
            .buttonStyle(.borderedProminent)
            .disabled(answer.isEmpty || sending)
        }
    }

    private func send() {
        sending = true
        Task {
            if await plan.answer(capture, answer) { text = "" }
            sending = false
        }
    }
}
