import Foundation

/// Dates and times written as the dashboard writes them (`server/src/dashboard/fr.rs`).
public enum French {
    static let weekdays = ["lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche"]
    static let months = [
        "janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre", "novembre", "décembre",
    ]
    static let monthsShort = ["janv.", "févr.", "mars", "avr.", "mai", "juin", "juil.", "août", "sept.", "oct.", "nov.", "déc."]
    /// Column heads of the agenda.
    public static let weekdaysShort = ["Lun.", "Mar.", "Mer.", "Jeu.", "Ven.", "Sam.", "Dim."]

    public static func capitalize(_ text: String) -> String {
        text.prefix(1).uppercased() + text.dropFirst()
    }

    /// "1er", "2"…
    static func number(_ day: Day) -> String {
        day.day == 1 ? "1er" : String(day.day)
    }

    /// Within six months of today, the year goes without saying, even across New Year.
    static func withYear(_ text: String, _ day: Day, today: Day) -> String {
        abs(today.days(to: day)) <= 183 ? text : "\(text) \(day.year)"
    }

    public static func weekday(_ day: Day) -> String {
        weekdays[day.weekdayFromMonday]
    }

    public static func monthShort(_ day: Day) -> String {
        monthsShort[day.month - 1]
    }

    /// "mardi 29 décembre", with the year when it is far from `today`.
    public static func longDate(_ day: Day, today: Day) -> String {
        withYear("\(weekday(day)) \(number(day)) \(months[day.month - 1])", day, today: today)
    }

    /// "29 déc."
    public static func shortDate(_ day: Day, today: Day) -> String {
        withYear("\(day.day) \(monthShort(day))", day, today: today)
    }

    /// "Mer. 30 déc."
    public static func weekdayDate(_ day: Day, today: Day) -> String {
        "\(weekdaysShort[day.weekdayFromMonday]) \(shortDate(day, today: today))"
    }

    /// "mercredi 30".
    public static func weekdayNumber(_ day: Day) -> String {
        "\(weekday(day)) \(number(day))"
    }

    /// "Lun. 28", for a day close to today.
    public static func weekdayDay(_ day: Day) -> String {
        "\(weekdaysShort[day.weekdayFromMonday]) \(day.day)"
    }

    /// "aujourd'hui", "hier", "demain", or "mardi 29 décembre".
    public static func relativeDay(_ day: Day, today: Day) -> String {
        switch today.days(to: day) {
        case 0: "aujourd'hui"
        case -1: "hier"
        case 1: "demain"
        default: longDate(day, today: today)
        }
    }

    static func plural(_ count: Int, _ word: String) -> String {
        count > 1 ? "\(count) \(word)s" : "\(count) \(word)"
    }

    /// For a day in the past: "hier", "il y a 3 jours", "il y a 2 semaines".
    public static func daysAgo(_ days: Int) -> String {
        switch days {
        case ...0: "aujourd'hui"
        case 1: "hier"
        case 2...13: "il y a \(days) jours"
        default: "il y a \(plural(days / 7, "semaine"))"
        }
    }

    /// For a day ahead: "demain", "dans 5 jours", "dans 3 semaines", "dans 2 mois".
    public static func daysAway(_ days: Int) -> String {
        switch days {
        case ...0: "aujourd'hui"
        case 1: "demain"
        case 2...13: "dans \(days) jours"
        case 14...59: "dans \(days / 7) semaines"
        default: "dans \(days / 30) mois"
        }
    }

    /// "il y a 5 min", "il y a 2 h".
    public static func minutesAgo(_ minutes: Int) -> String {
        switch minutes {
        case ...0: "à l'instant"
        case 1...59: "il y a \(minutes) min"
        default: "il y a \(minutes / 60) h"
        }
    }

    /// "30 min", "1 h", "1 h 30".
    public static func duration(_ minutes: Int) -> String {
        switch (minutes / 60, minutes % 60) {
        case (0, let m): "\(m) min"
        case (let h, 0): "\(h) h"
        case (let h, let m): String(format: "%d h %02d", h, m)
        }
    }

    /// "09:53".
    public static func time(_ date: Date, in timeZone: TimeZone = .current) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let parts = calendar.dateComponents([.hour, .minute], from: date)
        return String(format: "%02d:%02d", parts.hour ?? 0, parts.minute ?? 0)
    }

    /// "09:53" today, "hier, 09:53", otherwise "29 déc., 09:53".
    public static func moment(_ date: Date, today: Day, in timeZone: TimeZone = .current) -> String {
        let time = time(date, in: timeZone)
        let day = Day(date, in: timeZone)
        switch day.days(to: today) {
        case 0: return time
        case 1: return "hier, \(time)"
        default: return "\(shortDate(day, today: today)), \(time)"
        }
    }

    /// The voice message an item comes from: "message de 09:52", "message d'hier, 18:02", "message du 26 déc.".
    public static func source(_ recorded: Date, today: Day, in timeZone: TimeZone = .current) -> String {
        let day = Day(recorded, in: timeZone)
        switch day.days(to: today) {
        case 0: return "message de \(time(recorded, in: timeZone))"
        case 1: return "message d'hier, \(time(recorded, in: timeZone))"
        default: return "message du \(shortDate(day, today: today))"
        }
    }

    /// The title of a range of days: "28 déc. – 7 févr.", the year once at the end when it must be written.
    public static func range(_ start: Day, _ end: Day, today: Day) -> String {
        let from = start.year == end.year ? "\(start.day) \(monthShort(start))" : shortDate(start, today: today)
        return "\(from) – \(shortDate(end, today: today))"
    }

    /// "1 chose", "4 choses".
    public static func count(_ count: Int, _ word: String) -> String {
        plural(count, word)
    }
}
