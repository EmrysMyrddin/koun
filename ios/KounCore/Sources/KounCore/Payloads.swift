import Foundation

// From the types generated from server/openapi.json (`Components.Schemas`) to the app's. A field the
// server renames or retypes breaks the build here.

typealias Schemas = Components.Schemas

/// Stands for the schema's `Item` (see openapi-generator-config.yaml): the generated `oneOf` throws on
/// a type it does not know, which would fail the whole response. This one keeps it as `unknown`.
enum LenientItem: Codable, Hashable, Sendable {
    case todo(Schemas.TodoItem)
    case reminder(Schemas.ReminderItem)
    case event(Schemas.EventItem)
    case note(Schemas.NoteItem)
    case complex(Schemas.ComplexItem)
    /// Only the fields every item has.
    case unknown(ItemContent)

    private enum CodingKeys: String, CodingKey {
        case type
    }

    init(from decoder: Decoder) throws {
        switch try decoder.container(keyedBy: CodingKeys.self).decode(ItemKind.self, forKey: .type) {
        case .todo: self = .todo(try .init(from: decoder))
        case .reminder: self = .reminder(try .init(from: decoder))
        case .event: self = .event(try .init(from: decoder))
        case .note: self = .note(try .init(from: decoder))
        case .complex: self = .complex(try .init(from: decoder))
        case .unknown: self = .unknown(try .init(from: decoder))
        }
    }

    func encode(to encoder: Encoder) throws {
        switch self {
        case .todo(let item): try item.encode(to: encoder)
        case .reminder(let item): try item.encode(to: encoder)
        case .event(let item): try item.encode(to: encoder)
        case .note(let item): try item.encode(to: encoder)
        case .complex(let item): try item.encode(to: encoder)
        case .unknown(let item): try item.encode(to: encoder)
        }
    }
}

extension ItemContent {
    init(_ item: LenientItem) {
        switch item {
        case .todo(let todo):
            self.init(type: .todo, title: todo.title, excerpt: todo.excerpt, doubt: todo.doubt, due: todo.due)
        case .reminder(let reminder):
            self.init(type: .reminder, title: reminder.title, excerpt: reminder.excerpt, doubt: reminder.doubt,
                      at: reminder.at, insistence: reminder.insistence)
        case .event(let event):
            self.init(type: .event, title: event.title, excerpt: event.excerpt, doubt: event.doubt, date: event.date,
                      time: event.time, durationMinutes: event.durationMinutes, location: event.location)
        case .note(let note):
            self.init(type: .note, title: note.title, excerpt: note.excerpt, doubt: note.doubt, content: note.content,
                      tags: note.tags)
        case .complex(let complex):
            self.init(type: .complex, title: complex.title, excerpt: complex.excerpt, doubt: complex.doubt,
                      instructions: complex.instructions)
        case .unknown(let content):
            self = content
        }
    }
}

/// The fields of a capture, which the list, the detail and a review each send with more.
protocol CapturePayload {
    var id: String { get }
    var recordedAt: Date { get }
    var receivedAt: Date { get }
    var audioMime: String { get }
    var status: CaptureStatus { get }
    var transcript: String? { get }
    var error: String? { get }
    var reviewId: Int64? { get }
    var question: String? { get }
    var items: [Schemas.ItemRecord] { get }
}

extension Schemas.CaptureSummary: CapturePayload {}
extension Schemas.CaptureDetail: CapturePayload {}
extension Schemas.ReviewCapture: CapturePayload {}

extension Capture {
    init(_ capture: some CapturePayload) throws {
        self.init(
            id: try UUID(wire: capture.id), recordedAt: capture.recordedAt, receivedAt: capture.receivedAt,
            audioMime: capture.audioMime, status: capture.status, transcript: capture.transcript,
            error: capture.error, reviewId: capture.reviewId.map(Int.init), question: capture.question,
            items: try capture.items.map(ItemRecord.init)
        )
    }
}

extension CaptureDetail {
    init(_ detail: Schemas.CaptureDetail) throws {
        let capture = try Capture(detail)
        self.init(
            capture: capture, items: capture.items ?? [], changes: detail.changes.map(ItemChange.init),
            events: detail.events.map(CaptureEvent.init), messages: detail.messages.map(CaptureMessage.init)
        )
    }
}

extension CaptureMessage {
    init(_ message: Schemas.CaptureMessage) {
        self.init(id: Int(message.id), at: message.at, author: message.author, question: message.question,
                  text: message.text, reviewId: message.reviewId.map(Int.init))
    }
}

/// The fields of an item, which `/api/now` sends with its completion for the items done today.
protocol ItemRecordPayload {
    var id: Int64 { get }
    var captureId: String? { get }
    var kind: ItemKind { get }
    var item: LenientItem { get }
    var doubt: String? { get }
    var state: ItemState { get }
    var userLocked: Bool { get }
    var taskRef: String? { get }
    var dueDate: String? { get }
    var dueTime: String? { get }
    var createdAt: Date { get }
    var updatedAt: Date { get }
}

extension Schemas.ItemRecord: ItemRecordPayload {}
extension Schemas.DoneItem: ItemRecordPayload {}

extension ItemRecord {
    init(_ record: some ItemRecordPayload) throws {
        self.init(
            id: Int(record.id), captureId: try record.captureId.map(UUID.init(wire:)), kind: record.kind,
            item: ItemContent(record.item), doubt: record.doubt, state: record.state, userLocked: record.userLocked,
            taskRef: record.taskRef, dueDate: try record.dueDate.map(Day.init(wire:)), dueTime: record.dueTime,
            createdAt: record.createdAt, updatedAt: record.updatedAt
        )
    }
}

extension ItemChange {
    init(_ change: Schemas.ItemChange) {
        self.init(id: Int(change.id), itemId: Int(change.itemId), at: change.at, actor: change.actor,
                  action: change.action, item: change.item.map { ItemContent($0.value1) }, reason: change.reason)
    }
}

extension CaptureEvent {
    init(_ event: Schemas.CaptureEvent) {
        // Free-form: read again as `JSONValue`.
        let data = event.data.flatMap { data in
            (try? JSONEncoder().encode(data)).flatMap { try? JSONDecoder().decode(JSONValue.self, from: $0) }
        }
        self.init(id: Int(event.id), at: event.at, kind: event.kind, message: event.message, data: data)
    }
}

extension NowPlan {
    init(_ now: Schemas.Now) throws {
        let records = { (records: [Schemas.ItemRecord]) in try records.map(ItemRecord.init) }
        self.init(
            date: try Day(wire: now.date), time: now.time,
            questions: try now.questions.map {
                Question(captureId: try UUID(wire: $0.captureId), recordedAt: $0.recordedAt, question: $0.question)
            },
            overdue: try records(now.overdue), today: try records(now.today), upcoming: try records(now.upcoming),
            upcomingUntil: try Day(wire: now.upcomingUntil), importantLater: try records(now.importantLater),
            laterCount: now.laterCount, undated: try records(now.undated), agents: try records(now.agents),
            doneToday: try now.doneToday.map {
                Completion(record: try ItemRecord($0), completedBy: $0.completedBy, completedAt: $0.completedAt)
            }
        )
    }
}

extension ReviewerStatus {
    init(_ status: Schemas.ReviewerStatus) {
        self.init(enabled: status.enabled, waiting: status.waiting, running: status.running,
                  intervalMinutes: status.intervalMinutes)
    }
}

extension ReviewBatch {
    init(_ batch: Schemas.ReviewBatch) throws {
        self.init(id: Int(batch.id), createdAt: batch.createdAt, status: batch.status, summary: batch.summary,
                  error: batch.error, completedAt: batch.completedAt, reasoning: batch.reasoning, output: batch.output,
                  captures: try batch.captures.map(Capture.init))
    }
}

extension UUID {
    init(wire string: String) throws {
        guard let id = UUID(uuidString: string) else { throw KounError.invalidResponse }
        self = id
    }
}

extension Day {
    init(wire string: String) throws {
        guard let day = Day(string) else { throw KounError.invalidResponse }
        self = day
    }
}
