import SwiftUI

/// Marks the "+N" of a `FitFlow`: the view to show when `N` items do not fit.
private struct FitMore: LayoutValueKey {
    static let defaultValue: Int? = nil
}

extension View {
    func fitMore(_ hidden: Int) -> some View {
        layoutValue(key: FitMore.self, value: hidden)
    }
}

/// Lays out items in lines, as many as fit in the space it is given, then a "+N" for the others. Its
/// views are the items, then one "+N" for each N (`fitMore`): only the one that applies shows. Items that
/// fill the width go one per line.
struct FitFlow: Layout {
    var spacing: CGFloat = 2
    var lineSpacing: CGFloat = 2

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        proposal.replacingUnspecifiedDimensions()
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let items = subviews.filter { $0[FitMore.self] == nil }
        var mores: [Int: LayoutSubview] = [:]
        for subview in subviews {
            if let hidden = subview[FitMore.self] { mores[hidden] = subview }
        }
        let size = { (view: LayoutSubview) in
            let fit = view.sizeThatFits(ProposedViewSize(width: bounds.width, height: nil))
            return CGSize(width: min(fit.width, bounds.width), height: fit.height)
        }
        let sizes = items.map(size)

        var shown: [(LayoutSubview, CGSize)] = Array(zip(items, sizes))
        if positions(sizes, in: bounds.size).count < items.count {
            // The most items that still leave room for their "+N".
            shown = []
            for count in stride(from: items.count - 1, through: 0, by: -1) {
                guard let more = mores[items.count - count] else { continue }
                let candidate = Array(zip(items.prefix(count), sizes.prefix(count))) + [(more, size(more))]
                if positions(candidate.map(\.1), in: bounds.size).count == candidate.count {
                    shown = candidate
                    break
                }
            }
        }

        let points = positions(shown.map(\.1), in: bounds.size)
        var placed = Set<Int>()
        for ((view, size), point) in zip(shown, points) {
            view.place(
                at: CGPoint(x: bounds.minX + point.x, y: bounds.minY + point.y),
                proposal: ProposedViewSize(size)
            )
            placed.insert(subviews.firstIndex(of: view) ?? -1)
        }
        // The others go out of sight, with no size.
        for (index, view) in subviews.enumerated() where !placed.contains(index) {
            view.place(at: CGPoint(x: bounds.minX - 10_000, y: bounds.minY), proposal: .zero)
        }
    }

    /// Where views of these sizes go, in order, for as many as fit.
    private func positions(_ sizes: [CGSize], in space: CGSize) -> [CGPoint] {
        var points: [CGPoint] = []
        var x: CGFloat = 0, y: CGFloat = 0, lineHeight: CGFloat = 0
        for size in sizes {
            if x > 0, x + size.width > space.width + 0.5 {
                x = 0
                y += lineHeight + lineSpacing
                lineHeight = 0
            }
            if y + size.height > space.height + 0.5 { break }
            points.append(CGPoint(x: x, y: y))
            x += size.width + spacing
            lineHeight = max(lineHeight, size.height)
        }
        return points
    }
}

/// Lays out views in lines, wrapping when a line is full, and takes the height they need.
struct Wrap: Layout {
    var spacing: CGFloat = 6
    var lineSpacing: CGFloat = 6

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let frames = frames(subviews, width: proposal.width ?? .infinity)
        let width = frames.map(\.maxX).max() ?? 0
        return CGSize(width: width, height: frames.map(\.maxY).max() ?? 0)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        for (view, frame) in zip(subviews, frames(subviews, width: bounds.width)) {
            view.place(at: CGPoint(x: bounds.minX + frame.minX, y: bounds.minY + frame.minY), proposal: ProposedViewSize(frame.size))
        }
    }

    private func frames(_ subviews: Subviews, width: CGFloat) -> [CGRect] {
        var frames: [CGRect] = []
        var x: CGFloat = 0, y: CGFloat = 0, lineHeight: CGFloat = 0
        for view in subviews {
            var size = view.sizeThatFits(.unspecified)
            size.width = min(size.width, width)
            if x > 0, x + size.width > width {
                x = 0
                y += lineHeight + lineSpacing
                lineHeight = 0
            }
            frames.append(CGRect(origin: CGPoint(x: x, y: y), size: size))
            x += size.width + spacing
            lineHeight = max(lineHeight, size.height)
        }
        return frames
    }
}
