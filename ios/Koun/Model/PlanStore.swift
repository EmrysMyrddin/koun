import Foundation
import KounCore
import Observation

/// What there is to do: "Maintenant", the agenda's days and the reviewer, kept up to date by the server's
/// live updates while the app is open. Actions on items go through here, so that every screen shows them.
@MainActor @Observable
final class PlanStore {
    static let shared = PlanStore()

    private(set) var now: NowPlan?
    /// When `now` last came from the server; older when shown from the cache.
    private(set) var nowLoadedAt: Date?
    private(set) var nowError: String?
    private(set) var reviewer: ReviewerStatus?
    /// The agenda's items by day, for the weeks loaded. A loaded day without items has an empty list.
    private(set) var days: [Day: [ItemRecord]] = [:]
    /// Bumped on each change the server announces: open screens reload what they show.
    private(set) var revision = 0
    /// Connected to the server's live updates.
    private(set) var isLive = false
    /// The last action that failed, for an alert.
    var actionError: String?
    /// Items being changed, shown in their new state until the server answers.
    private(set) var pending: [Int: ItemState] = [:]

    private var loadedWeeks: Set<Day> = []
    /// The weeks the agenda shows, reloaded on changes.
    private var agendaWindow: ClosedRange<Day>?
    private var refreshTask: Task<Void, Never>?
    private let cacheURL = URL.applicationSupportDirectory.appending(path: "now.json")

    private init() {
        if let data = try? Data(contentsOf: cacheURL), let cached = try? KounJSON.decoder().decode(CachedNow.self, from: data) {
            now = cached.plan
            nowLoadedAt = cached.loadedAt
        }
    }

    private var client: KounClient? { CaptureLibrary.shared.client }

    func state(of record: ItemRecord) -> ItemState {
        pending[record.id] ?? record.state
    }

    // MARK: Loading

    func refreshNow() async {
        guard let client else {
            nowError = KounError.notConfigured.localizedDescription
            return
        }
        do {
            let plan = try await client.now()
            now = plan
            nowLoadedAt = .now
            nowError = nil
            try? KounJSON.encoder().encode(CachedNow(plan: plan, loadedAt: .now)).write(to: cacheURL, options: .atomic)
        } catch {
            nowError = error.localizedDescription
        }
    }

    func refreshReviewer() async {
        reviewer = try? await client?.reviewer()
    }

    /// Loads the weeks from `first` to `last` (their Mondays) that are not loaded yet.
    func showWeeks(_ first: Day, _ last: Day) async {
        agendaWindow = first...last
        let missing = stride(from: 0, through: first.days(to: last) / 7, by: 1)
            .map { first.adding(weeks: $0) }
            .filter { !loadedWeeks.contains($0) }
        guard let from = missing.first, let to = missing.last, let client else { return }
        loadedWeeks.formUnion(missing)
        do {
            let records = try await client.items(from: from, to: to.adding(days: 6))
            var found: [Day: [ItemRecord]] = [:]
            for record in records {
                if let date = record.dueDate { found[date, default: []].append(record) }
            }
            for offset in 0..<(from.days(to: to) + 7) {
                let day = from.adding(days: offset)
                days[day] = Timing.timedFirst(found[day] ?? [])
            }
        } catch {
            loadedWeeks.subtract(missing)
        }
    }

    /// Everything, now.
    func refreshAll() async {
        async let now: Void = refreshNow()
        async let captures: Void = CaptureLibrary.shared.refresh()
        async let reviewer: Void = refreshReviewer()
        async let agenda: Void = reloadAgenda()
        _ = await (now, captures, reviewer, agenda)
        revision += 1
    }

    private func reloadAgenda() async {
        loadedWeeks.removeAll()
        if let agendaWindow { await showWeeks(agendaWindow.lowerBound, agendaWindow.upperBound) }
    }

    /// Changes often come in bursts (an item, then its capture): one reload for all of them.
    private func scheduleRefresh() {
        refreshTask?.cancel()
        refreshTask = Task {
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled else { return }
            await refreshAll()
        }
    }

    /// Follows the server's changes until cancelled, reconnecting when the connection drops.
    func listen() async {
        var delay: Duration = .seconds(1)
        while !Task.isCancelled {
            if let client {
                let changes = client.changes()
                isLive = true
                // What changed while not listening.
                scheduleRefresh()
                do {
                    for try await _ in changes {
                        scheduleRefresh()
                        delay = .seconds(1)
                    }
                } catch {}
                isLive = false
            }
            try? await Task.sleep(for: delay)
            delay = min(delay * 2, .seconds(30))
        }
        isLive = false
    }

    // MARK: Actions

    func set(_ record: ItemRecord, to state: ItemState) async {
        guard let client else { return }
        pending[record.id] = state
        do {
            switch state {
            case .done: try await client.complete(item: record.id)
            case .cancelled: try await client.cancel(item: record.id)
            case .active: try await client.reopen(item: record.id)
            }
        } catch {
            actionError = error.localizedDescription
        }
        await refreshAll()
        pending[record.id] = nil
    }

    /// Whether the answer went through.
    func answer(_ capture: UUID, _ text: String) async -> Bool {
        await perform { try await $0.answer(capture: capture, text) }
    }

    func clearQuestion(_ capture: UUID) async {
        await perform { try await $0.clearQuestion(capture: capture) }
    }

    func retry(_ capture: UUID) async {
        await perform { try await $0.retry(capture: capture) }
    }

    func runReview() async {
        await perform { try await $0.runReview() }
    }

    @discardableResult
    private func perform(_ action: (KounClient) async throws -> Void) async -> Bool {
        guard let client else { return false }
        defer { scheduleRefresh() }
        do {
            try await action(client)
            return true
        } catch {
            actionError = error.localizedDescription
            return false
        }
    }
}

private struct CachedNow: Codable {
    let plan: NowPlan
    let loadedAt: Date
}
