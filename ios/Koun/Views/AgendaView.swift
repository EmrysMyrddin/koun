import KounCore
import SwiftUI

enum AgendaMode: String, CaseIterable {
    /// Six weeks on screen, a week per row.
    case grid = "grille"
    /// One week, a day per row.
    case week = "semaine"

    /// How many weeks the screen shows, and how far ‹ and › move.
    var span: Int { self == .grid ? 6 : 1 }
    var step: Int { self == .grid ? 4 : 1 }
}

/// "Agenda": weeks that scroll up and down, as a grid or a week at a time. A day opens in a sheet.
struct AgendaView: View {
    @Environment(PlanStore.self) private var plan
    @AppStorage("agenda.mode") private var mode: AgendaMode = .grid
    /// The Monday of the first week on screen.
    @State private var top: Day?
    @State private var selected: Day?
    @State private var opened: Day?
    @State private var clock = Clock.now()
    /// The weeks that can be scrolled to: three years each way.
    @State private var mondays = (-156...156).map { Day.today().monday.adding(weeks: $0) }

    private var today: Day { clock.today }
    private var thisMonday: Day { today.monday }
    private var first: Day { top ?? thisMonday }

    init() {
        _top = State(initialValue: Day.today().monday)
        #if DEBUG
        if let start = UserDefaults.standard.string(forKey: "KounAgendaStart").flatMap(Day.init) {
            _top = State(initialValue: start.monday)
        }
        if let day = UserDefaults.standard.string(forKey: "KounDay").flatMap(Day.init) {
            _selected = State(initialValue: day)
            _opened = State(initialValue: day)
        }
        #endif
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                rangeBar
                if mode == .grid { weekdays }
                GeometryReader { geometry in
                    weeks(height: geometry.size.height)
                }
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Aujourd'hui") {
                        clock = .now()
                        selected = today
                        withAnimation(.smooth) { top = thisMonday }
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Picker("Affichage", selection: modeBinding) {
                        Label("6 semaines", systemImage: "calendar").tag(AgendaMode.grid)
                        Label("Semaine", systemImage: "list.bullet").tag(AgendaMode.week)
                    }
                    .pickerStyle(.segmented)
                    .labelStyle(.iconOnly)
                    .fixedSize()
                }
            }
            .sheet(item: $opened) { day in
                DaySheet(day: day)
            }
            .task(id: first) {
                // Once scrolling settles, the weeks on screen and a few around them.
                try? await Task.sleep(for: .milliseconds(150))
                guard !Task.isCancelled else { return }
                await plan.showWeeks(first.adding(weeks: -4), first.adding(weeks: 10))
            }
            .onAppear { clock = .now() }
            .onChange(of: plan.revision) { clock = .now() }
        }
    }

    /// ‹ the days on screen ›
    private var rangeBar: some View {
        HStack {
            Button {
                withAnimation(.smooth) { top = first.adding(weeks: -mode.step) }
            } label: {
                Image(systemName: "chevron.left").frame(width: 36, height: 32)
            }
            .accessibilityLabel(mode == .grid ? "4 semaines plus tôt" : "Semaine précédente")
            Spacer()
            Text(French.range(first, first.adding(days: mode.span * 7 - 1), today: today))
                .font(.headline)
                .monospacedDigit()
                .contentTransition(.numericText())
                .animation(.default, value: first)
            Spacer()
            Button {
                withAnimation(.smooth) { top = first.adding(weeks: mode.step) }
            } label: {
                Image(systemName: "chevron.right").frame(width: 36, height: 32)
            }
            .accessibilityLabel(mode == .grid ? "4 semaines plus tard" : "Semaine suivante")
        }
        .buttonStyle(.borderless)
        .padding(.horizontal, 8)
        .padding(.bottom, 4)
    }

    private var weekdays: some View {
        HStack(spacing: 0) {
            Text("S").frame(width: GridWeek.numberWidth)
            ForEach(French.weekdaysShort, id: \.self) { Text($0).frame(maxWidth: .infinity) }
        }
        .font(.caption2.weight(.semibold))
        .foregroundStyle(.secondary)
        .padding(.bottom, 4)
        .accessibilityHidden(true)
    }

    private func weeks(height: CGFloat) -> some View {
        let rowHeight = height / CGFloat(mode.span)
        return ScrollView(.vertical) {
            LazyVStack(spacing: 0) {
                ForEach(mondays, id: \.self) { monday in
                    Group {
                        switch mode {
                        case .grid:
                            GridWeek(monday: monday, clock: clock, selected: selected, open: open)
                        case .week:
                            WeekPage(monday: monday, clock: clock, selected: selected, open: open)
                        }
                    }
                    .frame(height: rowHeight)
                }
            }
            .scrollTargetLayout()
        }
        .scrollIndicators(.hidden)
        .modifier(Snap(mode: mode, row: rowHeight))
        .scrollPosition(id: $top, anchor: .top)
        // Each mode has its own rows: start again from the week to show.
        .id(mode)
    }

    private var modeBinding: Binding<AgendaMode> {
        Binding {
            mode
        } set: { new in
            // The other view opens on the same weeks: the week of today when on screen, else the first one.
            let shown = first...first.adding(days: mode.span * 7 - 1)
            let anchor = shown.contains(today) ? thisMonday : first
            mode = new
            top = anchor
        }
    }

    private func open(_ day: Day) {
        selected = day
        opened = day
    }
}

/// The grid scrolls freely and stops on a week; the week view moves a week per swipe.
private struct Snap: ViewModifier {
    let mode: AgendaMode
    let row: CGFloat

    func body(content: Content) -> some View {
        switch mode {
        case .grid: content.scrollTargetBehavior(RowSnap(row: row))
        case .week: content.scrollTargetBehavior(.paging)
        }
    }
}

/// Scrolling stops on a row, never between two.
private struct RowSnap: ScrollTargetBehavior {
    let row: CGFloat

    func updateTarget(_ target: inout ScrollTarget, context: TargetContext) {
        guard row > 0 else { return }
        target.rect.origin.y = (target.rect.minY / row).rounded() * row
    }
}

// MARK: - Grid

/// A week of the grid: its number, then its seven days.
private struct GridWeek: View {
    static let numberWidth: CGFloat = 20
    let monday: Day
    let clock: Clock
    let selected: Day?
    let open: (Day) -> Void

    var body: some View {
        HStack(spacing: 0) {
            Text(verbatim: "\(monday.isoWeek)")
                .font(.caption2.monospacedDigit())
                .foregroundStyle(monday == clock.today.monday ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
                .frame(width: Self.numberWidth)
                .frame(maxHeight: .infinity, alignment: .top)
                .padding(.top, 5)
                .accessibilityLabel("Semaine \(monday.isoWeek)")
            ForEach(0..<7, id: \.self) { offset in
                let day = monday.adding(days: offset)
                GridCell(day: day, clock: clock, isSelected: day == selected, open: open)
            }
        }
    }
}

private struct GridCell: View {
    let day: Day
    let clock: Clock
    let isSelected: Bool
    let open: (Day) -> Void
    @Environment(PlanStore.self) private var plan

    var body: some View {
        let records = plan.days[day] ?? []
        Button {
            open(day)
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                DayNumber(day: day, clock: clock, withMonth: true)
                FitFlow(spacing: 0, lineSpacing: 1) {
                    ForEach(records) { record in
                        ItemChip(record: record, clock: clock, compact: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    ForEach(records.indices, id: \.self) { index in
                        Text(verbatim: "+\(index + 1)")
                            .font(.system(size: 10, weight: .semibold))
                            .foregroundStyle(.secondary)
                            .padding(.leading, 2)
                            .fitMore(index + 1)
                    }
                }
            }
            .padding(.horizontal, 1)
            .padding(.top, 3)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background(day.month.isMultiple(of: 2) ? Color.primary.opacity(0.035) : .clear)
            .overlay(alignment: .top) { MonthEdge(isMonthStart: day.adding(days: -7).month != day.month, horizontal: true) }
            .overlay(alignment: .leading) {
                if day.weekdayFromMonday > 0, day.adding(days: -1).month != day.month { MonthEdge(isMonthStart: true, horizontal: false) }
            }
            .overlay {
                if isSelected { RoundedRectangle(cornerRadius: 6).strokeBorder(.tint, lineWidth: 1.5) }
            }
            .opacity(day < clock.today ? 0.6 : 1)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(DayNumber.label(day, records: records, clock: clock))
    }
}

/// The line above a week, or left of a day: stronger where a month starts.
private struct MonthEdge: View {
    let isMonthStart: Bool
    let horizontal: Bool

    var body: some View {
        let color = isMonthStart ? Color.secondary.opacity(0.7) : Color(uiColor: .separator)
        let width: CGFloat = isMonthStart ? 1 : 0.5
        if horizontal {
            color.frame(height: width)
        } else {
            color.frame(width: width)
        }
    }
}

// MARK: - Week

/// A week, a day per row.
private struct WeekPage: View {
    let monday: Day
    let clock: Clock
    let selected: Day?
    let open: (Day) -> Void

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("Semaine \(monday.isoWeek)")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(monday == clock.today.monday ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                Spacer()
            }
            .padding(.horizontal, 12)
            .frame(height: 20)
            ForEach(0..<7, id: \.self) { offset in
                let day = monday.adding(days: offset)
                DayRow(day: day, clock: clock, isSelected: day == selected, open: open)
            }
        }
    }
}

private struct DayRow: View {
    let day: Day
    let clock: Clock
    let isSelected: Bool
    let open: (Day) -> Void
    @Environment(PlanStore.self) private var plan

    var body: some View {
        let records = plan.days[day] ?? []
        Button {
            open(day)
        } label: {
            HStack(alignment: .top, spacing: 8) {
                VStack(spacing: 0) {
                    Text(French.weekdaysShort[day.weekdayFromMonday])
                        .font(.system(size: 10, weight: .bold))
                        .textCase(.uppercase)
                        .foregroundStyle(.secondary)
                    DayNumber(day: day, clock: clock, withMonth: false)
                    if day.day == 1 {
                        Text(French.monthShort(day)).font(.system(size: 10, weight: .bold)).foregroundStyle(.tint)
                    }
                }
                .frame(width: 40)
                FitFlow(spacing: 4, lineSpacing: 4) {
                    ForEach(records) { ItemChip(record: $0, clock: clock, compact: false) }
                    ForEach(records.indices, id: \.self) { index in
                        Text(verbatim: "+\(index + 1)")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 3)
                            .background(Color.secondary.opacity(0.12), in: RoundedRectangle(cornerRadius: 5))
                            .fitMore(index + 1)
                    }
                }
                .padding(.top, 2)
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background(day.month.isMultiple(of: 2) ? Color.primary.opacity(0.035) : .clear)
            .overlay(alignment: .top) { MonthEdge(isMonthStart: day.day == 1, horizontal: true) }
            .overlay {
                if isSelected { RoundedRectangle(cornerRadius: 8).strokeBorder(.tint, lineWidth: 1.5) }
            }
            .opacity(day < clock.today ? 0.6 : 1)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(DayNumber.label(day, records: records, clock: clock))
    }
}

// MARK: - Shared

/// The number of a day; today's in a circle, and the month on the 1st.
private struct DayNumber: View {
    let day: Day
    let clock: Clock
    let withMonth: Bool

    var body: some View {
        let isToday = day == clock.today
        HStack(spacing: 2) {
            Text(verbatim: "\(day.day)")
                .font(.system(size: withMonth ? 12 : 17, weight: isToday || day.day == 1 ? .bold : .medium).monospacedDigit())
                .foregroundStyle(isToday ? AnyShapeStyle(.white) : day.day == 1 ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary))
                .frame(minWidth: withMonth ? 18 : 28, minHeight: withMonth ? 18 : 28)
                .background {
                    if isToday { Circle().fill(.tint) }
                }
            if withMonth, day.day == 1 {
                Text(French.monthShort(day)).font(.system(size: 10, weight: .bold)).foregroundStyle(.tint).lineLimit(1)
            }
        }
    }

    /// "Mercredi 30 décembre, 2 éléments".
    static func label(_ day: Day, records: [ItemRecord], clock: Clock) -> String {
        let count = switch records.count {
        case 0: "rien de prévu"
        case 1: "1 élément"
        case let n: "\(n) éléments"
        }
        return "\(French.capitalize(French.longDate(day, today: clock.today))), \(count)"
    }
}

/// An item in a day of the agenda: its time, then its title, on one line.
private struct ItemChip: View {
    let record: ItemRecord
    let clock: Clock
    /// The grid's: smaller, a bar instead of a background.
    let compact: Bool
    @Environment(PlanStore.self) private var plan

    var body: some View {
        let state = plan.state(of: record)
        let late = Timing.isLate(record, clock: clock)
        let color = late ? Color.kounDanger : record.kind.color
        HStack(spacing: 2) {
            if record.item.isImportant {
                Image(systemName: "bolt.fill").foregroundStyle(Color.kounWarn)
            }
            // The grid's days are too narrow for times: its sheet has them.
            if !compact, let time = record.dueTime {
                Text(time).fontWeight(.semibold).monospacedDigit()
            }
            Text(record.title)
        }
        .font(.system(size: compact ? 10 : 12))
        .lineLimit(1)
        .strikethrough(state != .active)
        .foregroundStyle(state == .active ? AnyShapeStyle(color) : AnyShapeStyle(.secondary))
        .padding(.horizontal, compact ? 2 : 6)
        .padding(.vertical, compact ? 0.5 : 3)
        .background {
            if compact {
                HStack(spacing: 0) {
                    color.frame(width: 2)
                    color.opacity(0.12)
                }
                .clipShape(RoundedRectangle(cornerRadius: 2))
            } else {
                RoundedRectangle(cornerRadius: 5).fill(color.opacity(0.14))
            }
        }
        .opacity(state == .active ? 1 : 0.7)
    }
}

// MARK: - A day

/// The detail of a day, in a sheet that leaves the weeks visible above it.
struct DaySheet: View {
    let day: Day
    @Environment(PlanStore.self) private var plan
    @Environment(\.dismiss) private var dismiss
    /// The sheet covers the tabs' layer: its own, for the confetti.
    @State private var celebrations = Celebrations()

    var body: some View {
        let clock = Clock.now()
        let records = plan.days[day] ?? []
        NavigationStack {
            List {
                Section {
                    if records.isEmpty {
                        Text("Rien de prévu ce jour-là.").foregroundStyle(.secondary)
                    }
                    ForEach(records) { TaskRow(record: $0, when: .agenda($0, clock: clock)) }
                } header: {
                    if let sub { Text(sub) }
                }
            }
            .navigationTitle(French.capitalize(French.longDate(day, today: clock.today)))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        dismiss()
                    } label: {
                        Image(systemName: "xmark")
                    }
                    .accessibilityLabel("Fermer")
                }
            }
            .navigationDestination(for: UUID.self) { CaptureDetailView(id: $0) }
        }
        .celebrations(celebrations)
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private var sub: String? {
        switch Day.today().days(to: day) {
        case 0: "aujourd'hui"
        case 1: "demain"
        case -1: "hier"
        case ..<0: "passé"
        default: nil
        }
    }
}
