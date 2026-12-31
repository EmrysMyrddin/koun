import Foundation

// Types of the server API (docs/api.md), mapped from the generated ones in Payloads.swift. Enums keep
// unknown values instead of failing, so a server that learns a new status or item type does not break
// the app. `Capture`, `ItemRecord` and `NowPlan` are also `Codable`, for the app's caches and the
// upload's answer.

public enum CaptureStatus: Hashable, Sendable, Codable {
    case received, transcribing, classifying, done, needsReview, failed
    case unknown(String)

    public init(rawValue: String) {
        switch rawValue {
        case "received": self = .received
        case "transcribing": self = .transcribing
        case "classifying": self = .classifying
        case "done": self = .done
        case "needs_review": self = .needsReview
        case "failed": self = .failed
        default: self = .unknown(rawValue)
        }
    }

    public init(from decoder: Decoder) throws {
        self.init(rawValue: try decoder.singleValueContainer().decode(String.self))
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }

    public var rawValue: String {
        switch self {
        case .received: "received"
        case .transcribing: "transcribing"
        case .classifying: "classifying"
        case .done: "done"
        case .needsReview: "needs_review"
        case .failed: "failed"
        case .unknown(let value): value
        }
    }

    /// The first pass is still running: the detail is worth polling.
    public var isProcessing: Bool {
        switch self {
        case .received, .transcribing, .classifying: true
        default: false
        }
    }

    public var label: String {
        switch self {
        case .received: "Reçu"
        case .transcribing: "Transcription…"
        case .classifying: "Analyse…"
        case .done: "✅ Traité"
        case .needsReview: "⚠️ À vérifier"
        case .failed: "❌ Échec"
        case .unknown(let value): value
        }
    }
}

public struct Capture: Codable, Hashable, Sendable, Identifiable {
    public let id: UUID
    public let recordedAt: Date
    public let receivedAt: Date
    public let audioMime: String?
    public let status: CaptureStatus
    public let transcript: String?
    public let error: String?
    public let reviewId: Int?
    public let question: String?
    /// What the server made of it; only in the list (`GET /api/captures`) and the detail.
    public let items: [ItemRecord]?
}

public struct CaptureDetail: Sendable {
    public let capture: Capture
    public let items: [ItemRecord]
    public let changes: [ItemChange]
    public let events: [CaptureEvent]
    /// The conversation with the reviewer, oldest first.
    public let messages: [CaptureMessage]

    /// The user's last message, not answered yet: waiting for the review, or being read by `review`.
    public func isWaitingForReply(review: ReviewBatch?) -> Bool {
        guard let last = messages.last, last.author == .user else { return false }
        guard let reviewId = last.reviewId else { return true }
        return review?.id == reviewId && review?.status == .submitted
    }
}

/// A message of the conversation on a capture: the user's, or the reviewer's (or an agent's) question or reply.
public struct CaptureMessage: Hashable, Sendable, Identifiable {
    public let id: Int
    public let at: Date
    public let author: Actor
    /// It asks the user something.
    public let question: Bool
    public let text: String
    /// The user's messages: the review that read it, nil until then. The others: the review that wrote it.
    public let reviewId: Int?
}

public enum ItemState: String, Codable, Hashable, Sendable {
    case active, done, cancelled

    public var label: String {
        switch self {
        case .active: "En cours"
        case .done: "Fait"
        case .cancelled: "Annulé"
        }
    }
}

public struct ItemRecord: Codable, Hashable, Sendable, Identifiable {
    public let id: Int
    /// `nil` for items added without a voice message.
    public let captureId: UUID?
    public let kind: ItemKind
    public let item: ItemContent
    public let doubt: String?
    public internal(set) var state: ItemState
    public let userLocked: Bool
    public let taskRef: String?
    /// The day it is due, and the time ("13:30") when there is one.
    public let dueDate: Day?
    public let dueTime: String?
    public let createdAt: Date
    public let updatedAt: Date

    public var title: String { item.title ?? "Sans titre" }
    public var isActive: Bool { state == .active }

    public func with(state: ItemState) -> ItemRecord {
        var record = self
        record.state = state
        return record
    }
}

public enum ItemKind: Hashable, Sendable, Codable {
    case todo, reminder, event, note, complex
    case unknown(String)

    public init(rawValue: String) {
        switch rawValue {
        case "todo": self = .todo
        case "reminder": self = .reminder
        case "event": self = .event
        case "note": self = .note
        case "complex": self = .complex
        default: self = .unknown(rawValue)
        }
    }

    public init(from decoder: Decoder) throws {
        self.init(rawValue: try decoder.singleValueContainer().decode(String.self))
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }

    public var rawValue: String {
        switch self {
        case .todo: "todo"
        case .reminder: "reminder"
        case .event: "event"
        case .note: "note"
        case .complex: "complex"
        case .unknown(let value): value
        }
    }

    public var label: String {
        switch self {
        case .todo: "À faire"
        case .reminder: "Rappel"
        case .event: "Événement"
        case .note: "Mémoire"
        case .complex: "Agent"
        case .unknown(let value): value
        }
    }
}

/// An `Item` (tagged by `type`), flattened: each type only fills its own fields.
public struct ItemContent: Codable, Hashable, Sendable {
    public let type: ItemKind
    public let title: String?
    public let excerpt: String?
    public let doubt: String?
    /// todo: `Day`
    public let due: String?
    /// reminder: `DayTime`
    public let at: String?
    public let insistence: String?
    /// event: `Day`, `"14:30"`
    public let date: String?
    public let time: String?
    public let durationMinutes: Int?
    public let location: String?
    /// note
    public let content: String?
    public let tags: [String]?
    /// complex
    public let instructions: String?

    init(type: ItemKind, title: String?, excerpt: String?, doubt: String?, due: String? = nil, at: String? = nil,
         insistence: String? = nil, date: String? = nil, time: String? = nil, durationMinutes: Int? = nil,
         location: String? = nil, content: String? = nil, tags: [String]? = nil, instructions: String? = nil) {
        self.type = type
        self.title = title
        self.excerpt = excerpt
        self.doubt = doubt
        self.due = due
        self.at = at
        self.insistence = insistence
        self.date = date
        self.time = time
        self.durationMinutes = durationMinutes
        self.location = location
        self.content = content
        self.tags = tags
        self.instructions = instructions
    }

    /// A reminder that must not be missed.
    public var isImportant: Bool { type == .reminder && insistence == "important" }
}

public enum Actor: Hashable, Sendable, Codable {
    case classifier, reviewer, agent, user
    case unknown(String)

    public init(from decoder: Decoder) throws {
        let value = try decoder.singleValueContainer().decode(String.self)
        switch value {
        case "classifier": self = .classifier
        case "reviewer": self = .reviewer
        case "agent": self = .agent
        case "user": self = .user
        default: self = .unknown(value)
        }
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        switch self {
        case .classifier: try container.encode("classifier")
        case .reviewer: try container.encode("reviewer")
        case .agent: try container.encode("agent")
        case .user: try container.encode("user")
        case .unknown(let value): try container.encode(value)
        }
    }

    public var label: String {
        switch self {
        case .classifier: "Tri rapide"
        case .reviewer: "Relecteur"
        case .agent: "Agent"
        case .user: "Vous"
        case .unknown(let value): value
        }
    }
}

public struct ItemChange: Hashable, Sendable, Identifiable {
    public let id: Int
    public let itemId: Int
    public let at: Date
    public let actor: Actor
    public let action: String
    public let item: ItemContent?
    public let reason: String?

    public var actionLabel: String {
        switch action {
        case "created": "a créé"
        case "updated": "a modifié"
        case "completed": "a marqué fait"
        case "cancelled": "a annulé"
        case "reopened": "a rouvert"
        default: action
        }
    }
}

public struct CaptureEvent: Hashable, Sendable, Identifiable {
    public let id: Int
    public let at: Date
    public let kind: String
    public let message: String
    /// What the step left behind: the model's reasoning and answer, the reviewer's changes…
    public let data: JSONValue?

    public var isError: Bool { kind == "error" }
}

/// Any JSON, for the parts of the API the app only shows.
public enum JSONValue: Codable, Hashable, Sendable {
    case null
    case bool(Bool)
    case number(Double)
    case string(String)
    case array([JSONValue])
    case object([String: JSONValue])

    public init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        if container.decodeNil() {
            self = .null
        } else if let value = try? container.decode(Bool.self) {
            self = .bool(value)
        } else if let value = try? container.decode(Double.self) {
            self = .number(value)
        } else if let value = try? container.decode(String.self) {
            self = .string(value)
        } else if let value = try? container.decode([JSONValue].self) {
            self = .array(value)
        } else {
            self = .object(try container.decode([String: JSONValue].self))
        }
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        switch self {
        case .null: try container.encodeNil()
        case .bool(let value): try container.encode(value)
        case .number(let value): try container.encode(value)
        case .string(let value): try container.encode(value)
        case .array(let value): try container.encode(value)
        case .object(let value): try container.encode(value)
        }
    }

    public subscript(key: String) -> JSONValue? {
        if case .object(let object) = self { object[key] } else { nil }
    }

    public var string: String? {
        if case .string(let value) = self { value } else { nil }
    }

    public var strings: [String] {
        if case .array(let values) = self { values.compactMap(\.string) } else { [] }
    }

    /// Indented JSON; a string that holds JSON is shown as that JSON.
    public var pretty: String {
        if case .string(let text) = self {
            guard let data = text.data(using: .utf8), let parsed = try? JSONDecoder().decode(JSONValue.self, from: data),
                  case .object = parsed else { return text }
            return parsed.pretty
        }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]
        return (try? encoder.encode(self)).map { String(decoding: $0, as: UTF8.self) } ?? ""
    }
}
