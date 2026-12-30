import KounCore
import SwiftUI

/// "Maintenant": the reviewer's questions, then what is left to do, in time order.
struct NowView: View {
    @Environment(PlanStore.self) private var plan
    @Environment(CaptureLibrary.self) private var library
    @Environment(AppRouter.self) private var router
    @AppStorage("now.folded.late") private var lateFolded = false
    @AppStorage("now.folded.someday") private var somedayFolded = false
    @AppStorage("now.folded.done") private var doneFolded = true
    @State private var path: [UUID] = []

    var body: some View {
        NavigationStack(path: $path) {
            TimelineView(.everyMinute) { context in
                let clock = Clock.now()
                List {
                    if let now = plan.now {
                        content(now, clock: clock)
                    }
                }
                .overlay {
                    if plan.now == nil { placeholder }
                }
                .navigationTitle(French.capitalize(French.longDate(clock.today, today: clock.today)))
                // A new day: the groups change.
                .onChange(of: clock.today) { Task { await plan.refreshNow() } }
            }
            .refreshable { await plan.refreshAll() }
            .navigationDestination(for: UUID.self) { CaptureDetailView(id: $0) }
            .recordDock()
        }
    }

    @ViewBuilder
    private var placeholder: some View {
        if library.config == nil {
            ContentUnavailableView(
                "Serveur non configuré",
                systemImage: "qrcode.viewfinder",
                description: Text("Scannez le code du tableau de bord depuis l'onglet Captures. Vos enregistrements restent sur l'iPhone en attendant.")
            )
        } else if let error = plan.nowError {
            ContentUnavailableView("Serveur injoignable", systemImage: "wifi.slash", description: Text(error))
        } else {
            ProgressView()
        }
    }

    @ViewBuilder
    private func content(_ now: NowPlan, clock: Clock) -> some View {
        Section {
            Text(summary(now))
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .listRowBackground(Color.clear)
                .listRowInsets(EdgeInsets(top: 0, leading: 4, bottom: 0, trailing: 4))
            if plan.nowError != nil, let loaded = plan.nowLoadedAt {
                Label("Hors ligne · à jour à \(French.moment(loaded, today: clock.today))", systemImage: "wifi.slash")
                    .font(.footnote)
                    .foregroundStyle(Color.kounWarn)
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets(top: 0, leading: 4, bottom: 0, trailing: 4))
            }
        }
        .listSectionSpacing(.compact)

        if !now.questions.isEmpty {
            Section {
                ForEach(now.questions) { question in
                    VStack(alignment: .leading, spacing: 8) {
                        Button {
                            path.append(question.captureId)
                        } label: {
                            Label {
                                Text(question.question).font(.headline).foregroundStyle(.primary).multilineTextAlignment(.leading)
                            } icon: {
                                Image(systemName: "questionmark.bubble.fill").foregroundStyle(.tint)
                            }
                        }
                        .buttonStyle(.borderless)
                        Text("Le relecteur demande · \(French.source(question.recordedAt, today: clock.today))")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        MessageField(capture: question.captureId)
                    }
                    .padding(.vertical, 4)
                }
            }
        }

        if now.isEmpty {
            Section {
                Text("Rien à faire pour l'instant. Un message vocal, et Koun s'en occupe.")
                    .foregroundStyle(.secondary)
            }
        } else {
            if !now.overdue.isEmpty {
                Section {
                    if !lateFolded {
                        ForEach(now.overdue) { TaskRow(record: $0, when: .overdue($0, clock: clock)) }
                    }
                } header: {
                    FoldHeader(title: "En retard", count: now.overdue.count, folded: $lateFolded)
                        .foregroundStyle(Color.kounDanger)
                }
            }
            if !now.undated.isEmpty {
                Section {
                    if !somedayFolded {
                        ForEach(now.undated) { TaskRow(record: $0) }
                    }
                } header: {
                    FoldHeader(title: "Quand vous pourrez", sub: "sans date", count: now.undated.count, folded: $somedayFolded)
                }
            }
            today(now, clock: clock)
            upcoming(now, clock: clock)
            if !now.agents.isEmpty {
                Section("Les agents s'en occupent") {
                    ForEach(now.agents) { TaskRow(record: $0, when: When(text: $0.taskRef ?? "En attente")) }
                }
            }
        }

        if !now.doneToday.isEmpty {
            Section {
                if !doneFolded {
                    ForEach(now.doneToday) { done in
                        TaskRow(record: done.record, details: ["\(Timing.completedBy(done.completedBy)), \(French.time(done.completedAt))"])
                    }
                }
            } header: {
                FoldHeader(title: "Fait aujourd'hui", count: now.doneToday.count, folded: $doneFolded)
            }
        }
    }

    /// Nothing left for today, and something for today was done.
    private func allDone(_ now: NowPlan) -> Bool {
        now.today.isEmpty && now.doneToday.contains { $0.record.dueDate == now.date }
    }

    private func summary(_ now: NowPlan) -> String {
        let first = if !now.today.isEmpty {
            "\(French.count(now.today.count, "chose")) aujourd'hui"
        } else if allDone(now) {
            "Tout est fait pour aujourd'hui"
        } else {
            "Rien de prévu aujourd'hui"
        }
        var parts = [first]
        if !now.overdue.isEmpty { parts.append("\(now.overdue.count) en retard") }
        if !now.doneToday.isEmpty { parts.append(French.count(now.doneToday.count, "faite")) }
        return parts.joined(separator: " · ")
    }

    /// Today in time order, with a line at the present moment.
    @ViewBuilder
    private func today(_ now: NowPlan, clock: Clock) -> some View {
        let ordered = Timing.timedFirst(now.today)
        let line = Timing.nowLineIndex(ordered, clock: clock)
        Section("Aujourd'hui") {
            if ordered.isEmpty {
                if allDone(now) {
                    Label("Tout est fait pour aujourd'hui. Bravo !", systemImage: "checkmark.seal.fill")
                        .labelStyle(Tinted(tint: .kounOK))
                        .foregroundStyle(Color.kounOK)
                        .transition(.scale(scale: 0.8).combined(with: .opacity))
                } else {
                    Text("Rien de prévu aujourd'hui.").foregroundStyle(.secondary)
                }
            }
            ForEach(Array(ordered.enumerated()), id: \.element.id) { index, record in
                if line == index { NowLine(time: clock.time) }
                TaskRow(record: record, when: .today(record, clock: clock))
            }
            if line == ordered.count { NowLine(time: clock.time) }
        }
    }

    /// The next days, then important things further away, then the way to the agenda.
    @ViewBuilder
    private func upcoming(_ now: NowPlan, clock: Clock) -> some View {
        let tomorrow = clock.today.adding(days: 1)
        Section {
            if now.upcoming.isEmpty && now.importantLater.isEmpty {
                Text("Rien de prévu cette semaine.").foregroundStyle(.secondary)
            }
            ForEach(Timing.byDay(now.upcoming), id: \.day) { group in
                DaySeparator(
                    title: group.day == tomorrow
                        ? "Demain · \(French.weekdayNumber(group.day))"
                        : French.capitalize(French.longDate(group.day, today: clock.today))
                )
                ForEach(group.records) { TaskRow(record: $0, when: .time($0)) }
            }
            if !now.importantLater.isEmpty {
                DaySeparator(title: "Plus loin, mais important", symbol: "bolt.fill")
                ForEach(now.importantLater) { TaskRow(record: $0, when: .later($0, clock: clock)) }
            }
            Button {
                router.tab = .agenda
            } label: {
                HStack {
                    Text("Tout l'agenda")
                    if now.laterCount > 0 {
                        Text("· \(French.count(now.laterCount, "autre")) après le \(now.upcomingUntil.day) \(French.monthShort(now.upcomingUntil))")
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                }
            }
        } header: {
            HStack(spacing: 6) {
                Text("À venir")
                Text("les 7 prochains jours").textCase(nil).foregroundStyle(.secondary)
            }
        }
    }
}

/// The present moment among today's items.
struct NowLine: View {
    let time: String

    var body: some View {
        HStack(spacing: 6) {
            Text(time)
                .font(.caption2.weight(.bold).monospacedDigit())
                .foregroundStyle(.white)
                .padding(.horizontal, 6)
                .padding(.vertical, 1)
                .background(Color.kounDanger, in: Capsule())
            Rectangle().fill(Color.kounDanger).frame(height: 1.5)
        }
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 2, leading: 16, bottom: 2, trailing: 16))
        .accessibilityLabel("Il est \(time)")
    }
}

/// A day's title inside a section.
struct DaySeparator: View {
    let title: String
    var symbol: String?

    var body: some View {
        HStack(spacing: 4) {
            if let symbol { Image(systemName: symbol).foregroundStyle(Color.kounWarn) }
            Text(title)
        }
        .font(.footnote.weight(.semibold))
        .foregroundStyle(.secondary)
        .listRowSeparator(.hidden, edges: .bottom)
        .accessibilityAddTraits(.isHeader)
    }
}
