import KounCore
import SwiftUI

struct CapturesView: View {
    @Environment(CaptureLibrary.self) private var library
    @Environment(PlanStore.self) private var plan
    @State private var scanning = false
    @State private var connecting = false
    @State private var setupError: String?
    @State private var path: [UUID] = []
    /// A failed capture to delete, once confirmed.
    @State private var deleting: UUID?

    init() {
        #if DEBUG
        // For the simulator: `-KounCapture <id>`.
        if let id = UserDefaults.standard.string(forKey: "KounCapture").flatMap(UUID.init(uuidString:)) {
            _path = State(initialValue: [id])
        }
        #endif
    }

    var body: some View {
        NavigationStack(path: $path) {
            List {
                if connecting {
                    Section {
                        HStack(spacing: 12) {
                            ProgressView()
                            Text(connectingHint)
                        }
                    }
                } else if library.config == nil {
                    Section {
                        Label("Serveur non configuré : les enregistrements restent sur l'iPhone en attendant.", systemImage: "exclamationmark.triangle")
                            .foregroundStyle(.orange)
                        Button {
                            scanning = true
                        } label: {
                            Label("Scanner le code du tableau de bord", systemImage: "qrcode.viewfinder")
                        }
                    }
                }
                overview
                history
                if let error = library.refreshError, library.config != nil {
                    Section {
                        Label(error, systemImage: "wifi.slash").font(.footnote).foregroundStyle(.secondary)
                    }
                }
            }
            .overlay {
                if library.rows.isEmpty {
                    ContentUnavailableView("Aucune capture", systemImage: "waveform", description: Text("Appuyez sur le bouton et parlez."))
                }
            }
            .refreshable { await plan.refreshAll() }
            .navigationTitle("Captures")
            .confirmationDialog("Supprimer ce message ?", isPresented: Binding { deleting != nil } set: { if !$0 { deleting = nil } },
                                titleVisibility: .visible) {
                Button("Supprimer", role: .destructive) {
                    guard let id = deleting else { return }
                    deleting = nil
                    Task {
                        do {
                            try await library.deleteFailed(id)
                        } catch {
                            plan.actionError = error.localizedDescription
                        }
                    }
                }
            } message: {
                Text("Le message et son audio seront supprimés. Ce n'est pas réversible.")
            }
            .navigationDestination(for: UUID.self) { id in
                CaptureDetailView(id: id)
            }
            .sheet(isPresented: $scanning) {
                // Once connected, the banner goes away and the list fills in: only failures need a message.
                SetupScannerView { config in
                    Task {
                        connecting = true
                        let result = await ServerSetup.connect(config)
                        connecting = false
                        if !result.ok { setupError = result.text }
                    }
                }
            }
            .alert("Connexion", isPresented: .constant(setupError != nil)) {
                Button("OK") { setupError = nil }
            } message: {
                Text(setupError ?? "")
            }
            .recordDock()
        }
    }

    /// What needs attention: the reviewer's queue, failures, questions. Oldest first: the longest waiting.
    @ViewBuilder
    private var overview: some View {
        let today = Day.today()
        let failed = library.server.reversed().filter { $0.status == .failed }
        let questions = library.server.reversed().filter { $0.question != nil }
        let reviewer = plan.reviewer
        let reviewBar = reviewer.map { $0.enabled && ($0.running || $0.waiting > 0) } ?? false
        if reviewBar || !failed.isEmpty || !questions.isEmpty {
            Section {
                if let reviewer, reviewBar {
                    if reviewer.running {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text("Le relecteur relit les messages…")
                        }
                    } else {
                        HStack(spacing: 10) {
                            Image(systemName: "sparkles").foregroundStyle(.tint)
                            VStack(alignment: .leading, spacing: 2) {
                                Text("**\(French.count(reviewer.waiting, "capture"))** \(reviewer.waiting > 1 ? "attendent" : "attend") le relecteur.")
                                Text("Il passe toutes les \(reviewer.intervalMinutes) minutes.").font(.caption).foregroundStyle(.secondary)
                            }
                            Spacer()
                            Button("Relire maintenant") { Task { await plan.runReview() } }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                        }
                    }
                }
                ForEach(failed) { capture in
                    NavigationLink(value: capture.id) {
                        Attention(symbol: "exclamationmark.triangle.fill", kicker: "Échec du traitement", tint: .kounDanger,
                                  time: French.moment(capture.recordedAt, today: today), text: capture.error ?? "Erreur inconnue")
                    }
                    .swipeActions(edge: .trailing) {
                        Button { deleting = capture.id } label: { Label("Supprimer", systemImage: "trash") }
                            .tint(.kounDanger)
                        Button { Task { await plan.retry(capture.id) } } label: { Label("Relancer", systemImage: "arrow.clockwise") }
                            .tint(.accentColor)
                    }
                }
                ForEach(questions) { capture in
                    NavigationLink(value: capture.id) {
                        Attention(symbol: "questionmark.bubble.fill", kicker: "Le relecteur demande", tint: .accentColor,
                                  time: French.moment(capture.recordedAt, today: today), text: capture.question ?? "")
                    }
                }
            }
        }
    }

    /// The messages, a section per day.
    @ViewBuilder
    private var history: some View {
        let today = Day.today()
        let days = Dictionary(grouping: library.rows) { Day($0.recordedAt) }
        ForEach(days.keys.sorted(by: >)) { day in
            Section {
                ForEach(days[day] ?? []) { row in
                    NavigationLink(value: row.id) {
                        CaptureRowView(row: row)
                    }
                }
            } header: {
                Text(French.capitalize(French.relativeDay(day, today: today)))
            }
        }
    }
}

private struct Attention: View {
    let symbol: String
    let kicker: String
    let tint: Color
    let time: String
    let text: String

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Label(kicker, systemImage: symbol).font(.caption.weight(.semibold)).foregroundStyle(tint)
                Spacer()
                Text(time).font(.caption).foregroundStyle(.secondary)
            }
            Text(text).lineLimit(3)
        }
    }
}

/// A message in the list: its time, where it is, what was said, and what Koun made of it.
struct CaptureRowView: View {
    @Environment(Uploader.self) private var uploader
    let row: CaptureRow
    /// Items shown under a message; the others are counted.
    private let chips = 3

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Text(French.time(row.recordedAt))
                .font(.subheadline.monospacedDigit())
                .foregroundStyle(.secondary)
            VStack(alignment: .leading, spacing: 6) {
                if let pill {
                    HStack(spacing: 6) {
                        if row.local?.origin == .watch, row.server == nil {
                            Image(systemName: "applewatch").foregroundStyle(.secondary)
                        }
                        StatusPill(pill.label, tint: pill.tint)
                    }
                }
                entryText
                let items = (row.server?.items ?? []).filter { $0.state != .cancelled }
                if !items.isEmpty {
                    Wrap(spacing: 4, lineSpacing: 4) {
                        ForEach(items.prefix(chips)) { record in
                            IconText(record.title, systemImage: record.kind.symbol)
                                .font(.caption)
                                .lineLimit(1)
                                .strikethrough(record.state == .done)
                                .foregroundStyle(record.state == .done ? AnyShapeStyle(.secondary) : AnyShapeStyle(record.kind.color))
                                .padding(.horizontal, 7)
                                .padding(.vertical, 3)
                                .background(record.kind.color.opacity(0.12), in: Capsule())
                        }
                        if items.count > chips {
                            Text("+\(items.count - chips)")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.secondary)
                                .padding(.horizontal, 7)
                                .padding(.vertical, 3)
                                .background(Color.secondary.opacity(0.12), in: Capsule())
                        }
                    }
                }
            }
        }
        .padding(.vertical, 2)
    }

    @ViewBuilder
    private var entryText: some View {
        let pending = { (text: String) in Text(text).italic().foregroundStyle(.secondary) }
        if let capture = row.server {
            switch capture.status {
            case .received: pending("En attente de transcription…")
            case .transcribing: pending("Transcription en cours…")
            case .failed: Text(capture.error ?? "Erreur inconnue").foregroundStyle(Color.kounDanger).lineLimit(3)
            default:
                if let transcript = capture.transcript, !transcript.trimmingCharacters(in: .whitespaces).isEmpty {
                    Text(transcript).lineLimit(3)
                } else if capture.status.isProcessing {
                    pending("Analyse en cours…")
                } else {
                    pending("Aucune parole détectée.")
                }
            }
        } else if let duration = row.local?.duration {
            pending("Message de \(formatDuration(duration))")
        }
    }

    /// The status, when it is worth a label: not for a message dealt with.
    private var pill: (label: String, tint: Color)? {
        if let server = row.server {
            return server.status == .done ? nil : (server.status.pillLabel, server.status.tint)
        }
        guard let local = row.local else { return nil }
        switch local.state {
        case .recording: return ("Enregistrement…", .kounDanger)
        case .pending: return (uploader.sending.contains(local.id) ? "Envoi…" : "En attente d'envoi", .secondary)
        case .confirmed: return (CaptureStatus.received.pillLabel, .accentColor)
        case .rejected: return ("Refusé", .kounDanger)
        }
    }
}

func formatDuration(_ seconds: TimeInterval) -> String {
    let total = Int(seconds.rounded())
    return String(format: "%d:%02d", total / 60, total % 60)
}
