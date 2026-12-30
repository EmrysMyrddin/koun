import CoreHaptics
import KounCore
import SwiftUI

/// Confetti and words of praise when something gets done. They are drawn on a layer above the whole
/// screen (`celebrations(_:)`), so that they can fly out of the row they come from.
@MainActor @Observable
final class Celebrations {
    /// The layer over the tabs.
    static let main = Celebrations()

    fileprivate private(set) var bursts: [Burst] = []
    private var warm = false

    /// The user just marked `record` done, from `origin` (global coordinates): a haptic, confetti and a
    /// word of praise, and confetti all over when nothing is left for today. Only the haptic when motion
    /// is reduced.
    func done(_ record: ItemRecord, at origin: CGPoint, plan: PlanStore, reduceMotion: Bool) {
        let today = plan.now?.today ?? []
        let clears = today.contains { $0.id == record.id }
            && today.allSatisfy { $0.id == record.id || plan.state(of: $0) != .active }
        var done = Set(plan.now?.doneToday.map(\.id) ?? [])
        done.formUnion(plan.pending.filter { $0.value == .done }.keys)
        done.insert(record.id)

        Haptics.shared.tick()
        if !reduceMotion {
            tick(at: origin, tint: record.kind.color, doneToday: clears ? nil : done.count)
        }
        if clears {
            Task {
                try? await Task.sleep(for: .milliseconds(550))
                Haptics.shared.allDone()
                if !reduceMotion { rain() }
            }
        }
    }

    /// An item done: confetti out of `origin` (global coordinates), and a word of praise unless the rain
    /// follows, with its own.
    func tick(at origin: CGPoint, tint: Color, doneToday: Int?) {
        let praise = doneToday.map { (Self.praises.randomElement() ?? "Bravo !", $0 > 1 ? "\($0) faites aujourd'hui" : "La première de la journée") }
        add(Burst(kind: .tick(origin: origin, praise: praise), pieces: Burst.explosion(tint: tint)))
    }

    /// Nothing left for today: confetti falling over the whole screen.
    func rain() {
        add(Burst(kind: .rain(title: "Journée bouclée !"), pieces: Burst.downpour()))
    }

    /// Draws a burst out of sight once, so that the first real one does not wait for fonts and drawing.
    func warmUp() {
        guard !warm else { return }
        warm = true
        add(Burst(kind: .tick(origin: CGPoint(x: -2000, y: -2000), praise: ("Bravo !", "1")), pieces: Burst.explosion(tint: .kounOK)))
    }

    private func add(_ burst: Burst) {
        bursts.append(burst)
        Task {
            try? await Task.sleep(for: .seconds(burst.life + 0.1))
            bursts.removeAll { $0.id == burst.id }
        }
    }

    /// Picked at random: the same word every time stops meaning anything.
    private static let praises = [
        "Bravo !", "Bien joué !", "Et hop !", "Une de moins !", "Super !", "Génial !", "Au top !",
        "Yes !", "Impeccable !", "Chapeau !", "Trop fort !", "Nickel !", "Belle bête !", "C'est fait !",
    ]
}

extension View {
    /// Where the confetti of the rows below are drawn.
    func celebrations(_ celebrations: Celebrations) -> some View {
        environment(celebrations).overlay { CelebrationLayer(celebrations: celebrations) }
    }
}

private struct CelebrationLayer: View {
    let celebrations: Celebrations
    /// Where the layer is on screen: bursts are placed in global coordinates.
    @State private var origin: CGPoint = .zero

    var body: some View {
        let bursts = celebrations.bursts
        TimelineView(.animation(paused: bursts.isEmpty)) { timeline in
            Canvas { context, size in
                context.translateBy(x: -origin.x, y: -origin.y)
                for burst in bursts {
                    burst.draw(in: context, size: size, offset: origin, at: timeline.date)
                }
            }
            // On the canvas itself: around it, the frame does not count the safe area it is drawn over.
            .onGeometryChange(for: CGPoint.self) { $0.frame(in: .global).origin } action: { origin = $0 }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

// MARK: - Drawing

private let palette: [Color] = [
    .kounOK, .yellow, Color(light: 0xFF4F9A, dark: 0xFF6FAE), Color(light: 0x3A8BFF, dark: 0x6EA8FF),
    Color(light: 0x8E5BFF, dark: 0xB08CFF), .orange,
]

private struct Piece {
    enum Shape: CaseIterable { case dot, strip, star }

    var shape: Shape
    var color: Color
    var size: CGFloat
    /// From the origin for an explosion; for rain, `x` is a share of the width.
    var x: CGFloat
    var y: CGFloat
    var vx: CGFloat
    var vy: CGFloat
    /// Turns, and flips around its own axis like a paper strip, in radians per second.
    var spin: Double
    var flip: Double
    /// Rain sways from side to side.
    var sway: CGFloat
    var phase: Double
    var delay: Double
    var life: Double
}

private struct Burst: Identifiable {
    enum Kind {
        case tick(origin: CGPoint, praise: (String, String)?)
        case rain(title: String)
    }

    let id = UUID()
    let start = Date.now
    let kind: Kind
    let pieces: [Piece]

    var life: Double {
        let pieces = pieces.map { $0.delay + $0.life }.max() ?? 0
        switch kind {
        case .tick: return max(pieces, Burst.praiseLife + 0.1)
        case .rain: return max(pieces, Burst.titleLife + 0.15)
        }
    }

    /// Out of the tick, mostly upwards.
    static func explosion(tint: Color) -> [Piece] {
        let colors = palette + [tint, tint]
        return (0..<48).map { index in
            let upwards = index % 4 != 0
            let angle = upwards ? Double.random(in: -.pi * 0.95 ... -.pi * 0.05) : Double.random(in: 0 ... 2 * .pi)
            let speed = CGFloat.random(in: 180...600)
            return Piece(
                shape: Piece.Shape.allCases.randomElement()!,
                color: colors.randomElement()!,
                size: .random(in: 4.5...9),
                x: 0, y: 0,
                vx: cos(angle) * speed, vy: sin(angle) * speed,
                spin: .random(in: -9...9), flip: .random(in: 6...16),
                sway: 0, phase: .random(in: 0 ... 2 * .pi),
                delay: .random(in: 0.06...0.12), life: .random(in: 1.5...2.3)
            )
        }
    }

    /// From above the screen, swaying down.
    static func downpour() -> [Piece] {
        (0..<170).map { _ in
            Piece(
                shape: Piece.Shape.allCases.randomElement()!,
                color: palette.randomElement()!,
                size: .random(in: 6...11),
                x: .random(in: 0...1), y: .random(in: -260 ... -20),
                vx: 0, vy: .random(in: 220...400),
                spin: .random(in: -6...6), flip: .random(in: 4...10),
                sway: .random(in: 8...30), phase: .random(in: 0 ... 2 * .pi),
                delay: .random(in: 0...1.2), life: .random(in: 2.8...3.8)
            )
        }
    }

    func draw(in context: GraphicsContext, size: CGSize, offset: CGPoint, at date: Date) {
        let elapsed = date.timeIntervalSince(start)
        switch kind {
        case .tick(let origin, let praise):
            drawRing(in: context, at: origin, elapsed: elapsed)
            for piece in pieces { drawExploding(piece, in: context, from: origin, elapsed: elapsed) }
            if let (praise, count) = praise {
                // Above the row, to leave its title in sight.
                drawPraise(praise, count, in: context, at: CGPoint(x: origin.x + 34, y: origin.y - 52), elapsed: elapsed)
            }
        case .rain(let title):
            for piece in pieces { drawFalling(piece, in: context, size: size, offset: offset, elapsed: elapsed) }
            drawTitle(title, in: context, at: CGPoint(x: offset.x + size.width / 2, y: offset.y + size.height * 0.38), elapsed: elapsed)
        }
    }

    /// A shockwave around the tick as it bounces.
    private func drawRing(in context: GraphicsContext, at center: CGPoint, elapsed: Double) {
        let progress = (elapsed - 0.06) / 0.7
        guard progress > 0, progress < 1 else { return }
        let eased = 1 - pow(1 - progress, 3)
        let radius = 13 + 52 * eased
        let ring = Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2))
        context.stroke(ring, with: .color(Color.kounOK.opacity(0.8 * (1 - progress))), lineWidth: 5 * (1 - progress) + 0.5)
    }

    private func drawExploding(_ piece: Piece, in context: GraphicsContext, from origin: CGPoint, elapsed: Double) {
        let t = elapsed - piece.delay
        guard t > 0, t < piece.life else { return }
        // Air slows them down, gravity pulls them down at a falling speed of `gravity / drag`.
        let drag = 2.6, gravity = 650.0
        let slowed = (1 - exp(-drag * t)) / drag
        let x = origin.x + piece.vx * slowed
        let y = origin.y + piece.vy * slowed + gravity / drag * (t - slowed)
        drawPiece(piece, in: context, at: CGPoint(x: x, y: y), t: t, alpha: fade(t, piece.life))
    }

    private func drawFalling(_ piece: Piece, in context: GraphicsContext, size: CGSize, offset: CGPoint, elapsed: Double) {
        let t = elapsed - piece.delay
        guard t > 0, t < piece.life else { return }
        let x = offset.x + piece.x * size.width + sin(t * 3 + piece.phase) * piece.sway
        let y = offset.y + piece.y + piece.vy * t
        drawPiece(piece, in: context, at: CGPoint(x: x, y: y), t: t, alpha: fade(t, piece.life))
    }

    /// Full, then fading over the last third of its life.
    private func fade(_ t: Double, _ life: Double) -> Double {
        min(1, (life - t) / (life / 3))
    }

    private func drawPiece(_ piece: Piece, in context: GraphicsContext, at point: CGPoint, t: Double, alpha: Double) {
        var context = context
        context.opacity = alpha
        context.translateBy(x: point.x, y: point.y)
        context.rotate(by: .radians(piece.phase + piece.spin * t))
        let s = piece.size
        switch piece.shape {
        case .dot:
            context.fill(Path(ellipseIn: CGRect(x: -s / 2, y: -s / 2, width: s, height: s)), with: .color(piece.color))
        case .strip:
            context.scaleBy(x: cos(piece.phase + piece.flip * t), y: 1)
            context.fill(Path(roundedRect: CGRect(x: -s * 0.7, y: -s * 0.25, width: s * 1.4, height: s * 0.5), cornerRadius: 1), with: .color(piece.color))
        case .star:
            context.scaleBy(x: 0.8 + 0.3 * sin(piece.flip * t), y: 0.8 + 0.3 * sin(piece.flip * t))
            context.fill(sparkle(s * 0.75), with: .color(piece.color))
        }
    }

    /// A four-pointed star.
    private func sparkle(_ r: CGFloat) -> Path {
        var path = Path()
        let points = [(0, -1), (0.22, -0.22), (1, 0), (0.22, 0.22), (0, 1), (-0.22, 0.22), (-1, 0), (-0.22, -0.22)]
        path.addLines(points.map { CGPoint(x: $0.0 * r, y: $0.1 * r) })
        path.closeSubpath()
        return path
    }

    /// How long the praise and the rain's title stay, to be read.
    static let praiseLife = 2.9
    static let titleLife = 3.8

    /// Pops, floats up slowly and fades.
    private func drawPraise(_ praise: String, _ count: String, in context: GraphicsContext, at point: CGPoint, elapsed: Double) {
        let t = elapsed - 0.1
        let life = Self.praiseLife - 0.1
        guard t > 0, t < life else { return }
        var context = context
        context.opacity = t < 0.12 ? t / 0.12 : t > life - 0.6 ? max(0, (life - t) / 0.6) : 1
        context.translateBy(x: point.x, y: point.y - 34 * (1 - pow(1 - t / life, 2)))
        let scale = t < 0.16 ? 0.5 + 0.7 * (t / 0.16) : max(1, 1.2 - 0.2 * ((t - 0.16) / 0.25))
        context.scaleBy(x: scale, y: scale)
        // In a bubble, to stay readable over the text below.
        let title = context.resolve(Text(praise).font(.system(size: 22, weight: .heavy, design: .rounded)).foregroundStyle(Color.kounOK))
        let sub = context.resolve(Text(count).font(.system(size: 13, weight: .semibold, design: .rounded)).foregroundStyle(.secondary))
        let titleSize = title.measure(in: CGSize(width: 400, height: 100))
        let subSize = sub.measure(in: CGSize(width: 400, height: 100))
        let bubble = CGRect(x: -12, y: -titleSize.height - 7, width: max(titleSize.width, subSize.width) + 24,
                            height: titleSize.height + subSize.height + 14)
        var shadowed = context
        shadowed.addFilter(.shadow(color: .black.opacity(0.2), radius: 10, y: 3))
        shadowed.fill(Path(roundedRect: bubble, cornerRadius: 16), with: .color(Color(.secondarySystemGroupedBackground)))
        context.stroke(Path(roundedRect: bubble, cornerRadius: 16), with: .color(Color.kounOK.opacity(0.35)), lineWidth: 1.5)
        context.draw(title, at: .zero, anchor: .bottomLeading)
        context.draw(sub, at: CGPoint(x: 1, y: 0), anchor: .topLeading)
    }

    /// The big title of the rain.
    private func drawTitle(_ title: String, in context: GraphicsContext, at point: CGPoint, elapsed: Double) {
        let t = elapsed - 0.15
        let life = Self.titleLife - 0.15
        guard t > 0, t < life else { return }
        var context = context
        context.opacity = t < 0.15 ? t / 0.15 : t > life - 0.7 ? max(0, (life - t) / 0.7) : 1
        context.translateBy(x: point.x, y: point.y)
        let scale = t < 0.2 ? 0.4 + 0.9 * (t / 0.2) : max(1, 1.3 - 0.3 * ((t - 0.2) / 0.25))
        context.scaleBy(x: scale, y: scale)
        context.rotate(by: .degrees(-4 * max(0, 1 - t / 0.45)))
        let text = context.resolve(Text(title).font(.system(size: 36, weight: .black, design: .rounded)).foregroundStyle(.white))
        let size = text.measure(in: CGSize(width: 600, height: 200))
        let bubble = CGRect(x: -size.width / 2 - 24, y: -size.height / 2 - 14, width: size.width + 48, height: size.height + 28)
        var shadowed = context
        shadowed.addFilter(.shadow(color: Color.kounOK.opacity(0.5), radius: 18, y: 6))
        shadowed.fill(Path(roundedRect: bubble, cornerRadius: bubble.height / 2), with: .color(Color.kounOK))
        context.draw(text, at: .zero, anchor: .center)
    }
}

// MARK: - Haptics

/// Patterns played with Core Haptics, timed with the animations; a plain "success" without it.
@MainActor
final class Haptics {
    static let shared = Haptics()
    private var engine: CHHapticEngine?
    private var running = false

    private init() {}

    /// Starts the engine ahead, while the app is in front: starting it on the first tick holds the screen.
    func prepare() {
        guard CHHapticEngine.capabilitiesForHardware().supportsHaptics else { return }
        if engine == nil {
            engine = try? CHHapticEngine()
            engine?.playsHapticsOnly = true
            engine?.stoppedHandler = { [weak self] _ in Task { @MainActor in self?.running = false } }
            engine?.resetHandler = { [weak self] in Task { @MainActor in self?.running = false; self?.prepare() } }
        }
        guard !running, let engine else { return }
        running = true
        engine.start { [weak self] error in
            if error != nil { Task { @MainActor in self?.running = false } }
        }
    }

    /// The press, the bounce with a rumble, then crackles while the confetti flies.
    func tick() {
        var events = [Self.tap(0, 0.5, 0.4), Self.tap(0.08, 1, 0.55), Self.rumble(0.08, 0.22, 0.7, 0.25)]
        for (index, time) in [0.34, 0.42, 0.53, 0.61, 0.74, 0.86, 1.02, 1.2].enumerated() {
            events.append(Self.tap(time, Float(0.85 - Double(index) * 0.06), 1))
        }
        play(events, curves: [Self.decay(0.08, 0.22)])
    }

    /// Three beats, then a long crackle while the confetti falls.
    func allDone() {
        var events = [Self.tap(0, 1, 0.6), Self.tap(0.14, 1, 0.6), Self.tap(0.28, 1, 0.8), Self.rumble(0.28, 0.5, 0.8, 0.3)]
        for index in 0..<16 {
            events.append(Self.tap(0.85 + Double(index) * 0.13 + .random(in: 0...0.05), Float(0.9 - Double(index) * 0.03), 1))
        }
        play(events, curves: [Self.decay(0.28, 0.5)])
    }

    private func play(_ events: [CHHapticEvent], curves: [CHHapticParameterCurve]) {
        do {
            prepare()
            guard let engine else { throw CocoaError(.featureUnsupported) }
            let player = try engine.makePlayer(with: CHHapticPattern(events: events, parameterCurves: curves))
            try player.start(atTime: CHHapticTimeImmediate)
        } catch {
            UINotificationFeedbackGenerator().notificationOccurred(.success)
        }
    }

    private static func tap(_ time: Double, _ intensity: Float, _ sharpness: Float) -> CHHapticEvent {
        CHHapticEvent(eventType: .hapticTransient, parameters: [
            CHHapticEventParameter(parameterID: .hapticIntensity, value: intensity),
            CHHapticEventParameter(parameterID: .hapticSharpness, value: sharpness),
        ], relativeTime: time)
    }

    private static func rumble(_ time: Double, _ duration: Double, _ intensity: Float, _ sharpness: Float) -> CHHapticEvent {
        CHHapticEvent(eventType: .hapticContinuous, parameters: [
            CHHapticEventParameter(parameterID: .hapticIntensity, value: intensity),
            CHHapticEventParameter(parameterID: .hapticSharpness, value: sharpness),
        ], relativeTime: time, duration: duration)
    }

    /// Fades a rumble out. The curve applies to every event of the pattern, and keeps its last value: it
    /// goes back up once the rumble is over, for what follows.
    private static func decay(_ time: Double, _ duration: Double) -> CHHapticParameterCurve {
        CHHapticParameterCurve(parameterID: .hapticIntensityControl, controlPoints: [
            CHHapticParameterCurve.ControlPoint(relativeTime: 0, value: 1),
            CHHapticParameterCurve.ControlPoint(relativeTime: duration, value: 0),
            CHHapticParameterCurve.ControlPoint(relativeTime: duration + 0.01, value: 1),
        ], relativeTime: time)
    }
}
