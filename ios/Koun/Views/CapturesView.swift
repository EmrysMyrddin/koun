import KounCore
import SwiftUI

struct CapturesView: View {
    @Environment(CaptureLibrary.self) private var library
    @Environment(Recorder.self) private var recorder
    @State private var toastVisible = false
    @State private var scanning = false
    @State private var connecting = false
    @State private var setupError: String?

    var body: some View {
        NavigationStack {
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
                Section {
                    ForEach(library.rows) { row in
                        NavigationLink(value: row.id) {
                            CaptureRowView(row: row)
                        }
                    }
                } footer: {
                    if let error = library.refreshError, library.config != nil {
                        Text(error)
                    }
                }
            }
            .overlay {
                if library.rows.isEmpty {
                    ContentUnavailableView("Aucune capture", systemImage: "waveform", description: Text("Appuyez sur le bouton et parlez."))
                }
            }
            .refreshable { await library.refresh() }
            .navigationTitle("Koun")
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
            .safeAreaInset(edge: .bottom) {
                RecordPanel()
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
}

struct CaptureRowView: View {
    @Environment(Uploader.self) private var uploader
    let row: CaptureRow

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: row.local?.origin == .watch ? "applewatch" : "waveform")
                .foregroundStyle(.secondary)
                .frame(width: 22)
            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    Text(row.recordedAt.kounLabel)
                        .font(.subheadline.weight(.medium))
                    Spacer()
                    Text(statusLabel)
                        .font(.caption)
                        .foregroundStyle(statusColor)
                }
                if let summary {
                    Text(summary)
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                }
            }
        }
        .padding(.vertical, 2)
    }

    private var summary: String? {
        if let question = row.server?.question { return "❓ " + question }
        if let transcript = row.server?.transcript, !transcript.isEmpty { return transcript }
        return row.local?.duration.map(formatDuration)
    }

    private var statusLabel: String {
        if let server = row.server { return server.status.label }
        guard let local = row.local else { return "" }
        switch local.state {
        case .recording: return "🎙 Enregistrement…"
        case .pending: return uploader.sending.contains(local.id) ? "Envoi…" : "En attente d'envoi"
        case .confirmed: return CaptureStatus.received.label
        case .rejected: return "❌ Refusé"
        }
    }

    private var statusColor: Color {
        switch row.server?.status {
        case .failed: .red
        case .needsReview: .orange
        case .done: .green
        case nil: row.local?.state == .rejected ? .red : .secondary
        default: .secondary
        }
    }
}

func formatDuration(_ seconds: TimeInterval) -> String {
    let total = Int(seconds.rounded())
    return String(format: "%d:%02d", total / 60, total % 60)
}

extension Date {
    /// "Aujourd'hui, 14:32", "Hier, 09:10", "lun. 28 déc., 14:32".
    var kounLabel: String {
        let time = formatted(date: .omitted, time: .shortened)
        let calendar = Calendar.current
        if calendar.isDateInToday(self) { return "Aujourd'hui, \(time)" }
        if calendar.isDateInYesterday(self) { return "Hier, \(time)" }
        return formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated)) + ", " + time
    }
}
