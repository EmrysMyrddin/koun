import Foundation
import OpenAPIRuntime

public enum KounDates {
    /// RFC 3339 with the given UTC offset, without fractional seconds: `2026-12-28T23:30:00+01:00`.
    public static func rfc3339(_ date: Date, utcOffset seconds: Int) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        formatter.timeZone = TimeZone(secondsFromGMT: seconds) ?? .gmt
        return formatter.string(from: date)
    }

    /// Parses the server's timestamps, which may carry up to nanoseconds
    /// (`2026-12-28T22:28:09.377997246Z`) or none (`2026-12-28T23:30:00+01:00`).
    public static func parse(_ string: String) -> Date? {
        let plain = ISO8601DateFormatter()
        plain.formatOptions = [.withInternetDateTime]
        guard let dot = string.firstIndex(of: ".") else { return plain.date(from: string) }

        let digits = string[string.index(after: dot)...].prefix(while: \.isNumber)
        let withoutFraction = String(string[..<dot]) + string[digits.endIndex...]
        guard let date = plain.date(from: withoutFraction) else { return nil }
        let fraction = Double("0." + digits) ?? 0
        return date.addingTimeInterval(fraction)
    }

    static func format(_ date: Date) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter.string(from: date)
    }

    // Item dates are local, without offset, prefixed with a French weekday: `vendredi 2027-01-01 13:30`.

    /// Parses a `Day` or a `DayTime` into the user's calendar date (and time, when there is one).
    public static func itemDate(_ string: String) -> DateComponents? {
        let parts = string.split(separator: " ")
        guard parts.count >= 2 else { return nil }
        let day = parts[1].split(separator: "-").compactMap { Int($0) }
        guard day.count == 3 else { return nil }
        var components = DateComponents(year: day[0], month: day[1], day: day[2])
        if parts.count >= 3 {
            let time = parts[2].split(separator: ":").compactMap { Int($0) }
            guard time.count == 2 else { return nil }
            components.hour = time[0]
            components.minute = time[1]
        }
        return components
    }

    /// The day of a `Day` or a `DayTime`, and its time ("13:30") when there is one.
    public static func itemDay(_ string: String) -> (day: Day, time: String?)? {
        guard let parts = itemDate(string), let year = parts.year, let month = parts.month, let day = parts.day else { return nil }
        let time = parts.hour.map { String(format: "%02d:%02d", $0, parts.minute ?? 0) }
        return (Day(year: year, month: month, day: day), time)
    }

    /// `ven. 1 janv.` or `ven. 1 janv. à 13:30`; the raw string when it cannot be read.
    public static func displayItemDate(_ string: String, time: String? = nil) -> String {
        guard var components = itemDate(string) else { return string }
        if let time {
            let parts = time.split(separator: ":").compactMap { Int($0) }
            if parts.count == 2 {
                components.hour = parts[0]
                components.minute = parts[1]
            }
        }
        var calendar = Calendar(identifier: .gregorian)
        calendar.locale = Locale(identifier: "fr_FR")
        guard let date = calendar.date(from: DateComponents(
            year: components.year, month: components.month, day: components.day,
            hour: components.hour ?? 12, minute: components.minute ?? 0
        )) else { return string }

        let style = Date.FormatStyle(locale: Locale(identifier: "fr_FR"), calendar: calendar)
        let day = date.formatted(style.weekday(.abbreviated).day().month(.abbreviated))
        guard let hour = components.hour, let minute = components.minute else { return day }
        return day + " à " + String(format: "%02d:%02d", hour, minute)
    }
}

/// Dates for the generated client: the runtime's ISO 8601 transcoder cannot read nanoseconds. Writes
/// with the device's UTC offset, which the server needs for `recorded_at` ("demain", "vendredi"…).
struct KounDateTranscoder: DateTranscoder {
    var timeZone = TimeZone.current

    func encode(_ date: Date) throws -> String {
        KounDates.rfc3339(date, utcOffset: timeZone.secondsFromGMT(for: date))
    }

    func decode(_ string: String) throws -> Date {
        guard let date = KounDates.parse(string) else {
            throw DecodingError.dataCorrupted(.init(codingPath: [], debugDescription: "Invalid date: \(string)"))
        }
        return date
    }
}

/// For the app's caches, and the upload's answer, which the background session receives as raw data.
public enum KounJSON {
    public static func decoder() -> JSONDecoder {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        decoder.dateDecodingStrategy = .custom { decoder in
            let container = try decoder.singleValueContainer()
            let string = try container.decode(String.self)
            guard let date = KounDates.parse(string) else {
                throw DecodingError.dataCorruptedError(in: container, debugDescription: "Invalid date: \(string)")
            }
            return date
        }
        return decoder
    }

    public static func encoder() -> JSONEncoder {
        let encoder = JSONEncoder()
        encoder.keyEncodingStrategy = .convertToSnakeCase
        encoder.dateEncodingStrategy = .custom { date, encoder in
            var container = encoder.singleValueContainer()
            try container.encode(KounDates.format(date))
        }
        encoder.outputFormatting = [.sortedKeys]
        return encoder
    }
}
