import KounCore
import SwiftUI

/// One line of a task list: tick, title, kind and details, and when. Swipe right for done, left to cancel
/// (or reopen once closed); a tap opens the message it comes from. An agent's task has no tick: the agent
/// says when it is done, and the user can only cancel it.
struct TaskRow: View {
    let record: ItemRecord
    var when: When?
    /// Replaces the details written under the title.
    var details: [String]?
    @Environment(PlanStore.self) private var plan
    @Environment(CaptureLibrary.self) private var library
    @Environment(Celebrations.self) private var celebrations
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// Times the user marked it done here, for the celebration.
    @State private var cheers = 0
    /// Just done: the row glows until it moves away.
    @State private var glowing = false
    /// The tick's centre on screen, where the confetti comes from.
    @State private var tickCenter: CGPoint = .zero

    private var state: ItemState { plan.state(of: record) }
    private var isActive: Bool { state == .active }
    private var isAgent: Bool { record.kind == .complex }

    var body: some View {
        Group {
            if let captureId = record.captureId {
                NavigationLink(value: captureId) { content }
            } else {
                content
            }
        }
        .swipeActions(edge: .leading, allowsFullSwipe: true) {
            if isActive, !isAgent {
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
        .listRowBackground(glowing ? RowGlow() : nil)
        .contextMenu {
            if isActive {
                if !isAgent {
                    Button { act(.done) } label: { Label("Fait", systemImage: "checkmark") }
                }
                Button { act(.cancelled) } label: { Label("Annuler", systemImage: "xmark") }
            } else {
                Button { act(.active) } label: { Label("Rouvrir", systemImage: "arrow.uturn.backward") }
            }
        }
    }

    private var content: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            if isAgent, isActive {
                AgentBadge(working: record.taskRef != nil)
                    .alignmentGuide(.firstTextBaseline) { $0[VerticalAlignment.center] + 5 }
            } else {
                Button {
                    act(isActive ? .done : .active)
                } label: {
                    Tick(state: state, cheers: cheers)
                        .alignmentGuide(.firstTextBaseline) { $0[VerticalAlignment.center] + 5 }
                        .onGeometryChange(for: CGPoint.self) {
                            let frame = $0.frame(in: .global)
                            return CGPoint(x: frame.midX, y: frame.midY)
                        } action: { tickCenter = $0 }
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(isActive ? "Fait" : "Rouvrir")
            }

            VStack(alignment: .leading, spacing: 3) {
                HStack(alignment: .firstTextBaseline, spacing: 4) {
                    if record.item.isImportant {
                        Image(systemName: "bolt.fill").foregroundStyle(Color.kounWarn).font(.caption)
                    }
                    StruckTitle(title: record.title, state: state)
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
        .keyframeAnimator(initialValue: 1.0, trigger: cheers) { content, scale in
            content.scaleEffect(scale, anchor: .leading)
        } keyframes: { _ in
            CubicKeyframe(1, duration: 0.07)
            SpringKeyframe(1.04, duration: 0.15)
            SpringKeyframe(1, duration: 0.5, spring: .bouncy)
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
        if state == .done {
            celebrations.done(record, at: tickCenter, plan: plan, reduceMotion: reduceMotion)
            cheers += 1
            glowing = true
            Task {
                // Where the row stays, as in the agenda's day sheet.
                try? await Task.sleep(for: .seconds(3))
                withAnimation(.easeOut(duration: 0.5)) { glowing = false }
            }
        }
        Task { await plan.set(record, to: state) }
    }
}

/// Behind a row just done: it lights up green, a shine sweeps across, and it stays tinted.
private struct RowGlow: View {
    @State private var lit = false

    var body: some View {
        ZStack {
            Color(.secondarySystemGroupedBackground)
            Color.kounOK.opacity(lit ? 0.14 : 0.32)
            GeometryReader { proxy in
                LinearGradient(colors: [.clear, .white.opacity(0.55), .clear], startPoint: .leading, endPoint: .trailing)
                    .frame(width: proxy.size.width * 0.35)
                    .rotationEffect(.degrees(12))
                    .offset(x: lit ? proxy.size.width * 1.1 : -proxy.size.width * 0.45)
                    .blendMode(.plusLighter)
            }
            .clipped()
        }
        .onAppear {
            withAnimation(.easeInOut(duration: 0.65).delay(0.12)) { lit = true }
        }
    }
}

/// The round tick. Done: it fills green with a bounce and its check draws itself.
private struct Tick: View {
    let state: ItemState
    /// Changes each time the user marks it done: plays the bounce.
    let cheers: Int

    var body: some View {
        let done = state == .done
        ZStack {
            Circle()
                .strokeBorder(Color.secondary.opacity(done ? 0 : 0.55), lineWidth: 1.5)
            Circle()
                .fill(Color.kounOK)
                .scaleEffect(done ? 1 : 0.2)
                .opacity(done ? 1 : 0)
                .animation(.spring(response: 0.3, dampingFraction: 0.55), value: done)
            CheckShape()
                .trim(from: 0, to: done ? 1 : 0)
                .stroke(.white, style: StrokeStyle(lineWidth: 2.4, lineCap: .round, lineJoin: .round))
                .padding(6.5)
                .animation(done ? .easeOut(duration: 0.22).delay(0.12) : .easeIn(duration: 0.1), value: done)
            if state == .cancelled {
                Image(systemName: "xmark").font(.system(size: 10, weight: .bold)).foregroundStyle(.secondary)
            }
        }
        .frame(width: 24, height: 24)
        .keyframeAnimator(initialValue: Bounce(), trigger: cheers) { content, bounce in
            content
                .scaleEffect(bounce.scale)
                .rotationEffect(.degrees(bounce.angle))
        } keyframes: { _ in
            KeyframeTrack(\.scale) {
                CubicKeyframe(0.7, duration: 0.08)
                SpringKeyframe(1.55, duration: 0.16)
                SpringKeyframe(1, duration: 0.6, spring: .bouncy(extraBounce: 0.25))
            }
            KeyframeTrack(\.angle) {
                CubicKeyframe(0, duration: 0.08)
                CubicKeyframe(-14, duration: 0.12)
                SpringKeyframe(0, duration: 0.5, spring: .bouncy)
            }
        }
    }
}

/// In place of the tick for an agent's task: it pulses while the agent works on it.
private struct AgentBadge: View {
    let working: Bool

    var body: some View {
        let tint = ItemKind.complex.color
        Image(systemName: ItemKind.complex.symbol)
            .font(.system(size: 11, weight: .semibold))
            .foregroundStyle(tint)
            .symbolEffect(.pulse, options: .repeating, isActive: working)
            .frame(width: 24, height: 24)
            .background(tint.opacity(0.12), in: Circle())
            .overlay(Circle().strokeBorder(tint.opacity(0.5), lineWidth: 1.5))
            .accessibilityLabel(working ? "Un agent s'en occupe" : "En attente d'un agent")
    }
}

private struct Bounce {
    var scale = 1.0
    var angle = 0.0
}

private struct CheckShape: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: rect.minX, y: rect.midY + rect.height * 0.05))
        path.addLine(to: CGPoint(x: rect.minX + rect.width * 0.38, y: rect.maxY - rect.height * 0.08))
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.minY + rect.height * 0.1))
        return path
    }
}

/// The title, struck through once closed. When it gets done, the line runs across it from left to right.
private struct StruckTitle: View {
    let title: String
    let state: ItemState

    var body: some View {
        let open = state == .active
        Text(title)
            .foregroundStyle(open ? .primary : .secondary)
            .overlay(alignment: .leading) {
                // The same text, struck through, revealed from the left.
                Text(title)
                    .strikethrough(true, color: state == .done ? .kounOK : .secondary)
                    .foregroundStyle(open ? .primary : .secondary)
                    .mask(alignment: .leading) {
                        Rectangle().scaleEffect(x: open ? 0 : 1, anchor: .leading)
                    }
                    .accessibilityHidden(true)
            }
            .animation(open ? .easeOut(duration: 0.15) : .easeInOut(duration: 0.4).delay(0.12), value: open)
    }
}
