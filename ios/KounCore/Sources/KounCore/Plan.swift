import Foundation

/// `GET /api/now`: what is left to do, grouped by when (docs/api.md).
public struct NowPlan: Codable, Hashable, Sendable {
    /// Today and the time, in the server's time zone.
    public let date: Day
    public let time: String
    /// Open questions of the reviewer, oldest first.
    public let questions: [Question]
    public let overdue: [ItemRecord]
    public let today: [ItemRecord]
    /// From tomorrow to `upcomingUntil` included.
    public let upcoming: [ItemRecord]
    public let upcomingUntil: Day
    public let importantLater: [ItemRecord]
    /// Other items after `upcomingUntil`, which the agenda shows.
    public let laterCount: Int
    public let undated: [ItemRecord]
    public let agents: [ItemRecord]
    /// Most recent first.
    public let doneToday: [Completion]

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

    private enum CodingKeys: String, CodingKey {
        case completedBy, completedAt
    }

    public init(from decoder: Decoder) throws {
        record = try ItemRecord(from: decoder)
        let container = try decoder.container(keyedBy: CodingKeys.self)
        completedBy = try container.decode(Actor.self, forKey: .completedBy)
        completedAt = try container.decode(Date.self, forKey: .completedAt)
    }

    public func encode(to encoder: Encoder) throws {
        try record.encode(to: encoder)
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(completedBy, forKey: .completedBy)
        try container.encode(completedAt, forKey: .completedAt)
    }
}

/// `GET /api/reviewer`.
public struct ReviewerStatus: Codable, Hashable, Sendable {
    public let enabled: Bool
    /// Captures waiting for the next batch.
    public let waiting: Int
    /// A batch is being reviewed right now.
    public let running: Bool
    public let intervalMinutes: Int
}

public enum ReviewStatus: Hashable, Sendable, Decodable {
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
}

/// `GET /api/reviews/{id}`: a batch, with the captures it covered.
public struct ReviewBatch: Decodable, Sendable, Identifiable {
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
