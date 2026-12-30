import KounCore
import SwiftUI
import UIKit

extension Color {
    /// A colour for light mode and one for dark mode, as `0xRRGGBB`.
    init(light: UInt32, dark: UInt32) {
        func color(_ hex: UInt32) -> UIColor {
            UIColor(
                red: CGFloat((hex >> 16) & 0xFF) / 255,
                green: CGFloat((hex >> 8) & 0xFF) / 255,
                blue: CGFloat(hex & 0xFF) / 255,
                alpha: 1
            )
        }
        self.init(uiColor: UIColor { $0.userInterfaceStyle == .dark ? color(dark) : color(light) })
    }

    // The dashboard's colours (server/assets/style.css).
    static let kounOK = Color(light: 0x1D8A4E, dark: 0x4CC27E)
    static let kounWarn = Color(light: 0xB86A00, dark: 0xF0A23B)
    static let kounDanger = Color(light: 0xC93A2E, dark: 0xF2685C)
}

extension ItemKind {
    var symbol: String {
        switch self {
        case .todo: "checklist"
        case .reminder: "bell"
        case .event: "calendar"
        case .note: "brain"
        case .complex: "sparkles"
        case .unknown: "questionmark.circle"
        }
    }

    var color: Color {
        switch self {
        case .todo: Color(light: 0x3A72D8, dark: 0x6EA2FF)
        case .reminder: Color(light: 0xC77700, dark: 0xF0A23B)
        case .event: Color(light: 0x7B4BD6, dark: 0xA98BFF)
        case .note: Color(light: 0x1F8A5B, dark: 0x4CC28A)
        case .complex: Color(light: 0xC2417A, dark: 0xEF7AAB)
        case .unknown: .secondary
        }
    }
}

extension CaptureStatus {
    /// The label of the status pill, without emoji.
    var pillLabel: String {
        switch self {
        case .received: "Reçu"
        case .transcribing: "Transcription…"
        case .classifying: "Analyse…"
        case .done: "Traité"
        case .needsReview: "À vérifier"
        case .failed: "Échec"
        case .unknown(let value): value
        }
    }

    var tint: Color {
        switch self {
        case .done: .kounOK
        case .needsReview: .kounWarn
        case .failed: .kounDanger
        default: .accentColor
        }
    }
}

struct StatusPill: View {
    let label: String
    let tint: Color

    init(_ status: CaptureStatus) {
        label = status.pillLabel
        tint = status.tint
    }

    init(_ label: String, tint: Color) {
        self.label = label
        self.tint = tint
    }

    var body: some View {
        Text(label)
            .font(.caption.weight(.semibold))
            .foregroundStyle(tint)
            .padding(.horizontal, 8)
            .padding(.vertical, 2)
            .background(tint.opacity(0.14), in: Capsule())
    }
}

/// An icon and a text. Unlike `Label`, keeps its text in a `List` row whatever the layout around it.
struct IconText: View {
    let text: String
    let symbol: String

    init(_ text: String, systemImage symbol: String) {
        self.text = text
        self.symbol = symbol
    }

    var body: some View {
        HStack(spacing: 4) {
            Image(systemName: symbol)
            Text(text)
        }
    }
}

/// A label with a small icon in a colour, instead of the list's icon column.
struct Tinted: LabelStyle {
    let tint: Color

    func makeBody(configuration: Configuration) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 6) {
            configuration.icon.foregroundStyle(tint)
            configuration.title
        }
    }
}

/// A section title that folds its section, and remembers it.
struct FoldHeader: View {
    let title: String
    var sub: String?
    let count: Int
    @Binding var folded: Bool

    var body: some View {
        Button {
            withAnimation(.snappy) { folded.toggle() }
        } label: {
            HStack(spacing: 6) {
                Image(systemName: "chevron.right")
                    .font(.caption.weight(.bold))
                    .rotationEffect(.degrees(folded ? 0 : 90))
                Text(title)
                Text("\(count)").foregroundStyle(.secondary).contentTransition(.numericText())
                if let sub { Text(sub).foregroundStyle(.secondary).textCase(nil) }
                Spacer()
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityValue(folded ? "replié" : "déplié")
    }
}
