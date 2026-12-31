import Foundation

/// `GET /api/now`: what is left to do, grouped by when (docs/api.md).
public struct NowPlan: Codable, Hashable, Sendable {
    /// Today and the time, in the server's time zone.
    public let date: Day
    public let time: String
    /// Open questions of the reviewer, oldest first.
    public internal(set) var questions: [Question]
    public internal(set) var overdue: [ItemRecord]
    public internal(set) var today: [ItemRecord]
    /// From tomorrow to `upcomingUntil` included.
    public internal(set) var upcoming: [ItemRecord]
    public internal(set) var upcomingUntil: Day
    public internal(set) var importantLater: [ItemRecord]
    /// Other items after `upcomingUntil`, which the agenda shows.
    public internal(set) var laterCount: Int
    public internal(set) var undated: [ItemRecord]
    public internal(set) var agents: [ItemRecord]
    /// Most recent first.
    public internal(set) var doneToday: [Completion]

    /// Nothing open at all.
    public var isEmpty: Bool {
        questions.isEmpty && overdue.isEmpty && today.isEmpty && upcoming.isEmpty && importantLater.isEmpty
            && undated.isEmpty && agents.isEmpty
    }

    /// Every item shown, for lookups.
    public var records: [ItemRecord] {
        overdue + today + upcoming + importantLater + undated + agents + doneToday.map(\.record)
    }
}

extension NowPlan {
    /// The plan once the user sets `record` to `state`, without waiting for the server: done goes to
    /// "Fait aujourd'hui", cancelled goes away, reopened goes back to its group. The server's next answer
    /// replaces it.
    public func setting(_ record: ItemRecord, to state: ItemState, at date: Date = .now) -> NowPlan {
        var plan = self
        let id = record.id
        for keyPath in [\NowPlan.overdue, \.today, \.upcoming, \.importantLater, \.undated, \.agents] {
            plan[keyPath: keyPath].removeAll { $0.id == id }
        }
        plan.doneToday.removeAll { $0.id == id }
        let changed = record.with(state: state)
        switch state {
        case .done: plan.doneToday.insert(Completion(record: changed, completedBy: .user, completedAt: date), at: 0)
        case .active: plan.place(changed)
        case .cancelled: break
        }
        return plan
    }

    /// Into its group, as the server sorts them (`server/src/now.rs`): by day, then time, then age.
    private mutating func place(_ record: ItemRecord) {
        let keyPath: WritableKeyPath<NowPlan, [ItemRecord]>
        if record.kind == .complex {
            keyPath = \.agents
        } else if let due = record.dueDate {
            if due < date {
                keyPath = \.overdue
            } else if due == date {
                keyPath = \.today
            } else if due <= upcomingUntil {
                keyPath = \.upcoming
            } else if record.item.isImportant {
                keyPath = \.importantLater
            } else {
                laterCount += 1
                return
            }
        } else if record.kind == .todo {
            keyPath = \.undated
        } else {
            return
        }
        let key = { (r: ItemRecord) in (r.dueDate ?? Day(year: 9999, month: 12, day: 31), r.dueTime ?? "", r.id) }
        let index = self[keyPath: keyPath].firstIndex { key($0) > key(record) } ?? self[keyPath: keyPath].count
        self[keyPath: keyPath].insert(record, at: index)
    }
}

public struct Question: Codable, Hashable, Sendable, Identifiable {
    public let captureId: UUID
    public let recordedAt: Date
    public let question: String

    public var id: UUID { captureId }
}

/// An item done today: the item, by whom and when.
public struct Completion: Codable, Hashable, Sendable, Identifiable {
    public let record: ItemRecord
    public let completedBy: Actor
    public let completedAt: Date

    public var id: Int { record.id }
}

/// `GET /api/reviewer`.
public struct ReviewerStatus: Hashable, Sendable {
    public let enabled: Bool
    /// Captures waiting for the next batch.
    public let waiting: Int
    /// A batch is being reviewed right now.
    public let running: Bool
    public let intervalMinutes: Int
}

public enum ReviewStatus: Hashable, Sendable, Codable {
    case submitted, done, failed
    case unknown(String)

    public init(from decoder: Decoder) throws {
        switch try decoder.singleValueContainer().decode(String.self) {
        case "submitted": self = .submitted
        case "done": self = .done
        case "failed": self = .failed
        case let value: self = .unknown(value)
        }
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        switch self {
        case .submitted: try container.encode("submitted")
        case .done: try container.encode("done")
        case .failed: try container.encode("failed")
        case .unknown(let value): try container.encode(value)
        }
    }
}

/// `GET /api/reviews/{id}`: a batch, with the captures it covered.
public struct ReviewBatch: Sendable, Identifiable {
    public let id: Int
    public let createdAt: Date
    public let status: ReviewStatus
    public let summary: String?
    public let error: String?
    public let completedAt: Date?
    /// The reviewer's thinking, when it shares it, and its answer as written.
    public let reasoning: String?
    public let output: String?
    public let captures: [Capture]
}
