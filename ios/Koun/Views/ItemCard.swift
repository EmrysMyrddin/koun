import KounCore
import SwiftUI

/// An item on its capture's page: everything about it, its history, and what can be done with it.
struct ItemCard: View {
    let record: ItemRecord
    let changes: [ItemChange]
    let today: Day
    @Environment(PlanStore.self) private var plan
    @Environment(Celebrations.self) private var celebrations
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// The "Fait" button's centre on screen, where the confetti comes from.
    @State private var doneCenter: CGPoint = .zero

    private var item: ItemContent { record.item }

    var body: some View {
        let state = plan.state(of: record)
        VStack(alignment: .leading, spacing: 8) {
            Wrap(spacing: 6, lineSpacing: 4) {
                IconText(record.kind == .complex ? "Tâche pour un agent" : record.kind.label, systemImage: record.kind.symbol)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(record.kind.color)
                if item.isImportant { Tag(text: "Important", symbol: "bolt.fill", tint: .kounWarn) }
                switch state {
                case .done: Tag(text: "Fait", symbol: "checkmark", tint: .kounOK)
                case .cancelled: Tag(text: "Annulé", symbol: "xmark", tint: .secondary)
                case .active: EmptyView()
                }
                if record.userLocked { Tag(text: "Vous", symbol: "lock.fill", tint: .secondary) }
                if let taskRef = record.taskRef { Tag(text: taskRef, symbol: nil, tint: .secondary) }
            }
            Text(record.title)
                .font(.headline)
                .strikethrough(state == .cancelled)
                .foregroundStyle(state == .active ? .primary : .secondary)
            facts
            if let content = item.type == .note ? item.content : item.type == .complex ? item.instructions : nil, !content.isEmpty {
                Text(content).font(.callout)
            }
            if state == .active, let doubt = record.doubt ?? item.doubt {
                Label(doubt, systemImage: "exclamationmark.triangle.fill")
                    .font(.callout)
                    .foregroundStyle(Color.kounWarn)
                    .labelStyle(Tinted(tint: .kounWarn))
            }
            if let excerpt = item.excerpt?.trimmingCharacters(in: .whitespaces), !excerpt.isEmpty {
                Text("« \(excerpt) »").font(.callout).italic().foregroundStyle(.secondary)
            }
            DisclosureGroup("Historique · \(changes.count)") {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(changes) { ChangeLine(change: $0, today: today) }
                }
                .padding(.top, 4)
            }
            .font(.subheadline)
            HStack {
                if state == .active {
                    // An agent's task: the agent says when it is done.
                    if record.kind != .complex {
                        Button { act(.done) } label: { Label("Fait", systemImage: "checkmark") }
                            .tint(.kounOK)
                            .onGeometryChange(for: CGPoint.self) {
                                let frame = $0.frame(in: .global)
                                return CGPoint(x: frame.midX, y: frame.midY)
                            } action: { doneCenter = $0 }
                    }
                    Button { act(.cancelled) } label: { Label("Annuler", systemImage: "xmark") }
                        .tint(.secondary)
                } else {
                    Button { act(.active) } label: { Label("Rouvrir", systemImage: "arrow.uturn.backward") }
                }
            }
            .buttonStyle(.bordered)
            .controlSize(.small)
        }
        .padding(.vertical, 6)
    }

    @ViewBuilder
    private var facts: some View {
        VStack(alignment: .leading, spacing: 4) {
            switch item.type {
            case .todo:
                if let due = item.due.flatMap(KounDates.itemDay) {
                    Label("Pour le **\(French.weekdayDate(due.day, today: today))**", systemImage: "clock")
                }
            case .reminder:
                if let at = item.at.flatMap(KounDates.itemDay) {
                    Label("**\(French.weekdayDate(at.day, today: today)) à \(at.time ?? "")**", systemImage: "clock")
                }
                if item.insistence == "low" { Text("discret, sans notification").foregroundStyle(.secondary) }
            case .event:
                if let date = item.date.flatMap(KounDates.itemDay) {
                    let time = item.time.map { " à \($0)" } ?? ""
                    Label("**\(French.weekdayDate(date.day, today: today))\(time)**", systemImage: "calendar")
                }
                if let minutes = item.durationMinutes, minutes > 0 { Label(French.duration(minutes), systemImage: "clock") }
                if let location = item.location, !location.isEmpty { Label(location, systemImage: "mappin") }
            case .note:
                if let tags = item.tags, !tags.isEmpty { Label(tags.joined(separator: ", "), systemImage: "tag") }
            case .complex, .unknown:
                EmptyView()
            }
        }
        .font(.subheadline)
        .labelStyle(Tinted(tint: .secondary))
    }

    private func act(_ state: ItemState) {
        if state == .done { celebrations.done(record, at: doneCenter, plan: plan, reduceMotion: reduceMotion) }
        Task { await plan.set(record, to: state) }
    }
}

private struct Tag: View {
    let text: String
    let symbol: String?
    let tint: Color

    var body: some View {
        HStack(spacing: 3) {
            if let symbol { Image(systemName: symbol) }
            Text(text)
        }
        .font(.caption2.weight(.semibold))
        .foregroundStyle(tint)
        .padding(.horizontal, 6)
        .padding(.vertical, 2)
        .background(tint.opacity(0.14), in: Capsule())
    }
}

/// "Relecteur a modifié · hier, 18:02", and why.
private struct ChangeLine: View {
    let change: ItemChange
    let today: Day

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack(alignment: .firstTextBaseline) {
                Text("**\(change.actor.label)** \(change.actor == .user ? "avez" : "a") \(verb)")
                Spacer()
                Text(French.moment(change.at, today: today)).font(.caption).foregroundStyle(.secondary)
            }
            if let reason = change.reason {
                Text(reason).font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    private var verb: String {
        switch change.action {
        case "created": "créé"
        case "updated": "modifié"
        case "completed": "marqué fait"
        case "cancelled": "annulé"
        case "reopened": "rouvert"
        default: change.action
        }
    }
}
