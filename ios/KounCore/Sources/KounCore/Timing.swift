import Foundation

/// Today and the time of day ("10:30"), which the lists compare items against.
public struct Clock: Hashable, Sendable {
    public let today: Day
    public let time: String
    public let timeZone: TimeZone

    public init(today: Day, time: String, timeZone: TimeZone = .current) {
        self.today = today
        self.time = time
        self.timeZone = timeZone
    }

    public static func now(in timeZone: TimeZone = .current) -> Clock {
        Clock(today: Day(.now, in: timeZone), time: French.time(.now, in: timeZone), timeZone: timeZone)
    }

    var minutes: Int { Self.minutes(time) ?? 0 }

    /// "13:30" → 810.
    static func minutes(_ time: String) -> Int? {
        let parts = time.split(separator: ":").compactMap { Int($0) }
        return parts.count == 2 ? parts[0] * 60 + parts[1] : nil
    }
}

/// The time column of a task line: "14:00", "Toute la journée", "Lun. 28" and "il y a 2 jours"…
public struct When: Hashable, Sendable {
    public var text: String
    public var sub: String?
    public var late: Bool

    public init(text: String = "", sub: String? = nil, late: Bool = false) {
        self.text = text
        self.sub = sub
        self.late = late
    }

    /// Its time on its day: "14:00", or the whole day.
    public static func time(_ record: ItemRecord) -> When {
        switch (record.dueTime, record.kind) {
        case (let time?, _): When(text: time)
        case (nil, .event): When(text: "Toute la journée")
        case (nil, _): When(text: "Dans la journée")
        }
    }

    /// Late, in "En retard": the day it was due.
    public static func overdue(_ record: ItemRecord, clock: Clock) -> When {
        let date = record.dueDate ?? clock.today
        let days = date.days(to: clock.today)
        let text = days < 7 ? French.weekdayDay(date) : French.shortDate(date, today: clock.today)
        return When(text: text, sub: French.daysAgo(days), late: true)
    }

    /// Today: its time, and how late it is once passed.
    public static func today(_ record: ItemRecord, clock: Clock) -> When {
        var when = time(record)
        if Timing.isLate(record, clock: clock) {
            when.late = true
            if let due = record.dueTime.flatMap(Clock.minutes) {
                when.sub = French.minutesAgo(clock.minutes - due)
            }
        }
        return when
    }

    /// Important, further than the next days.
    public static func later(_ record: ItemRecord, clock: Clock) -> When {
        let date = record.dueDate ?? clock.today
        return When(text: French.weekdayDate(date, today: clock.today), sub: French.daysAway(clock.today.days(to: date)))
    }

    /// A day of the agenda.
    public static func agenda(_ record: ItemRecord, clock: Clock) -> When {
        var when = time(record)
        if Timing.isLate(record, clock: clock) {
            when.late = true
            if let date = record.dueDate, date < clock.today { when.text = "En retard" }
        } else if record.kind == .event, let date = record.dueDate, date < clock.today {
            // Past events are over, nothing to do.
            when.sub = "passé"
        }
        return when
    }
}

public enum Timing {
    /// Timed items first, in time order, then the ones for the whole day: they are the ones to fit in.
    public static func timedFirst(_ records: [ItemRecord]) -> [ItemRecord] {
        records.filter { $0.dueTime != nil } + records.filter { $0.dueTime == nil }
    }

    /// Active and late: a todo or reminder whose day, or time today, has passed. Events are over, not late.
    public static func isLate(_ record: ItemRecord, clock: Clock) -> Bool {
        guard let date = record.dueDate, record.state == .active, record.kind == .todo || record.kind == .reminder else {
            return false
        }
        if date < clock.today { return true }
        guard date == clock.today, let time = record.dueTime else { return false }
        return time <= clock.time
    }

    /// Where the "now" line goes among today's items, already in `timedFirst` order: before the first one
    /// still ahead. `nil` when nothing has a time.
    public static func nowLineIndex(_ ordered: [ItemRecord], clock: Clock) -> Int? {
        guard ordered.contains(where: { $0.dueTime != nil }) else { return nil }
        return ordered.firstIndex { record in record.dueTime.map { $0 > clock.time } ?? true } ?? ordered.count
    }

    /// The next days grouped by day, each in `timedFirst` order.
    public static func byDay(_ records: [ItemRecord]) -> [(day: Day, records: [ItemRecord])] {
        var days: [(day: Day, records: [ItemRecord])] = []
        for record in records {
            guard let date = record.dueDate else { continue }
            if days.last?.day == date {
                days[days.count - 1].records.append(record)
            } else {
                days.append((date, [record]))
            }
        }
        return days.map { ($0.day, timedFirst($0.records)) }
    }

    /// Who closed an item, as "Fait aujourd'hui" says it.
    public static func completedBy(_ actor: Actor) -> String {
        switch actor {
        case .user: "par vous"
        case .agent: "par l'agent"
        case .reviewer: "par le relecteur"
        case .classifier: "dès le message"
        case .unknown(let name): "par \(name)"
        }
    }
}
