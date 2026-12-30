import KounCore
import SwiftUI

/// A voice message: where it is, the reviewer's question, what was said, what Koun made of it, and how.
struct CaptureDetailView: View {
    let id: UUID
    @Environment(CaptureLibrary.self) private var library
    @Environment(Uploader.self) private var uploader
    @Environment(PlanStore.self) private var plan
    @State private var detail: CaptureDetail?
    @State private var review: ReviewBatch?
    @State private var loadError: String?
    @State private var confirmRetry = false
    @State private var confirmDelete = false
    @Environment(\.dismiss) private var dismiss

    private var row: CaptureRow? { library.row(id) }
    private var capture: Capture? { detail?.capture ?? row?.server }
    /// The server has it, or may: an older capture is not in the list.
    private var isOnServer: Bool { row == nil || row?.server != nil || row?.local?.state == .confirmed }
    private var messages: [CaptureMessage] { detail?.messages ?? [] }
    private var reviewer: Bool { plan.reviewer?.enabled ?? false }
    /// The user can write to the reviewer, if there is one. A message written during processing is read right
    /// after; on a failed capture, it says what the audio did not.
    private var canWrite: Bool { reviewer && capture != nil }
    private var waitingForReply: Bool { detail?.isWaitingForReply(review: review) ?? false }

    var body: some View {
        let today = Day.today()
        List {
            Section {
                VStack(alignment: .leading, spacing: 8) {
                    Text(heading(today: today)).font(.title2.weight(.bold))
                    Wrap(spacing: 10, lineSpacing: 4) {
                        if let capture {
                            StatusPill(capture.status)
                            IconText("Reçu à \(French.time(capture.receivedAt))", systemImage: "clock")
                        } else if let local = row?.local {
                            StatusPill(localState(local), tint: local.state == .rejected ? .kounDanger : .secondary)
                        }
                        if let review, review.status == .done, let at = review.completedAt {
                            IconText("Relu \(French.moment(at, today: today))", systemImage: "sparkles")
                        }
                    }
                    .font(.caption)
                    .foregroundStyle(.secondary)
                }
                .listRowBackground(Color.clear)
                .listRowInsets(EdgeInsets(top: 0, leading: 4, bottom: 4, trailing: 4))
                if let error = row?.local?.lastError, row?.local?.state != .confirmed {
                    Text(error).foregroundStyle(Color.kounDanger)
                }
                if row?.local?.state == .rejected {
                    Button("Renvoyer") { Task { await uploader.resend(id) } }
                }
                if let loadError {
                    Label(loadError, systemImage: "wifi.slash").font(.footnote).foregroundStyle(.secondary)
                }
                if let capture, capture.status.isProcessing {
                    Steps(status: capture.status, reviewer: reviewer)
                }
            }

            if let capture, capture.status == .failed {
                Section {
                    Label("Le traitement a échoué", systemImage: "exclamationmark.triangle.fill")
                        .font(.headline)
                        .foregroundStyle(Color.kounDanger)
                    Text(capture.error ?? "Erreur inconnue").font(.callout)
                    HStack {
                        Button {
                            Task { await plan.retry(id) }
                        } label: {
                            Label("Relancer", systemImage: "arrow.clockwise")
                        }
                        .buttonStyle(.borderedProminent)
                        Button(role: .destructive) {
                            confirmDelete = true
                        } label: {
                            Label("Supprimer", systemImage: "trash")
                        }
                        .buttonStyle(.bordered)
                .confirmationDialog("Supprimer ce message ?", isPresented: $confirmDelete, titleVisibility: .visible) {
                    Button("Supprimer", role: .destructive) {
                        Task {
                            do {
                                try await library.deleteFailed(id)
                                dismiss()
                            } catch {
                                plan.actionError = error.localizedDescription
                            }
                        }
                    }
                } message: {
                    Text("Le message et son audio seront supprimés. Ce n'est pas réversible.")
                }
                    }
                    Text("Relancer garde l'audio. Supprimer, si le message ne contient rien d'utile.\(reviewer ? " Ou écrivez plus bas ce que vous vouliez dire : le relecteur s'en charge." : "")")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }

            if let question = capture?.question {
                Section {
                    VStack(alignment: .leading, spacing: 10) {
                        Label("Le relecteur vous demande", systemImage: "questionmark.bubble.fill")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.tint)
                        Text(question).font(.title3)
                        MessageField(capture: id, placeholder: "Votre réponse… (par exemple « le 8 »)")
                        Button("Ignorer la question") { Task { await plan.clearQuestion(id) } }
                            .buttonStyle(.borderless)
                            .font(.callout)
                            .foregroundStyle(.secondary)
                    }
                    .padding(.vertical, 4)
                }
            }

            Section("Message") {
                if isOnServer {
                    AudioPlayerView(id: id)
                }
                transcript
                if let summary = review?.summary, let review {
                    Note(symbol: "sparkles", who: "Relecture du lot #\(review.id)", text: summary)
                }
            }

            if let detail, !detail.items.isEmpty {
                Section {
                    ForEach(detail.items) { record in
                        ItemCard(record: record, changes: detail.changes.filter { $0.itemId == record.id }, today: today)
                    }
                } header: {
                    Text("Ce que Koun en a fait · \(detail.items.count)")
                }
            }

            if canWrite || !messages.isEmpty {
                Section("Échanges avec le relecteur") {
                    if messages.isEmpty {
                        Text("Une erreur, un détail en plus, autre chose à faire ? Écrivez-le ici : le relecteur reprend le message avec tout son historique, corrige et vous répond.")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                    }
                    ForEach(messages) { message in
                        Bubble(message: message, today: today)
                            .listRowSeparator(.hidden)
                    }
                    if waitingForReply {
                        HStack(spacing: 8) {
                            ProgressView()
                            Text(capture?.status.isProcessing == true ? "Le relecteur lira votre message une fois le traitement fini…" : "Le relecteur lit votre message…")
                                .foregroundStyle(.secondary)
                        }
                        .font(.callout)
                        .listRowSeparator(.hidden)
                    }
                    if canWrite {
                        MessageField(capture: id, placeholder: "Corriger, préciser, demander autre chose…", action: "Envoyer")
                    }
                }
            }

            if let detail {
                Section("Coulisses") {
                    if let event = detail.events.last(where: { $0.kind == "classified" && $0.data != nil }) {
                        FastPass(event: event, today: today)
                    }
                    if let review {
                        ReviewPass(review: review, detail: detail, today: today)
                    }
                    Journal(events: detail.events)
                    if capture?.status.isProcessing == false {
                        HStack {
                            Text("Retranscrire l'audio et refaire les deux analyses depuis le début.")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            Spacer()
                            Button {
                                confirmRetry = true
                            } label: {
                                Label("Relancer", systemImage: "arrow.clockwise")
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.small)
                        }
                    }
                }
            }
        }
        .navigationTitle("Capture")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await load() }
        .task(id: "\(isOnServer) \(plan.revision)") {
            guard isOnServer else { return }
            await load()
            // Without live updates, follow the first pass by asking.
            while !Task.isCancelled, !plan.isLive, detail?.capture.status.isProcessing == true || waitingForReply {
                try? await Task.sleep(for: .seconds(3))
                await load()
            }
        }
        .confirmationDialog("Relancer le traitement ?", isPresented: $confirmRetry, titleVisibility: .visible) {
            Button("Relancer") { Task { await plan.retry(id) } }
        } message: {
            Text("Ce que Koun en avait fait sera remplacé.")
        }
    }

    private func heading(today: Day) -> String {
        let recorded = capture?.recordedAt ?? row?.recordedAt ?? .now
        return "\(French.capitalize(French.longDate(Day(recorded), today: today))), \(French.time(recorded))"
    }

    @ViewBuilder
    private var transcript: some View {
        switch capture?.transcript {
        case let text? where !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty:
            Text(text).textSelection(.enabled)
        case .some:
            Text("Aucune parole détectée.").italic().foregroundStyle(.secondary)
        case nil where capture?.status.isProcessing == true:
            Text("La transcription arrive dans quelques secondes…").italic().foregroundStyle(.secondary)
        case nil where capture?.error != nil:
            Text("Pas de transcription : le traitement a échoué.").italic().foregroundStyle(.secondary)
        case nil:
            Text(capture == nil ? "Pas encore envoyé au serveur." : "Pas encore de transcription.").italic().foregroundStyle(.secondary)
        }
    }

    private func localState(_ local: LocalCapture) -> String {
        switch local.state {
        case .recording: "Enregistrement…"
        case .pending: uploader.sending.contains(local.id) ? "Envoi…" : "En attente d'envoi"
        case .confirmed: CaptureStatus.received.pillLabel
        case .rejected: "Refusé par le serveur"
        }
    }

    private func load() async {
        guard let client = library.client else { return }
        do {
            let detail = try await client.capture(id)
            self.detail = detail
            library.merge(detail.capture)
            loadError = nil
            if let reviewId = detail.capture.reviewId {
                review = try? await client.review(reviewId)
            } else {
                review = nil
            }
        } catch KounError.server(status: 404, _) where library.row(id)?.server != nil {
            // Deleted meanwhile, from the dashboard.
            await library.refresh()
            dismiss()
        } catch {
            loadError = error.localizedDescription
        }
    }
}

/// Where the first pass is: received, transcription, analysis, then review.
private struct Steps: View {
    let status: CaptureStatus
    let reviewer: Bool

    var body: some View {
        let names = ["Reçu", "Transcription", "Analyse"] + (reviewer ? ["Relecture"] : [])
        let current = status == .classifying ? 2 : 1
        HStack(spacing: 6) {
            ForEach(Array(names.enumerated()), id: \.offset) { index, name in
                VStack(spacing: 4) {
                    Capsule()
                        .fill(index <= current ? AnyShapeStyle(.tint) : AnyShapeStyle(.quaternary))
                        .frame(height: 4)
                        .opacity(index == current ? 0.6 : 1)
                    HStack(spacing: 3) {
                        if index < current { Image(systemName: "checkmark") }
                        if index == current { ProgressView().controlSize(.mini) }
                        Text(name)
                    }
                    .font(.caption2)
                    .foregroundStyle(index <= current ? .primary : .secondary)
                }
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Traitement : \(names[current])")
    }
}

/// A message of the conversation: the user's on the right, the reviewer's on the left.
private struct Bubble: View {
    let message: CaptureMessage
    let today: Day

    var body: some View {
        let mine = message.author == .user
        let shape = UnevenRoundedRectangle(
            topLeadingRadius: 16, bottomLeadingRadius: mine ? 16 : 4, bottomTrailingRadius: mine ? 4 : 16, topTrailingRadius: 16
        )
        VStack(alignment: mine ? .trailing : .leading, spacing: 3) {
            Text(message.text)
                .textSelection(.enabled)
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .foregroundStyle(mine ? Color.white : Color.primary)
                .background(mine ? Color.accentColor : Color(.tertiarySystemFill), in: shape)
            Text("\(message.author.label)\(message.question ? " · question" : "") · \(French.moment(message.at, today: today))")
                .font(.caption2)
                .foregroundStyle(.secondary)
                .padding(.horizontal, 4)
        }
        .frame(maxWidth: .infinity, alignment: mine ? .trailing : .leading)
        .padding(mine ? .leading : .trailing, 40)
    }
}

private struct Note: View {
    let symbol: String
    let who: String
    let text: String

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Image(systemName: symbol).foregroundStyle(.tint)
            VStack(alignment: .leading, spacing: 2) {
                Text(who).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
                Text(text).font(.callout)
            }
        }
    }
}

/// An analysis in "Coulisses", folded under its title.
private struct Analysis<Content: View>: View {
    let symbol: String
    let title: String
    let sub: String
    var expanded = false
    @ViewBuilder let content: Content
    @State private var isExpanded: Bool?

    var body: some View {
        DisclosureGroup(isExpanded: Binding { isExpanded ?? expanded } set: { isExpanded = $0 }) {
            VStack(alignment: .leading, spacing: 12) { content }
                .padding(.vertical, 6)
        } label: {
            Label {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.subheadline.weight(.semibold))
                    Text(sub).font(.caption).foregroundStyle(.secondary)
                }
            } icon: {
                Image(systemName: symbol).foregroundStyle(.tint)
            }
        }
    }
}

private struct Reasoning: View {
    let text: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("Raisonnement").font(.caption.weight(.semibold)).foregroundStyle(.secondary)
            if let text = text?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty {
                Text(text).font(.callout).textSelection(.enabled)
            } else {
                Text("Le modèle n'a pas partagé son raisonnement.").font(.callout).italic().foregroundStyle(.secondary)
            }
        }
    }
}

/// A model's raw answer, folded.
private struct Raw: View {
    let title: String
    let text: String?

    var body: some View {
        if let text = text?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty {
            DisclosureGroup(title) {
                ScrollView(.horizontal) {
                    Text(text).font(.caption.monospaced()).textSelection(.enabled).padding(.vertical, 4)
                }
            }
            .font(.caption)
        }
    }
}

private struct FastPass: View {
    let event: CaptureEvent
    let today: Day

    var body: some View {
        Analysis(symbol: "bolt", title: "Tri rapide", sub: "\(French.moment(event.at, today: today)) · \(event.message)") {
            Reasoning(text: event.data?["reasoning"]?.string)
            Raw(title: "Réponse brute du modèle", text: event.data?["model_output"]?.pretty)
        }
    }
}

private struct ReviewPass: View {
    let review: ReviewBatch
    let detail: CaptureDetail
    let today: Day

    var body: some View {
        let others = max(review.captures.count - 1, 0)
        let state = switch review.status {
        case .submitted: " · en cours…"
        case .failed: " · échec"
        default: ""
        }
        let with = others == 0 ? "" : " · avec \(others) \(others > 1 ? "autres messages" : "autre message")"
        let sub = "lot #\(review.id) · \(French.moment(review.completedAt ?? review.createdAt, today: today))\(state)\(with)"
        Analysis(symbol: "brain", title: "Relecture", sub: sub, expanded: true) {
            if let error = review.error {
                Label(error, systemImage: "exclamationmark.triangle.fill").font(.callout).foregroundStyle(Color.kounDanger)
            }
            if review.status == .done {
                let (applied, refused) = outcome
                VStack(alignment: .leading, spacing: 4) {
                    Text("Ce qu'il a changé").font(.caption.weight(.semibold)).foregroundStyle(.secondary)
                    if applied.isEmpty && refused.isEmpty {
                        Text("Rien : tout était juste.").font(.callout).italic().foregroundStyle(.secondary)
                    }
                    ForEach(applied, id: \.self) { change in
                        Label(change, systemImage: "checkmark").font(.callout).labelStyle(Tinted(tint: .kounOK))
                    }
                    ForEach(refused, id: \.self) { change in
                        Label(change, systemImage: "lock").font(.callout).labelStyle(Tinted(tint: .kounDanger))
                    }
                }
            }
            if review.status != .submitted {
                Reasoning(text: review.reasoning)
                Raw(title: "Réponse brute du modèle", text: review.output.map { JSONValue.string($0).pretty })
            }
        }
    }

    /// What the reviewer changed on this capture, from the event its review left.
    private var outcome: ([String], [String]) {
        guard let data = detail.events.last(where: { $0.at >= review.createdAt && $0.data?["applied"] != nil })?.data else {
            return ([], [])
        }
        // "élément 72 corrigé — …" reads better with the item's title.
        let named = { (text: String) in
            detail.items.reduce(text) { text, record in
                text.replacingOccurrences(of: "élément \(record.id) ", with: "« \(record.title) » ")
            }
        }
        return ((data["applied"]?.strings ?? []).map(named), (data["refused"]?.strings ?? []).map(named))
    }
}

private struct Journal: View {
    let events: [CaptureEvent]

    var body: some View {
        Analysis(symbol: "clock.arrow.circlepath", title: "Journal", sub: "\(events.count) \(events.count > 1 ? "événements" : "événement")") {
            ForEach(events) { event in
                VStack(alignment: .leading, spacing: 2) {
                    HStack(alignment: .firstTextBaseline) {
                        Text(event.message)
                            .font(.callout)
                            .foregroundStyle(event.isError ? Color.kounDanger : event.kind == "action" ? Color.accentColor : .primary)
                        Spacer()
                        Text(event.at.formatted(.dateTime.day(.twoDigits).month(.twoDigits).hour(.twoDigits(amPM: .omitted)).minute(.twoDigits).second(.twoDigits)))
                            .font(.caption2.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }
                    // The first pass's data is shown above.
                    if event.kind != "classified", let data = event.data {
                        Raw(title: "Détails", text: data.pretty)
                    }
                }
            }
        }
    }
}
