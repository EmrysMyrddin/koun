import KounCore
import SwiftUI

enum ItemAction {
    case complete, cancel, reopen
}

struct ItemRow: View {
    let record: ItemRecord
    let act: (ItemAction) -> Void

    private var item: ItemContent { record.item }
    private var isActive: Bool { record.state == .active }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(item.type.label).font(.caption).foregroundStyle(.secondary)
                Spacer()
                if let taskRef = record.taskRef {
                    Text(taskRef).font(.caption.monospaced()).foregroundStyle(.secondary)
                }
                if record.userLocked {
                    Text("🔒").font(.caption)
                }
            }
            Text(item.title ?? "Sans titre")
                .font(.body.weight(.medium))
                .strikethrough(record.state == .cancelled)
                .foregroundStyle(isActive ? .primary : .secondary)

            ForEach(details, id: \.self) { line in
                Text(line).font(.callout)
            }
            if let excerpt = item.excerpt, !excerpt.isEmpty {
                Text("« \(excerpt) »").font(.caption).italic().foregroundStyle(.secondary)
            }
            if isActive, let doubt = record.doubt ?? item.doubt {
                Text("⚠️ \(doubt)").font(.callout).foregroundStyle(.orange)
            }

            HStack {
                if isActive {
                    Button("✅ Fait") { act(.complete) }
                    Button("✖ Annuler") { act(.cancel) }
                } else {
                    Text(record.state.label).font(.callout).foregroundStyle(.secondary)
                    Spacer()
                    Button("↺ Rouvrir") { act(.reopen) }
                }
            }
            .buttonStyle(.bordered)
            .controlSize(.small)
        }
        .padding(.vertical, 4)
    }

    private var details: [String] {
        var lines: [String] = []
        switch item.type {
        case .todo:
            if let due = item.due { lines.append("Pour \(KounDates.displayItemDate(due))") }
        case .reminder:
            if let at = item.at { lines.append("🔔 \(KounDates.displayItemDate(at))") }
            switch item.insistence {
            case "low": lines.append("Discret (pas de notification)")
            case "important": lines.append("Important")
            default: break
            }
        case .event:
            if let date = item.date {
                var line = KounDates.displayItemDate(date, time: item.time)
                if let minutes = item.durationMinutes, minutes > 0 {
                    line += minutes >= 60 ? " (\(minutes / 60) h\(minutes % 60 == 0 ? "" : String(format: "%02d", minutes % 60)))" : " (\(minutes) min)"
                }
                lines.append(line)
            }
            if let location = item.location, !location.isEmpty { lines.append("📍 \(location)") }
        case .note:
            if let content = item.content, !content.isEmpty { lines.append(content) }
            if let tags = item.tags, !tags.isEmpty { lines.append(tags.map { "#\($0)" }.joined(separator: " ")) }
        case .complex:
            if let instructions = item.instructions { lines.append(instructions) }
        case .unknown:
            break
        }
        return lines
    }
}
