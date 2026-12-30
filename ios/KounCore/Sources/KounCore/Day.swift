import Foundation

/// A calendar day without a time zone, as the server writes them: `2026-12-30`. Days are those of the
/// server's time zone; the app shows them as they are.
public struct Day: Hashable, Comparable, Sendable, Codable, Identifiable, CustomStringConvertible {
    public let year: Int
    public let month: Int
    public let day: Int

    /// Gregorian, in UTC: day arithmetic without daylight saving surprises.
    private static let calendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        calendar.firstWeekday = 2
        calendar.minimumDaysInFirstWeek = 4
        return calendar
    }()

    public init(year: Int, month: Int, day: Int) {
        self.year = year
        self.month = month
        self.day = day
    }

    /// `2026-12-30`.
    public init?(_ string: some StringProtocol) {
        let parts = string.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3, (1...12).contains(parts[1]), (1...31).contains(parts[2]) else { return nil }
        self.init(year: parts[0], month: parts[1], day: parts[2])
    }

    /// The day `date` falls on in `timeZone`.
    public init(_ date: Date, in timeZone: TimeZone = .current) {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        self.init(year: parts.year ?? 1970, month: parts.month ?? 1, day: parts.day ?? 1)
    }

    public static func today(in timeZone: TimeZone = .current) -> Day {
        Day(.now, in: timeZone)
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        let string = try container.decode(String.self)
        guard let day = Day(string) else {
            throw DecodingError.dataCorruptedError(in: container, debugDescription: "Invalid day: \(string)")
        }
        self = day
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(description)
    }

    public var id: String { description }

    public var description: String {
        String(format: "%04d-%02d-%02d", year, month, day)
    }

    /// Midnight UTC of the day, for arithmetic only.
    private var date: Date {
        Self.calendar.date(from: DateComponents(year: year, month: month, day: day)) ?? .distantPast
    }

    public func adding(days: Int) -> Day {
        Day(Self.calendar.date(byAdding: .day, value: days, to: date) ?? date, in: .gmt)
    }

    public func adding(weeks: Int) -> Day {
        adding(days: weeks * 7)
    }

    /// Days from `self` to `other`: positive when `other` is later.
    public func days(to other: Day) -> Int {
        Self.calendar.dateComponents([.day], from: date, to: other.date).day ?? 0
    }

    /// 0 for Monday … 6 for Sunday.
    public var weekdayFromMonday: Int {
        (Self.calendar.component(.weekday, from: date) + 5) % 7
    }

    /// The Monday of its week.
    public var monday: Day {
        adding(days: -weekdayFromMonday)
    }

    /// ISO 8601 week number.
    public var isoWeek: Int {
        Self.calendar.component(.weekOfYear, from: date)
    }

    public static func < (lhs: Day, rhs: Day) -> Bool {
        (lhs.year, lhs.month, lhs.day) < (rhs.year, rhs.month, rhs.day)
    }
}
