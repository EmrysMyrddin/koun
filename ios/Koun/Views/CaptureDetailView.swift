import KounCore
import SwiftUI

struct CaptureDetailView: View {
    let id: UUID
    @Environment(CaptureLibrary.self) private var library
    @Environment(Uploader.self) private var uploader
    @State private var detail: CaptureDetail?
    @State private var error: String?
    @State private var loadError: String?

    private var row: CaptureRow? { library.row(id) }
    private var capture: Capture? { detail?.capture ?? row?.server }
    private var isOnServer: Bool { row?.server != nil || row?.local?.state == .confirmed }

    var body: some View {
        List {
            Section {
                LabeledContent("Enregistré", value: (capture?.recordedAt ?? row?.recordedAt ?? .now).kounLabel)
                if let capture {
                    LabeledContent("État", value: capture.status.label)
                } else if let local = row?.local {
                    LabeledContent("État", value: localState(local))
                }
                if let error = row?.local?.lastError, row?.local?.state != .confirmed {
                    Text(error).foregroundStyle(.red)
                }
                if row?.local?.state == .rejected {
                    Button("Renvoyer") { Task { await uploader.resend(id) } }
                }
                if let loadError {
                    Text(loadError).font(.callout).foregroundStyle(.secondary)
                }
            }

            if let question = capture?.question {
                Section("Question") {
                    Text(question).font(.title3)
                    Button("C'est réglé") { act { try await $0.clearQuestion(capture: id) } }
                        .buttonStyle(.borderedProminent)
                }
            }

            if capture?.status == .failed {
                Section {
                    Text(capture?.error ?? "Échec du traitement.").foregroundStyle(.red)
                    Button("Relancer") { act { try await $0.retry(capture: id) } }
                }
            }

            Section("Audio") {
                AudioPlayerView(id: id)
            }

            if let transcript = capture?.transcript, !transcript.isEmpty {
                Section("Transcription") {
                    Text(transcript).textSelection(.enabled)
                }
            }

            if let detail, !detail.items.isEmpty {
                Section("Éléments") {
                    ForEach(detail.items) { record in
                        ItemRow(record: record) { action in
                            act { client in
                                switch action {
                                case .complete: try await client.complete(item: record.id)
                                case .cancel: try await client.cancel(item: record.id)
                                case .reopen: try await client.reopen(item: record.id)
                                }
                            }
                        }
                    }
                }
            }

            if let detail, !detail.changes.isEmpty {
                Section("Historique") {
                    ForEach(detail.changes.reversed()) { change in
                        ChangeRow(change: change, items: detail.items)
                    }
                }
            }

            if let detail, !detail.events.isEmpty {
                Section("Journal") {
                    ForEach(detail.events.reversed()) { event in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(event.message).foregroundStyle(event.isError ? .red : .primary)
                            Text(event.at.kounLabel).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
            }
        }
        .navigationTitle("Capture")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await load() }
        .task(id: isOnServer) {
            guard isOnServer else { return }
            // No push yet: poll while the first pass runs.
            while !Task.isCancelled {
                await load()
                guard detail?.capture.status.isProcessing == true else { break }
                try? await Task.sleep(for: .seconds(3))
            }
        }
        .alert("Erreur", isPresented: .constant(error != nil)) {
            Button("OK") { error = nil }
        } message: {
            Text(error ?? "")
        }
    }

    private func localState(_ local: LocalCapture) -> String {
        switch local.state {
        case .recording: "Enregistrement…"
        case .pending: uploader.sending.contains(local.id) ? "Envoi…" : "En attente d'envoi"
        case .confirmed: CaptureStatus.received.label
        case .rejected: "❌ Refusé par le serveur"
        }
    }

    private func load() async {
        guard let client = library.client else { return }
        do {
            let detail = try await client.capture(id)
            self.detail = detail
            library.merge(detail.capture)
            loadError = nil
        } catch {
            loadError = error.localizedDescription
        }
    }

    private func act(_ action: @escaping (KounClient) async throws -> Void) {
        guard let client = library.client else { return }
        Task {
            do {
                try await action(client)
            } catch {
                self.error = error.localizedDescription
            }
            await load()
        }
    }
}

private struct ChangeRow: View {
    let change: ItemChange
    let items: [ItemRecord]

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text("\(change.actor.label) \(change.actionLabel) « \(title) »")
            if let reason = change.reason {
                Text(reason).font(.callout).foregroundStyle(.secondary)
            }
            Text(change.at.kounLabel).font(.caption).foregroundStyle(.secondary)
        }
    }

    private var title: String {
        change.item?.title ?? items.first { $0.id == change.itemId }?.item.title ?? "élément \(change.itemId)"
    }
}
