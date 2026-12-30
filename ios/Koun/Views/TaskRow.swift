import KounCore
import SwiftUI

/// One line of a task list: tick, title, kind and details, and when. Swipe right for done, left to cancel
/// (or reopen once closed); a tap opens the message it comes from.
struct TaskRow: View {
    let record: ItemRecord
    var when: When?
    /// Replaces the details written under the title.
    var details: [String]?
    @Environment(PlanStore.self) private var plan
    @Environment(CaptureLibrary.self) private var library

    private var state: ItemState { plan.state(of: record) }
    private var isActive: Bool { state == .active }

    var body: some View {
        Group {
            if let captureId = record.captureId {
                NavigationLink(value: captureId) { content }
            } else {
                content
            }
        }
        .swipeActions(edge: .leading, allowsFullSwipe: true) {
            if isActive {
                Button { act(.done) } label: { Label("Fait", systemImage: "checkmark") }
                    .tint(.kounOK)
            }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            if isActive {
                Button { act(.cancelled) } label: { Label("Annuler", systemImage: "xmark") }
                    .tint(.gray)
            } else {
                Button { act(.active) } label: { Label("Rouvrir", systemImage: "arrow.uturn.backward") }
                    .tint(.accentColor)
            }
        }
        .contextMenu {
            if isActive {
                Button { act(.done) } label: { Label("Fait", systemImage: "checkmark") }
                Button { act(.cancelled) } label: { Label("Annuler", systemImage: "xmark") }
            } else {
                Button { act(.active) } label: { Label("Rouvrir", systemImage: "arrow.uturn.backward") }
            }
        }
    }

    private var content: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Button {
                act(isActive ? .done : .active)
            } label: {
                Image(systemName: tickSymbol)
                    .font(.title3)
                    .foregroundStyle(isActive ? Color.secondary : Color.kounOK)
                    .contentTransition(.symbolEffect(.replace))
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(isActive ? "Fait" : "Rouvrir")
            .sensoryFeedback(.success, trigger: state) { _, new in new == .done }

            VStack(alignment: .leading, spacing: 3) {
                HStack(alignment: .firstTextBaseline, spacing: 4) {
                    if record.item.isImportant {
                        Image(systemName: "bolt.fill").foregroundStyle(Color.kounWarn).font(.caption)
                    }
                    Text(record.title)
                        .strikethrough(state == .cancelled)
                        .foregroundStyle(isActive ? .primary : .secondary)
                }
                meta
            }
            Spacer(minLength: 4)
            if let when, !when.text.isEmpty {
                VStack(alignment: .trailing, spacing: 1) {
                    Text(when.text)
                        .font(.subheadline.monospacedDigit())
                        .foregroundStyle(when.late ? Color.kounDanger : .secondary)
                    if let sub = when.sub {
                        Text(sub).font(.caption2).foregroundStyle(when.late ? Color.kounDanger : .secondary)
                    }
                }
                .multilineTextAlignment(.trailing)
            }
        }
        .padding(.vertical, 2)
    }

    private var tickSymbol: String {
        switch state {
        case .active: "circle"
        case .done: "checkmark.circle.fill"
        case .cancelled: "xmark.circle"
        }
    }

    private var meta: some View {
        let lines = details ?? defaultDetails
        let doubt = isActive ? (record.doubt ?? record.item.doubt) : nil
        let kind = Text("\(Image(systemName: record.kind.symbol)) \(record.kind.label)").foregroundStyle(record.kind.color)
        let warning = doubt == nil
            ? Text(verbatim: "")
            : Text("  \(Image(systemName: "exclamationmark.triangle.fill")) À vérifier").foregroundStyle(Color.kounWarn)
        let rest = Text(verbatim: lines.map { " · \($0)" }.joined()).foregroundStyle(.secondary)
        return Text("\(kind)\(warning)\(rest)")
            .font(.caption)
            .lineLimit(2)
    }

    /// Where and how long for events, and the message it comes from.
    private var defaultDetails: [String] {
        var details: [String] = []
        if record.kind == .event {
            if let minutes = record.item.durationMinutes, minutes > 0 { details.append(French.duration(minutes)) }
            if let location = record.item.location, !location.isEmpty { details.append(location) }
        }
        if let id = record.captureId, let recorded = library.recordedAt(id) {
            details.append(French.source(recorded, today: plan.now?.date ?? .today()))
        }
        return details
    }

    private func act(_ state: ItemState) {
        Task { await plan.set(record, to: state) }
    }
}
