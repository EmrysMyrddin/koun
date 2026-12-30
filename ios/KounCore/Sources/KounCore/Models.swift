import Foundation

// Types of the server API (docs/api.md). Enums keep unknown values instead of failing, so a server
// that learns a new status or item type does not break the app.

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
}

public struct CaptureDetail: Decodable, Sendable {
    public let capture: Capture
    public let items: [ItemRecord]
    public let changes: [ItemChange]
    public let events: [CaptureEvent]

    private enum CodingKeys: String, CodingKey {
        case items, changes, events
    }

    public init(from decoder: Decoder) throws {
        capture = try Capture(from: decoder)
        let container = try decoder.container(keyedBy: CodingKeys.self)
        items = try container.decode([ItemRecord].self, forKey: .items)
        changes = try container.decode([ItemChange].self, forKey: .changes)
        events = try container.decode([CaptureEvent].self, forKey: .events)
    }
}

public enum ItemState: String, Codable, Sendable {
    case active, done, cancelled

    public var label: String {
        switch self {
        case .active: "En cours"
        case .done: "Fait"
        case .cancelled: "Annulé"
        }
    }
}

public struct ItemRecord: Decodable, Hashable, Sendable, Identifiable {
    public let id: Int
    public let captureId: UUID
    public let kind: String
    public let item: ItemContent
    public let doubt: String?
    public let state: ItemState
    public let userLocked: Bool
    public let taskRef: String?
    public let createdAt: Date
    public let updatedAt: Date
}

public enum ItemKind: Hashable, Sendable, Decodable {
    case todo, reminder, event, note, complex
    case unknown(String)

    public init(from decoder: Decoder) throws {
        let value = try decoder.singleValueContainer().decode(String.self)
        switch value {
        case "todo": self = .todo
        case "reminder": self = .reminder
        case "event": self = .event
        case "note": self = .note
        case "complex": self = .complex
        default: self = .unknown(value)
        }
    }

    public var label: String {
        switch self {
        case .todo: "☑️ À faire"
        case .reminder: "🔔 Rappel"
        case .event: "📅 Événement"
        case .note: "🧠 Mémoire"
        case .complex: "🤖 Tâche pour les agents"
        case .unknown(let value): value
        }
    }
}

/// An `Item` (tagged by `type`), flattened: each type only fills its own fields.
public struct ItemContent: Decodable, Hashable, Sendable {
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
}

public enum Actor: Hashable, Sendable, Decodable {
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

public struct ItemChange: Decodable, Hashable, Sendable, Identifiable {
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

public struct CaptureEvent: Decodable, Hashable, Sendable, Identifiable {
    public let id: Int
    public let at: Date
    public let kind: String
    public let message: String

    public var isError: Bool { kind == "error" }
}
